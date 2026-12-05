package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.MigrationImportSql.update;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tpverp.tools.migration.backup.ExternalCommandRunner.CommandRequest;
import com.tpverp.tools.migration.backup.ProcessExternalCommandRunner;
import com.tpverp.tools.migration.config.MigrationProperties;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Explicit opt-in, synthetic data only. Creates two UUID-named databases and never
 * connects to, restores into, or drops the database named in TPV_ERP_TEST_DB_URL.
 * Requires PostgreSQL 18, CREATEDB/extension rights and the actual PostgreSQL CLI.
 */
@EnabledIfEnvironmentVariable(named = "TPV_MIGRATION_FRESH_INSTALLATION", matches = "1")
class DesktopGatewayFreshInstallationPostgreSqlTest {
    private static final int PRODUCT_COUNT = 10_000;
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    @EnabledIfEnvironmentVariable(named = "TPV_MIGRATION_BATCH_ROLLBACK_TEST", matches = "1")
    void rollsBackRealDatabaseFailureAfterEarlyAnalyze() throws Exception {
        final int productCount = CatalogInsertBatch.EARLY_ANALYZE_PRODUCT_THRESHOLD + 2;
        assertThat(productCount).isEqualTo(514);
        Path source = DesktopImportPostgreSqlTest.createSource(temporary.resolve("synthetic-rollback.BHB"), productCount);
        Path backups = Files.createDirectory(temporary.resolve("rollback-backups"));
        Path migrations = Path.of("../../backend/src/main/resources/db/migration").toAbsolutePath().normalize();
        try (var databases = new OwnedDatabases()) {
            String target = databases.create("source");
            migrate(databases, target, migrations, "307");
            UUID company = UUID.randomUUID(), store = UUID.randomUUID();
            try (var connection = databases.connection(target)) {
                initializeFreshInstallation(connection, company, store);
            }
            migrate(databases, target, migrations, "310");
            String nativeProduct, nativeIdentifier, nativePrice;
            try (var connection = databases.connection(target)) {
                // Fixture only: raise after observing the actual post-ANALYZE planner rows in this transaction.
                update(connection,"""
                    create function qa_fail_after_analyze() returns trigger language plpgsql as $$
                    begin
                      if NEW.valor='B000000000514' then
                        if (select reltuples from pg_class where oid='producto'::regclass)<513
                          or (select reltuples from pg_class where oid='producto_identificador'::regclass)<1025 then
                          raise exception 'EARLY_ANALYZE_NOT_OBSERVED' using errcode='P0001';
                        end if;
                        raise exception 'POST_ANALYZE_CONFIRMED_SYNTHETIC_FAILURE' using errcode='23514';
                      end if;
                      return NEW;
                    end; $$
                    """);
                update(connection,"create trigger qa_fail_after_analyze before insert on producto_identificador for each row execute function qa_fail_after_analyze()");
                nativeProduct = scalar(connection, "select id::text from producto");
                nativeIdentifier = scalar(connection, "select id::text from producto_identificador where valor='0'");
                nativePrice = scalar(connection, "select id::text from producto_precio where tarifa='VENTA' and importe=0");
            }
            MigrationProperties properties = properties(databases, target);
            try (var gateway = new DesktopMigrationGateway(json, properties)) {
                JsonNode opened = json.valueToTree(gateway.dispatch("OPEN", json.valueToTree(Map.of("source", source.toString()))));
                JsonNode plan = plan(opened.path("sourceSha256").asText());
                ObjectNode resolution = (ObjectNode) json.valueToTree(gateway.dispatch("RESOLUTIONS", json.createObjectNode()));
                Map<String,String> syntheticDocuments = Map.of("CUSTOMER:0001","SYNTHETIC-CUSTOMER-0001",
                        "CUSTOMER:0002","SYNTHETIC-CUSTOMER-0002", "SUPPLIER:0007","SYNTHETIC-SUPPLIER-0007");
                for (JsonNode party : resolution.path("parties")) {
                    String key = party.path("kind").asText()+":"+party.path("sourceId").asText();
                    assertThat(syntheticDocuments).containsKey(key);
                    ((ObjectNode) party).put("resolvedDocumentType", "OTRO")
                            .put("resolvedDocumentNumber", syntheticDocuments.get(key));
                }
                JsonNode request = json.valueToTree(Map.of("companyId",company.toString(), "storeId",store.toString(),
                        "backupDirectory",backups.toString(), "plan",plan, "resolution",resolution));
                JsonNode checked = json.valueToTree(gateway.dispatch("CHECK_TARGET", request));
                assertThat(checked.path("accepted").asBoolean()).as("CHECK_TARGET: %s", checked).isTrue();
                JsonNode prepared = json.valueToTree(gateway.dispatch("PREPARE", request));
                assertThat(prepared.path("accepted").asBoolean()).as("PREPARE: %s", prepared).isTrue();
                var error = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> gateway.dispatch("IMPORT", json.valueToTree(Map.of(
                        "preparedToken",prepared.path("preparedToken").asText(), "confirm",true))));
                assertThat(error).hasMessage("IMPORT_ROLLED_BACK");
                assertThat(error.getCause()).hasMessage("IMPORT_WRITE_REJECTED");
                assertThat(error.getCause().getCause()).isInstanceOf(SQLException.class);
                assertThat(((SQLException) error.getCause().getCause()).getSQLState()).isEqualTo("23514");
                assertThat(error.getCause().getCause().getMessage()).contains("POST_ANALYZE_CONFIRMED_SYNTHETIC_FAILURE");
                JsonNode recovery = json.valueToTree(gateway.dispatch("RECOVER_RECEIPT", json.valueToTree(Map.of(
                        "companyId",company.toString(), "storeId",store.toString(),
                        "sourceSha256",opened.path("sourceSha256").asText(),
                        "expectedPlanSha256",prepared.path("expectedReceipt").path("planSha256").asText(),
                        "expectedMigrationId",prepared.path("expectedReceipt").path("migrationId").asText()))));
                assertThat(recovery.path("status").asText()).isEqualTo("NOT_FOUND");
                assertThat(recovery.path("retryAllowed").asBoolean()).isFalse();
            }
            try (var connection = databases.connection(target)) {
                assertThat(scalar(connection, "select count(*) from producto")).isEqualTo("1");
                assertThat(scalar(connection, "select id::text from producto")).isEqualTo(nativeProduct);
                assertThat(scalar(connection, "select count(*) from producto where id='" + nativeProduct
                        + "' and nombre='ARTÍCULO VARIOS' and version=0")).isEqualTo("1");
                assertThat(scalar(connection, "select count(*) from producto p join impuesto_tienda t on t.id=p.impuesto_id "
                        + "where p.id='" + nativeProduct + "' and t.predeterminado and t.porcentaje=21")).isEqualTo("1");
                assertThat(scalar(connection, "select count(*) from producto_identificador")).isEqualTo("1");
                assertThat(scalar(connection, "select id::text from producto_identificador where valor='0'")).isEqualTo(nativeIdentifier);
                assertThat(scalar(connection, "select count(*) from producto_precio")).isEqualTo("1");
                assertThat(scalar(connection, "select id::text from producto_precio where tarifa='VENTA' and importe=0")).isEqualTo(nativePrice);
                for (String table : List.of("producto_proveedor", "existencia", "cliente", "proveedor", "documento",
                        "documento_linea", "vale", "miembro", "member_balance_lot"))
                    assertThat(scalar(connection, "select count(*) from " + table)).as(table).isEqualTo("0");
                assertThat(scalar(connection, "select count(*) from tienda where migracion_datos is not null")).isEqualTo("0");
                assertThat(scalar(connection, "select count(*) from pg_class where relname like 'migracion_%' and relpersistence='p'")).isEqualTo("0");
            }
        }
    }

    @Test void importsTenThousandProductsThroughTheRealGatewayAfterV307UpgradeAndRestoresItsBackup() throws Exception {
        Path source = DesktopImportPostgreSqlTest.createSource(temporary.resolve("synthetic-source.BHB"), PRODUCT_COUNT, true);
        Path backups = Files.createDirectory(temporary.resolve("backups"));
        Path migrations = Path.of("../../backend/src/main/resources/db/migration").toAbsolutePath().normalize();
        assertThat(migrations.resolve("V308__historico_migraciones_externas.sql")).isRegularFile();
        try (var databases = new OwnedDatabases()) {
            String target = databases.create("source");
            String restore = databases.create("restore");
            migrate(databases, target, migrations, "307");
            UUID company = UUID.randomUUID(), store = UUID.randomUUID();
            List<String> tablesAt307;
            try (var connection = databases.connection(target)) {
                assertThat(scalar(connection,"select max(version::integer) from flyway_schema_history where success")).isEqualTo("307");
                initializeFreshInstallation(connection,company,store);
                // Reproduce a database whose planner only knows the original bootstrap
                // rows. The import must refresh statistics without committing early.
                update(connection,"analyze");
                tablesAt307 = persistentTables(connection);
            }
            migrate(databases, target, migrations, "310");
            List<String> tablesBeforeImport;
            try (var connection = databases.connection(target)) {
                assertThat(scalar(connection,"select max(version::integer) from flyway_schema_history where success")).isEqualTo("310");
                tablesBeforeImport = persistentTables(connection);
                assertThat(tablesBeforeImport).containsExactlyElementsOf(tablesAt307);
                assertThat(scalar(connection,"select count(*) from producto")).isEqualTo("1");
            }
            // All bootstrap/Flyway connections have closed before the exclusive preflight.
            MigrationProperties properties = properties(databases,target);
            JsonNode prepared;
            JsonNode receipt;
            try (var gateway = new DesktopMigrationGateway(json,properties)) {
                JsonNode opened = json.valueToTree(gateway.dispatch("OPEN",json.valueToTree(Map.of("source",source.toString()))));
                JsonNode plan = plan(opened.path("sourceSha256").asText());
                ObjectNode resolution = (ObjectNode) json.valueToTree(gateway.dispatch("RESOLUTIONS",json.createObjectNode()));
                assertThat(resolution.path("parties").size()).isEqualTo(3);
                assertThat(resolution.path("productIdentifiers").size()).isZero();
                assertThat(resolution.path("vouchers").size()).isZero();
                Map<String,String> syntheticDocuments = Map.of("CUSTOMER:0001","SYNTHETIC-CUSTOMER-0001",
                        "CUSTOMER:0002","SYNTHETIC-CUSTOMER-0002", "SUPPLIER:0007","SYNTHETIC-SUPPLIER-0007");
                for (JsonNode party : resolution.path("parties")) {
                    String key = party.path("kind").asText()+":"+party.path("sourceId").asText();
                    assertThat(syntheticDocuments).containsKey(key);
                    ((ObjectNode) party).put("resolvedDocumentType","OTRO")
                            .put("resolvedDocumentNumber",syntheticDocuments.get(key));
                }
                JsonNode request = json.valueToTree(Map.of("companyId",company.toString(),"storeId",store.toString(),
                        "backupDirectory",backups.toString(),"plan",plan,"resolution",resolution));
                JsonNode checked = json.valueToTree(gateway.dispatch("CHECK_TARGET",request));
                assertThat(checked.path("accepted").asBoolean()).as("CHECK_TARGET: %s",checked).isTrue();
                assertThat(checked.path("preflight").path("actualSchemaVersion").asInt()).isEqualTo(310);
                assertThat(checked.path("simulation").path("loyaltyTotal").asText()).isEqualTo("1.05");
                prepared = json.valueToTree(gateway.dispatch("PREPARE",request));
                assertThat(prepared.path("accepted").asBoolean()).as("PREPARE: %s",prepared).isTrue();
                assertThat(prepared.path("manifest").path("archiveValidation").asText()).isEqualTo("ARCHIVE_CATALOG_READABLE");
                assertThat(prepared.path("manifest").path("automaticRestorePerformed").asBoolean()).isFalse();
                receipt = json.valueToTree(gateway.dispatch("IMPORT",json.valueToTree(Map.of(
                        "preparedToken",prepared.path("preparedToken").asText(),"confirm",true))));
                assertThat(receipt.path("completed").asBoolean()).as("IMPORT: %s",receipt).isTrue();
                assertThat(receipt.path("reconciliation").path("estado").asText()).isEqualTo("COMPLETADA");
                assertThat(receipt.path("sourceSha256").asText()).isEqualTo(opened.path("sourceSha256").asText());
                // Re-opening the exact same backup cannot permit another import.
                gateway.dispatch("OPEN",json.valueToTree(Map.of("source",source.toString())));
                JsonNode retry = json.valueToTree(gateway.dispatch("CHECK_TARGET",request));
                assertThat(retry.path("accepted").asBoolean()).isFalse();
                assertThat(retry.path("preflight").path("operationalCounts").path("MIGRACIONES").asLong()).isEqualTo(1);
                assertThatThrownBy(() -> gateway.dispatch("IMPORT",json.valueToTree(Map.of(
                        "preparedToken",prepared.path("preparedToken").asText(),"confirm",true))))
                        .hasMessage("PREPARATION_REQUIRED");
            }
            try (var connection = databases.connection(target)) {
                verifyImported(connection,receipt);
                assertThat(persistentTables(connection)).containsExactlyElementsOf(tablesBeforeImport);
            }
            JsonNode manifest = prepared.path("manifest");
            Path archive = backups.resolve("migracion-datos-"+manifest.path("backupToken").asText()+".dump");
            assertThat(archive).isRegularFile();
            assertThat(Files.size(archive)).isEqualTo(manifest.path("backupBytes").asLong());
            DesktopMigrationGateway.verifyFile(archive,manifest.path("backupSha256").asText());
            // Restore only into this test's second fresh database. No --clean/--create/force.
            var restored = new ProcessExternalCommandRunner().run(CommandRequest.discard(List.of(
                    properties.getPgRestoreCommand(),"--no-password","--exit-on-error","--single-transaction",
                    "--no-owner","--no-privileges","--dbname="+databases.url(restore).substring("jdbc:".length()),
                    "--username="+databases.user,archive.toString()),Map.of("PGPASSWORD",databases.password),Duration.ofMinutes(5)));
            assertThat(restored.exitCode()).as("Real pre-import backup restored").isZero();
            try (var connection = databases.connection(restore)) {
                assertThat(persistentTables(connection)).containsExactlyElementsOf(tablesBeforeImport);
                assertThat(scalar(connection,"select max(version::integer) from flyway_schema_history where success")).isEqualTo("310");
                assertThat(scalar(connection,"select count(*) from instalacion")).isEqualTo("1");
                assertThat(scalar(connection,"select count(*) from producto")).isEqualTo("1");
                assertThat(scalar(connection,"select count(*) from cliente")).isEqualTo("0");
                assertThat(scalar(connection,"select count(*) from documento")).isEqualTo("0");
                assertThat(scalar(connection,"select count(*) from tienda where migracion_datos is not null")).isEqualTo("0");
            }
            DesktopMigrationGateway.verifyFile(archive,manifest.path("backupSha256").asText());
        }
    }

    JsonNode plan(String hash) {
        return json.readTree("""
                {"version":1,"sourceSha256":"%s","rules":[
                  {"id":"swap","table":"articulo","type":"PRODUCT_IDENTIFIER","mode":"SWAP"},
                  {"id":"taxes","table":"articulo","type":"FIELD_MAPPING","targetField":"targetTaxesIncluded","constantValue":"true"},
                  {"id":"offer-mode","table":"articulo","type":"FIELD_MAPPING","targetField":"targetPriceUseMode","constantValue":"OFFER_PRICE"},
                  {"id":"offer-start","table":"articulo","type":"FIELD_MAPPING","targetField":"targetOfferStartsOn","constantValue":"2026-08-20"},
                  {"id":"offer-end","table":"articulo","type":"FIELD_MAPPING","targetField":"targetOfferEndsOn","constantValue":"2026-12-31"},
                  {"id":"points","table":"punto","type":"POINTS_TO_LOYALTY","pointsField":"Saldo","customerField":"ClienteID",
                   "pointsPerUnit":"20","eurosPerUnit":"1","destination":"LOYALTY"}
                ]}
                """.formatted(hash));
    }

    private MigrationProperties properties(OwnedDatabases databases,String target) {
        var properties = new MigrationProperties();
        properties.getDatabase().setUrl(databases.url(target));
        properties.getDatabase().setUsername(databases.user);
        properties.getDatabase().setPassword(databases.password);
        properties.setLockDirectory(temporary.resolve("lock"));
        properties.setPgDumpCommand(setting("TPV_PG_DUMP_COMMAND","C:\\Program Files\\PostgreSQL\\18\\bin\\pg_dump.exe"));
        properties.setPgRestoreCommand(setting("TPV_PG_RESTORE_COMMAND","C:\\Program Files\\PostgreSQL\\18\\bin\\pg_restore.exe"));
        byte[] seal = new byte[32]; new SecureRandom().nextBytes(seal);
        properties.setResolutionSealKey(Base64.getEncoder().encodeToString(seal));
        return properties;
    }

    static void migrate(OwnedDatabases databases,String name,Path migrations,String version) {
        Flyway.configure().dataSource(databases.url(name),databases.user,databases.password)
                .locations("filesystem:"+migrations).target(version)
                .configuration(Map.of("flyway.postgresql.transactional.lock","false")).load().migrate();
    }

    static void initializeFreshInstallation(Connection connection,UUID company,UUID store) throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
        String publicKey = Base64.getEncoder().encodeToString(generator.generateKeyPair().getPublic().getEncoded());
        update(connection,"""
                insert into instalacion(id,referencia,public_key,creada_en,demo_hasta)
                values (?,'SYNTHETIC-TEST',?,current_timestamp,current_timestamp+interval '720 hours')
                """,UUID.randomUUID(),publicKey);
        UUID role = UUID.randomUUID();
        update(connection,"insert into rol(id,nombre,protegido) values (?,'ADMIN',true)",role);
        // Deliberately non-login fixture hash: this test neither authenticates nor starts ERP services.
        update(connection,"""
                insert into usuario(id,nombre,user_name,password_hash,rol_id,protegido,must_change_password)
                values (?,'ADMIN','ADMIN','SYNTHETIC-NON-LOGIN',?,true,true)
                """,UUID.randomUUID(),role);
        DesktopImportPostgreSqlTest.initializeStore(connection,company,store);
        // SQL equivalent of CommercialBootstrapService on main: no SaaS/link/license call.
        for (String method : List.of("EFECTIVO","TARJETA","TRANSFERENCIA","VALE","DESCUENTO","OTRO",
                "SALDO_MIEMBRO","COMPENSACION_DEVOLUCION")) {
            update(connection,"""
                    insert into metodo_pago(id,empresa_id,nombre,protegido,activo,requiere_referencia,abre_caja_registradora)
                    values (?,?,?,true,true,false,?)
                    """,UUID.randomUUID(),company,method,method.equals("EFECTIVO"));
        }
        UUID product = UUID.randomUUID();
        update(connection,"""
                insert into producto(id,tienda_id,familia_id,impuesto_id,nombre,precio_compra,
                    impuestos_incluidos,product_type,discount_type,price_use_mode,activo)
                select ?,?,f.id,t.id,'ARTÍCULO VARIOS',0,true,'SERVICE','NORMAL','NORMAL',true
                from familia f join impuesto_tienda t on t.tienda_id=f.tienda_id
                where f.tienda_id=? and f.predeterminada and t.predeterminado
                """,product,store,store);
        update(connection,"insert into producto_identificador(id,tienda_id,producto_id,tipo,valor) values (?,?,?,'CODIGO','0')",
                UUID.randomUUID(),store,product);
        update(connection,"insert into producto_precio(id,producto_id,tarifa,importe) values (?,?,'VENTA',0)",UUID.randomUUID(),product);
    }

    void verifyImported(Connection connection,JsonNode receipt) throws Exception {
        assertThat(scalar(connection,"select count(*) from producto")).isEqualTo("10001");
        assertThat(scalar(connection,"select count(*) from producto_identificador")).isEqualTo("20001");
        assertThat(scalar(connection,"select count(*) from producto_precio")).isEqualTo("40001");
        assertThat(scalar(connection,"select count(*) from cliente")).isEqualTo("2");
        assertThat(scalar(connection,"select count(*) from proveedor")).isEqualTo("1");
        assertThat(scalar(connection,"select count(*) from existencia")).isEqualTo("10000");
        assertDecimal(connection,"select sum(cantidad) from existencia","29994.500");
        assertDecimal(connection,"select sum(importe) from producto_precio where tarifa='VENTA'","123400.000");
        assertDecimal(connection,"select sum(importe) from producto_precio where tarifa='OFERTA'","99900.000");
        assertThat(scalar(connection,"select count(*) from cliente where address_sync_status='LOCAL' and saas_address_revision is null and jsonb_array_length(addresses_json)=1")).isEqualTo("2");
        // DocumentoNo is the only redeemable code; Localizador is source metadata.
        assertThat(scalar(connection,"select count(*) from vale where codigo='1' and status='ACTIVE' and saldo=8.25 and importe_inicial=8.25 and caduca_el is null")).isEqualTo("1");
        assertThat(scalar(connection,"select count(*) from vale where codigo='2' and status='CONSUMED' and saldo=0 and importe_inicial=7")).isEqualTo("1");
        assertThat(scalar(connection,"select count(*) from vale where codigo in ('VALE-A','VALE-B')")).isEqualTo("0");
        assertThat(scalar(connection,"select count(*) from vale_familia")).isEqualTo("2");
        assertThat(scalar(connection,"select count(*) from miembro where member_points=0 and official_member_balance=0")).isEqualTo("2");
        assertDecimal(connection,"select sum(member_balance) from miembro","1.05");
        assertDecimal(connection,"select sum(amount_remaining) from member_balance_lot where balance_type='LOYALTY'","1.05");
        assertThat(scalar(connection,"select count(*) from member_balance_lot where expires_at is not null or expired_at is not null")).isEqualTo("0");
        assertThat(scalar(connection,"select count(*) from member_movement where type='AJUSTE_MANUAL_SALDO' and documento_id is null")).isEqualTo("2");
        assertThat(scalar(connection,"select count(*) from documento where estado='HISTORICO' and total=12.34 and origen_externo is not null")).isEqualTo("1");
        assertThat(scalar(connection,"select count(*) from documento_linea where origen_externo is not null and producto_id is not null and cantidad=1")).isEqualTo("1");
        assertThat(scalar(connection,"select count(*) from documento where tipo='APERTURA_DEUDA_CLIENTE' and total=30 and estado='PENDIENTE' and origen_apertura is not null")).isEqualTo("1");
        assertThat(scalar(connection,"select count(*) from documento where tipo='APERTURA_DEUDA_PROVEEDOR' and total=50 and estado='PENDIENTE' and origen_apertura is not null")).isEqualTo("1");
        for (String table : List.of("documento_pago","registro_fiscal","movimiento_stock","movimiento_caja",
                "sync_outbox","member_wallet_bootstrap_snapshot","inventory_snapshot_sync_checkpoint","licencia")) {
            assertThat(scalar(connection,"select count(*) from "+table)).as(table).isEqualTo("0");
        }
        JsonNode manifest = json.readTree(scalar(connection,"select migracion_datos::text from tienda"));
        assertThat(manifest.path("id").asText()).isEqualTo(receipt.path("migrationId").asText());
        assertThat(manifest.path("estado").asText()).isEqualTo("COMPLETADA");
        assertThat(manifest.path("reconciliaciones").size()).isEqualTo(MigrationRunLedger.SCOPES.size());
        for (JsonNode reconciliation : manifest.path("reconciliaciones")) {
            assertThat(reconciliation.path("registrosOrigen").asLong()).isEqualTo(
                    reconciliation.path("registrosImportados").asLong()+reconciliation.path("registrosOmitidos").asLong());
            assertThat(reconciliation.path("totalOrigen")).isEqualTo(reconciliation.path("totalImportado"));
            if (reconciliation.path("ambito").asText().equals("ESTADO_EXISTENCIAS")) {
                assertThat(reconciliation.path("registrosImportados").asLong()).isEqualTo(PRODUCT_COUNT);
                assertThat(reconciliation.path("registrosOmitidos").asLong()).isEqualTo(1);
            }
        }
        assertThat(scalar(connection,"select count(*) from pg_class where relname like 'migracion_%'")).isEqualTo("0");
        connection.setAutoCommit(false);
        assertThatThrownBy(() -> update(connection,"update documento set total=0 where estado='HISTORICO'"))
                .isInstanceOf(IllegalStateException.class);
        connection.rollback();
    }

    private static void assertDecimal(Connection connection,String sql,String expected) throws SQLException {
        assertThat(new BigDecimal(scalar(connection,sql))).isEqualByComparingTo(expected);
    }

    static List<String> persistentTables(Connection connection) throws SQLException {
        var tables = new ArrayList<String>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                select n.nspname||'.'||c.relname from pg_class c join pg_namespace n on n.oid=c.relnamespace
                where c.relkind in ('r','p') and c.relpersistence='p'
                  and n.nspname not in ('pg_catalog','information_schema') and n.nspname not like 'pg_toast%'
                order by 1
                """)) { while (rows.next()) tables.add(rows.getString(1)); }
        return List.copyOf(tables);
    }

    static String scalar(Connection connection,String sql) throws SQLException {
        try (var statement = connection.createStatement(); var result = statement.executeQuery(sql)) {
            if (!result.next()) throw new SQLException("TEST_RESULT_MISSING");
            return result.getString(1);
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing test setting: "+name);
        return value;
    }

    private static String setting(String name,String fallback) {
        String value = System.getenv(name); return value == null || value.isBlank() ? fallback : value;
    }

    static final class OwnedDatabases implements AutoCloseable {
        private final String configuredUrl = required("TPV_ERP_TEST_DB_URL");
        final String user = required("TPV_ERP_TEST_DB_USER");
        final String password = required("TPV_ERP_TEST_DB_PASSWORD");
        private final String prefix = "migrator_fresh_test_"+UUID.randomUUID().toString().replace("-","");
        private final List<OwnedDatabase> created = new ArrayList<>();
        private final String adminUrl;

        OwnedDatabases() {
            if (!configuredUrl.matches("jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1|\\[::1\\]):[0-9]{1,5}/[A-Za-z0-9_]+"))
                throw new IllegalArgumentException("Requires an explicit localhost test URL without query options");
            adminUrl = configuredUrl.substring(0,configuredUrl.lastIndexOf('/')+1)+"postgres";
        }

        String create(String suffix) throws SQLException {
            String name = prefix+"_"+suffix;
            validateName(name);
            try (var admin = DriverManager.getConnection(adminUrl,user,password); var statement = admin.createStatement()) {
                statement.execute("create database "+name+" template template0");
                // Remember its OID: cleanup refuses a replaced database with the same name.
                long oid = Long.parseLong(scalar(admin,"select oid from pg_database where datname='"+name+"'"));
                created.add(new OwnedDatabase(name,oid));
                // Bound a regression to quadratic reconciliation joins. This setting
                // belongs only to this owned throwaway database, never a user's role.
                statement.execute("alter database "+name+" set statement_timeout='120s'");
            }
            return name;
        }

        private void validateName(String name) {
            if (!name.matches("migrator_fresh_test_[a-f0-9]{32}_(source|restore)")
                    || !(name.equals(prefix+"_source") || name.equals(prefix+"_restore")))
                throw new IllegalArgumentException("TEST_DATABASE_NOT_OWNED");
        }

        String url(String name) {
            validateName(name);
            if (created.stream().noneMatch(database -> database.name().equals(name)))
                throw new IllegalStateException("TEST_DATABASE_NOT_CREATED");
            return adminUrl.substring(0,adminUrl.lastIndexOf('/')+1)+name;
        }

        Connection connection(String name) throws SQLException {
            return DriverManager.getConnection(url(name),user,password);
        }

        @Override public void close() throws SQLException {
            SQLException failure = null;
            for (OwnedDatabase database : created.reversed()) {
                validateName(database.name());
                try (var admin = DriverManager.getConnection(adminUrl,user,password); var statement = admin.createStatement()) {
                    long oid = Long.parseLong(scalar(admin,"select oid from pg_database where datname='"+database.name()+"'"));
                    if (oid != database.oid()) throw new SQLException("TEST_DATABASE_IDENTITY_CHANGED");
                    // No FORCE or termination: unexpected sessions surface a cleanup failure.
                    statement.execute("drop database "+database.name());
                } catch (SQLException error) {
                    if (failure == null) failure = error; else failure.addSuppressed(error);
                }
            }
            if (failure != null) throw failure;
        }
        private record OwnedDatabase(String name,long oid) {}
    }
}
