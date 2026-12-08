package com.tpverp.backend.document;

import com.tpverp.backend.party.Customer;
import com.tpverp.backend.party.CustomerDocumentIdentity;
import com.tpverp.backend.party.CustomerRepository;
import com.tpverp.backend.party.DocumentType;
import java.util.UUID;

/** Fiscal identification is required when a party becomes the recipient or supplier of an invoice. */
public final class InvoicePartyTaxId {
    private InvoicePartyTaxId() {}

    public static void require(DocumentType type, String number) {
        if (type == null || number == null || number.isBlank()
                || type == DocumentType.PASAPORTE || type == DocumentType.OTRO) {
            throw InvoicePartyTaxIdException.required();
        }
        try {
            CustomerDocumentIdentity.validate(type, number);
        } catch (IllegalArgumentException ex) {
            throw InvoicePartyTaxIdException.invalid();
        }
    }

    static void requireCustomer(Customer customer) {
        require(customer.getDocumentType(), customer.getDocumentNumber());
        if (!customer.hasCompleteFiscalData()) {
            throw new IllegalStateException("El cliente no tiene datos fiscales completos");
        }
    }

    static void requireCustomer(CustomerRepository customers, UUID companyId, UUID id) {
        requireCustomer(requireActiveCustomer(customers, companyId, id));
    }

    static Customer requireActiveCustomer(CustomerRepository customers, UUID companyId, UUID id) {
        if (id == null) {
            throw new IllegalStateException("La factura de venta necesita cliente");
        }
        var customer = customers.findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> new IllegalStateException("Cliente de factura no encontrado"));
        if (!customer.isActive()) {
            throw new IllegalStateException("message.document.customer_inactivo");
        }
        return customer;
    }
}
