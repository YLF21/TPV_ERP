package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.initializeStore;
import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.scalar;
import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.start;
import static com.tpverp.tools.migration.MigrationImportSql.update;
import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MigrationRunLedgerPostgreSqlTest {
    @Test void sourceCountsAndAnApprovalCodeCannotAuthorizeAnUnselectedPartyOmission() throws Exception {
        try (var database=new DesktopImportPostgreSqlTestSupport(); var connection=database.connection()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID(),migration=UUID.randomUUID();
            initializeStore(connection,company,store); connection.setAutoCommit(false);
            start(connection,migration,company,store,"A".repeat(64),"B".repeat(64));
            var counts=new java.util.LinkedHashMap<String,Long>();
            for (String scope : MigrationRunLedger.SCOPES) {
                long omitted=scope.equals("CLIENTES") ? 1 : 0;
                counts.put(scope,omitted);
                MigrationImportSql.reconciliation(connection,migration,company,store,scope,omitted,0,omitted,
                        BigDecimal.ZERO,BigDecimal.ZERO,omitted>0 ? MigrationSourceExpectations.PARTY_OMISSION_CODE : null);
            }
            var expected=new MigrationSourceExpectations("A".repeat(64),"B".repeat(64),counts,0);
            var ledger=new MigrationRunLedger();
            assertEquals("IMPORT_PARTY_OMISSION_MISMATCH_CLIENTES",assertThrows(IllegalStateException.class,
                    ()->ledger.verifySource(connection,migration,company,store,expected)).getMessage());
            assertEquals("IMPORT_PARTY_OMISSION_MISMATCH_CLIENTES",assertThrows(IllegalStateException.class,
                    ()->ledger.finish(connection,migration,company,store)).getMessage());
            assertEquals(0,scalar(connection,"select count(*) from tienda where migracion_datos is not null"));
            connection.rollback();
        }
    }

    @Test void emptyDestinationCountersCannotConcealNonemptyFrozenSourceOrMissingTaxes() throws Exception {
        try(var database=new DesktopImportPostgreSqlTestSupport();var connection=database.connection()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID(),migration=UUID.randomUUID();
            initializeStore(connection,company,store); connection.setAutoCommit(false);
            start(connection,migration,company,store,"A".repeat(64),"B".repeat(64));
            var counts=new java.util.LinkedHashMap<String,Long>();
            for(String scope:MigrationRunLedger.SCOPES) {
                counts.put(scope,0L);
                MigrationImportSql.reconciliation(connection,migration,company,store,scope,0,0,0,BigDecimal.ZERO,BigDecimal.ZERO,null);
            }
            var ledger=new MigrationRunLedger();
            counts.put("PRODUCTOS",1L);
            var source=new MigrationSourceExpectations("A".repeat(64),"B".repeat(64),counts,0);
            assertEquals("IMPORT_SOURCE_COUNT_MISMATCH_PRODUCTOS",assertThrows(IllegalStateException.class,
                    ()->ledger.verifySource(connection,migration,company,store,source)).getMessage());
            counts.put("PRODUCTOS",0L);
            var taxes=new MigrationSourceExpectations("A".repeat(64),"B".repeat(64),counts,1);
            assertEquals("IMPORT_SOURCE_TAX_COUNT_MISMATCH",assertThrows(IllegalStateException.class,
                    ()->ledger.verifySource(connection,migration,company,store,taxes)).getMessage());
            assertEquals(0,scalar(connection,"select count(*) from tienda where migracion_datos is not null"));
            connection.rollback();
        }
    }
    @Test void missingScopeAndInventedDestinationsCannotProduceACompletionReceipt() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection()) {
            UUID company=UUID.randomUUID(), store=UUID.randomUUID(), migration=UUID.randomUUID();
            initializeStore(connection,company,store);
            connection.setAutoCommit(false);
            start(connection,migration,company,store,"A".repeat(64),"B".repeat(64));
            assertEquals("IMPORT_SCOPES_INCOMPLETE",assertThrows(IllegalStateException.class,
                    () -> new MigrationRunLedger().finish(connection,migration,company,store)).getMessage());
            assertEquals(0,scalar(connection,"select count(*) from tienda where migracion_datos is not null"));
            connection.rollback();
            start(connection,migration,company,store,"A".repeat(64),"B".repeat(64));
            for (String scope : MigrationRunLedger.SCOPES) {
                long count=scope.equals("PRODUCTOS") ? 1 : 0;
                MigrationImportSql.reconciliation(connection,migration,company,store,scope,count,count,0,
                        BigDecimal.ZERO,BigDecimal.ZERO,null);
            }
            update(connection,"""
                    insert into migracion_correspondencia values (?,?,?,?,'PRODUCTO','articulo','missing',?,?)
                    """,UUID.randomUUID(),migration,company,store,UUID.randomUUID(),"C".repeat(64));
            assertEquals("IMPORT_COUNT_MISMATCH_PRODUCTOS",assertThrows(IllegalStateException.class,
                    () -> new MigrationRunLedger().finish(connection,migration,company,store)).getMessage());
            assertEquals(0,scalar(connection,"select count(*) from tienda where migracion_datos is not null"));
            connection.rollback();
        }
    }

    @Test void completedRunKeepsOnlyTheStoreReceiptAndPreventsAnotherInitialLoad() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection()) {
            UUID company=UUID.randomUUID(), store=UUID.randomUUID(), migration=UUID.randomUUID();
            initializeStore(connection,company,store);
            connection.setAutoCommit(false);
            start(connection,migration,company,store,"A".repeat(64),"B".repeat(64));
            for (String scope : MigrationRunLedger.SCOPES)
                MigrationImportSql.reconciliation(connection,migration,company,store,scope,0,0,0,BigDecimal.ZERO,BigDecimal.ZERO,null);
            var receipt=new MigrationRunLedger().finish(connection,migration,company,store);
            assertEquals("COMPLETADA",receipt.get("estado"));
            connection.commit();
            assertEquals(0,scalar(connection,"select count(*) from pg_class where relnamespace=pg_my_temp_schema() and relkind='r'"));
            assertThrows(IllegalArgumentException.class,
                    () -> start(connection,UUID.randomUUID(),company,store,"A".repeat(64),"B".repeat(64)));
            connection.rollback();
            assertThrows(IllegalStateException.class,()->update(connection,"update tienda set migracion_datos=null where id=?",store));
            connection.rollback();
        }
    }
}
