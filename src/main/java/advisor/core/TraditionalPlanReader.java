package advisor.core;

import java.util.*;
import java.util.regex.Pattern;

/** Parse saved mysql batch TSV, bordered or vertical CLI output without JDBC. */
final class TraditionalPlanReader {
    private static final Pattern VERTICAL_ROW=Pattern.compile("\\*+\\s+([1-9][0-9]*)\\. row\\s+\\*+");
    private static final Pattern FOOTER=Pattern.compile("([0-9]+) rows? in set(?:, [0-9]+ warnings?)?(?: \\(.*\\))?");
    static TraditionalPlan read(String text,TraditionalPlan.Options options){
        Objects.requireNonNull(options);
        if(text==null || text.isBlank())throw invalid("empty input");
        var lines=new ArrayList<>(text.lines().toList());
        while(!lines.isEmpty() && lines.getFirst().isBlank())lines.removeFirst();
        while(!lines.isEmpty() && lines.getLast().isBlank())lines.removeLast();
        if(VERTICAL_ROW.matcher(lines.getFirst().strip()).matches())return vertical(lines,options);
        boolean grid=border(lines.getFirst());
        if(grid){
            var footer=FOOTER.matcher(lines.getLast().strip());
            if(footer.matches()){
                if(!Integer.toString(lines.size()-5).equals(footer.group(1)))throw invalid("grid row count");
                lines.removeLast();
            }
            if(lines.size()<5 || !lines.getFirst().equals(lines.get(2)) || !lines.getFirst().equals(lines.getLast()))
                throw invalid("grid borders");
            lines.removeLast();lines.remove(2);lines.removeFirst();
        }
        var labels=cells(lines.removeFirst(),grid);
        return readRows(labels,lines.stream().map(line->cells(line,grid)).toList(),options);
    }
    // mysql's \G format repeats the column names per row. Never inherit cells
    // from the preceding row or treat colons inside Extra as field separators.
    private static TraditionalPlan vertical(List<String> lines,TraditionalPlan.Options options){
        var rows=new ArrayList<List<String>>();
        var labels=new ArrayList<String>();
        var cells=new LinkedHashMap<String,String>();
        int number=0;
        for(int i=0;i<lines.size();i++){
            String line=lines.get(i).strip();
            if(line.isEmpty())continue;
            var marker=VERTICAL_ROW.matcher(line);
            if(marker.matches()){
                if(number>0)appendVertical(labels,cells,rows);
                if(!Integer.toString(++number).equals(marker.group(1)))throw invalid("vertical row number");
                continue;
            }
            var footer=FOOTER.matcher(line);
            if(i==lines.size()-1 && footer.matches()){
                if(!Integer.toString(number).equals(footer.group(1)))throw invalid("vertical row count");
                break;
            }
            int split=line.indexOf(':');
            if(split<1)throw invalid("vertical field at rows["+(number-1)+"]");
            String key=line.substring(0,split).strip().toLowerCase(Locale.ROOT);
            if(!key.matches("[a-z_][a-z0-9_]*") || cells.putIfAbsent(key,line.substring(split+1).strip())!=null)
                throw invalid("vertical label at rows["+(number-1)+"]");
        }
        appendVertical(labels,cells,rows);
        return readRows(labels,rows,options);
    }
    private static void appendVertical(List<String> labels,Map<String,String> cells,List<List<String>> rows){
        if(cells.isEmpty())throw invalid("empty vertical row");
        if(rows.isEmpty())labels.addAll(cells.keySet());
        if(labels.size()!=cells.size() || !cells.keySet().containsAll(labels))throw invalid("vertical column mismatch");
        rows.add(labels.stream().map(cells::get).toList());
        cells.clear();
    }
    static TraditionalPlan readRows(List<String> labels,List<List<String>> input,TraditionalPlan.Options options){
        var header=labels.stream().map(x->x.toLowerCase(Locale.ROOT)).toList();
        if(header.contains("") || new HashSet<>(header).size()!=header.size() ||
                !header.containsAll(List.of("table","type","select_type")) || input.isEmpty())throw invalid("header or missing rows");
        var rows=new ArrayList<Map<String,String>>();
        var findings=new ArrayList<Finding>();
        for(var fields:input){
            if(fields.size()!=header.size())throw invalid("column count at rows["+rows.size()+"]");
            var row=new LinkedHashMap<String,String>();
            for(int i=0;i<header.size();i++)row.put(header.get(i),fields.get(i));
            String path="rows["+rows.size()+"]";
            String select=row.get("select_type"),access=row.get("type");
            if(options.selectTypes().contains(select))add(findings,path,"SELECT_TYPE","select_type",select,"enum","查询块类型命中筛查配置。");
            if(options.accessTypes().contains(access))add(findings,path,"ACCESS_TYPE","type",access,"enum","访问方式命中筛查配置。");
            boolean leading=rows.isEmpty() && input.size()>1;
            if(!leading && row.containsKey("ref") && missing(row.get("ref")))
                add(findings,path,"NO_REF","ref",row.get("ref"),"text","计划未报告索引查找的引用值。");
            if(!missing(row.get("rows"))){
                long count;
                try{count=Long.parseLong(row.get("rows"));}catch(NumberFormatException ex){throw invalid(path+"/rows");}
                if(count<0)throw invalid(path+"/rows");
                if(manyRows(options,count))
                    add(findings,path,"ESTIMATED_ROWS","rows",count,"rows/scan","每次扫描的预计行数达到筛查阈值。");
            }
            if(!missing(row.get("filtered"))){
                double pct;
                try{pct=Double.parseDouble(row.get("filtered"));}catch(NumberFormatException ex){throw invalid(path+"/filtered");}
                if(!Double.isFinite(pct) || pct<0 || pct>100)throw invalid(path+"/filtered");
                if(highFiltered(options,leading,pct))
                    add(findings,path,"HIGH_FILTERED","filtered",pct,"percent","预计保留比例达到筛查阈值，不代表独立的性能问题。");
            }
            rows.add(row);
        }
        return new TraditionalPlan(rows,findings,TraditionalGlossary.describe(rows,options),null);
    }
    private static boolean manyRows(TraditionalPlan.Options o,long rows){return o.maxRows()>0 && rows>=o.maxRows();}
    private static boolean highFiltered(TraditionalPlan.Options o,boolean leading,double pct){
        return !leading && o.maxFiltered()>0.001 && pct>=o.maxFiltered();
    }
    private static boolean border(String line){return line.matches("\\+(?:-+\\+)+");}
    static List<Finding> reviewAccesses(List<ExplainPlan.Node> rows,TraditionalPlan.Options options){
        var findings=new ArrayList<Finding>();
        for(int i=0;i<rows.size();i++){
            var row=rows.get(i);String path=row.path();
            boolean leading=i==0 && rows.size()>1;
            row.accessType().filter(options.accessTypes()::contains).ifPresent(type->
                    add(findings,path,"ACCESS_TYPE","access_type",type,"enum","访问方式命中筛查配置。"));
            if(!leading && (row.refs().isEmpty() || row.refs().stream().allMatch(TraditionalPlanReader::missing)))
                // Absence is not a fabricated JSON ref value. Anchor the observation at the actual table.
                add(findings,path,"NO_REF","table_name",row.table().orElseThrow(),"name","该表访问未报告索引查找的引用值。");
            row.estimatedRows().filter(n->manyRows(options,n)).ifPresent(n->
                    add(findings,path,"ESTIMATED_ROWS","rows_examined_per_scan",n,"rows/scan","每次扫描的预计行数达到筛查阈值。"));
            row.filteredPercent().filter(n->highFiltered(options,leading,n)).ifPresent(n->
                    add(findings,path,"HIGH_FILTERED","filtered",n,"percent","预计保留比例达到筛查阈值，不代表独立的性能问题。"));
        }
        return List.copyOf(findings);
    }
    private static List<String> cells(String line,boolean grid){
        if(grid){
            if(!line.startsWith("|") || !line.endsWith("|") || line.length()<2)throw invalid("grid row");
            line=line.substring(1,line.length()-1);
        }
        return Arrays.stream(line.split(grid?"\\|":"\\t",-1)).map(String::strip).toList();
    }
    private static boolean missing(String s){return s==null || s.isEmpty() || "NULL".equalsIgnoreCase(s) || "\\N".equals(s);}
    private static IllegalArgumentException invalid(String why){return new IllegalArgumentException("Invalid EXPLAIN table: "+why);}
    private static void add(List<Finding> out,String path,String code,String metric,Object value,String unit,String message){
        out.add(new Finding(code,Finding.Severity.INFO,message,List.of(Evidence.plan(path,metric,value,unit)),
            "结合表规模、选择性和实际负载判断；估算值不是实测耗时。"));
    }
}
