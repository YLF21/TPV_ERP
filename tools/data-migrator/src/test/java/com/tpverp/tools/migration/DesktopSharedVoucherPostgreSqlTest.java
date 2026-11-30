package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.*;
import static com.tpverp.tools.migration.DesktopSharedVoucherTest.*;
import static org.assertj.core.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class DesktopSharedVoucherPostgreSqlTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void writerPreservesCanonicalIdsStateNativePrintSnapshotAndSealedPolicy() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection(); var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store);
            session.open(archive(temporary.resolve("vouchers.BHB"), List.of(voucher("00001", "Shared", "0", "0", ""),
                    voucher("aBc002", "Shared", "1", "0", ""), voucher("00003", "Unique", "0", "-1", "2020-02-29"),
                    voucher("00004", "00004", "0", "0", "0000-00-00"))));
            var plan = json.valueToTree(Map.of("version", 1, "sourceSha256", session.sourceSha256(), "rules", List.of()));
            var simulation = json.valueToTree(session.simulate(plan, null));
            assertThat(simulation.path("accepted").asBoolean()).isTrue();
            var expected = MigrationSourceExpectations.freeze(session, plan);
            connection.setAutoCommit(false);
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, json.valueToTree(session.resolutions()));
            new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
            new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
            for (var entry : Map.of("00001", "00001", "aBc002", "aBc002", "00003", "00003", "00004", "00004").entrySet()) {
                try (var query = connection.prepareStatement("select codigo,importe_inicial,saldo,status,caduca_el,creado_en,impresion_snapshot,tickets_origen,familia_id from vale where id=? and tienda_id=?")) {
                    query.setObject(1, MigrationImportSql.id(migration, "VALE", entry.getKey())); query.setObject(2, store);
                    try (var row = query.executeQuery()) {
                        assertThat(row.next()).isTrue(); assertThat(row.getString(1)).isEqualTo(entry.getValue());
                        assertThat(row.getBigDecimal(2)).isEqualByComparingTo("8.25");
                        assertThat(row.getBigDecimal(3)).isEqualByComparingTo(entry.getKey().equals("aBc002") ? "0" : "8.25");
                        assertThat(row.getString(4)).isEqualTo(entry.getKey().equals("aBc002") ? "CONSUMED" : "ACTIVE");
                        if (entry.getKey().equals("00003")) assertThat(row.getDate(5).toLocalDate()).isEqualTo("2020-02-29");
                        else assertThat(row.getDate(5)).isNull();
                        assertThat(row.getTimestamp(6).toInstant().atZone(java.time.ZoneOffset.UTC).toLocalDate()).isEqualTo("2020-02-29");
                        var snapshot = json.readTree(row.getString(7));
                        assertThat(snapshot.path("schemaVersion").asInt()).isEqualTo(3);
                        assertThat(snapshot.at("/template/code").asText()).isEqualTo("INTEGRATED_VALE_TICKET_80");
                        assertThat(snapshot.at("/template/sha256").asText()).matches("[0-9a-f]{64}");
                        assertThat(snapshot.at("/traceability/0/documentNumber").asText()).isEqualTo(entry.getKey());
                        assertThat(snapshot.at("/traceability/0/operation").asText()).isEqualTo("IMPORTACION_VALE");
                        assertThat(snapshot.path("userName").isNull()).isTrue();
                        assertThat(snapshot.path("terminalName").isNull()).isTrue();
                        assertThat(row.getString(8)).isEqualTo("[]");
                        assertThat(row.getObject(9)).isNotNull();
                        if (entry.getKey().equals("00001")) {
                            var fixture = json.createObjectNode();
                            fixture.put("codigo", row.getString(1)); fixture.put("importe_inicial", row.getBigDecimal(2).toPlainString());
                            fixture.put("saldo", row.getBigDecimal(3).toPlainString()); fixture.put("creado_en", row.getTimestamp(6).toInstant().toString());
                            fixture.putNull("caduca_el"); fixture.set("tickets_origen", json.readTree(row.getString(8)));
                            fixture.set("impresion_snapshot", snapshot);
                            java.nio.file.Files.writeString(Path.of("target/imported-voucher-native-fixture.json"), json.writeValueAsString(fixture));
                        }
                    }
                }
            }
            var ledger = new MigrationRunLedger(); ledger.verifySource(connection, migration, company, store, expected);
            MigrationImportSql.update(connection, "update migracion_origen set voucher_code_policy='{\"version\":1,\"sharedLocalizerSha256\":[]}'::jsonb where id=?", migration);
            assertThatThrownBy(() -> ledger.verifySource(connection, migration, company, store, expected)).hasMessage("IMPORT_VOUCHER_POLICY_MISMATCH");
            MigrationRunLedger.voucherPolicy(connection, migration, company, store, DesktopVoucherProjection.policy());
            var receipt = ledger.finish(connection, migration, company, store);
            String policy = json.writeValueAsString(receipt.get("voucherCodePolicy"));
            assertThat(policy).contains("DocumentoNo").doesNotContain("sharedLocalizerSha256", "Shared", "00001", "aBc002");
            connection.commit();
            assertThat(scalar(connection, "select count(*) from vale where codigo='Shared' or codigo='SHARED'")).isZero();
            assertThat(scalar(connection, "select count(*) from vale")).isEqualTo(4);
            assertThat(scalar(connection, "select count(*) from pg_class where relname='migracion_origen' and relnamespace=pg_my_temp_schema()")).isZero();

            // A new installation in this company cannot reuse a discarded shared localizer, or an existing number alias.
            UUID secondStore = UUID.randomUUID();
            MigrationImportSql.update(connection, """
                    insert into tienda(id,empresa_id,nombre,direccion,address_normalized_hash,moneda,codigo_tienda,timezone,locale)
                    select ?,empresa_id,'Second',direccion,'second','EUR','002','UTC','es-ES' from tienda where id=?
                    """, secondStore, store);
            connection.commit();
            for (var candidate : List.of(voucher("NEW1", "shared", "0", "0", ""), voucher("00003", "NEW2", "0", "0", ""))) {
                try (var next = new DesktopMigrationSession()) {
                    next.open(archive(temporary.resolve(candidate.get("DocumentoNo")+".BHB"), List.of(candidate)));
                    var nextPlan = json.valueToTree(Map.of("version",1,"sourceSha256",next.sourceSha256(),"rules",List.of()));
                    if (candidate.get("DocumentoNo").equals("00003")) assertThatThrownBy(() -> DesktopVoucherProjection.verifyTarget(connection, secondStore, next, nextPlan)).hasMessage("VOUCHER_CODE_ALREADY_EXISTS_IN_TARGET");
                    else assertThatCode(() -> DesktopVoucherProjection.verifyTarget(connection, secondStore, next, nextPlan)).doesNotThrowAnyException();
                }
            }
            UUID otherCompany = UUID.randomUUID(), otherStore = UUID.randomUUID();
            MigrationImportSql.update(connection, "insert into empresa(id,tax_id,razon_social,domicilio_fiscal) select ?,'OTHER-TAX','Other',domicilio_fiscal from empresa where id=?", otherCompany, company);
            MigrationImportSql.update(connection, """
                    insert into tienda(id,empresa_id,nombre,direccion,address_normalized_hash,moneda,codigo_tienda,timezone,locale)
                    select ?,?,'Other',direccion,'other','EUR','003','UTC','es-ES' from tienda where id=?
                    """, otherStore, otherCompany, store);
            for (String localizer : List.of("unique", "SHARED")) try (var next = new DesktopMigrationSession()) {
                next.open(archive(temporary.resolve(localizer+"-other.BHB"), List.of(voucher("NEW-OTHER", localizer, "0", "0", ""))));
                var nextPlan = json.valueToTree(Map.of("version",1,"sourceSha256",next.sourceSha256(),"rules",List.of()));
                assertThatCode(() -> DesktopVoucherProjection.verifyTarget(connection, otherStore, next, nextPlan)).doesNotThrowAnyException();
            }
            connection.rollback();
        }
    }
}
