package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MigrationReceiptSerializationTest {
    @Test void keepsExactDecimalTextAcrossJsonWithoutMutatingTheVerifiedTotals() {
        var source = new LinkedHashMap<String,Object>();
        source.put("ambito", "HISTORICO_VENTAS");
        source.put("registrosOrigen", 2L);
        source.put("totalOrigen", new BigDecimal("9007199254740993.123456789"));
        source.put("totalImportado", new BigDecimal("9007199254740993.123456789"));
        source.put("resultadoCodigo", null);
        var rows = MigrationRunLedger.receiptRows(Map.of("HISTORICO_VENTAS", source));
        var json = JsonMapper.builder().build();
        var encoded = json.readTree(json.writeValueAsString(rows));
        assertThat(encoded.get(0).path("totalOrigen").isTextual()).isTrue();
        assertThat(encoded.get(0).path("totalImportado").asText()).isEqualTo("9007199254740993.123456789");
        assertThat(encoded.get(0).path("resultadoCodigo").isNull()).isTrue();
        assertThat(source.get("totalOrigen")).isInstanceOf(BigDecimal.class);
    }

    @Test void preservesNullTotalsAndNegativeStockQuantities() {
        var source = new LinkedHashMap<String,Object>();
        source.put("totalOrigen", null);
        source.put("totalImportado", new BigDecimal("-0.123456789"));
        var row = MigrationRunLedger.receiptRows(Map.of("ESTADO_EXISTENCIAS", source)).getFirst();
        assertThat(row).containsEntry("totalOrigen", null).containsEntry("totalImportado", "-0.123456789");
    }
}
