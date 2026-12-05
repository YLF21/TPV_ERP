package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tpverp.backend.party.DocumentType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class InvoicePartyTaxIdTest {
    @ParameterizedTest
    @CsvSource({"DNI,12345678Z,12345678A", "NIE,X0000000T,X0000000A", "CIF,B12345674,B12345678"})
    void checksTheControlCharacterForEachTaxId(DocumentType type, String valid, String invalid) {
        InvoicePartyTaxId.require(type, valid);
        assertThatThrownBy(() -> InvoicePartyTaxId.require(type, invalid))
                .isInstanceOfSatisfying(InvoicePartyTaxIdException.class,
                        error -> assertThat(error.code()).isEqualTo("INVOICE_PARTY_TAX_ID_INVALID"));
    }

    @ParameterizedTest
    @EnumSource(value = DocumentType.class, names = {"PASAPORTE", "OTRO"})
    void aNonFiscalDocumentCannotBeSubmittedAsTheRecipientsNif(DocumentType type) {
        assertThatThrownBy(() -> InvoicePartyTaxId.require(type, "P12345"))
                .isInstanceOfSatisfying(InvoicePartyTaxIdException.class,
                        error -> assertThat(error.code()).isEqualTo("INVOICE_PARTY_TAX_ID_REQUIRED"));
    }
}
