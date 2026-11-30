package com.tpverp.tools.migration;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class HistoricalDocumentTestFixtures {

    private HistoricalDocumentTestFixtures() {
    }

    static Map<String, String> ticket(
            String id,
            String date,
            String customerId,
            String total,
            String declaredPaymentTotal,
            String declaredLines,
            String destinationType,
            String destinationId) {
        var values = header(
                id, date, customerId, total, declaredLines, destinationType, destinationId);
        values.put("CobroTotal", declaredPaymentTotal);
        return values;
    }

    static Map<String, String> document(
            String id,
            String date,
            String thirdPartyId,
            String total,
            String declaredLines) {
        return header(id, date, thirdPartyId, total, declaredLines, "", "0");
    }

    static Map<String, String> line(
            String documentId, String productId, String name, String quantity, String price) {
        return values(
                "DocumentoNo", documentId,
                "ArticuloID", productId,
                "CodigoBarra", "",
                "NombreES", name,
                "Cantidad", quantity,
                "Precio", price,
                "Descuento", "0.00",
                "IVA", "0.00",
                "REQ", "0.00",
                "PrecioCoste", "1.0000",
                "OrdenNo", "0");
    }

    static Map<String, String> payment(String documentId, String date, String amount) {
        return values(
                "DocumentoNo", documentId,
                "Fecha", date,
                "Importe", amount,
                "FormaDePago", "Efectivo",
                "Bloqueado", "0");
    }

    static Map<String, String> invoiceTaxTotal(String documentId, String date, String subtotal) {
        return values(
                "DocumentoNo", documentId,
                "Fecha", date,
                "IVA", "0.00",
                "REQ", "0.00",
                "BaseImponible", subtotal,
                "ImporteIVA", "0.0000",
                "ImporteREQ", "0.0000",
                "SubTotal", subtotal);
    }

    static Map<String, String> technicalRow() {
        return values("TechnicalID", "1");
    }

    static LegacyBackupRow row(String table, Map<String, String> values) {
        return MasterDataTestFixtures.row(table, values);
    }

    static void createArchive(Path target, Map<String, List<Map<String, String>>> rowsByTable)
            throws IOException {
        MasterDataTestFixtures.createArchive(target, rowsByTable);
    }

    private static LinkedHashMap<String, String> header(
            String id,
            String date,
            String thirdPartyId,
            String total,
            String declaredLines,
            String destinationType,
            String destinationId) {
        return values(
                "DocumentoNo", id,
                "Fecha", date,
                "EmpresaID", thirdPartyId,
                "Total", total,
                "LineaTotal", declaredLines,
                "DocumentoOrigenTipo", "",
                "DocumentoOrigenNo", "0",
                "DocumentoDestinoTipo", destinationType,
                "DocumentoDestinoNo", destinationId,
                "Anulado", "0");
    }

    private static LinkedHashMap<String, String> values(String... pairs) {
        var result = new LinkedHashMap<String, String>();
        for (int index = 0; index < pairs.length; index += 2) {
            result.put(pairs[index], pairs[index + 1]);
        }
        return result;
    }
}
