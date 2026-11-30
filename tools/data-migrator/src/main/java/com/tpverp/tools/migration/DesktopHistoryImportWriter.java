package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.MigrationImportSql.*;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Imports immutable rows into the ERP book, without invoking operational or fiscal services. */
public final class DesktopHistoryImportWriter {
    private static final List<String> DOCUMENT_TABLES = List.of("factura", "extra", "albaran", "albaranproveedor", "ticket");
    private final Connection connection;
    private final UUID migrationId, companyId, storeId;
    private final Map<String, UUID> mappings = new HashMap<>();
    private final Map<String, String> partyNames = new HashMap<>();
    private final Map<String, Map<String,String>> historyOnlyCustomers = new HashMap<>();
    private final Map<String, List<Map<String,String>>> taxes = new HashMap<>();
    private final Set<String> derivedDocuments = new HashSet<>();
    private final Map<String, HistoricalLink> links = new LinkedHashMap<>();
    private long sales, purchases, lines, relations;
    private BigDecimal salesTotal = BigDecimal.ZERO, purchaseTotal = BigDecimal.ZERO, lineTotal = BigDecimal.ZERO;

    public DesktopHistoryImportWriter(Connection connection, UUID migrationId, UUID companyId, UUID storeId) {
        this.connection = connection; this.migrationId = migrationId; this.companyId = companyId; this.storeId = storeId;
    }

    public void write(DesktopMigrationSession session, JsonNode plan) {
        var historyOnlyOrdinals = DesktopPartyOmissions.readHistoryOnlyCustomers(plan);
        // Recheck at the write boundary, before issuing any destination writes.
        if (!historyOnlyOrdinals.isEmpty()) DesktopPartyOmissions.inspect(session, plan);
        loadMappings();
        // The original ticket remains the economic document, even when converted to an invoice.
        session.forEachTable("ticket", plan, preview -> {
            var ticket = document("ticket", row("ticket", preview));
            String target = destination(ticket);
            if (target != null) registerLink(target,ticket.destinationId().orElseThrow(),"ticket",ticket.id(),preview.source());
        });
        // Some sources keep the relation only on the derived invoice header.
        for (String table : List.of("factura","extra")) session.forEachTable(table,plan,preview -> {
            var invoice = document(table,row(table,preview));
            String origin = normalize(invoice.originType().orElse(null));
            if (List.of("ticket","albaran").contains(origin) && invoice.originId().isPresent()) {
                registerLink(table,invoice.id(),origin,invoice.originId().orElseThrow(),preview.source());
            }
        });
        for (String table : List.of("factura","extra","ticket","albaran")) {
            session.forEachTable(table + "ivatotal", plan, preview -> {
                String docId = preview.source().get("DocumentoNo");
                if (docId == null || docId.isBlank()) throw new IllegalArgumentException("HISTORICAL_TAX_DOCUMENT_MISSING");
                taxes.computeIfAbsent(table + ":" + normalize(docId), ignored -> new ArrayList<>())
                        .add(new LinkedHashMap<>(preview.source()));
            });
        }
        for (String table : List.of("cliente", "proveedor")) {
            session.forEachTable(table, plan, preview -> {
                Map<String,String> row = preview.source();
                partyNames.put(table + ":" + normalize(row.get("EmpresaID")), first(row.get("NombreES"), row.get("NombreCN")));
                if ("cliente".equals(table) && historyOnlyOrdinals.contains(Long.parseLong(preview.sourceRowId().substring(8))))
                    historyOnlyCustomers.put(LegacyOpeningDebtPlan.normalize(row.get("EmpresaID")), historicalCustomerIdentity(row));
            });
        }
        try (var documents = new Batch(connection, """
                insert into documento(id,tienda_id,tipo,estado,fecha,creado_en,
                    cliente_id,proveedor_id,total,base_total,impuesto_total,origen_externo)
                values (?,?,?,'HISTORICO',?,current_timestamp,?,?,?,?,?,cast(? as jsonb))
                """)) {
            for (String table : DOCUMENT_TABLES) session.forEachTable(table, plan, preview -> {
                var source = row(table, preview);
                LegacyHistoricalDocument doc = document(table, source);
                boolean purchase = "albaranproveedor".equals(table);
                boolean canonical = !derivedDocuments.contains(table + ":" + normalize(doc.id()));
                boolean included = countsInTotals(table, doc.cancelled(), canonical);
                String partyTable = purchase ? "proveedor" : "cliente";
                String partyId = doc.thirdPartyId().orElse(null);
                UUID party = mappings.get(partyTable + ":" + normalize(partyId));
                Map<String,String> historyOnlyCustomer = purchase ? null : historyOnlyCustomers.get(LegacyOpeningDebtPlan.normalize(partyId));
                if (historyOnlyCustomer != null && party != null)
                    throw new IllegalArgumentException("HISTORY_ONLY_CUSTOMER_MAPPING_CONFLICT");
                Map<String,Object> snapshot = snapshot(preview.source());
                snapshot.put("tabla",table); snapshot.put("id",doc.id()); snapshot.put("numero",doc.id());
                snapshot.put("categoria",purchase ? "COMPRA" : "VENTA");
                snapshot.put("tercero_nombre",first(preview.source().get("EmpresaNombre"), partyNames.get(partyTable + ":" + normalize(partyId))));
                if (historyOnlyCustomer != null) {
                    snapshot.put("tercero_tratamiento", "SOLO_HISTORICO");
                    snapshot.put("tercero_identidad_verificada", false);
                    snapshot.put("tercero_fuente", historyOnlyCustomer);
                    snapshot.put("tercero_fuente_sha256", hash(historyOnlyCustomer));
                    snapshot.put("tercero_nombre", first(preview.source().get("EmpresaNombre"), historyOnlyCustomer.get("NombreES"), historyOnlyCustomer.get("NombreCN")));
                }
                snapshot.put("anulado",doc.cancelled()); snapshot.put("es_canonico",canonical);
                snapshot.put("incluir_en_agregados",included);
                snapshot.put("impuestos", taxes.remove(table + ":" + normalize(doc.id())));
                documents.add(documentId(table, doc.id()), storeId, erpType(table),
                        doc.date().orElseThrow(() -> new IllegalArgumentException("HISTORICAL_DATE_MISSING")),
                        purchase ? null : party, purchase ? party : null, doc.total(),
                        optionalDecimal(preview.source().get("BaseImponible")),
                        optionalDecimal(preview.source().get("ImporteIVA")), json(snapshot));
                if (purchase) { purchases++; if (included) purchaseTotal = purchaseTotal.add(doc.total()); }
                else { sales++; if (included) salesTotal = salesTotal.add(doc.total()); }
            });
        }
        if (!taxes.isEmpty()) throw new IllegalArgumentException("HISTORICAL_TAX_DOCUMENT_NOT_FOUND");
        try (var lineBatch = new Batch(connection, """
                insert into documento_linea(id,documento_id,posicion,producto_id,codigo,codigo_barras,nombre,
                    cantidad,precio_unitario,descuento,porcentaje_impuesto,total,base,impuesto,
                    regimen_impuesto,impuestos_incluidos,origen_externo)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,null,null,cast(? as jsonb))
                """)) {
            for (String table : DOCUMENT_TABLES) session.forEachTable(table + "articulo", plan, preview -> {
                var source = row(table + "articulo", preview);
                LegacyHistoricalDocumentLine line = line(table, source);
                String productId = line.productId().orElse(null);
                // A source line without a recorded subtotal stays null: never recalculate historic money.
                BigDecimal recordedTotal = optionalDecimal(preview.source().get("SubTotal"));
                lineBatch.add(id(migrationId, "HISTORICO_LINEA", preview.sourceRowId()),
                        documentId(table, line.documentId()), Math.toIntExact(line.position()),
                        mappings.get("articulo:" + normalize(productId)), productId == null ? "" : productId, line.barcode().orElse(null),
                        first(line.name().orElse(null), preview.source().get("NombreCN"), ""),
                        line.quantity(), line.unitPrice(), line.discountPercent(), line.vatPercent(), recordedTotal,
                        optionalDecimal(preview.source().get("BaseImponible")),
                        optionalDecimal(preview.source().get("ImporteIVA")), json(snapshot(preview.source())));
                lines++;
                if (recordedTotal != null) lineTotal = lineTotal.add(recordedTotal);
            });
        }
        try (var relationBatch = new Batch(connection, """
                insert into documento_relacion(documento_id,origen_id,tipo,origen_externo)
                    values (?,?,'FACTURA_DE',cast(? as jsonb))
                """)) {
            for (var link : links.values()) {
                relationBatch.add(documentId(link.targetTable(),link.targetId()),
                        documentId(link.sourceTable(),link.sourceId()),json(snapshot(link.source())));
                relations++;
            }
        }
        DesktopVoucherPrintSnapshot.linkHistoricalOrigins(connection, migrationId, storeId, session, plan);
        reconciliation(connection,migrationId,companyId,storeId,"HISTORICO_VENTAS",sales,sales,0,salesTotal,salesTotal,null);
        reconciliation(connection,migrationId,companyId,storeId,"HISTORICO_COMPRAS",purchases,purchases,0,purchaseTotal,purchaseTotal,null);
        reconciliation(connection,migrationId,companyId,storeId,"HISTORICO_LINEAS",lines,lines,0,lineTotal,lineTotal,null);
        reconciliation(connection,migrationId,companyId,storeId,"HISTORICO_RELACIONES",relations,relations,0,null,null,null);
    }

    static boolean countsInTotals(String table, boolean cancelled, boolean canonical) {
        return !cancelled && canonical && List.of("ticket", "factura", "extra").contains(table);
    }

    static Map<String,String> historicalCustomerIdentity(Map<String,String> source) {
        // Preserve only the recorded identification/address, never operational, bank or access data.
        // These are unverified source values, not a synthesized or corrected customer identity.
        var result = new LinkedHashMap<String,String>();
        for (String key : List.of("EmpresaID", "NombreES", "NombreCN", "CIF", "NumeroIVA", "Domicilio",
                "CodigoPostal", "Poblacion", "Provincia", "Pais", "CountryID"))
            if (source.containsKey(key)) result.put(key, source.get(key));
        return result;
    }

    private void registerLink(String targetTable,String targetId,String sourceTable,String sourceId,Map<String,String> source) {
        String target = targetTable + ":" + normalize(targetId);
        if ("ticket".equals(sourceTable)) derivedDocuments.add(target);
        links.putIfAbsent(target + ":" + sourceTable + ":" + normalize(sourceId),
                new HistoricalLink(targetTable,targetId,sourceTable,sourceId,new LinkedHashMap<>(source)));
    }

    private record HistoricalLink(String targetTable,String targetId,String sourceTable,String sourceId,Map<String,String> source) {}

    private static String erpType(String table) {
        return switch (table) {
            case "ticket" -> "TICKET";
            case "factura", "extra" -> "FACTURA_VENTA";
            case "albaran" -> "ALBARAN_VENTA";
            case "albaranproveedor" -> "ALBARAN_COMPRA";
            default -> throw new IllegalArgumentException("HISTORICAL_TABLE_UNSUPPORTED");
        };
    }

    private Map<String,Object> snapshot(Map<String,String> source) {
        Map<String,Object> value = new LinkedHashMap<>();
        value.put("migracion_id", migrationId.toString()); value.put("empresa_id",companyId.toString());
        value.put("sha256",hash(source)); value.put("fuente",source);
        return value;
    }

    private static String json(Object value) {
        return tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(value);
    }

    static LegacyBackupRow row(String table, DesktopMigrationTransform.Preview preview) {
        var schema = new LegacyBackupSchema("", Map.of(table,List.copyOf(preview.source().keySet())));
        var definition = schema.table(table);
        List<String> values = definition.physicalColumns().stream().map(preview.source()::get).toList();
        return new LegacyBackupRow(definition,values,Long.parseLong(preview.sourceRowId().split(":")[1]),1);
    }

    private void loadMappings() {
        try (var statement = connection.prepareStatement("""
                select tabla_origen,identificador_origen,identificador_destino from migracion_correspondencia
                where migracion_id=? and empresa_id=? and tienda_id=?
                  and entidad_destino in ('PRODUCTO','CLIENTE','PROVEEDOR')
                """)) {
            bind(statement,migrationId,companyId,storeId);
            try (var result = statement.executeQuery()) {
                while (result.next()) mappings.put(result.getString(1)+":"+normalize(result.getString(2)), result.getObject(3,UUID.class));
            }
        } catch (SQLException e) { throw new IllegalStateException("IMPORT_MAPPING_READ_FAILED",e); }
    }

    private UUID documentId(String table, String sourceId) { return id(migrationId,"HISTORICO:"+table,normalize(sourceId)); }
    private static String normalize(String value) { return value == null ? "" : value.strip().toLowerCase(Locale.ROOT); }
    private static String first(String... values) { for (String value : values) if(value != null && !value.isBlank()) return value; return values.length == 3 ? "" : null; }
    private static BigDecimal optionalDecimal(String value) { return value == null || value.isBlank() ? null : new BigDecimal(value); }
    private static String destination(LegacyHistoricalDocument doc) {
        if (doc.destinationType().isEmpty() && doc.destinationId().isEmpty()) return null;
        if (doc.destinationType().isEmpty() || doc.destinationId().isEmpty()) throw new IllegalArgumentException("HISTORICAL_RELATION_INCOMPLETE");
        String target = normalize(doc.destinationType().orElseThrow());
        if (!List.of("factura","extra").contains(target)) throw new IllegalArgumentException("HISTORICAL_RELATION_UNSUPPORTED");
        return target;
    }
    static LegacyHistoricalDocument document(String table, LegacyBackupRow row) {
        return switch(table) {
            case "ticket" -> LegacyHistoricalRowMappers.ticket(row);
            case "factura" -> LegacyHistoricalRowMappers.salesInvoice(row);
            case "extra" -> LegacyHistoricalRowMappers.extraDocument(row);
            case "albaran" -> LegacyHistoricalRowMappers.salesDeliveryNote(row);
            case "albaranproveedor" -> LegacyHistoricalRowMappers.supplierDeliveryNote(row);
            default -> throw new IllegalArgumentException("HISTORICAL_TABLE_UNSUPPORTED");
        };
    }
    private static LegacyHistoricalDocumentLine line(String table, LegacyBackupRow row) {
        return switch(table) {
            case "ticket" -> LegacyHistoricalRowMappers.ticketLine(row);
            case "factura" -> LegacyHistoricalRowMappers.salesInvoiceLine(row);
            case "extra" -> LegacyHistoricalRowMappers.extraDocumentLine(row);
            case "albaran" -> LegacyHistoricalRowMappers.salesDeliveryNoteLine(row);
            case "albaranproveedor" -> LegacyHistoricalRowMappers.supplierDeliveryNoteLine(row);
            default -> throw new IllegalArgumentException("HISTORICAL_TABLE_UNSUPPORTED");
        };
    }

    private static final class Batch implements AutoCloseable {
        private final PreparedStatement statement;
        private int queued;
        Batch(Connection connection, String sql) {
            try { statement = connection.prepareStatement(sql); }
            catch(SQLException e) { throw new IllegalStateException("IMPORT_WRITE_REJECTED",e); }
        }
        void add(Object... values) {
            try { bind(statement,values); statement.addBatch(); if(++queued >= 500) flush(); }
            catch(SQLException e) { throw new IllegalStateException("IMPORT_WRITE_REJECTED",e); }
        }
        void flush() throws SQLException { if(queued > 0) { statement.executeBatch(); queued=0; } }
        @Override public void close() {
            try { try { flush(); } finally { statement.close(); } }
            catch(SQLException e) { throw new IllegalStateException("IMPORT_WRITE_REJECTED",e); }
        }
    }
}
