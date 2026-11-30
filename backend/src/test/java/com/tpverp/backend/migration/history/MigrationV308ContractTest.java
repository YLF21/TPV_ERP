package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MigrationV308ContractTest {
    @Test void identifierFastPathRequiresAnActualExclusiveWriterLockAndStillChecksDuplicates() throws Exception {
        assertThat(sql()).contains("create or replace function validar_identificador_producto_cruzado()",
                "held.pid = pg_backend_pid()", "held.locktype = 'relation'", "held.relation = tg_relid",
                "held.granted", "'sharerowexclusivelock', 'exclusivelock', 'accessexclusivelock'",
                "perform pg_advisory_xact_lock(", "existente.producto_id <> new.producto_id",
                "using errcode = '23505'");
        assertThat(sql()).contains("create index ix_producto_identificador_tienda_valor",
                "on producto_identificador(tienda_id, valor)")
                .doesNotContain("create unique index ix_producto_identificador_tienda_valor");
    }

    private String sql() throws Exception {
        try (var input = getClass().getClassLoader().getResourceAsStream("db/migration/V308__historico_migraciones_externas.sql")) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).toLowerCase(java.util.Locale.ROOT);
        }
    }

    @Test void reusesExistingTablesAndKeepsExactHistoricalValuesWithoutWeakeningOperationalDecimals() throws Exception {
        assertThat(sql()).doesNotContain("create table ","create temporary table ","create temp table ")
                .contains("alter table tienda add column migracion_datos jsonb", "alter table documento",
                        "alter table documento_linea", "alter table documento_relacion",
                        "alter column total type numeric", "ck_documento_precision_operativa",
                        "ck_documento_linea_precision_operativa", "total = round(total,2)", "abs(total) < 1e17");
    }

    @Test void historyIsInsertOnlyInsideImportContextAndCannotGenerateFiscalStockOrCashEffects() throws Exception {
        assertThat(sql()).contains("pg_temp.migracion_origen","migration_context_required",
                "historical_document_immutable","historical_line_immutable","historical_relation_immutable",
                "create trigger registro_fiscal_rechazar_importado", "create trigger movimiento_stock_rechazar_importado",
                "create trigger movimiento_caja_rechazar_historico", "historical_document_not_payable",
                "migration_manifest_immutable","historical_totals_reconciliation_failed");
    }

    @Test void operationalJpaCannotLoadHistoricalOrOpeningDocuments() {
        var restriction = com.tpverp.backend.document.CommercialDocument.class
                .getAnnotation(org.hibernate.annotations.SQLRestriction.class);
        assertThat(restriction.value()).contains("estado <> 'HISTORICO'", "APERTURA_DEUDA_CLIENTE", "APERTURA_DEUDA_PROVEEDOR");
    }

    @Test void doesNotReplaceQuantityPricingOrFiscalPrintProtectionsIntroducedAfterTheOldBranch() throws Exception {
        assertThat(sql()).doesNotContain("drop constraint ck_documento_linea_tipo_linea",
                "drop constraint ck_documento_linea_promocion_motor_version",
                "drop constraint ck_documento_linea_precio_cantidad",
                "drop constraint documento_ticket_print_fiscal_profile_check",
                "drop column precio_cantidad_snapshot", "drop column cliente_contacto_snapshot");
    }
}
