package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import org.junit.jupiter.api.Test;

class LegacyHistoricalRowMappersTest {

    @Test
    void mapsIdentifiersAsTextAndUsesTypedEconomicAndDateValues() {
        String identifier = "999999999999999999999999";
        LegacyTicket ticket = LegacyHistoricalRowMappers.ticket(HistoricalDocumentTestFixtures.row(
                "ticket",
                HistoricalDocumentTestFixtures.ticket(
                        identifier, "2026-08-20", "0", "12.3400", "999.0000", "1",
                        "Factura", "888888888888888888888888")));
        LegacyTicketLine line = LegacyHistoricalRowMappers.ticketLine(
                HistoricalDocumentTestFixtures.row(
                        "ticketarticulo",
                        HistoricalDocumentTestFixtures.line(
                                identifier, "", "Snapshot", "2.5000", "4.2500")));

        assertEquals(identifier, ticket.id());
        assertEquals(LocalDate.of(2026, 8, 20), ticket.date().orElseThrow());
        assertTrue(ticket.thirdPartyId().isEmpty());
        assertEquals(new BigDecimal("12.3400"), ticket.total());
        assertEquals(new BigDecimal("999.0000"), ticket.declaredPaymentTotal());
        assertEquals("888888888888888888888888", ticket.destinationId().orElseThrow());
        assertEquals(new BigDecimal("2.5000"), line.quantity());
        assertEquals(new BigDecimal("4.2500"), line.unitPrice());
        assertTrue(line.productId().isEmpty());
        assertFalse(ticket.cancelled());
    }

    @Test
    void treatsBlankAndZeroSentinelsAsAbsentAndRejectsInvalidDatesSafely() {
        var blankDate = HistoricalDocumentTestFixtures.document(
                "1", "0000-00-00", "0", "0.0000", "0");
        LegacySalesInvoice invoice = LegacyHistoricalRowMappers.salesInvoice(
                HistoricalDocumentTestFixtures.row("factura", blankDate));

        assertTrue(invoice.date().isEmpty());
        assertTrue(invoice.thirdPartyId().isEmpty());
        assertTrue(invoice.originId().isEmpty());
        assertTrue(invoice.destinationId().isEmpty());

        var invalidDate = new LinkedHashMap<>(blankDate);
        invalidDate.put("Fecha", "20/08/2026");
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> LegacyHistoricalRowMappers.salesInvoice(
                        HistoricalDocumentTestFixtures.row("factura", invalidDate)));
        assertEquals("HISTORICAL_DATE_INVALID", exception.getMessage());
    }
}
