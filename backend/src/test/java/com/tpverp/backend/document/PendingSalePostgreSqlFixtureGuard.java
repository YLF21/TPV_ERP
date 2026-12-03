package com.tpverp.backend.document;

import java.sql.Connection;
import java.sql.SQLException;

/** Never create or drop test schemas in a store database, even if its JDBC URL was supplied by mistake. */
final class PendingSalePostgreSqlFixtureGuard {
    private PendingSalePostgreSqlFixtureGuard() {}

    static void requireTestDatabase(Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("select current_database()");
             var row = query.executeQuery()) {
            if (!row.next() || !row.getString(1).matches("(?:test_[a-z0-9_]+|[a-z0-9_]+_test|qa_[a-z0-9_]*fixture_[0-9]+)")) {
                throw new IllegalStateException("A dedicated PostgreSQL test database is required");
            }
        }
    }
}
