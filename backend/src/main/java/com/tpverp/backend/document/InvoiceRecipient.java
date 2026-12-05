package com.tpverp.backend.document;

import com.tpverp.backend.party.Customer;
import com.tpverp.backend.party.CustomerAddressEntry.Address;
import java.util.Map;

/** The recipient printed on the invoice as it was issued. */
public record InvoiceRecipient(String name, String taxId, Address address) {
    static InvoiceRecipient fromFiscalRecord(Map<String, Object> snapshot) {
        if (!("FACTURA_VENTA".equals(snapshot.get("tipo")) || "RECTIFICATIVA_VENTA".equals(snapshot.get("tipo")))
                || !(snapshot.get("cliente") instanceof Map<?, ?> customer)) {
            return null;
        }
        Address address = null;
        if (customer.get("direccion") instanceof Map<?, ?> data) {
            address = new Address((String) data.get("calle"), (String) data.get("codigoPostal"),
                    (String) data.get("ciudad"), (String) data.get("provincia"), (String) data.get("pais"));
        }
        return new InvoiceRecipient((String) customer.get("nombreFiscal"), (String) customer.get("numeroDocumento"), address);
    }

    public static InvoiceRecipient forPrint(CommercialDocument document, Customer customer, FiscalPrintView fiscal) {
        if (fiscal != null && fiscal.recipient() != null) {
            return fiscal.recipient();
        }
        return new InvoiceRecipient(customer.getFiscalName(), customer.getDocumentNumber(),
                Address.from(DocumentCustomerContact.addressFor(document, customer)));
    }
}
