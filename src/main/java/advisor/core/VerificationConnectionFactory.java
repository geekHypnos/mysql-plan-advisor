package advisor.core;

import java.sql.*;

/** Supplies a NEW non-pooled physical connection to an isolated MySQL instance,
 * authenticated as a SELECT-only user. The calling verifier or index sampler takes ownership.
 * Do not supply an application's borrowed connection or a pooled proxy. */
@FunctionalInterface
public interface VerificationConnectionFactory {
    Connection open() throws SQLException;
}
