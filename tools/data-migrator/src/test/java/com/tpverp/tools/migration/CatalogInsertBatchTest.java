package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CatalogInsertBatchTest {
    @Test void analyzesOnceAfterEntireEighthSuccessfulBatchAndBeforeNinth() throws Exception {
        var jdbc = new Jdbc();
        try (var batch = new CatalogInsertBatch(jdbc.connection)) {
            enqueueProducts(batch, 512);
            assertThat(jdbc.executed.subList(jdbc.executed.size()-6,jdbc.executed.size()))
                    .containsExactly("product:64","identifier:64","price:64","supplier:64","mapping:64","ANALYZE");
            enqueueProducts(batch, 1024);
            batch.flush();
        }
        assertThat(jdbc.executed.stream().filter("ANALYZE"::equals).count()).isEqualTo(1);
        assertThat(jdbc.executed.get(41)).isEqualTo("product:64");
    }

    @Test void smallFinalBatchAndCloseDoNotAnalyze() throws Exception {
        var jdbc = new Jdbc();
        try (var batch = new CatalogInsertBatch(jdbc.connection)) {
            enqueueProducts(batch, 511);
            batch.flush();
        }
        assertThat(jdbc.executed).doesNotContain("ANALYZE");
    }

    @Test void directCodeZeroBarrierDoesNotCountAsANormalProduct() throws Exception {
        var jdbc = new Jdbc();
        try (var batch = new CatalogInsertBatch(jdbc.connection)) {
            enqueueProducts(batch, 511);
            batch.flush(); // Existing writer barrier, before direct code-0 adoption.
            jdbc.executed.add("DIRECT_CODE_ZERO"); // Direct writer does not call completeProduct.
            batch.flush(); // Empty barrier must not advance the threshold.
            assertThat(jdbc.executed).doesNotContain("ANALYZE");
            enqueueProducts(batch, 1);
            assertThat(jdbc.executed).doesNotContain("ANALYZE");
            batch.flush();
        }
        assertThat(jdbc.executed.get(jdbc.executed.size()-1)).isEqualTo("ANALYZE");
        assertThat(jdbc.executed.stream().filter("ANALYZE"::equals).count()).isEqualTo(1);
    }

    @Test void thresholdBatchFailureNeverAnalyzesOrRetriesOnClose() throws Exception {
        for (String phase : List.of("product","identifier","price","supplier","mapping")) {
            var jdbc = new Jdbc();
            var batch = new CatalogInsertBatch(jdbc.connection);
            enqueueProducts(batch, 448);
            jdbc.failOn = phase;
            assertThatThrownBy(() -> enqueueProducts(batch,64)).isInstanceOf(SQLException.class);
            assertThatThrownBy(batch::flush).hasMessage("CATALOG_BATCH_FAILED");
            batch.close();
            assertThat(jdbc.executed).doesNotContain("ANALYZE");
        }
    }

    @Test void statisticsFailurePropagatesAndNeverRetries() throws Exception {
        var jdbc = new Jdbc(); jdbc.failAnalyze = true;
        var batch = new CatalogInsertBatch(jdbc.connection);
        assertThatThrownBy(() -> enqueueProducts(batch,512)).hasMessage("synthetic analyze failure");
        assertThatThrownBy(batch::flush).hasMessage("CATALOG_BATCH_FAILED");
        batch.close();
        assertThat(jdbc.executed.stream().filter("ANALYZE"::equals).count()).isEqualTo(1);
    }

    @Test void analyzeCannotEscapeTheImportTransaction() throws Exception {
        var jdbc = new Jdbc(); when(jdbc.connection.getAutoCommit()).thenReturn(true);
        try (var batch = new CatalogInsertBatch(jdbc.connection)) {
            assertThatThrownBy(() -> enqueueProducts(batch,512)).hasMessage("IMPORT_TRANSACTION_REQUIRED");
        }
        assertThat(jdbc.executed).doesNotContain("ANALYZE");
    }

    private static void enqueueProducts(CatalogInsertBatch batch,int count) throws Exception {
        for(int i=0;i<count;i++) {
            for(var phase:CatalogInsertBatch.Phase.values()) batch.add(phase,phase.name().toLowerCase(java.util.Locale.ROOT),i);
            batch.completeProduct();
        }
    }
    @Test void flushesInForeignKeyOrderRegardlessOfEnqueueOrder() throws Exception {
        var jdbc = new Jdbc();
        try (var batch = new CatalogInsertBatch(jdbc.connection)) {
            batch.add(CatalogInsertBatch.Phase.MAPPING, "mapping", "m");
            batch.add(CatalogInsertBatch.Phase.PRICE, "price", "p");
            batch.add(CatalogInsertBatch.Phase.IDENTIFIER, "identifier", "i");
            batch.add(CatalogInsertBatch.Phase.SUPPLIER, "supplier", "s");
            batch.add(CatalogInsertBatch.Phase.PRODUCT, "product", "x");
            batch.completeProduct();
            batch.flush();
        }
        assertThat(jdbc.executed).containsExactly("product:1", "identifier:1", "price:1", "supplier:1", "mapping:1");
    }

    @Test void limitIsSixtyFourProductsAndFinalFlushKeepsRemainder() throws Exception {
        var jdbc = new Jdbc();
        try (var batch = new CatalogInsertBatch(jdbc.connection)) {
            for (int i = 0; i < CatalogInsertBatch.PRODUCT_LIMIT - 1; i++) {
                batch.add(CatalogInsertBatch.Phase.PRODUCT, "product", i);
                batch.completeProduct();
            }
            assertThat(jdbc.executed).isEmpty();
            batch.add(CatalogInsertBatch.Phase.PRODUCT, "product", 63);
            batch.completeProduct();
            assertThat(jdbc.executed).containsExactly("product:64");
            batch.add(CatalogInsertBatch.Phase.PRODUCT, "product", 64);
            batch.completeProduct();
            batch.flush();
        }
        assertThat(jdbc.executed).containsExactly("product:64", "product:1");
    }

    @Test void failedPhaseNeverFlushesLaterPhasesOrOnClose() throws Exception {
        var jdbc = new Jdbc();
        jdbc.failOn = "identifier";
        var batch = new CatalogInsertBatch(jdbc.connection);
        batch.add(CatalogInsertBatch.Phase.PRODUCT, "product", "x");
        batch.add(CatalogInsertBatch.Phase.IDENTIFIER, "identifier", "i");
        batch.add(CatalogInsertBatch.Phase.PRICE, "price", "p");
        assertThatThrownBy(batch::flush).isInstanceOf(SQLException.class).hasMessage("synthetic failure");
        assertThatThrownBy(batch::flush).isInstanceOf(SQLException.class).hasMessage("CATALOG_BATCH_FAILED");
        batch.close();
        assertThat(jdbc.executed).containsExactly("product:1");
    }

    @Test void closeDiscardsUnflushedRowsWithoutWriting() throws Exception {
        var jdbc = new Jdbc();
        var batch = new CatalogInsertBatch(jdbc.connection);
        batch.add(CatalogInsertBatch.Phase.PRODUCT, "product", "x");
        batch.close();
        assertThat(jdbc.executed).isEmpty();
    }

    @Test void acceptsOnlyOneRowOrSuccessNoInfoPerIndividualInsert() throws Exception {
        for (int invalid : new int[] {0, 2, -1, java.sql.Statement.EXECUTE_FAILED}) {
            var jdbc = new Jdbc();
            jdbc.reportedCount = invalid;
            try (var batch = new CatalogInsertBatch(jdbc.connection)) {
                batch.add(CatalogInsertBatch.Phase.PRODUCT, "product", "x");
                assertThatThrownBy(batch::flush).isInstanceOf(SQLException.class)
                        .hasMessage("CATALOG_BATCH_INSERT_FAILED");
            }
        }
        var jdbc = new Jdbc();
        jdbc.reportedCount = java.sql.Statement.SUCCESS_NO_INFO;
        try (var batch = new CatalogInsertBatch(jdbc.connection)) {
            batch.add(CatalogInsertBatch.Phase.PRODUCT, "product", "x");
            batch.flush();
        }
        assertThat(jdbc.executed).containsExactly("product:1");
    }

    private static final class Jdbc {
        final Connection connection = mock(Connection.class);
        final Map<String, Integer> queued = new HashMap<>();
        final List<String> executed = new ArrayList<>();
        String failOn;
        int reportedCount = 1;
        boolean failAnalyze;

        Jdbc() throws SQLException {
            when(connection.createStatement()).thenAnswer(ignored -> {
                Statement statement=mock(Statement.class);
                when(statement.executeUpdate("ANALYZE producto, producto_identificador")).thenAnswer(call -> {
                    executed.add("ANALYZE");
                    if(failAnalyze) throw new SQLException("synthetic analyze failure");
                    return 0;
                });
                return statement;
            });
            when(connection.prepareStatement(anyString())).thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                PreparedStatement statement = mock(PreparedStatement.class);
                doAnswer(ignored -> { queued.merge(sql, 1, Integer::sum); return null; }).when(statement).addBatch();
                doAnswer(ignored -> { queued.put(sql, 0); return null; }).when(statement).clearBatch();
                when(statement.executeBatch()).thenAnswer(ignored -> {
                    if (sql.equals(failOn)) throw new SQLException("synthetic failure");
                    int count = queued.getOrDefault(sql, 0);
                    executed.add(sql + ":" + count);
                    queued.put(sql, 0);
                    int[] result = new int[count];
                    java.util.Arrays.fill(result, reportedCount);
                    return result;
                });
                return statement;
            });
        }
    }
}
