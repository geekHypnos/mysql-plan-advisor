package advisor.workload;

import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.math.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;

/** Bounded ingestion of MySQL FILE slow logs. Files are independent rotation segments. */
public final class SlowLog {
    public static final String VERSION="mysql-file-v3";
    private static final int MAX_BYTES=65536, MAX_GROUPS=10000, MAX_VALUES=250000, MAX_RETAINED=2_000_000;
    // Do not case-fold ordinary identifiers: lower_case_table_names may be 0.
    private static final Set<String> RESERVED=Set.of("select","from","where","and","or","not","in",
            "is","null","order","by","group","having","limit","join","inner","outer","left","right",
            "as","on","union","all","distinct","between","like","update","delete","insert","into","set");
    private static final Pattern USER=Pattern.compile("^# User(?:@Host)?:\\s*([^\\[\\s]+)\\[");
    private static final Pattern CONNECTION=Pattern.compile("\\sId:\\s*[1-9][0-9]{0,19}$");
    private static final Pattern DB=Pattern.compile("(?i)^use\\s+`?([a-z0-9_$]+)`?;$");
    private static final Pattern SCHEMA=Pattern.compile("(?:^|\\s)Schema:\\s*([a-zA-Z0-9_$]+)(?:\\s|$)");
    private static final Pattern DURATION=Pattern.compile("^# Query_time:\\s*([0-9]{1,10}(?:\\.[0-9]{1,6})?)(?:\\s|$)");
    private static final Pattern SET=Pattern.compile("(?i)^SET timestamp=([0-9]{1,11});$");
    private static final Pattern NUMBER=Pattern.compile("(?i)(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:e[+-]?[0-9]+)?|0x[0-9a-f]+|0b[01]+");
    public record Filter(String user,String schema,Instant from,Instant until){
        public Filter{
            if(from!=null&&until!=null&&!from.isBefore(until))throw new IllegalArgumentException();
        }
        public String scope(){return hash(Objects.toString(user,"")+"\0"+Objects.toString(schema,""));}
    }
    private static final class Event {
        String user,db,error,connection;
        Instant time;
        Long micros;
        final StringBuilder sql=new StringBuilder();
        int bytes;
        boolean userSeen,querySeen,stamped,quit;
    }
    private static final class Group {
        String id,fp,sample;
        Instant first,last;
        BigDecimal seconds=BigDecimal.ZERO;
        long calls;
        boolean template;
        List<Long> times=new ArrayList<>();
        void add(Event e,boolean retain){
            calls++;seconds=seconds.add(BigDecimal.valueOf(e.micros,6));
            if(e.time!=null){
                if(first==null||e.time.isBefore(first))first=e.time;
                if(last==null||last.isBefore(e.time))last=e.time;
            }
            if(!retain)times=null;
            else if(times!=null)times.add(e.micros);
        }
        long quantile(int pct){return times.get((times.size()*pct+99)/100-1);}
        ObjectNode json(boolean include){
            var row=JsonNodeFactory.instance.objectNode().put("checksum",id).put("attribute","fingerprint")
                    .put("fingerprint",include?fp:"opaque:"+id).put("query_count",calls)
                    .put("inputKind",template?"PARAMETER_TEMPLATE":"OBSERVED_SQL");
            if(first!=null)row.put("ts_min",first.toString()).put("ts_max",last.toString());
            if(include && !template)row.putObject("example").put("query",sample);
            row.putObject("metrics").putObject("Query_time").put("sum",seconds.toPlainString());
            row.put("meanMs",seconds.movePointRight(3).divide(BigDecimal.valueOf(calls),MathContext.DECIMAL128));
            if(times==null)row.putNull("p95Ms").putNull("p99Ms").put("percentileReason","RAW_SAMPLE_LIMIT");
            else{
                times.sort(Long::compare);
                row.put("p95Ms",BigDecimal.valueOf(quantile(95),3)).put("p99Ms",BigDecimal.valueOf(quantile(99),3));
            }
            return row;
        }
    }
    private final Map<String,Group> groups=new HashMap<>();
    private final Map<String,Long> rejected=new TreeMap<>();
    private final Filter filter;
    private int retained;
    private long filtered,accepted,administrative,inferredSchema;
    public SlowLog(Filter filter){this.filter=filter;}
    public static String hash(String value){
        try{return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private void reject(String code){rejected.merge(code,1L,Long::sum);}
    private static boolean userHeader(String line){
        return line.startsWith("# User@Host:") || line.startsWith("# User:");
    }
    private static boolean boundary(String line,Event e){
        // Thread_id may precede Query_time (Percona) or follow it (extra metadata).
        return line.startsWith("# Time:")
                || userHeader(line) && (e==null||e.userSeen||e.querySeen)
                || line.startsWith("# Thread_id:") && (e==null||!e.sql.isEmpty()||e.quit)
                || line.startsWith("# Query_time:") && (e==null||e.querySeen);
    }
    public void read(Path path)throws IOException{
        try(var in=new BufferedInputStream(Files.newInputStream(path))){
            byte[] buf=new byte[MAX_BYTES];int n=0;
            Context previous=null;
            Event e=null;boolean oversized=false,orphan=false;
            var decoder=StandardCharsets.UTF_8.newDecoder();
            for(int b;(b=in.read())>=0;){
                if(b!='\n'){
                    if(n<buf.length)buf[n++]=(byte)b;else oversized=true;
                    continue;
                }
                String line;
                boolean invalid=false;
                try{line=decoder.decode(java.nio.ByteBuffer.wrap(buf,0,n)).toString().stripTrailing();}
                catch(CharacterCodingException malformed){line="";invalid=true;}
                if(boundary(line,e)){
                    if(e!=null)previous=finish(e,previous);
                    e=new Event();orphan=false;
                }
                if(e==null){
                    if(!orphan && (invalid || !line.isBlank()&&!line.startsWith("Tcp port:")&&!line.contains("mysqld, Version:")&&!line.startsWith("Time "))){
                        reject("ORPHAN");orphan=true;
                    }
                }else if(oversized || (e.bytes+=n+1)>MAX_BYTES)e.error="OVERSIZE";
                else if(invalid)e.error="INVALID_UTF8";
                else if(e.error==null)line(e,line);
                if(e!=null){
                    e.userSeen|=userHeader(line);
                    e.querySeen|=line.startsWith("# Query_time:");
                }
                n=0;oversized=false;
            }
            if(n!=0||oversized)reject(oversized?"OVERSIZE":"TRUNCATED");
            else if(e!=null)finish(e,previous);
        }
    }
    private static void line(Event e,String line){
        if(line.startsWith("# Time:")){
            try{e.time=Instant.parse(line.substring(7).strip());}
            catch(DateTimeException bad){e.error="INVALID_TIME";}
        }else if(userHeader(line)){
            var m=USER.matcher(line);if(m.find())e.user=m.group(1);
            if(e.user!=null && CONNECTION.matcher(line).find())e.connection=line;
        }else if(line.startsWith("# Query_time:")){
            var m=DURATION.matcher(line);
            if(!m.find())e.error="INVALID_DURATION";
            else e.micros=new BigDecimal(m.group(1)).movePointRight(6).longValueExact();
        }else if(e.sql.isEmpty() && line.startsWith("#")){
            if(line.equals("# administrator command: Quit;"))e.quit=true;
            else if(!e.stamped){
                var m=SCHEMA.matcher(line);if(m.find())e.db=m.group(1);
            }
        }else if(e.sql.isEmpty() && line.isBlank())return;
        else{
            var db=DB.matcher(line.strip());var stamp=SET.matcher(line.strip());
            if(!e.stamped&&e.sql.isEmpty()&&db.matches())e.db=db.group(1);
            else if(!e.stamped&&e.sql.isEmpty()&&stamp.matches()){
                e.stamped=true;
                if(e.time==null)e.time=Instant.ofEpochSecond(Long.parseLong(stamp.group(1)));
            }else e.sql.append(line).append('\n');
        }
    }
    // MySQL FILE suppresses repeated USE lines. Keep only one contiguous, identified
    // session within this physical file. A rejected record must break the chain.
    private record Context(String connection,String db){}
    private Context finish(Event e,Context previous){
        if(e.quit && e.error==null && e.micros!=null && e.stamped && e.sql.isEmpty()){
            administrative++;
            return null;
        }
        boolean inherit=e.db==null && e.stamped && previous!=null && previous.connection.equals(e.connection);
        if(inherit)e.db=previous.db;
        long before=accepted+filtered;
        process(e);
        if(before==accepted+filtered)return null;
        if(inherit)inferredSchema++;
        return e.db!=null && e.stamped && e.connection!=null ? new Context(e.connection,e.db) : null;
    }
    private void process(Event e){
        if(e.quit){reject("MIXED_ADMIN_RECORD");return;}
        if(e.error!=null){reject(e.error);return;}
        if(e.micros==null){reject("INVALID_DURATION");return;}
        String sql=e.sql.toString().strip();
        if(!sql.endsWith(";")){reject("TRUNCATED");return;}
        if(filter.user!=null&&e.user==null || filter.schema!=null&&e.db==null ||
                (filter.from!=null||filter.until!=null)&&e.time==null){reject("MISSING_DIMENSION");return;}
        if(sql.contains("/*!")||sql.contains("/*+")){reject("UNSUPPORTED_COMMENT");return;}
        var tokens=new StringJoiner(" ");
        boolean parameter=false,ended=false;
        try{
            var parser=CCJSqlParserUtil.newParser(sql);
            for(var t=parser.getNextToken();t.kind!=0;t=parser.getNextToken()){
                String w=t.image;
                if(ended){reject("MULTIPLE_STATEMENTS");return;}
                if(tokens.length()==0 && w.equalsIgnoreCase("use")){reject("AMBIGUOUS_USE");return;}
                if(w.equals(";")){ended=true;continue;}
                if(w.equals("?"))parameter=true;
                if(w.startsWith("'")||w.startsWith("\"")||NUMBER.matcher(w).matches()||
                        w.matches("(?is)(?:[xnb]|_[a-z0-9]+)'.*'"))w="?";
                else if(RESERVED.contains(w.toLowerCase(Locale.ROOT)))w=w.toLowerCase(Locale.ROOT);
                tokens.add(w);
            }
        }catch(net.sf.jsqlparser.parser.TokenMgrException|IllegalArgumentException ex){reject("LEXICAL_ERROR");return;}
        if(!ended||tokens.length()==0){reject("LEXICAL_ERROR");return;}
        if(filter.user!=null&&!filter.user.equals(e.user)||filter.schema!=null&&!filter.schema.equals(e.db)
                ||filter.from!=null&&e.time.isBefore(filter.from)||filter.until!=null&&!e.time.isBefore(filter.until)){filtered++;return;}
        String fp=tokens.toString();
        String id=hash(VERSION+"\0"+Objects.toString(e.db,"")+"\0"+parameter+"\0"+fp);
        var g=groups.get(id);
        if(g==null){
            if(groups.size()>=MAX_GROUPS||fp.length()>MAX_BYTES||retained+fp.length()+sql.length()>MAX_RETAINED){
                reject("GROUP_MEMORY_LIMIT");return;
            }
            retained+=fp.length()+sql.length();
            g=new Group();g.fp=fp;g.template=parameter;g.id=id;g.sample=sql;groups.put(id,g);
        }
        g.add(e,++accepted<=MAX_VALUES);
    }
    public ObjectNode report(boolean include){
        var root=JsonNodeFactory.instance.objectNode().put("version",VERSION).put("scope",filter.scope())
            .put("administrative",administrative).put("inferredSchema",inferredSchema)
            .put("accepted",accepted).put("filtered",filtered).put("complete",rejected.isEmpty());
        if(filter.from!=null)root.put("from",filter.from.toString());
        if(filter.until!=null)root.put("until",filter.until.toString());
        var errors=root.putObject("rejected");rejected.forEach(errors::put);
        var rows=root.putArray("classes");
        groups.values().stream().sorted(Comparator.comparing((Group g)->g.seconds).reversed().thenComparing(g->g.id))
                .forEach(g->rows.add(g.json(include)));
        return root;
    }
}
