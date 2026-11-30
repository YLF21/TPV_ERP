package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;

/** Frozen source-side counts, independent of the destination writer's success counters. */
public record MigrationSourceExpectations(String sourceSha256, String planSha256,
        Map<String,Long> sourceCounts, long historicalTaxRows, Map<String,Long> authorizedPartyOmissions) {
    static final String PARTY_OMISSION_CODE = "OMISION_TERCERO_SOLO_ORIGEN_APROBADA";
    static final Map<String,String> PARTY_OMISSION_SCOPES = Map.of(
            "CLIENTES", "customers", "PROVEEDORES", "suppliers", "CONTACTOS_PROVEEDOR", "supplierContacts",
            "PRODUCTOS_PROVEEDORES", "productSupplierLinks");

    public MigrationSourceExpectations(String sourceSha256, String planSha256,
            Map<String,Long> sourceCounts, long historicalTaxRows) {
        this(sourceSha256, planSha256, sourceCounts, historicalTaxRows, partyOmissionCounts(Map.of()));
    }

    public MigrationSourceExpectations {
        sourceCounts = Map.copyOf(sourceCounts);
        authorizedPartyOmissions = Map.copyOf(authorizedPartyOmissions);
        if (!sourceCounts.keySet().equals(MigrationRunLedger.SCOPES)
                || sourceCounts.values().stream().anyMatch(value -> value < 0) || historicalTaxRows < 0)
            throw new IllegalArgumentException("IMPORT_SOURCE_EXPECTATIONS_INVALID");
        if (!authorizedPartyOmissions.keySet().equals(PARTY_OMISSION_SCOPES.keySet()))
            throw new IllegalArgumentException("IMPORT_PARTY_OMISSION_EXPECTATIONS_INVALID");
        for (var entry : authorizedPartyOmissions.entrySet())
            if (entry.getValue() < 0 || entry.getValue() > sourceCounts.get(entry.getKey()))
                throw new IllegalArgumentException("IMPORT_PARTY_OMISSION_EXPECTATIONS_INVALID");
    }

    public static MigrationSourceExpectations freeze(DesktopMigrationSession source, JsonNode plan) {
        var inventory = new LinkedHashMap<String,Long>();
        var analysis = source.sourceAnalysis();
        if (!analysis.sha256().equalsIgnoreCase(source.sourceSha256()))
            throw new IllegalArgumentException("IMPORT_SOURCE_EXPECTATIONS_HASH_MISMATCH");
        for (var table : analysis.tables()) {
            if (table.excludedFromMigration()) continue;
            if (table.rows() < 0 || inventory.putIfAbsent(table.table(),table.rows()) != null)
                throw new IllegalArgumentException("IMPORT_SOURCE_INVENTORY_INVALID");
        }
        var counts = new LinkedHashMap<String,Long>();
        MigrationRunLedger.SCOPES.forEach(scope -> counts.put(scope,0L));
        Map.of("IMPUESTOS","ivatipo", "ALMACENES","almacen", "CLIENTES","cliente",
                "PROVEEDORES","proveedor", "PRODUCTOS","articulo", "ESTADO_EXISTENCIAS","stock",
                "ESTADO_VALES","vale", "ESTADO_FIDELIZACION","punto").forEach(
                        (scope,table) -> counts.put(scope,rows(inventory,table)));
        counts.put("ESTADO_DEUDAS_CLIENTES",sum(inventory,"ticketsincobrado","otrosincobrado"));
        counts.put("ESTADO_DEUDAS_PROVEEDORES",rows(inventory,"otrosinpagado"));
        counts.put("HISTORICO_VENTAS",sum(inventory,"ticket","factura","extra","albaran"));
        counts.put("HISTORICO_COMPRAS",rows(inventory,"albaranproveedor"));
        counts.put("HISTORICO_LINEAS",sum(inventory,"ticketarticulo","facturaarticulo","extraarticulo",
                "albaranarticulo","albaranproveedorarticulo"));

        // Only derived cardinalities need row inspection. Never rescan historical lines, stock,
        // tax rows, balances or run the full analyzers again: their indexed inventory is sufficient.
        scan(source,plan,inventory,"articuloclase",preview -> add(counts,
                zero(text(preview.result(),"PadreID")) ? "FAMILIAS" : "SUBFAMILIAS"));
        scan(source,plan,inventory,"proveedor",preview -> {
            var row=preview.result();
            if (text(row,row.containsKey("targetContactName") ? "targetContactName" : "PersonaContacto") != null)
                add(counts,"CONTACTOS_PROVEEDOR");
        });
        scan(source,plan,inventory,"articulo",preview -> {
            var row=preview.result();
            add(counts,"IDENTIFICADORES_PRODUCTO");
            String barcode=text(row,"targetBarcode"), code=text(row,"targetCode");
            if (barcode != null && !barcode.equalsIgnoreCase(code)) add(counts,"IDENTIFICADORES_PRODUCTO");
            add(counts,"PRECIOS_PRODUCTO"); // Every product has its retail price, including zero.
            if (positive(row,"targetMemberPrice","PrecioSocio")) add(counts,"PRECIOS_PRODUCTO");
            if (positive(row,"targetWholesalePrice","PrecioMayor")) add(counts,"PRECIOS_PRODUCTO");
            if ("OFFER_PRICE".equals(text(row,"targetPriceUseMode")) || positive(row,"targetOfferPrice","PrecioOferta"))
                add(counts,"PRECIOS_PRODUCTO");
            if (!zero(text(row,"EmpresaID"))) add(counts,"PRODUCTOS_PROVEEDORES");
        });
        var links = new HashSet<String>();
        scan(source,plan,inventory,"ticket",preview -> {
            var row=preview.source();
            String target=normalize(row.get("DocumentoDestinoTipo")), id=nonZeroId(row.get("DocumentoDestinoNo"));
            if (id != null && Set.of("factura","extra").contains(target))
                links.add(link(target,id,"ticket",row.get("DocumentoNo")));
        });
        for (String table : List.of("factura","extra")) scan(source,plan,inventory,table,preview -> {
            var row=preview.source();
            String origin=normalize(row.get("DocumentoOrigenTipo")), id=nonZeroId(row.get("DocumentoOrigenNo"));
            if (id != null && Set.of("ticket","albaran").contains(origin))
                links.add(link(table,row.get("DocumentoNo"),origin,id));
        });
        counts.put("HISTORICO_RELACIONES",(long)links.size());
        return new MigrationSourceExpectations(source.sourceSha256(),source.planSha256(plan),counts,
                sum(inventory,"ticketivatotal","facturaivatotal","extraivatotal","albaranivatotal"),
                partyOmissionCounts(DesktopPartyOmissions.inspect(source,plan).counts()));
    }

    static Map<String,Long> partyOmissionCounts(Map<String,?> audit) {
        var result = new LinkedHashMap<String,Long>();
        PARTY_OMISSION_SCOPES.forEach((scope,field) -> {
            Object count = audit.get(field);
            result.put(scope, count instanceof Number number ? number.longValue() : 0L);
        });
        return result;
    }

    public void verifyCounts(Map<String,Long> reported) {
        if (!reported.keySet().equals(sourceCounts.keySet()))
            throw new IllegalStateException("IMPORT_SOURCE_SCOPE_COVERAGE_MISMATCH");
        sourceCounts.forEach((scope,expected) -> {
            if (!expected.equals(reported.get(scope)))
                throw new IllegalStateException("IMPORT_SOURCE_COUNT_MISMATCH_"+scope);
        });
    }

    private static void scan(DesktopMigrationSession source,JsonNode plan,Map<String,Long> inventory,
            String table,Consumer<DesktopMigrationTransform.Preview> consumer) {
        long[] seen={0};
        source.forEachTable(table,plan,preview -> { seen[0]=Math.addExact(seen[0],1); consumer.accept(preview); });
        if (seen[0] != rows(inventory,table))
            throw new IllegalArgumentException("IMPORT_SOURCE_INVENTORY_MISMATCH_"+table.toUpperCase(Locale.ROOT));
    }
    private static long rows(Map<String,Long> inventory,String table) { return inventory.getOrDefault(table,0L); }
    private static long sum(Map<String,Long> inventory,String... tables) {
        long count=0; for(String table:tables) count=Math.addExact(count,rows(inventory,table)); return count;
    }
    private static void add(Map<String,Long> counts,String scope) { counts.put(scope,Math.addExact(counts.get(scope),1)); }
    private static String text(Map<String,String> row,String key) {
        String value=row.get(key); return value==null || value.isBlank() ? null : value.strip();
    }
    private static boolean zero(String value) { return value==null || "0".equals(value); }
    private static boolean positive(Map<String,String> row,String mapped,String original) {
        String value=text(row,mapped); if(value==null) value=text(row,original);
        try { return value != null && new BigDecimal(value).signum()>0; }
        catch(NumberFormatException e) { throw new IllegalArgumentException("IMPORT_SOURCE_PRICE_INVALID"); }
    }
    private static String normalize(String value) { return value==null ? "" : value.strip().toLowerCase(Locale.ROOT); }
    private static String nonZeroId(String value) {
        String normalized=normalize(value); return normalized.isEmpty() || normalized.matches("0+") ? null : normalized;
    }
    private static String link(String targetTable,String target,String sourceTable,String source) {
        return targetTable+":"+normalize(target)+":"+sourceTable+":"+normalize(source);
    }
}
