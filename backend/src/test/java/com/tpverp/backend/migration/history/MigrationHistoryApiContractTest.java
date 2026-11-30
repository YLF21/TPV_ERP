package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MigrationHistoryApiContractTest {

    @Test void totalsSerializeAsDecimalTextWithoutBrowserFloatingPointLoss() {
        var json = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(
                new MigrationHistoryTotals(3,1,new java.math.BigDecimal("1234567890123456789.123456")));
        assertThat(json).contains("\"total\":\"1234567890123456789.123456\"", "\"documents\":3", "\"countedDocuments\":1");
    }

    @Test
    void publicDocumentViewContainsOnlyBusinessConsultationFields() {
        assertThat(componentNames(MigrationHistoryDocumentSummary.class))
                .containsExactly(
                        "id",
                        "category",
                        "number",
                        "date",
                        "partyName",
                        "total",
                        "cancelled");
    }

    @Test
    void publicLineViewDoesNotExposeSourceIdentifiers() {
        assertThat(componentNames(MigrationHistoryLine.class))
                .containsExactly(
                        "position",
                        "code",
                        "name",
                        "quantity",
                        "total","unitPrice","discountPercent","taxPercent","surchargePercent",
                        "base","tax","surcharge","barcode");
    }

    private static String[] componentNames(Class<?> recordType) {
        return Arrays.stream(recordType.getRecordComponents())
                .map(RecordComponent::getName)
                .toArray(String[]::new);
    }
}
