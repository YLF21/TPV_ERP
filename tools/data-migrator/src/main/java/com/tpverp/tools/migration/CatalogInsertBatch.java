package com.tpverp.tools.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Small, transaction-owned catalog batches. Never flush from close or an error path. */
final class CatalogInsertBatch implements AutoCloseable {
    static final int PRODUCT_LIMIT = 64;
    static final int EARLY_ANALYZE_PRODUCT_THRESHOLD = 512;

    enum Phase { PRODUCT, IDENTIFIER, PRICE, SUPPLIER, MAPPING }

    private final Connection connection;
    private final Map<Phase, LinkedHashMap<String, PreparedStatement>> statements = new EnumMap<>(Phase.class);
    private final Map<PreparedStatement, Integer> pending = new LinkedHashMap<>();
    private int products;
    private boolean failed;
    private long submittedProducts;
    private boolean statisticsRefreshed;

    CatalogInsertBatch(Connection connection) { this.connection = connection; }

    void add(Phase phase, String sql, Object... values) throws SQLException {
        if (failed) throw new SQLException("CATALOG_BATCH_FAILED");
        var phaseStatements = statements.computeIfAbsent(phase, ignored -> new LinkedHashMap<>());
        var statement = phaseStatements.get(sql);
        if (statement == null) {
            statement = connection.prepareStatement(sql);
            phaseStatements.put(sql, statement);
        }
        MigrationImportSql.bind(statement, values);
        statement.addBatch();
        pending.merge(statement, 1, Integer::sum);
    }

    void completeProduct() throws SQLException {
        if (++products >= PRODUCT_LIMIT) flush();
    }

    void flush() throws SQLException {
        if (failed) throw new SQLException("CATALOG_BATCH_FAILED");
        try {
            for (var phase : Phase.values()) {
                var phaseStatements = statements.get(phase);
                if (phaseStatements == null) continue;
                for (var statement : phaseStatements.values()) {
                    int count = pending.getOrDefault(statement, 0);
                    if (count == 0) continue;
                    int[] result = statement.executeBatch();
                    if (result.length != count) throw new SQLException("CATALOG_BATCH_COUNT_MISMATCH");
                    for (int changed : result) {
                        if (changed != 1 && changed != Statement.SUCCESS_NO_INFO)
                            throw new SQLException("CATALOG_BATCH_INSERT_FAILED");
                    }
                    statement.clearBatch();
                    pending.remove(statement);
                }
            }
            // Count only complete normal products whose entire FK-ordered batch succeeded.
            // The direct code-0 adoption is outside this batch and never advances this count.
            submittedProducts += products;
            products = 0;
            if (!statisticsRefreshed && submittedProducts >= EARLY_ANALYZE_PRODUCT_THRESHOLD) {
                if (connection.getAutoCommit()) throw new SQLException("IMPORT_TRANSACTION_REQUIRED");
                try (var analyze = connection.createStatement()) {
                    analyze.executeUpdate("ANALYZE producto, producto_identificador");
                }
                statisticsRefreshed = true;
            }
        } catch (SQLException error) {
            failed = true;
            discard();
            throw error;
        }
    }

    private void discard() {
        for (var statement : pending.keySet()) {
            try { statement.clearBatch(); } catch (SQLException ignored) { /* Outer transaction rolls back. */ }
        }
        pending.clear();
        products = 0;
    }

    @Override public void close() throws SQLException {
        discard();
        SQLException failure = null;
        for (var phaseStatements : statements.values()) {
            for (var statement : phaseStatements.values()) {
                try { statement.close(); } catch (SQLException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
            }
        }
        statements.clear();
        if (failure != null) throw failure;
    }
}
