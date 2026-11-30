package com.tpverp.tools.migration.preflight;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class TargetSchemaContractTest {
    @Test void reusesApplicationTablesAndRequiresHistoricalSafeguards() {
        assertThat(TargetSchemaContract.requiredRelations())
                .contains("tienda", "documento", "documento_linea", "documento_relacion", "documento_pago",
                        "producto", "cliente", "proveedor", "existencia", "vale", "member_balance_lot")
                .noneMatch(name -> name.startsWith("migracion_") || name.startsWith("historico_documento_"));
        assertThat(TargetSchemaContract.requiredColumns())
                .contains("tienda.migracion_datos", "documento.origen_externo", "documento.origen_apertura",
                        "documento_linea.origen_externo", "documento_relacion.origen_externo", "producto.quantity_pricing",
                        "cliente.addresses_json", "proveedor.addresses_json", "vale.codigo", "vale.impresion_snapshot", "vale.familia_id",
                        "vale.importe_inicial", "vale.saldo", "vale.status", "vale.creado_en", "vale.caduca_el", "vale.tickets_origen");
        assertThat(TargetSchemaContract.requiredFunctions())
                .contains("exigir_contexto_importacion(text,uuid,text)", "proteger_documento_historico()",
                        "proteger_pago_historico()", "proteger_manifest_migracion()");
        assertThat(TargetSchemaContract.requiredTriggers())
                .contains("documento_historico_inmutable", "documento_linea_historica_inmutable",
                        "documento_relacion_historica_inmutable", "registro_fiscal_rechazar_importado",
                        "movimiento_stock_rechazar_importado", "documento_ajuste_rechazar_importado",
                        "documento_pago_rechazar_historico", "tienda_manifest_migracion_inmutable");
    }

    @Test void guardsTheInitialStoreAndCompanyWithoutASecondMigrationTable() {
        assertThat(TargetSchemaContract.operationalQueries())
                .extracting(TargetSchemaContract.OperationalQuery::code)
                .contains("PRODUCTOS", "CLIENTES", "PROVEEDORES", "DOCUMENTOS", "MIGRACIONES");
        assertThat(TargetSchemaContract.operationalQueries())
                .filteredOn(query -> query.scope() == TargetSchemaContract.OperationalScope.COMPANY)
                .extracting(TargetSchemaContract.OperationalQuery::code)
                .containsExactly("CLIENTES", "PROVEEDORES", "MIEMBROS", "CAPTURAS_SALDO_MIEMBROS");
        assertThat(TargetSchemaContract.operationalQueries())
                .filteredOn(query -> query.scope() == TargetSchemaContract.OperationalScope.COMPANY)
                .extracting(TargetSchemaContract.OperationalQuery::sql)
                .allMatch(sql -> sql.contains("empresa_id = ?"))
                .allMatch(sql -> !sql.contains("select empresa_id from tienda"));
        assertThat(TargetSchemaContract.operationalQueries())
                .filteredOn(query -> query.code().equals("MIGRACIONES"))
                .extracting(TargetSchemaContract.OperationalQuery::sql)
                .containsExactly("select count(*) from tienda where id = ? and migracion_datos is not null");
    }

    @Test void rejectsCurrentOperationalAndPublishedStateWithoutRewritingSync() {
        var queries = TargetSchemaContract.operationalQueries();
        assertThat(queries).extracting(TargetSchemaContract.OperationalQuery::code)
                .contains("TRASPASOS_ALMACEN", "SOLICITUDES_REPOSICION", "CAPTURAS_INVENTARIO",
                        "CAPTURAS_SALDO_MIEMBROS", "TRABAJOS_PDA", "LOTES_STOCK_PDA");
        assertThat(queries).extracting(TargetSchemaContract.OperationalQuery::sql)
                .contains("select count(*) from traspaso_almacen where tienda_id = ?",
                        "select count(*) from replenishment_request where store_id = ?",
                        "select count(*) from inventory_snapshot_sync_checkpoint where store_id = ?",
                        "select count(*) from member_wallet_bootstrap_snapshot where empresa_id = ?",
                        "select count(*) from pda_trabajo_operativo where tienda_id = ?",
                        "select count(*) from pda_lote_stock where tienda_id = ?")
                .allMatch(sql -> sql.stripLeading().startsWith("select count(*)"));
        assertThat(TargetSchemaContract.requiredRelations()).contains("traspaso_almacen",
                "replenishment_request", "inventory_snapshot_sync_checkpoint",
                "member_wallet_bootstrap_snapshot", "producto_historial_comercial",
                "pda_trabajo_operativo", "pda_lote_stock");
    }

    @Test void excludesOnlyAnUnmodifiedBootstrapProduct() {
        assertThat(TargetSchemaContract.PRODUCTS_WITHOUT_BOOTSTRAP_SQL)
                .contains("p.quantity_pricing is null", "from producto_historial_comercial h",
                        "p.version = 0", "from existencia e", "from producto_precio_historial h");
    }
}
