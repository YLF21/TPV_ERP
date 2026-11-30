package com.tpverp.tools.migration;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Native presentation for an esPOS copy, never a reconstructed legacy issuance. */
final class DesktopVoucherPrintSnapshot {
    static final String TEMPLATE_RESOURCE = "/reports/documents/v2/VALE_TICKET_80.jrxml";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ObjectNode presentation;

    DesktopVoucherPrintSnapshot(Connection connection, UUID store) {
        presentation = JSON.createObjectNode();
        presentation.put("schemaVersion", 3);
        presentation.putNull("observations");
        presentation.putNull("logo");
        presentation.putNull("terminalName");
        presentation.putNull("userName");
        presentation.put("showStoreName", true);
        var template = presentation.putObject("template");
        template.putNull("id");
        template.put("code", "INTEGRATED_VALE_TICKET_80");
        template.put("version", 2);
        template.put("dataSchemaVersion", 1);
        template.put("builtIn", true);
        try (var source = DesktopVoucherPrintSnapshot.class.getResourceAsStream(TEMPLATE_RESOURCE)) {
            if (source == null) throw new IllegalStateException("VOUCHER_PRINT_TEMPLATE_MISSING");
            template.put("sha256", MigrationImportSql.sha256(source.readAllBytes()).toLowerCase(Locale.ROOT));
        } catch (IOException error) { throw new IllegalStateException("VOUCHER_PRINT_TEMPLATE_UNREADABLE", error); }
        try (var query = connection.prepareStatement("""
                select c.observaciones_vale,c.mostrar_nombre_tienda,c.logo_id,l.mime_type,l.sha256
                from configuracion_documento_impreso_tienda c left join logo_documento_tienda l
                on l.id=c.logo_id and l.tienda_id=c.tienda_id where c.tienda_id=?
                """)) {
            query.setObject(1, store);
            try (var row = query.executeQuery()) {
                if (row.next()) {
                    // Current commercial conditions are not evidence of legacy voucher terms.
                    presentation.put("showStoreName", row.getBoolean(2));
                    if (row.getObject(3) != null) {
                        DesktopMigrationTransform.require(row.getString(4) != null && row.getString(5) != null, "VOUCHER_PRINT_LOGO_MISSING");
                        var logo = presentation.putObject("logo");
                        logo.put("id", row.getObject(3).toString());
                        logo.put("contentType", row.getString(4));
                        logo.put("sha256", row.getString(5));
                    }
                }
            }
        } catch (SQLException error) { throw new IllegalStateException("VOUCHER_PRINT_SETTINGS_UNREADABLE", error); }
        resolveConfiguredTemplate(connection, store, template);
    }

    private void resolveConfiguredTemplate(Connection connection, UUID store, ObjectNode template) {
        try (var query = connection.prepareStatement("""
                select p.id,p.codigo,p.version_plantilla,p.schema_version,p.sha256
                from tienda t join configuracion_origen_plantilla_documento c on c.tienda_id=t.id
                left join lateral (select p.* from plantilla_documento p where p.tipo='VALE' and p.formato='TICKET_80'
                    and p.estado='ACTIVE' and ((p.ambito='STORE' and p.tienda_id=t.id)
                    or (p.ambito='COMPANY' and p.empresa_id=t.empresa_id and p.tienda_id is null)
                    or (p.ambito='SYSTEM' and p.empresa_id is null and p.tienda_id is null))
                    order by case p.ambito when 'STORE' then 0 when 'COMPANY' then 1 else 2 end limit 1) p on true
                where t.id=? and c.tipo='VALE' and c.formato='TICKET_80' and c.origen='IMPORTED'
                """)) {
            query.setObject(1, store);
            try (var row = query.executeQuery()) {
                if (row.next()) {
                    DesktopMigrationTransform.require(row.getObject(1) != null && row.getString(5) != null,
                            "VOUCHER_PRINT_CONFIGURED_TEMPLATE_MISSING");
                    template.put("id", row.getObject(1).toString()); template.put("code", row.getString(2));
                    template.put("version", row.getInt(3)); template.put("dataSchemaVersion", row.getInt(4));
                    template.put("sha256", row.getString(5)); template.put("builtIn", false);
                }
            }
        } catch (SQLException error) { throw new IllegalStateException("VOUCHER_PRINT_TEMPLATE_UNREADABLE", error); }
    }

    /** Resolve only actual documents written by this migration, after the historical writer. */
    static void linkHistoricalOrigins(Connection connection, UUID migration, UUID store,
            DesktopMigrationSession session, tools.jackson.databind.JsonNode plan) {
        session.forEachTable("vale", plan, voucher -> {
            String table = normalizedOrigin(voucher.source().get("DocumentoOrigenTipo")).toLowerCase(Locale.ROOT);
            String number = normalizedOrigin(voucher.source().get("DocumentoOrigenNo"));
            if (!java.util.Set.of("ticket", "factura", "extra", "albaran", "albaranproveedor").contains(table)
                    || number.isEmpty() || number.matches("0+")) return;
            try (var query = connection.prepareStatement("""
                    select origen_externo->>'numero',tipo,fecha from documento where tienda_id=? and estado='HISTORICO'
                    and origen_externo->>'migracion_id'=? and origen_externo->>'tabla'=? and origen_externo->>'id'=?
                    """)) {
                MigrationImportSql.bind(query, store, migration.toString(), table, number);
                try (var row = query.executeQuery()) {
                    if (!row.next()) return;
                    var trace = JSON.createObjectNode();
                    trace.put("documentNumber", row.getString(1)); trace.put("documentType", row.getString(2));
                    trace.put("documentDate", row.getDate(3).toLocalDate().toString()); trace.put("operation", "ORIGEN");
                    var tickets = JSON.createArrayNode().add(row.getString(1));
                    DesktopMigrationTransform.require(!row.next(), "VOUCHER_ORIGIN_AMBIGUOUS");
                    int changed = MigrationImportSql.update(connection, """
                            update vale set tickets_origen=?::jsonb,
                            impresion_snapshot=jsonb_set(impresion_snapshot,'{traceability}',?::jsonb)
                            where id=? and tienda_id=? and codigo=?
                            """, JSON.writeValueAsString(tickets), JSON.writeValueAsString(JSON.createArrayNode().add(trace)),
                            MigrationImportSql.id(migration, "VALE", voucher.source().get("DocumentoNo")), store, voucher.source().get("DocumentoNo"));
                    DesktopMigrationTransform.require(changed == 1, "VOUCHER_ORIGIN_TARGET_MISSING");
                }
            } catch (SQLException error) { throw new IllegalStateException("VOUCHER_ORIGIN_UNREADABLE", error); }
        });
    }

    private static String normalizedOrigin(String value) { return value == null ? "" : value.strip(); }

    String create(String documentNumber, LocalDate sourceDate) {
        var snapshot = presentation.deepCopy();
        var trace = snapshot.putArray("traceability").addObject();
        trace.put("documentNumber", documentNumber);
        trace.putNull("documentType");
        trace.put("documentDate", sourceDate.toString());
        trace.put("operation", "IMPORTACION_VALE");
        return JSON.writeValueAsString(snapshot);
    }
}
