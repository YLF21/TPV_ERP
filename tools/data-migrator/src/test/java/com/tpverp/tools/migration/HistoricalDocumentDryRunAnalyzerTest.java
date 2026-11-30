package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class HistoricalDocumentDryRunAnalyzerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void buildsCanonicalAggregateWithoutTrustingTheTicketDeclaredPaymentTotal()
            throws Exception {
        Path archive = temporaryDirectory.resolve("private-source-name.BHB");
        HistoricalDocumentTestFixtures.createArchive(archive, sourceRows());

        HistoricalDocumentDryRunReport report =
                new HistoricalDocumentDryRunAnalyzer().analyze(archive);
        String serialized = JsonMapper.builder().build().writeValueAsString(report);

        assertEquals(3, report.rowCount(HistoricalDocumentEntityCode.TICKET));
        assertEquals(3, report.rowCount(HistoricalDocumentEntityCode.TICKET_LINE));
        assertEquals(3, report.rowCount(HistoricalDocumentEntityCode.TICKET_PAYMENT));
        assertEquals(1, report.rowCount(HistoricalDocumentEntityCode.SALES_INVOICE));
        assertEquals(1, report.rowCount(HistoricalDocumentEntityCode.SUPPLIER_DELIVERY_NOTE));
        assertEquals(1, report.relationCount(
                HistoricalDocumentRelationCode.TICKET_TRANSFORMED_TO_INVOICE));
        assertEquals(1, report.relationCount(
                HistoricalDocumentRelationCode.TICKET_TRANSFORMED_TO_EXTRA_DOCUMENT));
        assertEquals(4, report.representationCount(
                HistoricalDocumentRepresentationCode.CANONICAL_SALES_INCLUDED));
        assertEquals(2, report.representationCount(
                HistoricalDocumentRepresentationCode.NON_CANONICAL_SALES_EXCLUDED));
        assertEquals(1, report.representationCount(
                HistoricalDocumentRepresentationCode.CANONICAL_PURCHASE_INCLUDED));
        assertEquals(4, report.representationCount(
                HistoricalDocumentRepresentationCode.TECHNICAL_HISTORY_EXCLUDED));

        assertEquals(1, report.findingCount(
                HistoricalDocumentFindingCode.ORPHAN_TICKET_LINE));
        assertEquals(1, report.findingCount(
                HistoricalDocumentFindingCode.ORPHAN_TICKET_PAYMENT));
        assertEquals(1, report.findingCount(
                HistoricalDocumentFindingCode.TICKET_WITHOUT_PAYMENT));
        assertEquals(0, report.findingCount(
                HistoricalDocumentFindingCode.TICKET_WITHOUT_PAYMENT_NON_ZERO_TOTAL));
        assertEquals(0, report.findingCount(
                HistoricalDocumentFindingCode.TICKET_PAYMENT_TOTAL_MISMATCH));
        assertEquals(1, report.findingCount(
                HistoricalDocumentFindingCode.LINKED_DOCUMENT_DATE_MISMATCH));
        assertEquals(0, report.findingCount(
                HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_SUBCENT_DIFFERENCE));
        assertEquals(1, report.findingCount(
                HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_CENT_MISMATCH));
        assertEquals(1, report.findingCount(
                HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_MATERIAL_MISMATCH));
        assertEquals(1, report.findingCount(
                HistoricalDocumentFindingCode.LINKED_DOCUMENT_THIRD_PARTY_MISMATCH));

        assertEquals(new BigDecimal("15.0000"), report.total(
                HistoricalDocumentAmountCode.REFERENCED_TICKET_PAYMENT_TOTAL));
        assertEquals(new BigDecimal("18.0000"), report.total(
                HistoricalDocumentAmountCode.CANONICAL_SALES_TOTAL));
        assertEquals(new BigDecimal("20.0000"), report.total(
                HistoricalDocumentAmountCode.CANONICAL_PURCHASE_TOTAL));

        assertFalse(serialized.contains("private-source-name"));
        assertFalse(serialized.contains("CUSTOMER-PRIVATE"));
        assertFalse(serialized.contains("SUPPLIER-PRIVATE"));
        assertFalse(serialized.contains("PRIVATE-SNAPSHOT"));
    }

    @Test
    void classifiesMoneyBoundariesWhilePreservingFourDecimalSourceAmounts() {
        assertEquals(
                Set.of(HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_SUBCENT_DIFFERENCE),
                HistoricalDocumentDryRunAnalyzer.linkedTotalDifferenceFindings(
                        new BigDecimal("10.0049"), new BigDecimal("10.0000")));
        assertEquals(
                Set.of(HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_CENT_MISMATCH),
                HistoricalDocumentDryRunAnalyzer.linkedTotalDifferenceFindings(
                        new BigDecimal("10.0050"), new BigDecimal("10.0000")));
        assertEquals(
                Set.of(
                        HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_CENT_MISMATCH,
                        HistoricalDocumentFindingCode.LINKED_DOCUMENT_TOTAL_MATERIAL_MISMATCH),
                HistoricalDocumentDryRunAnalyzer.linkedTotalDifferenceFindings(
                        new BigDecimal("10.0100"), new BigDecimal("10.0000")));
    }

    private static Map<String, List<Map<String, String>>> sourceRows() {
        Map<String, String> ticket1 = HistoricalDocumentTestFixtures.ticket(
                "T-1", "2026-08-01", "CUSTOMER-PRIVATE-1", "10.0000", "999.0000", "1",
                "Factura", "I-1");
        Map<String, String> ticket2 = HistoricalDocumentTestFixtures.ticket(
                "T-2", "2026-08-02", "CUSTOMER-PRIVATE-2", "5.0000", "0.0000", "1",
                "Extra", "E-1");
        Map<String, String> ticket3 = HistoricalDocumentTestFixtures.ticket(
                "T-3", "", "0", "0.0000", "123.0000", "0", "", "0");
        return Map.ofEntries(
                Map.entry("ticket", List.of(ticket1, ticket2, ticket3)),
                Map.entry("ticketarticulo", List.of(
                        HistoricalDocumentTestFixtures.line(
                                "T-1", "P-1", "PRIVATE-SNAPSHOT-1", "1.0000", "10.0000"),
                        HistoricalDocumentTestFixtures.line(
                                "T-2", "P-2", "PRIVATE-SNAPSHOT-2", "1.0000", "5.0000"),
                        HistoricalDocumentTestFixtures.line(
                                "T-MISSING", "P-3", "PRIVATE-SNAPSHOT-3", "1.0000", "1.0000"))),
                Map.entry("ticketcobro", List.of(
                        HistoricalDocumentTestFixtures.payment("T-1", "2026-08-01", "10.0000"),
                        HistoricalDocumentTestFixtures.payment("T-2", "2026-08-02", "5.0000"),
                        HistoricalDocumentTestFixtures.payment(
                                "T-MISSING", "2026-08-02", "0.0000"))),
                Map.entry("factura", List.of(HistoricalDocumentTestFixtures.document(
                        "I-1", "2026-08-01", "CUSTOMER-PRIVATE-1", "10.0000", "1"))),
                Map.entry("facturaarticulo", List.of(HistoricalDocumentTestFixtures.line(
                        "I-1", "P-1", "PRIVATE-SNAPSHOT-4", "1.0000", "10.0000"))),
                Map.entry("facturaivatotal", List.of(
                        HistoricalDocumentTestFixtures.invoiceTaxTotal(
                                "I-1", "2026-08-01", "10.0000"))),
                Map.entry("albaran", List.of(HistoricalDocumentTestFixtures.document(
                        "A-1", "2026-08-04", "CUSTOMER-PRIVATE-4", "2.0000", "1"))),
                Map.entry("albaranarticulo", List.of(HistoricalDocumentTestFixtures.line(
                        "A-1", "P-4", "PRIVATE-SNAPSHOT-5", "1.0000", "2.0000"))),
                Map.entry("extra", List.of(HistoricalDocumentTestFixtures.document(
                        "E-1", "2026-08-03", "CUSTOMER-PRIVATE-3", "6.0000", "1"))),
                Map.entry("extraarticulo", List.of(HistoricalDocumentTestFixtures.line(
                        "E-1", "P-2", "PRIVATE-SNAPSHOT-6", "1.0000", "6.0000"))),
                Map.entry("albaranproveedor", List.of(HistoricalDocumentTestFixtures.document(
                        "AP-1", "2026-08-05", "SUPPLIER-PRIVATE", "20.0000", "1"))),
                Map.entry("albaranproveedorarticulo", List.of(
                        HistoricalDocumentTestFixtures.line(
                                "AP-1", "P-5", "PRIVATE-SNAPSHOT-7", "2.0000", "10.0000"))),
                Map.entry("ticketcolgando", List.of(HistoricalDocumentTestFixtures.technicalRow())),
                Map.entry("ticketcolgandoarticulo", List.of(
                        HistoricalDocumentTestFixtures.technicalRow())),
                Map.entry("stockentrada", List.of(HistoricalDocumentTestFixtures.technicalRow())),
                Map.entry("stockentradaarticulo", List.of(
                        HistoricalDocumentTestFixtures.technicalRow())),
                Map.entry("stockajuste", List.of(HistoricalDocumentTestFixtures.technicalRow())),
                Map.entry("stockajustearticulo", List.of(
                        HistoricalDocumentTestFixtures.technicalRow())),
                Map.entry("stocksalida", List.of(HistoricalDocumentTestFixtures.technicalRow())),
                Map.entry("stocksalidaarticulo", List.of(
                        HistoricalDocumentTestFixtures.technicalRow())));
    }
}
