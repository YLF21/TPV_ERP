package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class OpeningDebtRepositoryTest {
    @Test void partyFilterIsBoundBeforePaginationForBothDebtTypes() {
        for (boolean supplier : new boolean[] {false, true}) {
            JdbcTemplate jdbc = mock(JdbcTemplate.class);
            UUID store = UUID.randomUUID(), company = UUID.randomUUID(), party = UUID.randomUUID();
            new OpeningDebtRepository(jdbc).list(store, company, supplier, party, 30, 10);
            var query = mockingDetails(jdbc).getInvocations().iterator().next();
            String sql = query.getArgument(0);
            assertThat(sql).contains("d.tienda_id=? and t.empresa_id=? and d.tipo=?")
                    .contains("and (cast(? as uuid) is null or " + (supplier ? "d.proveedor_id" : "d.cliente_id")
                            + " = ?) order by d.fecha,d.id limit ? offset ?");
            assertThat(query.getArguments()).containsSubsequence(store, company,
                    supplier ? "APERTURA_DEUDA_PROVEEDOR" : "APERTURA_DEUDA_CLIENTE", party, party, 10, 30);
        }
    }
    @Test void customerCashIsAnInflow() {
        for (boolean supplier : new boolean[] {false}) {
            JdbcTemplate jdbc = mock(JdbcTemplate.class);
            new OpeningDebtRepository(jdbc).insertPayment(debt(supplier), UUID.randomUUID(), request(), UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Instant.now());
            var movement = mockingDetails(jdbc).getInvocations().stream()
                    .filter(i -> i.getArgument(0).toString().contains("insert into movimiento_caja")).findFirst().orElseThrow();
            assertThat(List.of(movement.getArguments())).contains(supplier ? "RETIRADA" : "COBRO_EFECTIVO");
            var update = mockingDetails(jdbc).getInvocations().stream()
                    .filter(i -> i.getArgument(0).toString().startsWith("update documento")).findFirst().orElseThrow();
            assertThat(List.of(update.getArguments())).contains("PARCIAL");
        }
    }
    @Test void supplierCashCannotBypassTheCashWithdrawalService() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        assertThatThrownBy(() -> new OpeningDebtRepository(jdbc).insertPayment(debt(true), UUID.randomUUID(),
                request(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(jdbc);
    }
    @Test void transferHasNoCashAndFinalPaymentClosesBalance() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var request = new OpeningDebtService.PaymentRequest(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("20"), "REF", LocalDate.now());
        new OpeningDebtRepository(jdbc).insertPayment(debt(true), request.methodId(), request, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), null, Instant.now());
        assertThat(mockingDetails(jdbc).getInvocations()).noneMatch(i -> i.getArgument(0).toString().contains("movimiento_caja"));
        var update = mockingDetails(jdbc).getInvocations().stream()
                .filter(i -> i.getArgument(0).toString().startsWith("update documento")).findFirst().orElseThrow();
        assertThat(List.of(update.getArguments())).contains("PAGADO");
        assertThat(mockingDetails(jdbc).getInvocations()).noneMatch(i -> {
            String sql = i.getArgument(0).toString();
            return sql.contains("movimiento_saldo") || sql.contains("verifactu") || sql.contains("movimiento_stock");
        });
    }
    private static OpeningDebtRepository.Debt debt(boolean supplier) {
        return new OpeningDebtRepository.Debt(UUID.randomUUID(), UUID.randomUUID(), "Test party", "10", supplier, LocalDate.now(),
                "PENDIENTE", new BigDecimal("20"), BigDecimal.ZERO, new BigDecimal("20"), 0);
    }
    private static OpeningDebtService.PaymentRequest request() {
        return new OpeningDebtService.PaymentRequest(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("10"), null, null);
    }
}
