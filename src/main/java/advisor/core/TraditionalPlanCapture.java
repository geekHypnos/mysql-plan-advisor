package advisor.core;

import java.math.BigDecimal;
import java.sql.*;
import java.util.*;

/** All statements use the caller's exclusive connection. No transaction or session settings are changed. */
final class TraditionalPlanCapture {
    static TraditionalPlan read(Connection c,ParsedQuery query,TraditionalPlan.Options rules,TraditionalPlan.Capture capture)throws SQLException{
        TraditionalPlan plan;
        try(var st=c.createStatement();var rs=st.executeQuery("EXPLAIN FORMAT=TRADITIONAL "+query.sql())){
            var md=rs.getMetaData();int width=md.getColumnCount();
            var labels=new ArrayList<String>(width);
            for(int i=1;i<=width;i++)labels.add(md.getColumnLabel(i));
            var cells=new ArrayList<List<String>>();
            while(rs.next()){
                var row=new ArrayList<String>(width);
                for(int i=1;i<=width;i++)row.add(Objects.toString(rs.getString(i),"NULL"));
                cells.add(row);
            }
            try{plan=TraditionalPlanReader.readRows(labels,cells,rules);}
            catch(IllegalArgumentException ex){throw new SQLException("Invalid EXPLAIN FORMAT=TRADITIONAL result",ex);}
        }
        if(!capture.warnings() && !capture.lastQueryCost())return plan;
        var missing=new ArrayList<String>();
        List<TraditionalPlan.Warning> warnings=null;
        // Read warnings BEFORE session status; another statement can replace the diagnostics area.
        if(capture.warnings()){
            try{warnings=warnings(c);}
            catch(SQLException ex){TraditionalPlan.Capture.rethrowSessionFailure(ex);missing.add("warnings");}
        }
        Double cost=null;
        if(capture.lastQueryCost()){
            try{cost=cost(c);}
            catch(SQLException ex){TraditionalPlan.Capture.rethrowSessionFailure(ex);missing.add("lastQueryCost");}
        }
        var hits=new ArrayList<>(plan.findings());
        if(cost!=null && cost>capture.maxQueryCost()){
            var e=Evidence.plan("session.lastQueryCost","Last_query_cost",cost,"cost units");
            hits.add(new Finding("HIGH_QUERY_COST",Finding.Severity.INFO,"会话报告的优化器成本超过筛查阈值。",List.of(e),
                    "成本是估算单位，不是毫秒，也不是已验证的收益；不要归到某个计划节点。"));
        }
        return new TraditionalPlan(plan.rows(),hits,plan.explanations(),new TraditionalPlan.Session(warnings,cost,missing));
    }
    private static List<TraditionalPlan.Warning> warnings(Connection c)throws SQLException{
        var result=new ArrayList<TraditionalPlan.Warning>();
        try(var st=c.createStatement();var rs=st.executeQuery("SHOW WARNINGS")){
            while(rs.next()){
                String level=rs.getString(1),message=rs.getString(3);
                int code;
                try{code=Integer.parseInt(rs.getString(2));}
                catch(NumberFormatException ex){throw new SQLException("Malformed warning code");}
                if(level==null || level.isBlank() || code<0 || message==null)throw new SQLException("Malformed warning row");
                if(code!=1681)result.add(new TraditionalPlan.Warning(level,code,message));
            }
        }
        return result;
    }
    private static double cost(Connection c)throws SQLException{
        try(var st=c.createStatement();var rs=st.executeQuery("SHOW SESSION STATUS WHERE Variable_name = 'Last_query_cost'")){
            if(!rs.next() || !"Last_query_cost".equalsIgnoreCase(rs.getString(1)))throw new SQLException("Missing Last_query_cost");
            String raw=rs.getString(2);
            if(raw==null || rs.next())throw new SQLException("Invalid Last_query_cost result");
            try{
                var number=new BigDecimal(raw);
                double value=number.doubleValue();
                if(number.signum()<0 || !Double.isFinite(value))throw new NumberFormatException();
                return value;
            }catch(NumberFormatException ex){throw new SQLException("Invalid Last_query_cost value");}
        }
    }
}
