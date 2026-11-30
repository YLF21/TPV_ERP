package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Read-only, aggregate-only analysis of finalized and technical document history. */
public final class HistoricalDocumentDryRunAnalyzer {

    private static final int MONEY_SCALE = 2;
    private static final RoundingMode MONEY_ROUNDING = RoundingMode.HALF_UP;
    private static final BigDecimal MATERIAL_DIFFERENCE = new BigDecimal("0.01");
    static final Set<String> SOURCE_TABLES = Set.of(
            "ticket", "ticketarticulo", "ticketcobro",
            "factura", "facturaarticulo", "facturaivatotal",
            "albaran", "albaranarticulo",
            "extra", "extraarticulo",
            "albaranproveedor", "albaranproveedorarticulo",
            "ticketcolgando", "ticketcolgandoarticulo",
            "stockentrada", "stockentradaarticulo",
            "stockajuste", "stockajustearticulo",
            "stocksalida", "stocksalidaarticulo");

    public HistoricalDocumentDryRunReport analyze(Path archivePath) {
        var accumulator = new Accumulator();
        new LegacyArchiveTableReader().read(archivePath, SOURCE_TABLES, accumulator::accept);
        return accumulator.report();
    }

    HistoricalDocumentDryRunReport analyzeRows(java.util.function.Consumer<java.util.function.Consumer<LegacyBackupRow>> rows) {
        var accumulator = new Accumulator();
        rows.accept(row -> { if (SOURCE_TABLES.contains(row.table())) accumulator.accept(row); });
        return accumulator.report();
    }

    private static final class Accumulator {

        private final EnumMap<HistoricalDocumentEntityCode, Long> rowCounts =
                new EnumMap<>(HistoricalDocumentEntityCode.class);
        private final EnumMap<HistoricalDocumentFindingCode, Long> findings =
                new EnumMap<>(HistoricalDocumentFindingCode.class);
        private final EnumMap<HistoricalDocumentAmountCode, BigDecimal> totals =
                new EnumMap<>(HistoricalDocumentAmountCode.class);
        private final Map<String, LegacyTicket> tickets = new HashMap<>();
        private final Map<String, LegacySalesInvoice> invoices = new HashMap<>();
        private final Map<String, LegacySalesDeliveryNote> salesDeliveryNotes = new HashMap<>();
        private final Map<String, LegacyExtraDocument> extraDocuments = new HashMap<>();
        private final Map<String, LegacySupplierDeliveryNote> supplierDeliveryNotes = new HashMap<>();
        private final Map<String, Long> ticketLines = new HashMap<>();
        private final Map<String, Long> invoiceLines = new HashMap<>();
        private final Map<String, Long> salesDeliveryNoteLines = new HashMap<>();
        private final Map<String, Long> extraDocumentLines = new HashMap<>();
        private final Map<String, Long> supplierDeliveryNoteLines = new HashMap<>();
        private final Map<String, PaymentAggregate> payments = new HashMap<>();
        private final Map<String, TaxAggregate> invoiceTaxTotals = new HashMap<>();

        private Accumulator() {
            for (HistoricalDocumentEntityCode code : HistoricalDocumentEntityCode.values()) {
                rowCounts.put(code, 0L);
            }
            for (HistoricalDocumentFindingCode code : HistoricalDocumentFindingCode.values()) {
                findings.put(code, 0L);
            }
            for (HistoricalDocumentAmountCode code : HistoricalDocumentAmountCode.values()) {
                totals.put(code, BigDecimal.ZERO);
            }
        }

        private void accept(LegacyBackupRow row) {
            switch (row.table()) {
                case "ticket" -> acceptTicket(LegacyHistoricalRowMappers.ticket(row));
                case "ticketarticulo" -> acceptLine(
                        LegacyHistoricalRowMappers.ticketLine(row), ticketLines);
                case "ticketcobro" -> acceptPayment(
                        LegacyHistoricalRowMappers.ticketPayment(row));
                case "factura" -> acceptDocument(
                        LegacyHistoricalRowMappers.salesInvoice(row), invoices,
                        HistoricalDocumentAmountCode.SOURCE_INVOICE_TOTAL);
                case "facturaarticulo" -> acceptLine(
                        LegacyHistoricalRowMappers.salesInvoiceLine(row), invoiceLines);
                case "facturaivatotal" -> acceptInvoiceTaxTotal(
                        LegacyHistoricalRowMappers.salesInvoiceTaxTotal(row));
                case "albaran" -> acceptDocument(
                        LegacyHistoricalRowMappers.salesDeliveryNote(row), salesDeliveryNotes,
                        HistoricalDocumentAmountCode.SOURCE_SALES_DELIVERY_NOTE_TOTAL);
                case "albaranarticulo" -> acceptLine(
                        LegacyHistoricalRowMappers.salesDeliveryNoteLine(row), salesDeliveryNoteLines);
                case "extra" -> acceptDocument(
                        LegacyHistoricalRowMappers.extraDocument(row), extraDocuments,
                        HistoricalDocumentAmountCode.SOURCE_EXTRA_DOCUMENT_TOTAL);
                case "extraarticulo" -> acceptLine(
                        LegacyHistoricalRowMappers.extraDocumentLine(row), extraDocumentLines);
                case "albaranproveedor" -> acceptDocument(
                        LegacyHistoricalRowMappers.supplierDeliveryNote(row), supplierDeliveryNotes,
                        HistoricalDocumentAmountCode.SOURCE_SUPPLIER_DELIVERY_NOTE_TOTAL);
                case "albaranproveedorarticulo" -> acceptLine(
                        LegacyHistoricalRowMappers.supplierDeliveryNoteLine(row),
                        supplierDeliveryNoteLines);
                case "ticketcolgando" -> increment(
                        HistoricalDocumentEntityCode.TECHNICAL_SUSPENDED_TICKET);
                case "ticketcolgandoarticulo" -> increment(
                        HistoricalDocumentEntityCode.TECHNICAL_SUSPENDED_TICKET_LINE);
                case "stockentrada" -> increment(
                        HistoricalDocumentEntityCode.TECHNICAL_STOCK_ENTRY);
                case "stockentradaarticulo" -> increment(
                        HistoricalDocumentEntityCode.TECHNICAL_STOCK_ENTRY_LINE);
                case "stockajuste" -> increment(
                        HistoricalDocumentEntityCode.TECHNICAL_STOCK_ADJUSTMENT);
                case "stockajustearticulo" -> increment(
                        HistoricalDocumentEntityCode.TECHNICAL_STOCK_ADJUSTMENT_LINE);
                case "stocksalida" -> increment(
                        HistoricalDocumentEntityCode.TECHNICAL_STOCK_EXIT);
                case "stocksalidaarticulo" -> increment(
                        HistoricalDocumentEntityCode.TECHNICAL_STOCK_EXIT_LINE);
                default -> throw new IllegalArgumentException("HISTORICAL_ROW_ENTITY_INVALID");
            }
        }

        private void acceptTicket(LegacyTicket ticket) {
            increment(ticket.entityCode());
            addTotal(HistoricalDocumentAmountCode.SOURCE_TICKET_TOTAL, ticket.total());
            acceptUniqueDocument(ticket, tickets);
        }

        private <T extends LegacyHistoricalDocument> void acceptDocument(
                T document,
                Map<String, T> documents,
                HistoricalDocumentAmountCode totalCode) {
            increment(document.entityCode());
            addTotal(totalCode, document.total());
            acceptUniqueDocument(document, documents);
        }

        private <T extends LegacyHistoricalDocument> void acceptUniqueDocument(
                T document, Map<String, T> documents) {
            if (document.date().isEmpty()) {
                addFinding(HistoricalDocumentFindingCode.DOCUMENT_DATE_MISSING, 1);
            }
            if (documents.putIfAbsent(normalizedKey(document.id()), document) != null) {
                addFinding(HistoricalDocumentFindingCode.DUPLICATE_DOCUMENT_ID, 1);
            }
        }

        private void acceptLine(
                LegacyHistoricalDocumentLine line, Map<String, Long> lineCountsByDocument) {
            increment(line.entityCode());
            lineCountsByDocument.merge(normalizedKey(line.documentId()), 1L, Long::sum);
        }

        private void acceptPayment(LegacyTicketPayment payment) {
            increment(HistoricalDocumentEntityCode.TICKET_PAYMENT);
            payments.computeIfAbsent(
                    normalizedKey(payment.documentId()), ignored -> new PaymentAggregate())
                    .add(payment);
        }

        private void acceptInvoiceTaxTotal(LegacySalesInvoiceTaxTotal taxTotal) {
            increment(HistoricalDocumentEntityCode.SALES_INVOICE_TAX_TOTAL);
            invoiceTaxTotals.computeIfAbsent(
                    normalizedKey(taxTotal.documentId()), ignored -> new TaxAggregate())
                    .add(taxTotal);
            addTotal(HistoricalDocumentAmountCode.INVOICE_TAXABLE_BASE_TOTAL,
                    taxTotal.taxableBase());
            addTotal(HistoricalDocumentAmountCode.INVOICE_VAT_TOTAL, taxTotal.vatAmount());
            addTotal(HistoricalDocumentAmountCode.INVOICE_SURCHARGE_TOTAL,
                    taxTotal.surchargeAmount());
        }

        private HistoricalDocumentDryRunReport report() {
            countOrphansAndDeclaredLines();
            countInvoiceTaxFindings();
            countPaymentFindings();
            List<HistoricalCanonicalRelation> relations = canonicalRelations();
            var relationCounts = relationCounts(relations);
            var representationCounts = representationCounts(relations);
            countCanonicalTotals(relations);
            return new HistoricalDocumentDryRunReport(
                    rowCounts, relationCounts, representationCounts, findings, totals);
        }

        private void countOrphansAndDeclaredLines() {
            countLineState(
                    tickets, ticketLines,
                    HistoricalDocumentFindingCode.ORPHAN_TICKET_LINE);
            countLineState(
                    invoices, invoiceLines,
                    HistoricalDocumentFindingCode.ORPHAN_INVOICE_LINE);
            countLineState(
                    salesDeliveryNotes, salesDeliveryNoteLines,
                    HistoricalDocumentFindingCode.ORPHAN_SALES_DELIVERY_NOTE_LINE);
            countLineState(
                    extraDocuments, extraDocumentLines,
                    HistoricalDocumentFindingCode.ORPHAN_EXTRA_DOCUMENT_LINE);
            countLineState(
                    supplierDeliveryNotes, supplierDeliveryNoteLines,
                    HistoricalDocumentFindingCode.ORPHAN_SUPPLIER_DELIVERY_NOTE_LINE);
        }

        private <T extends LegacyHistoricalDocument> void countLineState(
                Map<String, T> documents,
                Map<String, Long> lineCounts,
                HistoricalDocumentFindingCode orphanCode) {
            long orphanLines = lineCounts.entrySet().stream()
                    .filter(entry -> !documents.containsKey(entry.getKey()))
                    .mapToLong(Map.Entry::getValue)
                    .sum();
            addFinding(orphanCode, orphanLines);
            long mismatches = documents.entrySet().stream()
                    .filter(entry -> entry.getValue().declaredLineCount()
                            != lineCounts.getOrDefault(entry.getKey(), 0L))
                    .count();
            addFinding(HistoricalDocumentFindingCode.DOCUMENT_DECLARED_LINE_COUNT_MISMATCH,
                    mismatches);
        }

        private void countInvoiceTaxFindings() {
            for (var entry : invoiceTaxTotals.entrySet()) {
                LegacySalesInvoice invoice = invoices.get(entry.getKey());
                TaxAggregate tax = entry.getValue();
                if (invoice == null) {
                    addFinding(HistoricalDocumentFindingCode.ORPHAN_INVOICE_TAX_TOTAL, tax.rows);
                    continue;
                }
                if (tax.subtotal.compareTo(invoice.total()) != 0) {
                    addFinding(HistoricalDocumentFindingCode.INVOICE_TAX_TOTAL_MISMATCH, 1);
                }
                long dateMismatches = tax.dates.entrySet().stream()
                        .filter(date -> !date.getKey().equals(invoice.date()))
                        .mapToLong(Map.Entry::getValue)
                        .sum();
                addFinding(HistoricalDocumentFindingCode.INVOICE_TAX_DATE_MISMATCH,
                        dateMismatches);
            }
            long withoutTaxTotal = invoices.keySet().stream()
                    .filter(invoiceId -> !invoiceTaxTotals.containsKey(invoiceId))
                    .count();
            addFinding(HistoricalDocumentFindingCode.INVOICE_WITHOUT_TAX_TOTAL, withoutTaxTotal);
        }

        private void countPaymentFindings() {
            for (var entry : payments.entrySet()) {
                if (!tickets.containsKey(entry.getKey())) {
                    addFinding(HistoricalDocumentFindingCode.ORPHAN_TICKET_PAYMENT,
                            entry.getValue().rows);
                    addTotal(HistoricalDocumentAmountCode.ORPHAN_TICKET_PAYMENT_TOTAL,
                            entry.getValue().total);
                }
            }
            for (var entry : tickets.entrySet()) {
                LegacyTicket ticket = entry.getValue();
                PaymentAggregate payment = payments.get(entry.getKey());
                BigDecimal paid = payment == null ? BigDecimal.ZERO : payment.total;
                if (payment == null) {
                    addFinding(HistoricalDocumentFindingCode.TICKET_WITHOUT_PAYMENT, 1);
                    if (ticket.total().compareTo(BigDecimal.ZERO) != 0) {
                        addFinding(
                                HistoricalDocumentFindingCode.TICKET_WITHOUT_PAYMENT_NON_ZERO_TOTAL,
                                1);
                    }
                }
                // The authoritative reconciliation is the sum of ticketcobro.Importe.
                // ticket.CobroTotal is deliberately mapped but never used here.
                if (paid.compareTo(ticket.total()) != 0) {
                    addFinding(HistoricalDocumentFindingCode.TICKET_PAYMENT_TOTAL_MISMATCH, 1);
                }
                addTotal(HistoricalDocumentAmountCode.REFERENCED_TICKET_PAYMENT_TOTAL, paid);
            }
        }

        private List<HistoricalCanonicalRelation> canonicalRelations() {
            var relations = new ArrayList<HistoricalCanonicalRelation>();
            for (LegacyTicket ticket : tickets.values()) {
                Optional<String> type = ticket.destinationType()
                        .map(value -> value.strip().toLowerCase(Locale.ROOT));
                Optional<String> targetId = ticket.destinationId().map(Accumulator::normalizedKey);
                if (type.isEmpty() && targetId.isEmpty()) {
                    continue;
                }
                if (type.isEmpty() || targetId.isEmpty()) {
                    addFinding(HistoricalDocumentFindingCode.TICKET_RELATION_INCOMPLETE, 1);
                    continue;
                }
                HistoricalCanonicalRelation relation = switch (type.orElseThrow()) {
                    case "factura" -> relation(
                            ticket, targetId.orElseThrow(), invoices,
                            HistoricalDocumentRelationCode.TICKET_TRANSFORMED_TO_INVOICE);
                    case "extra" -> relation(
                            ticket, targetId.orElseThrow(), extraDocuments,
                            HistoricalDocumentRelationCode.TICKET_TRANSFORMED_TO_EXTRA_DOCUMENT);
                    default -> {
                        addFinding(HistoricalDocumentFindingCode.TICKET_RELATION_UNSUPPORTED, 1);
                        yield null;
                    }
                };
                if (relation != null) {
                    relations.add(relation);
                }
            }
            return List.copyOf(relations);
        }

        private <T extends LegacyHistoricalDocument> HistoricalCanonicalRelation relation(
                LegacyTicket ticket,
                String targetId,
                Map<String, T> targets,
                HistoricalDocumentRelationCode relationCode) {
            T target = targets.get(targetId);
            if (target == null) {
                addFinding(HistoricalDocumentFindingCode.TICKET_RELATION_TARGET_MISSING, 1);
                return null;
            }
            if (!ticket.date().equals(target.date())) {
                addFinding(HistoricalDocumentFindingCode.LINKED_DOCUMENT_DATE_MISMATCH, 1);
            }
            linkedTotalDifferenceFindings(ticket.total(), target.total())
                    .forEach(code -> addFinding(code, 1));
            if (!normalizedOptional(ticket.thirdPartyId())
                    .equals(normalizedOptional(target.thirdPartyId()))) {
                addFinding(HistoricalDocumentFindingCode.LINKED_DOCUMENT_THIRD_PARTY_MISMATCH, 1);
            }
            return new HistoricalCanonicalRelation(
                    relationCode,
                    new HistoricalDocumentKey(
                            HistoricalDocumentEntityCode.TICKET, normalizedKey(ticket.id())),
                    new HistoricalDocumentKey(target.entityCode(), targetId));
        }

        private EnumMap<HistoricalDocumentRelationCode, Long> relationCounts(
                List<HistoricalCanonicalRelation> relations) {
            var counts = initializedCounts(HistoricalDocumentRelationCode.class);
            relations.forEach(relation -> counts.merge(relation.code(), 1L, Long::sum));
            return counts;
        }

        private EnumMap<HistoricalDocumentRepresentationCode, Long> representationCounts(
                List<HistoricalCanonicalRelation> relations) {
            var counts = initializedCounts(HistoricalDocumentRepresentationCode.class);
            long nonCanonical = relations.size();
            long canonicalSales = tickets.size() - nonCanonical
                    + invoices.size()
                    + salesDeliveryNotes.size()
                    + extraDocuments.size();
            long technicalDocuments = rowCount(
                    HistoricalDocumentEntityCode.TECHNICAL_SUSPENDED_TICKET)
                    + rowCount(HistoricalDocumentEntityCode.TECHNICAL_STOCK_ENTRY)
                    + rowCount(HistoricalDocumentEntityCode.TECHNICAL_STOCK_ADJUSTMENT)
                    + rowCount(HistoricalDocumentEntityCode.TECHNICAL_STOCK_EXIT);
            counts.put(HistoricalDocumentRepresentationCode.CANONICAL_SALES_INCLUDED,
                    canonicalSales);
            counts.put(HistoricalDocumentRepresentationCode.NON_CANONICAL_SALES_EXCLUDED,
                    nonCanonical);
            counts.put(HistoricalDocumentRepresentationCode.CANONICAL_PURCHASE_INCLUDED,
                    (long) supplierDeliveryNotes.size());
            counts.put(HistoricalDocumentRepresentationCode.TECHNICAL_HISTORY_EXCLUDED,
                    technicalDocuments);
            return counts;
        }

        private void countCanonicalTotals(List<HistoricalCanonicalRelation> relations) {
            var nonCanonicalTicketIds = new HashSet<String>();
            relations.forEach(relation -> nonCanonicalTicketIds.add(
                    relation.nonCanonicalSource().id()));
            BigDecimal salesTotal = tickets.entrySet().stream()
                    .filter(entry -> !nonCanonicalTicketIds.contains(entry.getKey()))
                    .map(entry -> entry.getValue().total())
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            salesTotal = addDocumentTotals(salesTotal, invoices);
            salesTotal = addDocumentTotals(salesTotal, salesDeliveryNotes);
            salesTotal = addDocumentTotals(salesTotal, extraDocuments);
            totals.put(HistoricalDocumentAmountCode.CANONICAL_SALES_TOTAL, salesTotal);
            totals.put(HistoricalDocumentAmountCode.CANONICAL_PURCHASE_TOTAL,
                    addDocumentTotals(BigDecimal.ZERO, supplierDeliveryNotes));
        }

        private static BigDecimal addDocumentTotals(
                BigDecimal initial, Map<String, ? extends LegacyHistoricalDocument> documents) {
            return documents.values().stream()
                    .map(LegacyHistoricalDocument::total)
                    .reduce(initial, BigDecimal::add);
        }

        private void increment(HistoricalDocumentEntityCode code) {
            rowCounts.merge(code, 1L, Long::sum);
        }

        private long rowCount(HistoricalDocumentEntityCode code) {
            return rowCounts.get(code);
        }

        private void addFinding(HistoricalDocumentFindingCode code, long count) {
            findings.merge(code, count, Long::sum);
        }

        private void addTotal(HistoricalDocumentAmountCode code, BigDecimal amount) {
            totals.merge(code, amount, BigDecimal::add);
        }

        private static String normalizedKey(String value) {
            return value.strip().toLowerCase(Locale.ROOT);
        }

        private static Optional<String> normalizedOptional(Optional<String> value) {
            return value.map(Accumulator::normalizedKey);
        }

        private static <E extends Enum<E>> EnumMap<E, Long> initializedCounts(Class<E> type) {
            var counts = new EnumMap<E, Long>(type);
            for (E code : type.getEnumConstants()) {
                counts.put(code, 0L);
            }
            return counts;
        }
    }

    /**
     * Keeps the four-decimal source amounts untouched and classifies only their
     * comparison. MATERIAL_MISMATCH is intentionally a subset of CENT_MISMATCH.
     */
    static Set<HistoricalDocumentFindingCode> linkedTotalDifferenceFindings(
            BigDecimal source, BigDecimal target) {
        if (source == null || target == null) {
            throw new IllegalArgumentException("HISTORICAL_LINKED_TOTAL_REQUIRED");
        }
        BigDecimal difference = source.subtract(target).abs();
        if (difference.signum() == 0) {
            return Set.of();
        }
        if (money(source).compareTo(money(target)) == 0) {
            return Set.of(
                    HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_SUBCENT_DIFFERENCE);
        }
        if (difference.compareTo(MATERIAL_DIFFERENCE) >= 0) {
            return Set.of(
                    HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_CENT_MISMATCH,
                    HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_MATERIAL_MISMATCH);
        }
        return Set.of(HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_CENT_MISMATCH);
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(MONEY_SCALE, MONEY_ROUNDING);
    }

    private static final class PaymentAggregate {

        private long rows;
        private BigDecimal total = BigDecimal.ZERO;

        private void add(LegacyTicketPayment payment) {
            rows++;
            total = total.add(payment.amount());
        }
    }

    private static final class TaxAggregate {

        private long rows;
        private BigDecimal subtotal = BigDecimal.ZERO;
        private final Map<Optional<LocalDate>, Long> dates = new HashMap<>();

        private void add(LegacySalesInvoiceTaxTotal taxTotal) {
            rows++;
            subtotal = subtotal.add(taxTotal.subtotal());
            dates.merge(taxTotal.date(), 1L, Long::sum);
        }
    }
}
