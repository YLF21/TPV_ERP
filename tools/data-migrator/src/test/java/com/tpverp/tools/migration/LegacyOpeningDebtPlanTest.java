package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LegacyOpeningDebtPlanTest {
    @Test void opensOnlyTheRemainingDocumentAmountForCustomersAndSuppliers() {
        var result = LegacyOpeningDebtPlan.validate(List.of(source("ticketsincobrado", "10", "100.00", "30.00"),
                source("otrosinpagado", "20", "70.00", "20.00")), Set.of("1"), Set.of("1"));
        assertThat(result).hasSize(2);
        assertThat(result.getFirst().outstanding()).isEqualByComparingTo("70.00");
        assertThat(result.get(1).outstanding()).isEqualByComparingTo("50.00");
        assertThat(result.get(1).supplier()).isTrue();
    }
    @Test void emptySourcesAreValid() {
        assertThat(LegacyOpeningDebtPlan.validate(List.of(), Set.of(), Set.of())).isEmpty();
    }
    @Test void neverAddsDailyTotalsToDocumentDebt() {
        assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(List.of(
                source("ticketsincobrado", "10", "100", "30"),
                new LegacyOpeningDebtPlan.Source("clientediariototal", Map.of("Total", "70"))), Set.of("1"), Set.of()))
                .hasMessage("DEBT_DAILY_BALANCE_REQUIRES_RECONCILIATION");
    }
    @Test void equalDailyAmountAndDateDoNotProveTheSameCutoffOrPaymentState() {
        var debt = source("ticketsincobrado", "10", "100", "30");
        for (String dailyTotal : List.of("70", "69", "100")) {
            var daily = new LegacyOpeningDebtPlan.Source("clientediariototal",
                    Map.of("Total", dailyTotal, "EmpresaID", "1", "Fecha", "2026-08-11"), "clientediariototal:7");
            assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(List.of(debt, daily), Set.of("1"), Set.of()))
                    .isInstanceOf(LegacyOpeningDebtPlan.DailyBalanceNotComparable.class)
                    .hasMessage("DEBT_DAILY_BALANCE_REQUIRES_RECONCILIATION")
                    .satisfies(error -> assertThat(((LegacyOpeningDebtPlan.DailyBalanceNotComparable) error).sourceRowId()).isEqualTo("clientediariototal:7"));
        }
    }
    @Test void zeroDailySummariesAreNeverImportedAndDoNotSuppressExplicitDebts() {
        var result = LegacyOpeningDebtPlan.validate(List.of(source("ticketsincobrado", "10", "100", "30"),
                new LegacyOpeningDebtPlan.Source("clientediariototal", Map.of("Total", "0.0000"))), Set.of("1"), Set.of());
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().outstanding()).isEqualByComparingTo("70.00");
    }
    @Test void blocksOverlappingDocumentReferencesAcrossSources() {
        assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(List.of(
                source("ticketsincobrado", "10", "100", "30"),
                source("otrosincobrado", "10", "100", "30")), Set.of("1"), Set.of()))
                .hasMessage("DEBT_DUPLICATE_REFERENCE");
    }
    @Test void blocksOriginalDocumentOverlapWithoutGuessingWhichRowWins() {
        var second = source("otrosincobrado", "20", "100", "30");
        second.values().put("DocumentoNoOriginal", "10");
        assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(List.of(
                source("ticketsincobrado", "10", "100", "30"), second), Set.of("1"), Set.of()))
                .hasMessage("DEBT_DUPLICATE_REFERENCE");
    }
    @Test void requiresPartyAndExactMoneyAndDoesNotConvertIntoLoyalty() {
        assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(List.of(source("otrosincobrado", "10", "10", "0")),
                Set.of(), Set.of())).hasMessage("DEBT_PARTY_UNRESOLVED");
        assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(List.of(source("otrosincobrado", "10", "10.0001", "0")),
                Set.of("1"), Set.of())).hasMessage("DEBT_PRECISION_REQUIRES_DECISION");
        assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(List.of(source("otrosincobrado", "10", "10", "11")),
                Set.of("1"), Set.of())).hasMessage("DEBT_AMOUNT_REQUIRES_DECISION");
        assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(List.of(source("otrosincobrado", "10", "10.001", "0.001")),
                Set.of("1"), Set.of())).hasMessage("DEBT_PRECISION_REQUIRES_DECISION");
    }
    @Test void doesNotGuessNonzeroDiscountOrShippingSemantics() {
        var row = source("otrosinpagado", "10", "10", "0");
        row.values().put("DescuentoExtra", "5");
        assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(List.of(row), Set.of(), Set.of("1")))
                .hasMessage("DEBT_ADJUSTMENT_REQUIRES_DECISION");
    }
    static LegacyOpeningDebtPlan.Source source(String table, String id, String total, String paid) {
        var row = new LinkedHashMap<String, String>();
        row.put("DocumentoNo", id); row.put("DocumentoNoOriginal", "0"); row.put("EmpresaID", "1");
        row.put("Fecha", "2026-08-11"); row.put("Total", total);
        row.put(table.equals("otrosinpagado") ? "PagoTotal" : "CobroTotal", paid);
        row.put("DescuentoExtra", "0"); row.put("EnvioGasto", "0");
        return new LegacyOpeningDebtPlan.Source(table, row);
    }
}
