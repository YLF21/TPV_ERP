package com.tpverp.tools.migration;

final class LegacyHistoricalRowMappers {

    private LegacyHistoricalRowMappers() {
    }

    static LegacyTicket ticket(LegacyBackupRow row) {
        DocumentValues document = document(row, "ticket");
        var values = LegacyHistoricalValueReader.forTable(row, "ticket");
        return new LegacyTicket(
                document.id(), document.date(), document.thirdPartyId(), document.total(),
                values.decimal("CobroTotal"), document.declaredLineCount(),
                document.originType(), document.originId(), document.destinationType(),
                document.destinationId(), document.cancelled());
    }

    static LegacyTicketLine ticketLine(LegacyBackupRow row) {
        LineValues line = line(row, "ticketarticulo");
        return new LegacyTicketLine(
                line.documentId(), line.productId(), line.barcode(), line.name(),
                line.quantity(), line.unitPrice(), line.discountPercent(), line.vatPercent(),
                line.surchargePercent(), line.costPrice(), line.position());
    }

    static LegacyTicketPayment ticketPayment(LegacyBackupRow row) {
        var values = LegacyHistoricalValueReader.forTable(row, "ticketcobro");
        return new LegacyTicketPayment(
                values.requiredId("DocumentoNo"),
                values.optionalDate("Fecha"),
                values.decimal("Importe"),
                values.optionalText("FormaDePago"),
                values.bool("Bloqueado"));
    }

    static LegacySalesInvoice salesInvoice(LegacyBackupRow row) {
        DocumentValues document = document(row, "factura");
        return new LegacySalesInvoice(
                document.id(), document.date(), document.thirdPartyId(), document.total(),
                document.declaredLineCount(), document.originType(), document.originId(),
                document.destinationType(), document.destinationId(), document.cancelled());
    }

    static LegacySalesInvoiceLine salesInvoiceLine(LegacyBackupRow row) {
        LineValues line = line(row, "facturaarticulo");
        return new LegacySalesInvoiceLine(
                line.documentId(), line.productId(), line.barcode(), line.name(),
                line.quantity(), line.unitPrice(), line.discountPercent(), line.vatPercent(),
                line.surchargePercent(), line.costPrice(), line.position());
    }

    static LegacySalesInvoiceTaxTotal salesInvoiceTaxTotal(LegacyBackupRow row) {
        var values = LegacyHistoricalValueReader.forTable(row, "facturaivatotal");
        return new LegacySalesInvoiceTaxTotal(
                values.requiredId("DocumentoNo"),
                values.optionalDate("Fecha"),
                values.decimal("IVA"),
                values.decimal("REQ"),
                values.decimal("BaseImponible"),
                values.decimal("ImporteIVA"),
                values.decimal("ImporteREQ"),
                values.decimal("SubTotal"));
    }

    static LegacySalesDeliveryNote salesDeliveryNote(LegacyBackupRow row) {
        DocumentValues document = document(row, "albaran");
        return new LegacySalesDeliveryNote(
                document.id(), document.date(), document.thirdPartyId(), document.total(),
                document.declaredLineCount(), document.originType(), document.originId(),
                document.destinationType(), document.destinationId(), document.cancelled());
    }

    static LegacySalesDeliveryNoteLine salesDeliveryNoteLine(LegacyBackupRow row) {
        LineValues line = line(row, "albaranarticulo");
        return new LegacySalesDeliveryNoteLine(
                line.documentId(), line.productId(), line.barcode(), line.name(),
                line.quantity(), line.unitPrice(), line.discountPercent(), line.vatPercent(),
                line.surchargePercent(), line.costPrice(), line.position());
    }

    static LegacyExtraDocument extraDocument(LegacyBackupRow row) {
        DocumentValues document = document(row, "extra");
        return new LegacyExtraDocument(
                document.id(), document.date(), document.thirdPartyId(), document.total(),
                document.declaredLineCount(), document.originType(), document.originId(),
                document.destinationType(), document.destinationId(), document.cancelled());
    }

    static LegacyExtraDocumentLine extraDocumentLine(LegacyBackupRow row) {
        LineValues line = line(row, "extraarticulo");
        return new LegacyExtraDocumentLine(
                line.documentId(), line.productId(), line.barcode(), line.name(),
                line.quantity(), line.unitPrice(), line.discountPercent(), line.vatPercent(),
                line.surchargePercent(), line.costPrice(), line.position());
    }

    static LegacySupplierDeliveryNote supplierDeliveryNote(LegacyBackupRow row) {
        DocumentValues document = document(row, "albaranproveedor");
        return new LegacySupplierDeliveryNote(
                document.id(), document.date(), document.thirdPartyId(), document.total(),
                document.declaredLineCount(), document.originType(), document.originId(),
                document.destinationType(), document.destinationId(), document.cancelled());
    }

    static LegacySupplierDeliveryNoteLine supplierDeliveryNoteLine(LegacyBackupRow row) {
        LineValues line = line(row, "albaranproveedorarticulo");
        return new LegacySupplierDeliveryNoteLine(
                line.documentId(), line.productId(), line.barcode(), line.name(),
                line.quantity(), line.unitPrice(), line.discountPercent(), line.vatPercent(),
                line.surchargePercent(), line.costPrice(), line.position());
    }

    private static DocumentValues document(LegacyBackupRow row, String table) {
        var values = LegacyHistoricalValueReader.forTable(row, table);
        return new DocumentValues(
                values.requiredId("DocumentoNo"),
                values.optionalDate("Fecha"),
                values.optionalNonZeroId("EmpresaID"),
                values.decimal("Total"),
                values.nonNegativeLong("LineaTotal"),
                values.optionalText("DocumentoOrigenTipo"),
                values.optionalNonZeroId("DocumentoOrigenNo"),
                values.optionalText("DocumentoDestinoTipo"),
                values.optionalNonZeroId("DocumentoDestinoNo"),
                values.bool("Anulado"));
    }

    private static LineValues line(LegacyBackupRow row, String table) {
        var values = LegacyHistoricalValueReader.forTable(row, table);
        return new LineValues(
                values.requiredId("DocumentoNo"),
                values.optionalId("ArticuloID"),
                values.optionalText("CodigoBarra"),
                values.optionalText("NombreES"),
                values.decimal("Cantidad"),
                values.decimal("Precio"),
                values.decimal("Descuento"),
                values.decimal("IVA"),
                values.decimal("REQ"),
                values.decimal("PrecioCoste"),
                values.nonNegativeLong("OrdenNo"));
    }

    private record DocumentValues(
            String id,
            java.util.Optional<java.time.LocalDate> date,
            java.util.Optional<String> thirdPartyId,
            java.math.BigDecimal total,
            long declaredLineCount,
            java.util.Optional<String> originType,
            java.util.Optional<String> originId,
            java.util.Optional<String> destinationType,
            java.util.Optional<String> destinationId,
            boolean cancelled) {
    }

    private record LineValues(
            String documentId,
            java.util.Optional<String> productId,
            java.util.Optional<String> barcode,
            java.util.Optional<String> name,
            java.math.BigDecimal quantity,
            java.math.BigDecimal unitPrice,
            java.math.BigDecimal discountPercent,
            java.math.BigDecimal vatPercent,
            java.math.BigDecimal surchargePercent,
            java.math.BigDecimal costPrice,
            long position) {
    }
}
