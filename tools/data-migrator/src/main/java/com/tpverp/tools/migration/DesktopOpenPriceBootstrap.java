package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopMigrationTransform.require;

import com.tpverp.tools.migration.preflight.TargetSchemaContract;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Explicit, source-hash-bound adoption of the one untouched native code-zero product. */
public final class DesktopOpenPriceBootstrap {
    private DesktopOpenPriceBootstrap() {}
    private static final Set<String> FIELDS = Set.of("rowId", "sourceCode", "sourceName", "targetTaxPercent");

    public record Target(UUID product, UUID identifier, UUID retailPrice, UUID tax) {}

    public static void validateShape(JsonNode plan) {
        if (plan == null || !plan.has("openPriceBootstrap")) return;
        JsonNode decision = plan.path("openPriceBootstrap");
        require(decision.isObject() && decision.size() == FIELDS.size(), "OPEN_PRICE_BOOTSTRAP_DECISION_INVALID");
        decision.properties().forEach(entry -> require(FIELDS.contains(entry.getKey()) && entry.getValue().isTextual(),
                "OPEN_PRICE_BOOTSTRAP_DECISION_INVALID"));
        require(decision.path("rowId").asText().matches("articulo:[1-9][0-9]*")
                && "0".equals(decision.path("sourceCode").asText())
                && !decision.path("sourceName").asText().isBlank()
                && decision.path("sourceName").asText().equals(decision.path("sourceName").asText().strip())
                && decision.path("sourceName").asText().length() <= 240
                && decision.path("targetTaxPercent").asText().matches("(?:0|[1-9][0-9]{0,2})\\.[0-9]{2}"), "OPEN_PRICE_BOOTSTRAP_DECISION_INVALID");
        require(new BigDecimal(decision.path("targetTaxPercent").asText()).compareTo(new BigDecimal("100")) <= 0,
                "OPEN_PRICE_BOOTSTRAP_DECISION_INVALID");
    }

    public static boolean selected(JsonNode plan, DesktopMigrationTransform.Preview row) {
        return plan != null && plan.has("openPriceBootstrap") && plan.path("openPriceBootstrap").path("rowId").asText().equals(row.sourceRowId());
    }

    public static boolean inspect(DesktopMigrationSession session, JsonNode plan) {
        validateShape(plan);
        if (plan == null || !plan.has("openPriceBootstrap")) return false;
        long[] found = {0};
        session.forEachTable("articulo", plan, row -> {
            if (selected(plan, row)) { validateSource(row, plan.path("openPriceBootstrap").path("sourceName").asText()); found[0]++; }
            else require(!"0".equals(text(row.source(), "ArticuloID"))
                    && !"0".equals(text(row.source(), "CodigoBarra"))
                    && !"0".equals(text(row.result(), "targetCode"))
                    && !"0".equals(text(row.result(), "targetBarcode")), "OPEN_PRICE_BOOTSTRAP_SOURCE_DUPLICATE");
        });
        require(found[0] == 1, "OPEN_PRICE_BOOTSTRAP_SOURCE_MISMATCH");
        session.forEachTable("stock", plan, row -> {
            if ("0".equals(text(row.source(), "ArticuloID"))) {
                require(decimal(row.source(), "stock").compareTo(decimal(row.result(), "stock")) == 0,
                        "OPEN_PRICE_BOOTSTRAP_STOCK_CHANGED");
            }
        });
        return true;
    }

    private static void validateSource(DesktopMigrationTransform.Preview row, String sourceName) {
        var source = row.source(); var result = row.result();
        require(row.issues().stream().noneMatch(issue -> "BLOCKING".equals(issue.severity())), "OPEN_PRICE_BOOTSTRAP_SOURCE_CONFIGURATION_INVALID");
        require("0".equals(text(source, "ArticuloID")) && sourceName.equals(text(source, "NombreES"))
                && "0".equals(text(result, "targetCode")) && text(source, "CodigoBarra").isEmpty()
                && text(source, "MultiCodigo").isEmpty() && text(result, "targetBarcode").isEmpty(),
                "OPEN_PRICE_BOOTSTRAP_SOURCE_MISMATCH");
        require(decimal(source, "PrecioCoste").signum() == 0 && decimal(source, "PrecioDetalle").signum() == 0,
                "OPEN_PRICE_BOOTSTRAP_SOURCE_PRICE_CHANGED");
        for (String field : List.of("PrecioCoste", "PrecioDetalle", "PrecioSocio", "PrecioMayor", "PrecioOferta",
                "targetCostPrice", "targetRetailPrice", "targetMemberPrice", "targetWholesalePrice", "targetOfferPrice"))
            require(zero(source, field) && zero(result, field), "OPEN_PRICE_BOOTSTRAP_SOURCE_PRICE_CHANGED");
        require((text(result, "targetName").isEmpty() || sourceName.equals(text(result, "targetName")))
                && (text(result, "targetUnit").isEmpty() || "UNIT".equals(text(result, "targetUnit")))
                && (text(result, "targetTaxesIncluded").isEmpty() || "true".equals(text(result, "targetTaxesIncluded")))
                && text(result, "targetTaxId").isEmpty()
                && (text(result, "targetPriceUseMode").isEmpty() || "NORMAL".equals(text(result, "targetPriceUseMode")))
                && zero(result, "Oferta") && zero(result, "Bloqueado") && zero(result, "EmpresaID"),
                "OPEN_PRICE_BOOTSTRAP_SOURCE_CONFIGURATION_INVALID");
    }

    /** Called before backup and again inside the transaction, before any catalog writes. */
    public static Target verifyTarget(Connection connection, UUID store, DesktopMigrationSession session, JsonNode plan) {
        if (!inspect(session, plan)) return null;
        try {
            String baseline = TargetSchemaContract.operationalQueries().stream()
                    .filter(query -> "PRODUCTOS".equals(query.code())).findFirst().orElseThrow().sql();
            try (var statement = connection.prepareStatement(baseline)) {
                statement.setObject(1, store);
                try (var rows = statement.executeQuery()) {
                    require(rows.next() && rows.getLong(1) == 0, "OPEN_PRICE_BOOTSTRAP_TARGET_NOT_INTACT");
                }
            }
            try (var statement = connection.prepareStatement("""
                    select p.id,i.id,v.id,t.id from producto p
                    join producto_identificador i on i.producto_id=p.id and i.tienda_id=p.tienda_id
                    join producto_precio v on v.producto_id=p.id and v.tarifa='VENTA'
                    join impuesto_tienda t on t.id=p.impuesto_id and t.tienda_id=p.tienda_id
                    where p.tienda_id=? and i.tipo='CODIGO' and i.valor='0'
                      and t.predeterminado and t.activo and t.porcentaje=?
                    """)) {
                statement.setObject(1, store);
                statement.setBigDecimal(2, new BigDecimal(plan.path("openPriceBootstrap").path("targetTaxPercent").asText()));
                try (var rows = statement.executeQuery()) {
                    require(rows.next(), "OPEN_PRICE_BOOTSTRAP_TARGET_TAX_OR_IDENTITY_MISMATCH");
                    var target = new Target(rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), rows.getObject(3, UUID.class), rows.getObject(4, UUID.class));
                    require(!rows.next(), "OPEN_PRICE_BOOTSTRAP_TARGET_AMBIGUOUS");
                    return target;
                }
            }
        } catch (SQLException exception) { throw new IllegalStateException("OPEN_PRICE_BOOTSTRAP_TARGET_CHECK_FAILED", exception); }
    }

    private static String text(Map<String,String> row, String field) {
        String value = row.get(field); return value == null ? "" : value.strip();
    }
    private static boolean zero(Map<String,String> row, String field) {
        return text(row, field).isEmpty() || decimal(row, field).signum() == 0;
    }
    private static BigDecimal decimal(Map<String,String> row, String field) {
        try { return new BigDecimal(text(row, field)); }
        catch (NumberFormatException exception) { throw DesktopMigrationTransform.invalid("OPEN_PRICE_BOOTSTRAP_SOURCE_NUMBER_INVALID"); }
    }
}
