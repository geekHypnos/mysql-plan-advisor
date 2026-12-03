package advisor.core;

import java.util.*;
import java.util.regex.*;

final class TreePlanParser {
    private static final String NUM = "(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?";
    private static final Pattern ACTUAL = Pattern.compile(" \\(actual time=("+NUM+")\\.\\.("+NUM+") rows=("+NUM+") loops=([0-9]+)\\)$");
    private static final Pattern ESTIMATE = Pattern.compile(" \\(cost="+NUM+"(?:\\.\\."+NUM+")?(?: rows=("+NUM+"))?\\)$");

    private record Line(int indent,String body,int number) {}
    private final List<Line> lines = new ArrayList<>();
    private int next;

    static RuntimePlan parse(String text) {
        var parser=new TreePlanParser();
        int number=0;
        for(String raw:text.lines().toList()){
            number++;
            if(raw.isBlank())continue;
            int i=0;while(i<raw.length() && raw.charAt(i)==' ')i++;
            if(!raw.startsWith("-> ",i))throw invalid(number);
            parser.lines.add(new Line(i,raw.substring(i+3).strip(),number));
        }
        if(parser.lines.isEmpty())throw invalid(1);
        var root=parser.node("root",0);
        if(parser.next!=parser.lines.size())throw invalid(parser.lines.get(parser.next).number);
        return new RuntimePlan(root);
    }

    private RuntimePlan.Node node(String path,int depth){
        var line=lines.get(next++);
        if(depth>256)throw invalid(line.number);
        var text=line.body;
        Optional<Double> estimate=Optional.empty(), first=Optional.empty(), inclusive=Optional.empty(), rows=Optional.empty();
        Optional<Long> loops=Optional.empty();
        boolean skipped=text.endsWith(" (never executed)");
        if(skipped)text=text.substring(0,text.length()-" (never executed)".length()).stripTrailing();
        else {
            var actual=ACTUAL.matcher(text);
            if(actual.find()){
                first=number(actual.group(1),line); inclusive=number(actual.group(2),line);
                rows=number(actual.group(3),line); loops=Optional.of(Long.parseLong(actual.group(4)));
                text=text.substring(0,actual.start()).stripTrailing();
            }
        }
        var cost=ESTIMATE.matcher(text);
        if(cost.find()){
            if(cost.group(1)!=null)estimate=number(cost.group(1),line);
            text=text.substring(0,cost.start()).stripTrailing();
        }
        if(text.isBlank() || text.contains(" (actual time=") || text.contains(" (cost="))throw invalid(line.number);
        var children=new ArrayList<RuntimePlan.Node>();
        if(next<lines.size() && lines.get(next).indent>line.indent){
            int childIndent=lines.get(next).indent;
            while(next<lines.size() && lines.get(next).indent>line.indent){
                if(lines.get(next).indent!=childIndent)throw invalid(lines.get(next).number);
                children.add(node(path+"/"+children.size(),depth+1));
            }
        }
        return new RuntimePlan.Node(path,text,estimate,first,inclusive,rows,loops,skipped,children);
    }

    private static Optional<Double> number(String input,Line line){
        double n=Double.parseDouble(input);
        if(!Double.isFinite(n))throw invalid(line.number);
        return Optional.of(n);
    }
    private static IllegalArgumentException invalid(int line){return new IllegalArgumentException("Invalid TREE at line "+line);}
}
