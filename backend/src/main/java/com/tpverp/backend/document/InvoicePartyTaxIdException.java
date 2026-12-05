package com.tpverp.backend.document;

public final class InvoicePartyTaxIdException extends IllegalArgumentException {
    private final String code;

    private InvoicePartyTaxIdException(String code, String messageKey) {
        super(messageKey);
        this.code = code;
    }

    static InvoicePartyTaxIdException required() {
        return new InvoicePartyTaxIdException("INVOICE_PARTY_TAX_ID_REQUIRED", "message.invoice.party_tax_id_required");
    }

    static InvoicePartyTaxIdException invalid() {
        return new InvoicePartyTaxIdException("INVOICE_PARTY_TAX_ID_INVALID", "message.invoice.party_tax_id_invalid");
    }

    public String code() {
        return code;
    }
}
