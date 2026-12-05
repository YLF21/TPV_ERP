package com.tpverp.tools.migration.preflight;

import java.util.List;

public final class TargetSchemaContract {

    private TargetSchemaContract() {
    }

    public static List<String> requiredRelations() {
        return List.of("customer_identity_queue", "tienda", "documento", "documento_linea", "documento_relacion", "documento_pago",
                "producto", "cliente", "proveedor", "existencia", "vale", "member_balance_lot",
                "traspaso_almacen", "replenishment_request", "inventory_snapshot_sync_checkpoint",
                "member_wallet_bootstrap_snapshot", "producto_historial_comercial",
                "pda_trabajo_operativo", "pda_lote_stock", "vale_familia", "vale_familia_contador",
                "configuracion_documento_impreso_tienda", "logo_documento_tienda", "plantilla_documento", "configuracion_origen_plantilla_documento",
                "ux_documento_origen_externo", "ix_documento_historico_fecha", "ux_documento_origen_apertura");
    }

    public static List<String> requiredFunctions() {
        return List.of("exigir_contexto_importacion(text,uuid,text)", "proteger_documento_historico()", "proteger_linea_historica()",
                "proteger_relacion_historica()", "rechazar_efecto_documento_importado()",
                "proteger_pago_historico()", "proteger_manifest_migracion()", "proteger_documento_apertura()");
    }

    public static List<String> requiredTriggers() {
        return List.of("documento_historico_inmutable", "documento_linea_historica_inmutable",
                "documento_relacion_historica_inmutable", "registro_fiscal_rechazar_importado",
                "movimiento_stock_rechazar_importado", "documento_ajuste_rechazar_importado",
                "documento_pago_rechazar_historico", "tienda_manifest_migracion_inmutable",
                "documento_apertura_inmutable", "movimiento_caja_rechazar_historico",
                "pos_cash_checkout_rechazar_historico", "pos_card_checkout_rechazar_historico");
    }

    public static List<String> requiredColumns() {
        return List.of("tienda.migracion_datos", "documento.origen_externo", "documento.origen_apertura",
                "documento_linea.origen_externo", "documento_relacion.origen_externo", "producto.quantity_pricing",
                "cliente.addresses_json","proveedor.addresses_json", "vale.codigo", "vale.familia_id",
                "vale.importe_inicial", "vale.saldo", "vale.status", "vale.creado_en", "vale.caduca_el",
                "vale.tickets_origen", "vale.impresion_snapshot", "vale.version",
                "vale_familia.consecutivo", "vale_familia.identificador", "vale_familia.creado_en",
                "configuracion_documento_impreso_tienda.observaciones_vale",
                "configuracion_documento_impreso_tienda.mostrar_nombre_tienda");
    }

    public static String triggerTable(String trigger) {
        return switch (trigger) {
            case "documento_historico_inmutable", "documento_apertura_inmutable" -> "documento";
            case "documento_linea_historica_inmutable" -> "documento_linea";
            case "documento_relacion_historica_inmutable" -> "documento_relacion";
            case "registro_fiscal_rechazar_importado" -> "registro_fiscal";
            case "movimiento_stock_rechazar_importado" -> "movimiento_stock";
            case "documento_ajuste_rechazar_importado" -> "documento_ajuste";
            case "documento_pago_rechazar_historico" -> "documento_pago";
            case "tienda_manifest_migracion_inmutable" -> "tienda";
            case "movimiento_caja_rechazar_historico" -> "movimiento_caja";
            case "pos_cash_checkout_rechazar_historico" -> "pos_cash_checkout";
            case "pos_card_checkout_rechazar_historico" -> "pos_card_checkout";
            default -> throw new IllegalArgumentException("UNKNOWN_REQUIRED_TRIGGER");
        };
    }

    public static List<OperationalQuery> operationalQueries() {
        // Draft work is operational even before it creates stock movements. Captured
        // snapshots also exclude a fresh import: never mutate or fabricate SaaS state.
        return List.of(
                new OperationalQuery(
                        "PRODUCTOS",
                        PRODUCTS_WITHOUT_BOOTSTRAP_SQL,
                        OperationalScope.STORE),
                new OperationalQuery(
                        "CLIENTES",
                        "select count(*) from cliente where empresa_id = ?",
                        OperationalScope.COMPANY),
                new OperationalQuery(
                        "PROVEEDORES",
                        "select count(*) from proveedor where empresa_id = ?",
                        OperationalScope.COMPANY),
                new OperationalQuery(
                        "MIEMBROS",
                        "select count(*) from miembro where empresa_id = ?",
                        OperationalScope.COMPANY),
                new OperationalQuery(
                        "CAPTURAS_SALDO_MIEMBROS",
                        "select count(*) from member_wallet_bootstrap_snapshot where empresa_id = ?",
                        OperationalScope.COMPANY),
                new OperationalQuery(
                        "DOCUMENTOS",
                        "select count(*) from documento where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "MOVIMIENTOS_STOCK",
                        "select count(*) from movimiento_stock movimiento "
                                + "join almacen on almacen.id = movimiento.almacen_id "
                                + "where almacen.tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "ENTRADAS_ALMACEN",
                        "select count(*) from entrada_almacen where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "SALIDAS_ALMACEN",
                        "select count(*) from salida_almacen where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "RECUENTOS_STOCK",
                        "select count(*) from recuento_stock where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "TRASPASOS_ALMACEN",
                        "select count(*) from traspaso_almacen where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "SOLICITUDES_REPOSICION",
                        "select count(*) from replenishment_request where store_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "CAPTURAS_INVENTARIO",
                        "select count(*) from inventory_snapshot_sync_checkpoint where store_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "TRABAJOS_PDA",
                        "select count(*) from pda_trabajo_operativo where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "LOTES_STOCK_PDA",
                        "select count(*) from pda_lote_stock where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "SESIONES_CAJA",
                        "select count(*) from sesion_caja where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "MOVIMIENTOS_CAJA",
                        "select count(*) from movimiento_caja where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "VALES",
                        "select count(*) from vale where tienda_id = ?",
                        OperationalScope.STORE),
                new OperationalQuery(
                        "MIGRACIONES",
                        "select count(*) from tienda where id = ? and migracion_datos is not null",
                        OperationalScope.STORE));
    }

    public enum OperationalScope {
        COMPANY,
        STORE
    }

    // The installation creates this single open-price service before the first sale.
    // It is retained, never replaced. A changed or used product is not a bootstrap baseline.
    static final String PRODUCTS_WITHOUT_BOOTSTRAP_SQL = """
            select count(*) from producto p where p.tienda_id = ? and not ((
                p.nombre = 'ARTÍCULO VARIOS' and p.product_type = 'SERVICE'
                and p.discount_type = 'NORMAL' and p.price_use_mode = 'NORMAL'
                and p.precio_compra = 0 and p.impuestos_incluidos and p.activo and p.version = 0
                and p.subfamilia_id is null and p.descripcion is null and p.comments is null
                and not p.oferta_activa and p.oferta_desde is null and p.oferta_hasta is null
                and p.oferta_descuento_porcentaje is null and p.descuento_compra_porcentaje is null
                and p.stock_min is null and p.stock_max is null and p.package_quantity = 1
                and p.quantity_pricing is null
                and not p.requires_serial_number
                and p.imagen_id is null and p.imagen_tipo is null
                and p.imagen_tamano is null and p.imagen_hash is null
                and exists (select 1 from familia f where f.id=p.familia_id
                    and f.tienda_id=p.tienda_id and f.predeterminada and f.family_id='GENERAL' and f.family_code='000')
                and exists (select 1 from impuesto_tienda t where t.id=p.impuesto_id
                    and t.tienda_id=p.tienda_id and t.predeterminado and t.activo)
                and (select count(*) from producto_identificador i where i.producto_id=p.id)=1
                and exists (select 1 from producto_identificador i where i.producto_id=p.id
                    and i.tienda_id=p.tienda_id and i.tipo='CODIGO' and i.valor='0' and i.version=0)
                and (select count(*) from producto_precio v where v.producto_id=p.id)=1
                and exists (select 1 from producto_precio v where v.producto_id=p.id
                    and v.tarifa='VENTA' and v.importe=0 and v.version=0)
                and not exists (select 1 from existencia e where e.producto_id=p.id)
                and not exists (select 1 from producto_proveedor r where r.producto_id=p.id)
                and not exists (select 1 from producto_precio_historial h where h.producto_id=p.id)
                and not exists (select 1 from producto_historial_comercial h where h.producto_id=p.id)
                and not exists (select 1 from stock_minimo_almacen s where s.producto_id=p.id)
            ) is true)
            """;

    public record OperationalQuery(String code, String sql, OperationalScope scope) {
    }
}
