package advisor.workload;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import java.util.*;

/** Fixed SOAR first tries literal equality; its regex branch requires the first match to be nonempty. */
public final class SoarBlacklist {
    public static final SoarBlacklist EMPTY=new SoarBlacklist(List.of(),List.of());
    private record Entry(String literal,Pattern regex){
        static Entry compile(String s){
            if(s==null||s.length()>2048)throw new IllegalArgumentException("invalid blacklist entry");
            try{return new Entry(s,Pattern.compile("(?i)"+s));}
            catch(PatternSyntaxException invalid){return new Entry(s,null);}
        }
        boolean matches(String s){
            if(literal.equals(s))return true;
            if(regex==null)return false;
            var m=regex.matcher(s);return m.find() && m.end()>m.start();
        }
    }
    private final List<Entry> fingerprints,samples;
    public SoarBlacklist(List<String> fp,List<String> sql){
        fingerprints=compile(fp);samples=compile(sql);
    }
    private static List<Entry> compile(List<String> src){
        if(src.size()>256)throw new IllegalArgumentException("too many blacklist entries");
        return src.stream().map(Entry::compile).toList();
    }
    String skipReason(PtDigestReader.Template t){
        if(fingerprints.stream().anyMatch(e->e.matches(t.fingerprint())))return "BLACKLISTED_FINGERPRINT";
        if(t.sample()!=null&&samples.stream().anyMatch(e->e.matches(t.sample())))return "BLACKLISTED_SAMPLE";
        return null;
    }
}
