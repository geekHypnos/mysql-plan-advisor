package advisor.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Token classes of vendored Vitess in SOAR c12ae96; NOT the server's reserved-word list. */
public final class FixedVitessWords {
    private static final Set<String> KEYWORDS;
    static {
        try(var stream=Objects.requireNonNull(FixedVitessWords.class.getResourceAsStream("fixed-vitess-keywords.txt"));
            var reader=new BufferedReader(new InputStreamReader(stream,StandardCharsets.US_ASCII))){
            KEYWORDS=Set.copyOf(reader.lines().toList());
        }catch(IOException bad){throw new ExceptionInInitializerError(bad);}
    }
    public static boolean keyword(String value){return KEYWORDS.contains(value.toLowerCase(Locale.ROOT));}
    private FixedVitessWords(){}
    /** Fixed scanner interpretation, not a MySQL session literal decoder. */
    public static String stringValue(String raw){
        if(raw.length()<2)return null;
        char quote=raw.charAt(0);
        if((quote!='\''&&quote!='"')||raw.charAt(raw.length()-1)!=quote)return null;
        var out=new StringBuilder();
        for(int i=1;i<raw.length()-1;i++){
            char c=raw.charAt(i);
            if(c=='\\'){
                if(++i>=raw.length()-1)return null;
                c=switch(raw.charAt(i)){
                    case '0'->0;case 'b'->'\b';case 'n'->'\n';case 'r'->'\r';case 't'->'\t';case 'Z'->26;
                    default->raw.charAt(i);
                };
            }else if(c==quote){if(++i>=raw.length()-1||raw.charAt(i)!=quote)return null;}
            out.append(c);
        }
        return out.toString();
    }
}
