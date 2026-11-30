package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.initializeStore;
import static com.tpverp.tools.migration.MigrationImportSql.bind;
import static com.tpverp.tools.migration.MigrationImportSql.update;
import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class MigrationIdentifierLockPostgreSqlTest {
    @Test void lookupIndexIsNonUniqueAndSameProductMayReuseItsValueAcrossTypes() throws Exception {
        try (var database=new DesktopImportPostgreSqlTestSupport();var connection=database.connection()) {
            assertEquals(1,count(connection,"""
                    select count(*) from pg_index i
                    join pg_class idx on idx.oid=i.indexrelid
                    join pg_am am on am.oid=idx.relam
                    where i.indrelid='producto_identificador'::regclass
                      and idx.relname='ix_producto_identificador_tienda_valor'
                      and not i.indisunique and i.indisvalid and i.indisready
                      and am.amname='btree' and i.indnkeyatts=2 and i.indnatts=2
                      and i.indpred is null and i.indexprs is null
                      and pg_get_indexdef(i.indexrelid,1,true)='tienda_id'
                      and pg_get_indexdef(i.indexrelid,2,true)='valor'
                    """));
            UUID company=UUID.randomUUID(),store=UUID.randomUUID();
            initializeStore(connection,company,store);
            UUID product=product(connection,store);
            insert(connection,store,product,"CODIGO","ALIAS");
            insert(connection,store,product,"CODIGO_BARRAS","ALIAS");
            assertEquals(2,count(connection,"select count(*) from producto_identificador where valor='ALIAS'"));
            connection.setAutoCommit(false);
            start(connection,company,store);
            insert(connection,store,product,"CODIGO_BARRAS_2","ALIAS");
            assertEquals(3,count(connection,"select count(*) from producto_identificador where valor='ALIAS'"));
            connection.rollback();
        }
    }

    @Test void normalWritesSerializeConflictingValuesUsingAdvisoryLocks() throws Exception {
        concurrentDuplicate(false);
    }

    @Test void importTableLockAvoidsAdvisoryLocksAndStillSerializesOtherWriters() throws Exception {
        concurrentDuplicate(true);
    }

    private void concurrentDuplicate(boolean bulk) throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport();
                var first = database.connection(); var second = database.connection()) {
            UUID company=UUID.randomUUID(), store=UUID.randomUUID();
            initializeStore(first,company,store);
            UUID product=product(first,store), other=product(first,store);
            first.setAutoCommit(false); second.setAutoCommit(false);
            if (bulk) start(first,company,store);
            insert(first,store,product,"CODIGO","SHARED");
            assertEquals(bulk ? 0 : 1, identifierLocks(first,store,"SHARED",null,true));
            // V276's write fence is independent of the V4/V308 per-value lock.
            // It must remain present even when the bulk identifier fast path is used.
            assertEquals(1,count(first,"""
                    select count(*) from pg_locks where pid=pg_backend_pid() and locktype='advisory'
                      and database=(select oid from pg_database where datname=current_database())
                      and classid=0 and objid=774151001 and objsubid=1 and mode='ShareLock' and granted
                    """));
            if (bulk) {
                for (int i=0;i<100;i++) insert(first,store,product(first,store),"CODIGO_BARRAS","BULK-"+i);
                assertEquals(0,identifierLocks(first,store,"SHARED",null,true));
                for (int i=0;i<100;i++) assertEquals(0,identifierLocks(first,store,"BULK-"+i,null,true),
                        "The bulk load must not retain the per-value lock for BULK-"+i);
                var savepoint=first.setSavepoint();
                assertEquals("23505",assertThrows(SQLException.class,
                        () -> insert(first,store,other,"CODIGO_BARRAS","SHARED")).getSQLState());
                first.rollback(savepoint);
            }
            long otherPid=count(second,"select pg_backend_pid()");
            try (var statement=second.createStatement()) { statement.execute("set local statement_timeout='10s'"); }
            var executor=Executors.newSingleThreadExecutor();
            try {
                var result=executor.submit(() -> {
                    try { insert(second,store,other,"CODIGO_BARRAS","SHARED"); return "INSERTED"; }
                    catch (SQLException failure) { return failure.getSQLState(); }
                });
                String waiting=bulk ? "relation" : "advisory";
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                boolean blocked=false;
                while (System.nanoTime()<deadline && !result.isDone()) {
                    long waitingLocks = bulk ? count(first,"select count(*) from pg_locks where pid="+otherPid
                            +" and not granted and locktype='relation' and relation='producto_identificador'::regclass")
                            : identifierLocks(first,store,"SHARED",otherPid,false);
                    if (waitingLocks>0) { blocked=true; break; }
                    Thread.sleep(20);
                }
                assertTrue(blocked,"Competing writer must wait on the actual "+waiting+" lock");
                first.commit();
                assertEquals("23505",result.get(10,TimeUnit.SECONDS));
                second.rollback();
                assertEquals(1,count(first,"select count(*) from producto_identificador where valor='SHARED'"));
            } finally {
                first.rollback(); // Release the blocker even when an assertion fails.
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(12,TimeUnit.SECONDS));
                second.rollback();
            }
        }
    }

    @Test void weakOrUnrelatedLocksDoNotEnableFastPathAndBusyDestinationFailsImmediately() throws Exception {
        try (var database=new DesktopImportPostgreSqlTestSupport();
                var first=database.connection(); var second=database.connection()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID();
            initializeStore(first,company,store);
            UUID product=product(first,store);
            first.setAutoCommit(false); second.setAutoCommit(false);
            update(first,"lock table producto in share row exclusive mode");
            update(first,"lock table producto_identificador in share mode");
            insert(first,store,product,"CODIGO","NORMAL");
            assertEquals(1,identifierLocks(first,store,"NORMAL",null,true));
            var failure=assertThrows(IllegalStateException.class,() -> start(second,company,store));
            assertInstanceOf(SQLException.class,failure.getCause());
            assertEquals("55P03",((SQLException)failure.getCause()).getSQLState());
            second.rollback(); first.rollback();
            // Every admitted mode must remove per-value locks without weakening uniqueness.
            for (String mode : new String[]{"share row exclusive","exclusive","access exclusive"}) {
                update(first,"lock table producto_identificador in "+mode+" mode");
                insert(first,store,product,"CODIGO","STRONG");
                assertEquals(0,identifierLocks(first,store,"STRONG",null,true));
                first.rollback();
            }
        }
    }

    private static void start(Connection connection,UUID company,UUID store) throws SQLException {
        new MigrationRunLedger().start(connection,UUID.randomUUID(),company,store,
                "A".repeat(64),"B".repeat(64),"C".repeat(64),null);
    }
    private static UUID product(Connection connection,UUID store) {
        UUID id=UUID.randomUUID();
        update(connection,"""
                insert into producto(id,tienda_id,familia_id,impuesto_id,nombre,precio_compra,
                    impuestos_incluidos,product_type,discount_type,price_use_mode,activo)
                select ?,?,f.id,t.id,'Test',0,true,'SERVICE','NORMAL','NORMAL',true
                from familia f join impuesto_tienda t on t.tienda_id=f.tienda_id
                where f.tienda_id=? and f.predeterminada and t.predeterminado
                """,id,store,store);
        return id;
    }
    private static void insert(Connection connection,UUID store,UUID product,String type,String value) throws SQLException {
        try (var statement=connection.prepareStatement(
                "insert into producto_identificador(id,tienda_id,producto_id,tipo,valor) values (?,?,?,?,?)")) {
            bind(statement,UUID.randomUUID(),store,product,type,value); statement.executeUpdate();
        }
    }
    private static long count(Connection connection,String sql) throws SQLException {
        try (var statement=connection.createStatement();var result=statement.executeQuery(sql)) {
            assertTrue(result.next()); return result.getLong(1);
        }
    }

    private static long identifierLocks(Connection connection,UUID store,String value,Long pid,boolean granted)
            throws SQLException {
        // pg_locks splits a one-bigint advisory key into unsigned high/low halves.
        // objsubid=1 distinguishes it from the two-integer-key advisory namespace.
        try (var statement=connection.prepareStatement("""
                with identifier_key as (select hashtextextended(?::text || ':' || ?::text,0) as value)
                select count(*) from pg_locks held cross join identifier_key expected
                where held.pid=coalesce(?::integer,pg_backend_pid()) and held.locktype='advisory'
                  and held.database=(select oid from pg_database where datname=current_database())
                  and held.classid::bigint=((expected.value >> 32) & 4294967295::bigint)
                  and held.objid::bigint=(expected.value & 4294967295::bigint)
                  and held.objsubid=1 and held.mode='ExclusiveLock' and held.granted=?
                """)) {
            bind(statement,store.toString(),value,pid,granted);
            try (var rows=statement.executeQuery()) { assertTrue(rows.next()); return rows.getLong(1); }
        }
    }
}
