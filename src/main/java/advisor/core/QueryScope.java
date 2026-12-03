package advisor.core;

import java.util.*;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.FromItem;
import static advisor.core.QueryFacts.Status.*;
import advisor.core.QueryFacts.Owner;
import advisor.core.QueryFacts.Status;

// FROM outputs form a tree. Looking up one name avoids materializing full schemas.
record QueryScope(int block, Output local, QueryScope parent) {
    static String visibleName(FromItem f){
        return f.getAlias()!=null?f.getAlias().getName():f instanceof Table t?t.getName():"";
    }
    record Hit(Status status,Owner owner) {}
    static final Hit UNKNOWN_HIT=new Hit(UNKNOWN,null);
    interface Output {
        // null means known absent, unlike UNKNOWN (cannot safely look further).
        Hit find(String column);
        Hit qualified(String alias,String column);
        boolean contains(Owner instance);
    }
    record TableInstance(Owner owner,Set<String> columns,boolean sourceOnly) implements Output {
        TableInstance(Owner owner,Set<String> columns){this(owner,columns,false);}
        public boolean contains(Owner instance){return owner==instance;}
        public Hit find(String col){return sourceOnly && owner.table()!=null?new Hit(SOURCE_ONLY,owner):columns==null?UNKNOWN_HIT:columns.stream().anyMatch(col::equalsIgnoreCase)?new Hit(BOUND,owner):null;}
        public Hit qualified(String alias,String column){
            if(owner.alias().equals(alias))return Objects.requireNonNullElse(find(column),UNKNOWN_HIT);
            // Without lower_case_table_names, a case-only local match may shadow an outer alias.
            return owner.alias().equalsIgnoreCase(alias)?UNKNOWN_HIT:null;
        }
    }
    record Joined(Output left,Output right,Set<String> using,boolean natural) implements Output {
        public boolean contains(Owner instance){return left.contains(instance) || right.contains(instance);}
        public Hit qualified(String alias,String column){
            var l=left.qualified(alias,column);var r=right.qualified(alias,column);
            if(l==null)return r;if(r==null)return l;
            return new Hit(AMBIGUOUS,null);
        }
        public Hit find(String col){
            var l=left.find(col);var r=right.find(col);
            boolean explicit=using.contains(col.toLowerCase(Locale.ROOT));
            if(explicit && (l==null || r==null))return UNKNOWN_HIT;
            if(l==null)return r;if(r==null)return l;
            if(l.status==AMBIGUOUS || r.status==AMBIGUOUS)return new Hit(AMBIGUOUS,null);
            if(l.status==UNKNOWN || r.status==UNKNOWN)return UNKNOWN_HIT;
            return new Hit(natural||explicit?MERGED:AMBIGUOUS,null);
        }
    }
    Hit bind(String alias,String col){
        for(var s=this;s!=null;s=s.parent){
            if(s.local==null)continue;
            var hit=alias==null?s.local.find(col):s.local.qualified(alias,col);
            if(hit!=null)return hit;
        }return UNKNOWN_HIT;
    }
}
