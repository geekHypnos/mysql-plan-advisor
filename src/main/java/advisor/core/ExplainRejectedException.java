package advisor.core;

import java.sql.SQLException;

/** The server rejected the ordinary JSON EXPLAIN itself, not a later dictionary lookup. */
public final class ExplainRejectedException extends SQLException {
    ExplainRejectedException(SQLException cause){
        super("Server rejected ordinary EXPLAIN",cause.getSQLState(),cause.getErrorCode(),cause);
    }
    public boolean permissionDenied(){
        return switch(getErrorCode()){case 1044,1142,1143,1227 -> true;default -> false;};
    }
}
