package advisor.core;

import java.sql.*;

// Package private: JDBC execution accepts only a validated query.
final class ExplainReader {
    static String read(Connection c,ParsedQuery q) throws SQLException {
        try(var stmt=c.createStatement();var rs=execute(stmt,q)){
            if(!rs.next()) throw new SQLException("EXPLAIN returned no plan");
            return rs.getString(1);
        }
    }
    private static ResultSet execute(Statement stmt,ParsedQuery q)throws SQLException{
        try{return stmt.executeQuery("EXPLAIN FORMAT=JSON "+q.sql());}
        catch(SQLException e){
            TraditionalPlan.Capture.rethrowSessionFailure(e);
            if(e.getErrorCode()<=0)throw e; // No confirmed server rejection.
            throw new ExplainRejectedException(e);
        }
    }
}
