package com.tpverp.tools.migration;

import java.util.Map;
import java.util.Set;

/** Explicit first-install scope for the observed legacy 3.30 source schema. */
final class MigrationScopePolicy {
    private static final Set<String> COUNTED_STOCK_HISTORY = Set.of("stockentrada", "stockentradaarticulo", "stockajuste", "stockajustearticulo");
    // 163 data names plus two schema-only technical names observed in STRU.XML on 2026-09-26.
    // A new name (even an empty table) must be reviewed, not silently accepted.
    private static final Set<String> KNOWN_SOURCE_TABLES = Set.of(
            "abono", "abonoarticulo", "abonodiariolista", "abonoivatotal", "abonoproveedor", "abonoproveedorarticulo", "abonoproveedorivatotal", "adjunto",
            "adjuntotemp", "agente", "agenteclase", "albaran", "albaranarticulo", "albaranivatotal", "albaranproveedor", "albaranproveedorarticulo",
            "almacen", "almacencloud", "almacenmovimiento", "almacenmovimientoarticulo", "archivoconfiguracion", "articulo", "articuloclase", "articuloclaseorden",
            "articulocodigobarra", "articulodibujo", "articuloeliminado", "articuloextra", "articuloorden", "articuloprecioconsulta", "articulopreciocoste", "articuloprop",
            "articulotiempoultimousar", "bartender", "binaryfile", "cadenaentrada", "cadenaentradaarticulo", "cadenamovimiento", "cadenasalida", "cadenasalidaarticulo",
            "cadenatienda", "cajon", "cajonimpexp", "cliente", "clienteclase", "clientediariototal", "clienteextra", "clientelogin",
            "clientesucursal", "cobro", "codigobarrabalanza", "consultatipo", "country", "cupon", "currencyrate", "dbsql",
            "device", "devolucion", "devolucionarticulo", "devolucionproveedor", "devolucionproveedorarticulo", "dibujo", "documentclouded", "documentlog",
            "documentointercambio", "documentono", "documenttocloud", "documenttosubtienda", "emailsent", "empaque", "empaquearticulo", "empleado",
            "empleadoclase", "empleadotodo", "etiqueta", "etiquetaarticulo", "extra", "extraarticulo", "extradiariolista", "extraivatotal",
            "factura", "facturaarticulo", "facturadiariolista", "facturaivatotal", "facturaproveedor", "facturaproveedorarticulo", "facturaproveedorivatotal", "gananciacambio",
            "gananciadiariototal", "hanzipinyin", "informeespecial", "inventario", "inventarioarticulo", "inventariodocstock", "ivatipo", "labeltemplate",
            "log", "opcion", "otrosincobrado", "otrosinpagado", "pago", "pagoforma", "pedido", "pedidoarticulo",
            "pedidocliente", "pedidoclientearticulo", "pedidoproveedor", "pedidoproveedorarticulo", "pedidotableta", "pedidotabletaarticulo", "pedidotemp", "pedidotemparticulo",
            "preformadepago", "presupuesto", "presupuestoarticulo", "presupuestoproveedor", "presupuestoproveedorarticulo", "prop", "propdeta", "proveedor",
            "proveedorclase", "proveedordiariototal", "proveedorextra", "proveedorlogin", "proveedorsucursal", "punto", "puntoentrada", "puntosalida",
            "reglacupon", "report", "stock", "stockajuste", "stockajustearticulo", "stockcambio", "stockcambiocloud", "stockentrada",
            "stockentradaarticulo", "stockextra", "stockextracambio", "stocksalida", "stocksalidaarticulo", "subtienda", "tablapropiedad", "ticket",
            "ticketarticulo", "ticketcambio", "ticketcobro", "ticketcolgando", "ticketcolgandoarticulo", "ticketdiariototal", "ticketextra", "ticketextraarticulo",
            "ticketextradiariolista", "ticketextraivatotal", "ticketivatotal", "ticketoferta", "ticketsincobrado", "transporte", "transportearticulo", "transportemodo",
            "transportista", "vale", "warn", "impresoraservidor", "ordenadorejecutando"
    );
    private static final Map<String, String> EXCLUSIONS = Map.ofEntries(
            Map.entry("dbsql", "TECHNICAL"), Map.entry("binaryfile", "TECHNICAL"),
            Map.entry("log", "TECHNICAL"), Map.entry("documentlog", "TECHNICAL"),
            Map.entry("emailsent", "TECHNICAL"), Map.entry("impresoraservidor", "TECHNICAL"),
            Map.entry("ordenadorejecutando", "TECHNICAL"), Map.entry("device", "TECHNICAL"),
            Map.entry("archivoconfiguracion", "TECHNICAL"), Map.entry("opcion", "TECHNICAL"),
            Map.entry("clientelogin", "TECHNICAL"), Map.entry("proveedorlogin", "TECHNICAL"),
            Map.entry("ticketcobro", "SEPARATE_TICKET_PAYMENT"),
            Map.entry("ticketcolgando", "PARKED_TICKET"), Map.entry("ticketcolgandoarticulo", "PARKED_TICKET"),
            Map.entry("almacenmovimiento", "WAREHOUSE_MOVEMENT"), Map.entry("almacenmovimientoarticulo", "WAREHOUSE_MOVEMENT"),
            Map.entry("stockentrada", "WAREHOUSE_MOVEMENT"), Map.entry("stockentradaarticulo", "WAREHOUSE_MOVEMENT"),
            Map.entry("stockajuste", "WAREHOUSE_MOVEMENT"), Map.entry("stockajustearticulo", "WAREHOUSE_MOVEMENT"),
            Map.entry("abono", "CREDIT_NOTE"), Map.entry("abonoarticulo", "CREDIT_NOTE"),
            Map.entry("abonodiariolista", "CREDIT_NOTE"), Map.entry("abonoivatotal", "CREDIT_NOTE"),
            Map.entry("abonoproveedor", "CREDIT_NOTE"), Map.entry("abonoproveedorarticulo", "CREDIT_NOTE"),
            Map.entry("abonoproveedorivatotal", "CREDIT_NOTE"),
            Map.entry("articuloeliminado", "DELETED_CATALOG"),
            Map.entry("empleado", "PERSONNEL"), Map.entry("empleadoclase", "PERSONNEL"),
            Map.entry("agente", "PERSONNEL"), Map.entry("agenteclase", "PERSONNEL"),
            Map.entry("clienteclase", "PARTY_CLASSIFICATION"), Map.entry("proveedorclase", "PARTY_CLASSIFICATION"),
            Map.entry("pagoforma", "PAYMENT_METHOD"), Map.entry("preformadepago", "PAYMENT_METHOD"),
            Map.entry("ticketdiariototal", "DAILY_SUMMARY"), Map.entry("gananciadiariototal", "DAILY_SUMMARY"),
            Map.entry("articuloextra", "NO_CONFIRMED_DESTINATION"), Map.entry("clienteextra", "NO_CONFIRMED_DESTINATION"),
            Map.entry("proveedorextra", "NO_CONFIRMED_DESTINATION"), Map.entry("articulotiempoultimousar", "NO_CONFIRMED_DESTINATION"),
            Map.entry("articuloorden", "NO_CONFIRMED_DESTINATION"), Map.entry("articuloclaseorden", "NO_CONFIRMED_DESTINATION"),
            Map.entry("stockextra", "AUXILIARY_STOCK"),
            Map.entry("cajon", "LEGACY_CASH"), Map.entry("cajonimpexp", "LEGACY_CASH")
    );

    private MigrationScopePolicy() {}

    static boolean excluded(String name) { return EXCLUSIONS.containsKey(name); }
    static String exclusionReason(String name) { return EXCLUSIONS.get(name); }
    static Set<String> excludedTables() { return EXCLUSIONS.keySet(); }
    static boolean known(String name) { return KNOWN_SOURCE_TABLES.contains(name); }
    static boolean countExcludedStockHistory(String name) { return COUNTED_STOCK_HISTORY.contains(name); }
}
