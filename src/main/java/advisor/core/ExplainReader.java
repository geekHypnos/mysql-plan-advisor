package advisor.core;

import java.sql.*;

// Package private: JDBC execution accepts only a validated query.
final class ExplainReader {
    static String read(Connection c,ParsedQuery q) throws SQLException {
        try(var stmt=c.createStatement();var rs=stmt.executeQuery("EXPLAIN FORMAT=JSON "+q.sql())){
            if(!rs.next()) throw new SQLException("EXPLAIN returned no plan");
            return rs.getString(1);
        }
    }
}
