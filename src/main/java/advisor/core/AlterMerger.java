package advisor.core;

import java.util.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.statement.alter.Alter;

/** Whole-batch, offline planning. Original clauses and evidence share a single token coordinate system. */
final class AlterMerger {
    private record Target(String schema,String name){
        String folded(){return (schema==null?"":schema+".").toLowerCase(Locale.ROOT)+name.toLowerCase(Locale.ROOT);}
    }
    private record Clause(String text,String check){}
    private static final class Group {
        final String table;
        final List<Clause> clauses=new ArrayList<>();
        final Set<String> changedColumns=new TreeSet<>(String.CASE_INSENSITIVE_ORDER),
                usedColumns=new TreeSet<>(String.CASE_INSENSITIVE_ORDER), indexes=new TreeSet<>(String.CASE_INSENSITIVE_ORDER),
                positions=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        final List<Evidence> evidence=new ArrayList<>();
        Map<String,String> policy;
        boolean dropsColumn,changesExistingIndex,renamed;
        void requireSamePolicy(Map<String,String> options){
            if(policy!=null && !policy.equals(options))throw new IllegalArgumentException("同表语句的显式 ALGORITHM/LOCK 要求不一致。");
            String algorithm=options.get("ALGORITHM"),lock=options.getOrDefault("LOCK","DEFAULT");
            if("INSTANT".equals(algorithm) && !"DEFAULT".equals(lock) || "COPY".equals(algorithm) && "NONE".equals(lock))
                throw new IllegalArgumentException("不兼容的 ALGORITHM/LOCK 组合。");
            policy=options;
        }
        Group(String table){this.table=table;}
        void column(String name){
            if(usedColumns.contains(name) || !changedColumns.add(name))throw conflict(name);
        }
        void uses(String name){
            if(changedColumns.contains(name))throw conflict(name);
            usedColumns.add(name);
        }
        void index(String name){if(!indexes.add(name))throw conflict(name);}
        void dropColumn(String name){column(name);dropsColumn=true;}
        void existingIndex(String name){index(name);changesExistingIndex=true;}
        void position(String anchor){
            if(!positions.add(anchor))throw conflict(anchor);
            if(!anchor.equals("#FIRST"))uses(anchor);
        }
        AlterMergeCandidate finish(boolean regroup){
            if(dropsColumn && changesExistingIndex)
                throw new IllegalArgumentException("DROP COLUMN 可能隐式删除或改变待删除/重命名的已有索引，离线不能确认独立。");
            String prefix="ALTER TABLE "+table+" ";
            String suffix=policy.entrySet().stream().map(e->", "+e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining());
            String candidate=prefix+String.join(", ",clauses.stream().map(Clause::text).toList())+suffix+";";
            // 5.2 rejects ordered ALTER key parts and signed numeric ALTER defaults.
            // Both were lexically validated; only the secondary AST shape check omits their direction/sign.
            String check=prefix+String.join(", ",clauses.stream().map(Clause::check).toList())+suffix;
            if(!(OfflineInput.single(check) instanceof Alter a) || a.getAlterExpressions().size()!=clauses.size()+policy.size())
                throw new IllegalArgumentException("合并候选未通过 ALTER 子句复检。");
            var notes=new ArrayList<>(List.of("在同一 MySQL 版本、schema 和持久表上验证：确认列、索引、约束和外键依赖，检查类型转换、现有数据及唯一性。",
                    "业务须接受合并后变化的提交、失败及锁边界；不依赖中间状态。另行核对在线 DDL 算法、锁与重建成本。"));
            if(renamed)notes.add("确认新表名尚未占用，应用、权限、触发器和外键不依赖中间表名；重命名仅在本次合并的最后生效。");
            if(regroup)notes.add("已明确接受跨独立表分组；调用方须核实不同表之间没有顺序、外键及迁移依赖。");
            return new AlterMergeCandidate(candidate,"PENDING_VALIDATION",notes,evidence);
        }
    }
    private static IllegalArgumentException conflict(String name){return new IllegalArgumentException("列、位置或索引存在重复或依赖："+name);}
    private static IllegalArgumentException syntax(){return new IllegalArgumentException("不支持该 DDL 形态，整批未合并。");}
    static OrderedDdlReview ordered(List<String> statements,boolean merge,boolean consent){
        return ordered(statements,merge,consent,null);
    }
    interface Observer{void accept(int ordinal,String sql,net.sf.jsqlparser.statement.Statement statement);}
    static OrderedDdlReview ordered(List<String> statements,boolean merge,boolean consent,Observer probe){
        if(statements==null||statements.isEmpty()||statements.size()>128)throw syntax();
        var tables=new LinkedHashMap<String,List<OrderedDdlReview.Location>>();
        var fixedTables=new LinkedHashMap<String,List<OrderedDdlReview.Location>>();
        var history=new IndexNameHistory.Projection();
        boolean containsView=false;
        var batch=new StringJoiner(";\n");
        for(int i=0;i<statements.size();i++){
            String sql=statements.get(i);
            try{
                if(sql==null||sql.length()>10000)throw syntax();
                var in=new Input(sql);
                boolean alter=in.take("ALTER"),view=false;
                boolean standaloneRename=!alter && in.take("RENAME");
                if(alter || standaloneRename)in.need("TABLE");
                else if(in.take("CREATE")){
                    if(in.take("OR")){in.need("REPLACE");in.need("VIEW");view=true;}
                    else if(in.take("VIEW"))view=true;
                    else if(in.take("TABLE")){if(in.take("IF")){in.need("NOT");in.need("EXISTS");}}
                    else{in.take("UNIQUE");in.need("INDEX");in.id();in.need("ON");}
                }else if(IndexNameHistory.droppedTable(sql)!=null){
                    in.need("DROP");in.need("TABLE");
                }else{in.need("DROP");in.need("INDEX");in.id();in.need("ON");}
                int begin=in.pos;
                String target=bare(in.id()),name=target;
                if(in.take(".")){name=bare(in.id());target+="."+name;}
                var first=in.tokens.get(begin);var last=in.tokens.get(in.pos-1);
                if(standaloneRename){
                    in.need("TO");in.id();if(in.take("."))in.id();
                    in.take(";");if(!in.end())throw syntax(); // never review only the first pair
                }
                // Preserve literal identifiers for merge authorization. The pinned rewrite
                // counter folds names and omits table renames and standalone DROP INDEX.
                boolean fixedTarget=!standaloneRename && !in.tokens.getFirst().image.equalsIgnoreCase("DROP");
                if(alter && in.pos+1<in.tokens.size() && in.tokens.get(in.pos).image.equalsIgnoreCase("RENAME"))
                    fixedTarget=Set.of("INDEX","KEY","COLUMN").contains(in.tokens.get(in.pos+1).image.toUpperCase(Locale.ROOT));
                var ast=orderedStatement(in,alter);
                if(view && !(ast instanceof net.sf.jsqlparser.statement.create.view.CreateView))throw syntax();
                containsView|=view;
                if(!name.equalsIgnoreCase("dual")){
                    var location=new OrderedDdlReview.Location(i,new Evidence.Span(first.absoluteBegin-1,last.absoluteEnd-1));
                    if(!view)tables.computeIfAbsent(target,k->new ArrayList<>()).add(location);
                    if(fixedTarget)fixedTables.computeIfAbsent(target.toLowerCase(Locale.ROOT),k->new ArrayList<>()).add(location);
                }
                history.accept(sql,ast,in.tokens);
                if(probe!=null)probe.accept(i,sql,ast);
                var end=in.tokens.getLast();
                batch.add(sql.substring(0,end.image.equals(";")?end.absoluteBegin-1:end.absoluteEnd-1));
            }catch(IllegalArgumentException|net.sf.jsqlparser.parser.TokenMgrException unsupported){
                throw new OrderedDdlReview.UnsupportedStatement(i);
            }
        }
        var hits=tables.entrySet().stream().filter(e->e.getValue().size()>1)
                .map(e->new OrderedDdlReview.RepeatedTarget(e.getKey(),e.getValue())).toList();
        String reason="NOT_REQUESTED";Optional<AlterMergeCandidate> candidate=Optional.empty();
        if(merge){
            if(containsView)reason="VIEW_DDL_NOT_MERGEABLE";
            else if(hits.isEmpty())reason="NO_REPEATED_TARGET";
            else if(!consent)reason="SEMANTIC_CONSENT_REQUIRED";
            else if(tables.size()!=1)reason="MULTIPLE_TARGETS_NOT_REGROUPED";
            else try{candidate=Optional.of(merge(batch.toString(),true));reason="CANDIDATE_GENERATED";}
                catch(IllegalArgumentException refused){
                    String msg=Objects.toString(refused.getMessage(),"");
                    reason=msg.contains("重复")||msg.contains("依赖")?"DDL_DEPENDENCY_OR_CONFLICT":"DDL_FORM_OR_POLICY_NOT_MERGEABLE";
                }
        }
        var fixedHits=fixedTables.entrySet().stream().filter(e->e.getValue().size()>1)
                .map(e->new OrderedDdlReview.RepeatedTarget(e.getKey(),e.getValue())).toList();
        return new OrderedDdlReview(hits,reason,candidate,history.steps(),fixedHits);
    }
    private static net.sf.jsqlparser.statement.Statement orderedStatement(Input in,boolean alter){
        try{return OfflineInput.mutation(in.sql);}
        catch(IllegalArgumentException original){
            // MySQL allows RENAME [TO | AS] target. The validation rendering is
            // never returned: observers and candidate generation see original SQL.
            // JSqlParser rejects DROP INDEX ix ON db.t. The complete token shape here is
            // already validated through the target. Never discard trailing clauses or SQL.
            if(in.tokens.getFirst().image.equalsIgnoreCase("DROP")){
                int end=in.pos;in.take(";");if(!in.end())throw original;
                var t=in.tokens;return OfflineInput.single("ALTER TABLE "+
                        in.sql.substring(t.get(4).absoluteBegin-1,t.get(end-1).absoluteEnd-1)+" DROP INDEX "+t.get(2).image);
            }
            int rename=in.pos;
            if(!alter || !in.take("RENAME"))throw original;
            if(!in.take("TO"))in.take("AS");
            int at=in.pos;
            in.id();if(in.take("."))in.id();
            String dest=in.text(at);
            in.take(";");if(!in.end())throw original;
            if(dest.contains(".")){
                String source=in.sql.substring(in.tokens.get(2).absoluteBegin-1,in.tokens.get(rename-1).absoluteEnd-1);
                return OfflineInput.single("RENAME TABLE "+source+" TO "+dest);
            }
            String normalized=in.sql.substring(0,in.tokens.get(rename).absoluteBegin-1)+"RENAME TO "+dest;
            var parsed=OfflineInput.single(normalized);
            if(!(parsed instanceof Alter))throw original;
            return parsed;
        }
    }
    static AlterMergeCandidate merge(String sql){return groups(sql,false).getFirst();}
    static AlterMergeCandidate merge(String sql,boolean acceptTerminalRename){return groups(sql,false,acceptTerminalRename).getFirst();}
    static List<AlterMergeCandidate> groups(String sql,boolean independentTables){return groups(sql,independentTables,false);}
    private static List<AlterMergeCandidate> groups(String sql,boolean independentTables,boolean acceptTerminalRename){
        Input in;
        try{in=new Input(sql);}
        catch(net.sf.jsqlparser.parser.TokenMgrException malformed){throw syntax();}
        var groups=new LinkedHashMap<Target,Group>();
        int count=0;
        while(!in.end()){
            int start=in.pos;
            boolean alter=in.take("ALTER"),create=false,unique=false;
            String index=null;
            boolean standaloneRename=!alter && acceptTerminalRename && in.take("RENAME");
            if(alter||standaloneRename)in.need("TABLE");
            else{
                if(in.take("CREATE")){create=true;unique=in.take("UNIQUE");}else in.need("DROP");
                in.need("INDEX");index=in.id();in.need("ON");
            }
            int tableStart=in.pos;
            String first=bare(in.id());
            Target target=in.take(".")?new Target(first,bare(in.id())):new Target(null,first);
            if(!groups.containsKey(target)){
                if(!groups.isEmpty() && !independentTables)throw new IllegalArgumentException("多表分组需明确确认表之间相互独立。");
                for(var other:groups.keySet()){
                    if(target.folded().equals(other.folded()) || target.name.equalsIgnoreCase(other.name) &&
                            (target.schema==null || other.schema==null))
                        throw new IllegalArgumentException("默认 schema 或表名大小写不明，不能区分目标表。");
                }
            }
            String spelling=in.text(tableStart);
            var g=groups.computeIfAbsent(target,k->new Group(spelling));
            var options=new TreeMap<String,String>();
            int before=g.clauses.size();
            if(standaloneRename){
                in.need("TO");String clause=terminalRename(in,g,target);
                g.clauses.add(new Clause(clause,clause));g.evidence.add(in.evidence(start));
            }else if(alter){
                do{
                    int at=in.pos;
                    if(option(in,options)){g.evidence.add(in.evidence(at));continue;}
                    String check=clause(in,g,target,acceptTerminalRename);
                    String original=in.text(at);
                    g.clauses.add(new Clause(original,check==null?original:check));g.evidence.add(in.evidence(at));
                }while(in.take(","));
            }else{
                String ddl,check;
                if(create){
                    g.index(bare(index));
                    int at=in.pos;
                    String parts=keyParts(in,g);
                    String add=unique?"ADD UNIQUE INDEX ":"ADD INDEX ";
                    ddl=add+index+" "+in.text(at);check=add+index+" "+parts;
                }else{g.existingIndex(bare(index));ddl=check="DROP INDEX "+index;}
                while(option(in,options)){/* standalone index options are whitespace-separated */}
                g.clauses.add(new Clause(ddl,check));g.evidence.add(in.evidence(start));
            }
            if(g.clauses.size()==before)throw syntax();
            if(g.renamed && !options.isEmpty())throw new IllegalArgumentException("暂不合并带显式 ALGORITHM/LOCK 的表重命名。");
            g.requireSamePolicy(options);count++;
            if(!in.end())in.need(";");
        }
        if(count<2)throw new IllegalArgumentException("至少需要两条 DDL。");
        return groups.values().stream().map(g->g.finish(groups.size()>1)).toList();
    }
    private static String terminalRename(Input in,Group g,Target target){
        int at=in.pos;
        String name=bare(in.id());
        var dest=in.take(".")?new Target(name,bare(in.id())):new Target(null,name);
        // A bare name cannot prove the schema of an explicitly qualified source.
        if(!Objects.equals(target.schema(),dest.schema()) || target.name().equalsIgnoreCase(dest.name()))
            throw new IllegalArgumentException("重命名须在同一明确作用域内，不能仅改变名字大小写。");
        if(!in.end() && !(in.pos+1==in.tokens.size() && ";".equals(in.tokens.get(in.pos).image)))
            throw new IllegalArgumentException("表重命名必须是整批最后一个操作。");
        g.renamed=true;
        return "RENAME TO "+in.text(at);
    }
    private static boolean option(Input in,Map<String,String> policy){
        String key;
        if(in.take("ALGORITHM"))key="ALGORITHM";else if(in.take("LOCK"))key="LOCK";else return false;
        in.take("=");String value=in.next().toUpperCase(Locale.ROOT);
        var choices=key.equals("LOCK")?Set.of("DEFAULT","SHARED","NONE","EXCLUSIVE"):Set.of("DEFAULT","INSTANT","INPLACE","COPY");
        if(!choices.contains(value) || policy.put(key,value)!=null)throw syntax();
        return true;
    }
    // Returns an AST-check-only rendering when JSqlParser's ALTER grammar differs from MySQL.
    private static String clause(Input in,Group g,Target target,boolean acceptTerminalRename){
        int start=in.pos;
        if(in.take("ADD")){
            boolean unique=in.take("UNIQUE");
            if(in.take("INDEX") || in.take("KEY")){
                String name=in.id();g.index(bare(name));
                String prefix=in.text(start);
                return prefix+" "+keyParts(in,g);
            }
            if(unique)throw syntax();
            if(in.take("PRIMARY")){
                in.need("KEY");g.index("PRIMARY");
                return "ADD PRIMARY KEY "+keyParts(in,g);
            }
            in.take("COLUMN");g.column(bare(in.id()));return definition(in,g,start);
        }else if(in.take("DROP")){
            if(in.take("INDEX") || in.take("KEY"))g.existingIndex(bare(in.id()));
            else if(in.take("PRIMARY")){in.need("KEY");g.existingIndex("PRIMARY");}
            else{in.need("COLUMN");g.dropColumn(bare(in.id()));}
        }else if(in.take("RENAME")){
            boolean col=in.take("COLUMN");
            if(!col && !in.take("INDEX") && !in.take("KEY")){
                if(!acceptTerminalRename)throw syntax();
                if(!in.take("TO"))in.take("AS");
                return terminalRename(in,g,target);
            }
            String old=bare(in.id());in.need("TO");String next=bare(in.id());
            if(col){g.column(old);g.column(next);}else{g.existingIndex(old);g.index(next);}
        }else if(in.take("MODIFY")){
            in.take("COLUMN");g.column(bare(in.id()));return definition(in,g,start);
        }else if(in.take("CHANGE")){
            in.take("COLUMN");String old=bare(in.id()),next=bare(in.id());g.column(old);
            if(!next.equalsIgnoreCase(old))g.column(next);
            return definition(in,g,start);
        }else throw syntax();
        return null;
    }
    private static String keyParts(Input in,Group g){
        in.need("(");var parts=new ArrayList<String>();
        var seen=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        do{
            int at=in.pos;String col=bare(in.id());
            if(!seen.add(col))throw conflict(col);
            g.uses(col);
            if(in.take("(")){in.number(1,65535);in.need(")");}
            parts.add(in.text(at));
            if(!in.take("ASC"))in.take("DESC");
        }while(in.take(","));
        in.need(")");return "("+String.join(", ",parts)+")";
    }
    private static String definition(Input in,Group g,int start){
        Token sign=null;
        String type=in.next().toUpperCase(Locale.ROOT);
        switch(type){
            case "TINYINT","SMALLINT","MEDIUMINT","INT","INTEGER","BIGINT" -> {
                if(in.take("(")){in.number(1,255);in.need(")");}
                if(!in.take("UNSIGNED"))in.take("SIGNED");
            }
            case "DATE","TEXT","BLOB" -> {}
            case "DATETIME","TIMESTAMP","TIME" -> {if(in.take("(")){in.number(0,6);in.need(")");}}
            case "CHAR","BINARY","VARCHAR","VARBINARY" -> {
                in.need("(");in.number(1,type.startsWith("VAR")?65535:255);in.need(")");
            }
            case "DECIMAL","NUMERIC" -> {
                if(in.take("(")){int p=in.number(1,65);if(in.take(","))in.number(0,Math.min(30,p));in.need(")");}
                in.take("UNSIGNED");
            }
            default -> throw syntax();
        }
        boolean notNull=in.take("NOT");
        if(notNull)in.need("NULL");else in.take("NULL");
        if(in.take("DEFAULT")){
            if(in.take("NULL")){if(notNull)throw syntax();}
            else if(!in.string()){
                if(in.take("-") || in.take("+"))sign=in.tokens.get(in.pos-1);
                if(!in.next().matches("[0-9]+(?:\\.[0-9]+)?"))throw syntax();
            }
        }
        if(in.take("COMMENT") && !in.string())throw syntax();
        if(in.take("FIRST"))g.position("#FIRST");
        else if(in.take("AFTER"))g.position(bare(in.id()));
        if(sign==null)return null;
        // Whitespace prevents DEFAULT-1 from becoming DEFAULT1 in the validation copy.
        return in.sql.substring(in.tokens.get(start).absoluteBegin-1,sign.absoluteBegin-1)+" "+
                in.sql.substring(sign.absoluteEnd-1,in.tokens.get(in.pos-1).absoluteEnd-1);
    }
    private static String bare(String name){return name.charAt(0)=='`'?name.substring(1,name.length()-1):name;}
    /** Consume every non-whitespace source character; a skipped comment is not silently erased. */
    private static final class Input {
        final String sql;final List<Token> tokens=new ArrayList<>();int pos;
        Input(String sql){
            if(sql==null || sql.isBlank())throw syntax();
            this.sql=sql;var parser=CCJSqlParserUtil.newParser(sql);int last=0;
            for(var t=parser.getNextToken();t.kind!=0;t=parser.getNextToken()){
                int a=t.absoluteBegin-1,b=t.absoluteEnd-1;
                if(a<last || b>sql.length() || !sql.substring(last,a).isBlank() || !sql.substring(a,b).equals(t.image))throw syntax();
                tokens.add(t);last=b;
            }
            if(!sql.substring(last).isBlank())throw syntax();
        }
        boolean end(){return pos==tokens.size();}
        String next(){if(end())throw syntax();return tokens.get(pos++).image;}
        boolean take(String s){if(end() || !s.equalsIgnoreCase(tokens.get(pos).image))return false;pos++;return true;}
        void need(String s){if(!take(s))throw syntax();}
        String id(){String s=next();if(!s.matches("[A-Za-z_][A-Za-z0-9_]*|`[A-Za-z_][A-Za-z0-9_]*`"))throw syntax();return s;}
        int number(int min,int max){
            String s=next();if(!s.matches("[0-9]{1,5}"))throw syntax();
            int n=Integer.parseInt(s);if(n<min || n>max)throw syntax();return n;
        }
        boolean string(){
            if(end())return false;
            String s=tokens.get(pos).image;
            if(s.length()<2 || !s.startsWith("'") || !s.endsWith("'") || s.indexOf('\\')>=0)return false;
            pos++;return true;
        }
        String text(int at){return sql.substring(tokens.get(at).absoluteBegin-1,tokens.get(pos-1).absoluteEnd-1);}
        Evidence evidence(int at){
            var span=new Evidence.Span(tokens.get(at).absoluteBegin-1,tokens.get(pos-1).absoluteEnd-1);
            return Evidence.sql(span,"ddl_source",text(at),"sql");
        }
    }
}
