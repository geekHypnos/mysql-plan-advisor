package advisor.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** Pinned SOAR naming policy, not a list of reserved words for the running server. */
final class SchemaNames {
    private record Rule(Pattern pattern,String replacement){}
    private static final Set<String> KEYWORDS;
    private static final Pattern IRREGULAR,INVARIANT;
    private static final List<Rule> RULES;
    static {
        var file=Objects.requireNonNull(SchemaNames.class.getResourceAsStream("soar-names.tsv"),"Missing SOAR naming policy");
        try(var reader=new BufferedReader(new InputStreamReader(file,StandardCharsets.UTF_8))){
            var rows=reader.lines().filter(s->!s.startsWith("#")).map(s->s.split("\t",-1)).iterator();
            KEYWORDS=Set.of(rows.next()[1].split(" "));
            IRREGULAR=Pattern.compile("(?i)(?:^|[^a-z0-9_])(?:"+rows.next()[1]+")$");
            INVARIANT=Pattern.compile("(?i)(?:"+rows.next()[1]+")");
            var rules=new ArrayList<Rule>();
            rows.forEachRemaining(r->rules.add(new Rule(Pattern.compile(r[1]),r[2])));
            RULES=List.copyOf(rules);
        }catch(IOException e){throw new ExceptionInInitializerError(e);}
    }
    static boolean keyword(String name){return KEYWORDS.contains(name.strip().toLowerCase(Locale.ROOT));}
    static boolean plural(String name){
        if(IRREGULAR.matcher(name).find())return true;
        if(INVARIANT.matcher(name).matches())return false;
        for(var rule:RULES){
            var m=rule.pattern().matcher(name);
            if(m.find())return !name.equals(m.replaceAll(rule.replacement()));
        }
        return false;
    }
}
