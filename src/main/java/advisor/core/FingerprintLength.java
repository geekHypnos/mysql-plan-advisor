package advisor.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** CLA.012 counts bytes, not SQL characters. Never publishes fingerprints or literal values. */
final class FingerprintLength {
    static final int DEFAULT=2048;
    private static final Set<String> VERBS=Set.of("select","with","update","delete","insert","replace");
    // Percona gives these context-dependent meanings; do not approximate its legacy behavior.
    private static final Set<String> SPECIAL=Set.of("null","asc","value","duplicate","call","use","administrator");
    private static final Pattern TOKEN=Pattern.compile(
            "[ \\t\\r\\n]++|[a-zA-Z_][a-zA-Z_0-9]*+|[0-9]++|'(?:[^'\\\\]++|\\\\.)*+'|`[\\p{L}\\p{N}_-]++`|[(),.*=<>!?;]");
    static void threshold(int max){if(max<0)throw new IllegalArgumentException("Expected a nonnegative fingerprint byte limit");}
    static List<Finding> supplied(String fp,int max){
        threshold(max);
        if(fp==null || fp.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(fp))
            throw new IllegalArgumentException("Expected normalized Percona fingerprint text");
        int bytes=fp.getBytes(StandardCharsets.UTF_8).length;
        return bytes<=max?List.of():List.of(finding(new Evidence("$.perconaFingerprint",null,"fingerprintBytes",bytes,"bytes"),max));
    }
    static List<Finding> append(List<Finding> hits,String sql,int max){
        var bytes=sqlBytes(sql);
        if(bytes.isEmpty() || bytes.getAsInt()<=max)return hits;
        var result=new ArrayList<>(hits);
        result.add(finding(Evidence.sql(new Evidence.Span(0,sql.length()),"fingerprintBytes",bytes.getAsInt(),"bytes"),max));
        return List.copyOf(result);
    }
    private static Finding finding(Evidence location,int max){
        return new Finding("CLA.012",Finding.Severity.INFO,"归一化指纹超过 "+max+" 字节。",List.of(location),
                "检查查询是否承担多个职责；长度不是慢查询证据，不自动拆分 SQL。");
    }

    // Count only source shapes with known transformations. The full Percona implementation
    // is not a SQL lexer; silently substituting an AST pretty-printer gives incorrect sizes.
    static OptionalInt sqlBytes(String sql){
        Matcher token=TOKEN.matcher(sql);
        int i=0,bytes=0;
        boolean pendingSpace=false;
        while(i<sql.length()){
            if(!token.region(i,sql.length()).lookingAt())return OptionalInt.empty();
            int start=i;i=token.end();char c=sql.charAt(start);
            if(space(c)){pendingSpace=bytes!=0;continue;}
            if(bytes==0 && !VERBS.contains(token.group().toLowerCase(Locale.ROOT)))return OptionalInt.empty();
            if(pendingSpace){bytes++;pendingSpace=false;}
            if(c=='\''){
                if(start>0 && (word(sql.charAt(start-1)) || sql.charAt(start-1)=='\''))return OptionalInt.empty();
                bytes++;
            }else if(c=='`'){
                String name=token.group();
                if(!name.equals(name.toLowerCase(Locale.ROOT)) && !name.chars().allMatch(ch->ch<128))return OptionalInt.empty();
                bytes+=name.getBytes(StandardCharsets.UTF_8).length;
            }else if(digit(c)){
                if(start>0 && !space(sql.charAt(start-1)) && "(,=<>!".indexOf(sql.charAt(start-1))<0 ||
                        i<sql.length() && (word(sql.charAt(i)) || sql.charAt(i)=='.'))return OptionalInt.empty();
                bytes++;
            }else if(word(c)){
                String name=token.group().toLowerCase(Locale.ROOT);
                if(SPECIAL.contains(name))return OptionalInt.empty();
                bytes+=i-start;
                if(name.equals("in") || name.equals("values")){
                    if(start==0 || !space(sql.charAt(start-1)))return OptionalInt.empty();
                    int open=skipSpace(sql,i);
                    // The pinned normalizer itself may fail on compact forms such as IN(1).
                    if(open==i)return OptionalInt.empty();
                    int close=endOfGroup(sql,open,token);
                    if(close<0)return OptionalInt.empty();
                    if(name.equals("values")){
                        // Adjoining VALUES rows form one fingerprint group. Spacing around
                        // tuple separators can change the upstream suffix, so decline it.
                        while(close<sql.length() && sql.charAt(close)==','){
                            close=endOfGroup(sql,close+1,token);
                            if(close<0)return OptionalInt.empty();
                        }
                    }
                    if(close!=sql.length() && sql.charAt(close)!=';' &&
                            (!space(sql.charAt(close)) || sql.startsWith(",",skipSpace(sql,close))))return OptionalInt.empty();
                    bytes+=4;i=close; // (?+)
                }
            }else{
                if(c=='(' && start>0 && "=<>!".indexOf(sql.charAt(start-1))>=0)return OptionalInt.empty();
                if(c=='*' && !(start>0 && (space(sql.charAt(start-1)) || "(.".indexOf(sql.charAt(start-1))>=0)))return OptionalInt.empty();
                if(c=='.' && (i==sql.length() || digit(sql.charAt(i))))return OptionalInt.empty();
                bytes++;
            }
        }
        return bytes==0?OptionalInt.empty():OptionalInt.of(bytes);
    }
    private static int endOfGroup(String sql,int start,Matcher token){
        if(start>=sql.length() || sql.charAt(start)!='(')return -1;
        int depth=1;int i=start+1;
        while(i<sql.length() && token.region(i,sql.length()).lookingAt()){
            char c=sql.charAt(i);
            if(c==';')return -1;
            if(c=='(')depth++;
            if(c==')' && --depth==0)return i==start+1?-1:i+1;
            i=token.end();
        }
        return -1;
    }
    private static boolean word(char c){return c>='a' && c<='z' || c>='A' && c<='Z' || c=='_' || digit(c);}
    private static boolean digit(char c){return c>='0' && c<='9';}
    private static boolean space(char c){return c==' ' || c=='\t' || c=='\r' || c=='\n';}
    private static int skipSpace(String s,int i){while(i<s.length() && space(s.charAt(i)))i++;return i;}
}
