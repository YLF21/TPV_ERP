package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Conservative, source-only evidence. Even tables excluded from the import must be examined. */
final class DesktopTypoCustomerEvidence {
    private static final Map<DesktopMigrationSession, Evidence> CACHE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final Set<String> HEADERS = Set.of("ticket", "factura", "extra", "albaran", "ticketextra",
            "ticketcolgando", "abono", "devolucion", "pedido", "pedidocliente", "pedidotableta", "pedidotemp",
            "presupuesto", "transporte", "facturaproveedor", "albaranproveedor", "abonoproveedor",
            "devolucionproveedor", "pedidoproveedor", "presupuestoproveedor");
    private static final Set<String> ECONOMIC = Set.of("ticketsincobrado", "otrosincobrado", "clientediariototal",
            "punto", "puntoentrada", "puntosalida", "vale", "cupon", "cobro", "clienteextra");
    private static final Set<String> CUSTOMER_EXTRA_ADMINISTRATIVE = Set.of("tiempoultimousar", "consultaparcial",
            "signo", "tiemposigno", "updatetimestamp", "createtimestamp");
    private static final Set<String> RUNNING_SESSION_PARAMETERS = Set.of("deviceuuid", "empleadonombre",
            "empresaidpordescuento", "logintiempo", "mysqlid", "mysqliduser", "observacion", "ordenadornombre", "programaid");
    private static final int MAX_IDENTITIES = 1_000_000;
    private DesktopTypoCustomerEvidence() {}

    static void release(DesktopMigrationSession session) { CACHE.remove(session); }

    static void verify(DesktopMigrationSession session, Set<String> identities) {
        Evidence evidence = evidence(session, "PLAN_SOURCE_ONLY_TYPO_CUSTOMER_UNVERIFIABLE");
        for (String id : identities) {
            require(!evidence.documents.contains(id), "PLAN_SOURCE_ONLY_TYPO_CUSTOMER_DOCUMENT_LINK");
            require(!evidence.economic.contains(id), "PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK");
        }
    }

    static void verifyHistoryOnly(DesktopMigrationSession session, Set<String> identities) {
        Evidence evidence = evidence(session, "PLAN_HISTORY_ONLY_CUSTOMER_UNVERIFIABLE");
        for (String id : identities) {
            require(!evidence.economic.contains(id), "PLAN_HISTORY_ONLY_CUSTOMER_ECONOMIC_LINK");
            require(!evidence.invalidHistoricalDocuments.contains(id), "PLAN_HISTORY_ONLY_CUSTOMER_UNVERIFIABLE");
            require(evidence.historicalDocuments.contains(id), "PLAN_HISTORY_ONLY_CUSTOMER_DOCUMENT_REQUIRED");
        }
    }

    private static Evidence evidence(DesktopMigrationSession session, String errorCode) {
        Evidence evidence = CACHE.get(session);
        if (evidence == null || !evidence.hash.equals(session.sourceSha256())) {
            evidence = read(session);
            CACHE.put(session, evidence);
        }
        // Never reinterpret an unknown schema, missing file, owner column, or malformed source as absence.
        if (evidence.unverifiable) {
            System.err.println("TYPO_CUSTOMER_EVIDENCE_DIAGNOSTIC " + evidence.failureReason);
            throw DesktopMigrationTransform.invalid(errorCode);
        }
        return evidence;
    }

    private static Evidence read(DesktopMigrationSession session) {
        Evidence result = new Evidence(session.sourceSha256());
        Map<String, Layout> layouts = new java.util.HashMap<>();
        try {
            Map<String, List<String>> originalColumns = session.sourceEvidenceColumns();
            originalColumns.forEach((table, fields) -> layouts.put(table, layout(table, fields)));
            // A second immutable scan is deliberate: the encrypted operational index omits some tables.
            // Cache all identities, not the selection, so successive operator decisions share one scan.
            var read = new LegacyArchiveTableReader().readAll(session.sourcePath(), name ->
                    layouts.getOrDefault(name, layout(name, List.of())).relevant, schema -> {
                layouts.clear();
                schema.tableNames().forEach(table -> layouts.put(table, layout(table, schema.physicalColumns(table))));
            }, row -> {
                String table = row.table();
                Layout layout = layouts.get(table);
                if (layout.unverifiable) {
                    result.unverifiable = true;
                    result.failureReason = MigrationScopePolicy.known(table) ? "OWNER_COLUMN_MISSING:" + table : "UNKNOWN_NONEMPTY_TABLE";
                    return;
                }
                if ("cliente".equals(table)) {
                    if (!row.hasColumn("EmpresaID")) { result.unverifiable = true; result.failureReason = "CUSTOMER_ID_COLUMN_MISSING"; return; }
                    if (hasEconomicValue(row, layout))
                        add(result.economic, row.value("EmpresaID"));
                    return;
                }
                if (Set.of("ticket", "factura", "extra", "albaran").contains(table)) {
                    // Only a document actually understood by the historical writer proves eligibility.
                    // An alternative owner column or an excluded table cannot stand in for EmpresaID.
                    try {
                        LegacyHistoricalDocument document = DesktopHistoryImportWriter.document(table, row);
                        require(document.date().isPresent(), "HISTORICAL_DATE_MISSING");
                        add(result.historicalDocuments, document.thirdPartyId().orElse(null));
                    } catch (RuntimeException malformed) {
                        for (String field : layout.references) add(result.invalidHistoricalDocuments, row.value(field));
                    }
                }
                // Supplier IDs are a distinct namespace. A customer's explicit ID on those rows still counts.
                for (String field : layout.references) {
                    String id = row.value(field);
                    if (layout.header) add(result.documents, id);
                    else if (layout.administrative) {
                        if (hasEconomicValue(row, layout)) add(result.economic, id);
                    } else add(result.economic, id);
                }
            });
            // Unknown data entries absent from STRU.XML must not disappear from the safety proof.
            if (!layouts.keySet().containsAll(read.entryBytesByTable().keySet())) { result.unverifiable = true; result.failureReason = "DATA_TABLE_NOT_IN_SCHEMA"; }
            if (!session.sourceSha256().equals(DesktopMigrationSession.hash(session.sourcePath()))) { result.unverifiable = true; result.failureReason = "SOURCE_CHANGED"; }
        } catch (RuntimeException exception) {
            result.unverifiable = true;
            result.failureReason = switch (exception.getMessage() == null ? "" : exception.getMessage()) {
                case "La copia no contiene todas las tablas permitidas" -> "EXPECTED_DATA_FILE_MISSING";
                case "No se pudo procesar una fila permitida" -> "ROW_PROCESSING_FAILED";
                case "Una fila no coincide con el esquema permitido" -> "ROW_SCHEMA_MISMATCH";
                case "Una tabla permitida no existe en el esquema interno" -> "TABLE_SCHEMA_MISSING";
                case "La copia cambio durante la lectura" -> "SOURCE_CHANGED_DURING_READ";
                case "No se pudo leer la copia seleccionada" -> "ARCHIVE_READ_FAILED";
                default -> "UNCLASSIFIED_READ_FAILURE";
            };
        }
        return result;
    }

    private static Layout layout(String table, List<String> fields) {
        boolean header = HEADERS.contains(table) || unknownDocumentTable(table);
        boolean runningSession = "ordenadorejecutando".equals(table);
        boolean supplier = table.contains("proveedor") || Set.of("articulo", "otrosinpagado", "pago").contains(table);
        // This field is a UI/session discount parameter, not the owner of a business row. Do not exempt
        // the table itself: a variant with an actual owner, balance or unfamiliar value still needs proof.
        List<String> businessFields = fields.stream().filter(field -> !runningSession || !"empresaidpordescuento".equals(key(field))).toList();
        List<String> references = businessFields.stream().filter(field -> customerReference(field, !supplier)).toList();
        List<String> valueFields = businessFields.stream().filter(DesktopTypoCustomerEvidence::economicField).toList();
        Set<String> administrativeFields = runningSession ? RUNNING_SESSION_PARAMETERS : CUSTOMER_EXTRA_ADMINISTRATIVE;
        List<String> unknownFields = "clienteextra".equals(table) || runningSession ? fields.stream()
                .filter(field -> !references.contains(field) && !valueFields.contains(field)
                        && !administrativeFields.contains(key(field))).toList() : List.of();
        boolean economic = ECONOMIC.contains(table) || economicTable(table)
                || (runningSession && (!valueFields.isEmpty() || !unknownFields.isEmpty()));
        boolean unknown = !MigrationScopePolicy.known(table);
        return new Layout(header, Set.of("clienteextra", "clientesucursal", "clientelogin").contains(table),
                unknown || ((header || economic) && !supplier && references.isEmpty()),
                unknown || header || economic || !references.isEmpty(), references, valueFields, unknownFields);
    }

    private static boolean hasEconomicValue(LegacyBackupRow row, Layout layout) {
        for (String field : layout.valueFields) if (hasValue(row.value(field))) return true;
        // A new extension field is not automatically administrative merely because its name is unfamiliar.
        for (String field : layout.unknownFields) if (row.value(field) != null && !row.value(field).isBlank()) return true;
        return false;
    }

    private record Layout(boolean header, boolean administrative, boolean unverifiable, boolean relevant,
                          List<String> references, List<String> valueFields, List<String> unknownFields) {}

    private static boolean unknownDocumentTable(String table) {
        if (MigrationScopePolicy.known(table)) return false;
        return List.of("ticket", "factura", "albaran", "invoice", "receipt", "document").stream().anyMatch(table::contains);
    }

    private static boolean economicTable(String table) {
        return List.of("socio", "member", "loyal", "fidel", "saldo", "balance", "deuda", "monedero", "cartera")
                .stream().anyMatch(table::contains);
    }

    private static boolean customerReference(String field, boolean genericCompany) {
        String key = key(field);
        boolean id = key.contains("id") || key.contains("codigo") || key.contains("code") || key.endsWith("no");
        return id && (key.contains("cliente") || key.contains("customer") || (genericCompany && key.contains("empresa")));
    }

    private static boolean economicField(String field) {
        String key = key(field);
        return List.of("saldo", "balance", "deuda", "debt", "punto", "point", "fidel", "loyal", "socio", "member",
                "tarjeta", "card", "credito", "credit", "sobregiro", "monedero", "cartera", "vale", "cupon",
                "anticipo", "pendiente", "acumulado", "importe", "descuento", "enviogasto")
                .stream().anyMatch(key::contains);
    }

    private static String key(String value) { return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); }
    private static boolean hasValue(String value) {
        if (value == null || value.isBlank() || "false".equalsIgnoreCase(value.strip())) return false;
        try { return new BigDecimal(value.strip()).signum() != 0; }
        catch (RuntimeException ignored) { return true; }
    }
    private static void add(Set<String> destination, String id) {
        String normalized = LegacyOpeningDebtPlan.normalize(id);
        if (normalized.isBlank() || "0".equals(normalized)) return;
        require(destination.size() < MAX_IDENTITIES || destination.contains(normalized), "PLAN_SOURCE_ONLY_TYPO_CUSTOMER_UNVERIFIABLE");
        destination.add(normalized);
    }
    private static void require(boolean condition, String code) { DesktopMigrationTransform.require(condition, code); }
    private static final class Evidence {
        final String hash;
        final Set<String> documents = new HashSet<>(), economic = new HashSet<>();
        final Set<String> historicalDocuments = new HashSet<>(), invalidHistoricalDocuments = new HashSet<>();
        boolean unverifiable;
        String failureReason = "UNCLASSIFIED_EVIDENCE_FAILURE";
        Evidence(String hash) { this.hash = hash; }
    }
}
