package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OperationalStateDryRunAnalyzerTest {

    @Test
    void classifiesAggregateStateWithoutReturningRowValues() {
        OperationalStateDryRunReport report = new OperationalStateDryRunAnalyzer().analyzeRows(List.of(
                row("clientediariototal", "Total", "-2.0000"),
                row("proveedordiariototal", "Total", "4.0000"),
                row("cobro", "Importe", "10.0000"),
                row("pago", "Importe", "3.0000"),
                row("ticketsincobrado", "Total", "12.0000", "CobroTotal", "5.0000"),
                row("otrosincobrado", "Total", "10.0000", "CobroTotal", "4.0000"),
                row("otrosinpagado", "Total", "9.0000", "PagoTotal", "2.0000"),
                row("vale", "Importe", "5.0000", "Usado", "0", "Caducado", "0",
                        "Localizador", "CODE-A", "Fecha", "", "DocumentoOrigenTipo", "",
                        "DocumentoOrigenNo", "0", "FechaCaducada", ""),
                row("vale", "Importe", "4.0000", "Usado", "0", "Caducado", "0",
                        "Localizador", "code-a", "Fecha", "", "DocumentoOrigenTipo", "",
                        "DocumentoOrigenNo", "0", "FechaCaducada", ""),
                row("vale", "Importe", "7.0000", "Usado", "0", "Caducado", "0",
                        "Localizador", "CODE-C", "Fecha", "2026-02-01",
                        "DocumentoOrigenTipo", "Ticket", "DocumentoOrigenNo", "8",
                        "FechaCaducada", ""),
                row("vale", "Importe", "7.0000", "Usado", "0", "Caducado", "0",
                        "Localizador", "code-c", "Fecha", "2026-02-01",
                        "DocumentoOrigenTipo", "Ticket", "DocumentoOrigenNo", "8",
                        "FechaCaducada", ""),
                row("vale", "Importe", "6.0000", "Usado", "0", "Caducado", "-1",
                        "Localizador", "CODE-B", "FechaCaducada", "2026-01-01"),
                row("vale", "Importe", "-1.0000", "Usado", "1", "Caducado", "0",
                        "Localizador", "code-a", "FechaCaducada", ""),
                row("punto", "Saldo", "7.0000"),
                row("puntoentrada", "Total", "8.0000"),
                row("puntosalida", "Total", "1.0000"),
                row("ticketdiariototal", "Total", "1.0000"),
                row("stockentrada", "DocumentoNo", "1"),
                row("stockentradaarticulo", "DocumentoNo", "1"),
                row("stockajuste", "DocumentoNo", "2"),
                row("stockajustearticulo", "DocumentoNo", "2")));

        assertEquals(6, report.rowCount(OperationalStateEntityCode.VOUCHER));
        assertEquals(4, report.findingCount(
                OperationalStateFindingCode.VOUCHER_UNUSED_ACTIVE));
        assertEquals(1, report.findingCount(
                OperationalStateFindingCode.VOUCHER_UNUSED_EXPIRED));
        assertEquals(1, report.findingCount(OperationalStateFindingCode.VOUCHER_USED));
        assertEquals(2, report.findingCount(
                OperationalStateFindingCode.VOUCHER_DUPLICATE_LOCALIZER));
        assertEquals(2, report.findingCount(
                OperationalStateFindingCode.VOUCHER_UNUSED_ACTIVE_DUPLICATE_LOCALIZER_GROUP));
        assertEquals(4, report.findingCount(
                OperationalStateFindingCode.VOUCHER_UNUSED_ACTIVE_DUPLICATE_LOCALIZER));
        assertEquals(1, report.findingCount(
                OperationalStateFindingCode
                        .VOUCHER_UNUSED_ACTIVE_DUPLICATE_IDENTICAL_PAYLOAD_GROUP));
        assertEquals(1, report.findingCount(
                OperationalStateFindingCode
                        .VOUCHER_UNUSED_ACTIVE_DUPLICATE_CONFLICTING_PAYLOAD_GROUP));
        assertEquals(4, report.findingCount(
                OperationalStateFindingCode.VOUCHER_UNUSED_EXPIRY_DATE_MISSING));
        assertEquals(1, report.findingCount(
                OperationalStateFindingCode.CUSTOMER_BALANCE_NEGATIVE));
        assertEquals(1, report.findingCount(
                OperationalStateFindingCode.SUPPLIER_BALANCE_POSITIVE));
        assertDecimal("13.0000", report.amountTotal(
                OperationalStateAmountCode.OPEN_RECEIVABLE_OUTSTANDING_TOTAL));
        assertDecimal("7.0000", report.amountTotal(
                OperationalStateAmountCode.OPEN_PAYABLE_OUTSTANDING_TOTAL));
        assertDecimal("23.0000", report.amountTotal(
                OperationalStateAmountCode.VOUCHER_UNUSED_ACTIVE_TOTAL));
        assertDecimal("7.0000", report.amountTotal(
                OperationalStateAmountCode.LOYALTY_BALANCE_TOTAL));
    }

    @Test
    void fillsMissingAggregateCodesWithZero() {
        OperationalStateDryRunReport report = new OperationalStateDryRunReport(
                Map.of(), Map.of(), Map.of());

        assertEquals(0, report.rowCount(OperationalStateEntityCode.VOUCHER));
        assertEquals(0, report.findingCount(OperationalStateFindingCode.VOUCHER_USED));
        assertEquals(BigDecimal.ZERO,
                report.amountTotal(OperationalStateAmountCode.VOUCHER_USED_TOTAL));
    }

    @Test
    void validatesOnlyPrintedCodesAcrossAllVouchersIndependentlyOfBalanceAndLocator() {
        var report = new OperationalStateDryRunAnalyzer().analyzeRows(List.of(
                sourceVoucher("00001", "", true), sourceVoucher("1", "SAME", true),
                sourceVoucher("000a", "SAME", true), sourceVoucher("000A", "SAME", false),
                sourceVoucher(" 2", "VALID-LOOKING", true), sourceVoucher("", "FALLBACK", false)));
        assertEquals(2, report.findingCount(OperationalStateFindingCode.VOUCHER_DOCUMENT_NUMBER_INVALID));
        assertEquals(2, report.findingCount(OperationalStateFindingCode.VOUCHER_DOCUMENT_NUMBER_DUPLICATE));
    }

    private static LegacyBackupRow sourceVoucher(String document, String locator, boolean active) {
        return row("vale", "DocumentoNo", document, "Localizador", locator, "Importe", "7", "Usado", active ? "0" : "1",
                "Caducado", "0", "Fecha", "", "FechaCaducada", "", "DocumentoOrigenTipo", "", "DocumentoOrigenNo", "");
    }

    private static LegacyBackupRow row(String table, String... pairs) {
        var values = new LinkedHashMap<String, String>();
        for (int index = 0; index < pairs.length; index += 2) {
            values.put(pairs[index], pairs[index + 1]);
        }
        return HistoricalDocumentTestFixtures.row(table, values);
    }

    private static void assertDecimal(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}
