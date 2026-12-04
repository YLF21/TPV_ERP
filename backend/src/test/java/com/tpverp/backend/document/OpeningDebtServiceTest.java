package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.terminal.CurrentTerminal;
import com.tpverp.backend.cash.CashSessionService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class OpeningDebtServiceTest {
    @Test void partyFilterKeepsStoreCompanyAndPaginationScope() {
        for (boolean supplier : new boolean[] {false, true}) {
            Fixture f = new Fixture(supplier);
            when(f.debts.list(f.store, f.company, supplier, f.debt.partyId(), 25, 10)).thenReturn(List.of(f.debt));
            assertThat(f.service.list(supplier, f.debt.partyId(), 25, 10, f.auth)).containsExactly(f.debt);
            verify(f.debts).list(f.store, f.company, supplier, f.debt.partyId(), 25, 10);
            f.service.list(supplier, 0, 50, f.auth);
            verify(f.debts).list(f.store, f.company, supplier, null, 0, 50);
        }
    }
    @Test void partyContextDoesNotBypassReadOrPaymentPermissions() {
        for (boolean supplier : new boolean[] {false, true}) {
            Fixture f = new Fixture(supplier);
            var auth = new UsernamePasswordAuthenticationToken("user", "token",
                    List.of(new SimpleGrantedAuthority(supplier ? "SUPPLIERS_EDIT" : "CUSTOMERS_EDIT")));
            assertThatThrownBy(() -> f.service.list(supplier, f.debt.partyId(), 0, 50, auth))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> f.service.pay(supplier, f.document, f.debt.partyId(), f.request, auth))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            verifyNoInteractions(f.debts);
        }
    }
    @Test void partyContextIsCheckedBeforeReadingOrReplayingAnyPayment() {
        for (boolean supplier : new boolean[] {false, true}) {
            Fixture f = new Fixture(supplier);
            when(f.debts.payment(f.request.requestId())).thenReturn(Optional.of(new OpeningDebtRepository.Payment(
                    UUID.randomUUID(), f.document, f.request.methodId(), f.request.amount(), null, null)));
            assertThatThrownBy(() -> f.service.pay(supplier, f.document, UUID.randomUUID(), f.request, f.auth))
                    .hasMessage("DEBT_NOT_FOUND");
            verify(f.debts, never()).payment(any());
            verify(f.debts, never()).insertPayment(any(), any(), any(), any(), any(), any(), any(), any());
            verifyNoInteractions(f.methods, f.terminals, f.cash);
        }
    }
    @Test void matchingPartyContextPreservesIdempotencyForBothDebtTypes() {
        for (boolean supplier : new boolean[] {false, true}) {
            Fixture f = new Fixture(supplier);
            UUID paymentId = UUID.randomUUID();
            when(f.debts.payment(f.request.requestId())).thenReturn(Optional.of(new OpeningDebtRepository.Payment(
                    paymentId, f.document, f.request.methodId(), f.request.amount(), null, null)));
            assertThat(f.service.pay(supplier, f.document, f.debt.partyId(), f.request, f.auth).paymentId())
                    .isEqualTo(paymentId);
            verify(f.debts, never()).insertPayment(any(), any(), any(), any(), any(), any(), any(), any());
            verifyNoInteractions(f.terminals, f.cash);
        }
    }
    @Test void supplierPaymentsRequireAdminNotMasterDataOrCustomerPaymentPermission() {
        var auth = new UsernamePasswordAuthenticationToken("user", "token",
                List.of(new SimpleGrantedAuthority("CUSTOMER_RECEIVABLES_PAY"), new SimpleGrantedAuthority("SUPPLIERS_EDIT")));
        assertThatThrownBy(() -> OpeningDebtService.authorize(auth, true, true))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatCode(() -> OpeningDebtService.authorize(auth, false, true)).doesNotThrowAnyException();
    }
    @Test void rejectsAmountsThatWouldRoundOrBecomeNegative() {
        for (String amount : List.of("0", "-1", "0.001", "100000000000000000")) {
            assertThatThrownBy(() -> OpeningDebtService.validated(new OpeningDebtService.PaymentRequest(
                    UUID.randomUUID(), UUID.randomUUID(), new BigDecimal(amount), null, null)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void paymentIsLockedBeforeReadingTheOutstandingBalanceAndCashClose() {
        Fixture f = new Fixture(false);
        UUID session = UUID.randomUUID(), paymentId = UUID.randomUUID();
        when(f.debts.lockOpenCashSession(f.terminal, f.store)).thenReturn(Optional.of(session));
        when(f.debts.insertPayment(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(paymentId);
        f.service.pay(false, f.document, f.request, f.auth);
        var order = inOrder(f.debts);
        order.verify(f.debts).lockRequest(f.request.requestId());
        order.verify(f.debts).lockDebt(f.document, f.store, f.company, false);
        order.verify(f.debts).payment(f.request.requestId());
        order.verify(f.debts).lockCashClose(f.terminal);
        order.verify(f.debts).lockOpenCashSession(f.terminal, f.store);
        order.verify(f.debts).insertPayment(eq(f.debt), eq(f.method.getId()), eq(f.request), eq(f.operator),
                eq(f.terminal), eq(f.store), eq(session), any());
    }
    @Test void repeatRequestDoesNotWriteOrRequireAnotherCashSession() {
        Fixture f = new Fixture(false);
        UUID paymentId = UUID.randomUUID();
        when(f.debts.payment(f.request.requestId())).thenReturn(Optional.of(new OpeningDebtRepository.Payment(
                paymentId, f.document, f.request.methodId(), f.request.amount(), null, null)));
        assertThat(f.service.pay(false, f.document, f.request, f.auth).paymentId()).isEqualTo(paymentId);
        verify(f.debts, never()).insertPayment(any(), any(), any(), any(), any(), any(), any(), any());
        verifyNoInteractions(f.terminals);
    }
    @Test void supplierCashDelegatesToFullWithdrawalPolicyAndNeverUsesDirectCashInsert() {
        Fixture f = new Fixture(true);
        UUID session = UUID.randomUUID(), payment = UUID.randomUUID();
        when(f.debts.lockOpenCashSession(f.terminal, f.store)).thenReturn(Optional.of(session));
        when(f.debts.insertPayment(any(), any(), any(), any(), any(), any(), isNull(), any())).thenReturn(payment);
        var denominations = List.of(new com.tpverp.backend.cash.CashDenominationCommand(new BigDecimal("10"), 1));
        var request = new OpeningDebtService.PaymentRequest(UUID.randomUUID(), f.method.getId(), new BigDecimal("10.00"),
                null, null, denominations, "manager", "private-password");
        f.service.pay(true, f.document, request, f.auth);
        verify(f.debts).insertPayment(eq(f.debt), eq(f.method.getId()), eq(request), eq(f.operator),
                eq(f.terminal), eq(f.store), isNull(), any());
        verify(f.cash).withdrawalForOpeningDebt(eq(f.terminal), argThat(value ->
                value.denominations().equals(denominations) && "manager".equals(value.authorizerUsername())
                && "private-password".equals(value.authorizerPassword())), eq(f.auth), eq(f.document), eq(payment));
        assertThat(request.toString()).doesNotContain("private-password");
    }
    @Test void insufficientOutstandingBalanceDoesNotCreatePayment() {
        Fixture f = new Fixture(false);
        var request = new OpeningDebtService.PaymentRequest(UUID.randomUUID(), f.request.methodId(), new BigDecimal("21"), null, null);
        assertThatThrownBy(() -> f.service.pay(false, f.document, request, f.auth))
                .hasMessage("DEBT_PAYMENT_EXCEEDS_OUTSTANDING");
        verify(f.debts, never()).insertPayment(any(), any(), any(), any(), any(), any(), any(), any());
    }
    @Test void transferSettlesSupplierDebtWithoutAnyCashMovement() {
        Fixture f = new Fixture(true);
        when(f.methods.findByIdAndEmpresaId(f.request.methodId(), f.company))
                .thenReturn(Optional.of(new PaymentMethod(f.company, "TRANSFERENCIA", true)));
        var request = new OpeningDebtService.PaymentRequest(UUID.randomUUID(), f.request.methodId(), new BigDecimal("10.00"),
                "BANK-1", LocalDate.of(2026, 9, 26));
        f.service.pay(true, f.document, request, f.auth);
        verify(f.debts, never()).lockCashClose(any());
        verify(f.debts).insertPayment(eq(f.debt), eq(request.methodId()), eq(request), eq(f.operator),
                eq(f.terminal), eq(f.store), isNull(), any());
    }
    @Test void transferDateUsesStoreBusinessDayAndRejectsFutureBeforeWriting() {
        // Canary summer time has already reached September 27 while the clock's UTC day is still September 26.
        Clock clock = Clock.fixed(Instant.parse("2026-09-26T23:30:00Z"), ZoneOffset.UTC);
        for (LocalDate date : List.of(LocalDate.of(2026, 9, 26), LocalDate.of(2026, 9, 27), LocalDate.of(2026, 9, 28))) {
            Fixture f = new Fixture(true, clock);
            when(f.methods.findByIdAndEmpresaId(f.request.methodId(), f.company))
                    .thenReturn(Optional.of(new PaymentMethod(f.company, "TRANSFERENCIA", true)));
            var request = new OpeningDebtService.PaymentRequest(UUID.randomUUID(), f.request.methodId(),
                    new BigDecimal("10.00"), "BANK-DATE", date);
            if (date.isAfter(LocalDate.of(2026, 9, 27))) {
                assertThatThrownBy(() -> f.service.pay(true, f.document, request, f.auth))
                        .hasMessage("message.payment.transfer_date_cannot_be_future");
                verify(f.debts, never()).insertPayment(any(), any(), any(), any(), any(), any(), any(), any());
                verifyNoInteractions(f.terminals);
            } else {
                assertThatCode(() -> f.service.pay(true, f.document, request, f.auth)).doesNotThrowAnyException();
                verify(f.debts).insertPayment(eq(f.debt), eq(request.methodId()), eq(request), eq(f.operator),
                        eq(f.terminal), eq(f.store), isNull(), any());
            }
        }
    }
    static class Fixture {
        final UUID store = UUID.randomUUID(), company = UUID.randomUUID(), operator = UUID.randomUUID(),
                terminal = UUID.randomUUID(), document = UUID.randomUUID();
        final OpeningDebtRepository debts = mock(OpeningDebtRepository.class);
        final PaymentMethodRepository methods = mock(PaymentMethodRepository.class);
        final CurrentOrganization organization = mock(CurrentOrganization.class, RETURNS_DEEP_STUBS);
        final CurrentTerminal terminals = mock(CurrentTerminal.class);
        final CashSessionService cash = mock(CashSessionService.class);
        final OpeningDebtService service;
        final PaymentMethod method = new PaymentMethod(company, "EFECTIVO", true);
        final OpeningDebtService.PaymentRequest request = new OpeningDebtService.PaymentRequest(
                UUID.randomUUID(), method.getId(), new BigDecimal("10.00"), null, null);
        final UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("admin", "token",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        final OpeningDebtRepository.Debt debt;
        Fixture(boolean supplier) {
            this(supplier, Clock.fixed(Instant.parse("2026-09-26T12:00:00Z"), ZoneOffset.UTC));
        }
        Fixture(boolean supplier, Clock clock) {
            service = new OpeningDebtService(debts, methods, organization, terminals, clock, cash);
            debt = new OpeningDebtRepository.Debt(document, UUID.randomUUID(), "Test party", "10", supplier, LocalDate.of(2026,8,11),
                    "PENDIENTE", new BigDecimal("20"), BigDecimal.ZERO, new BigDecimal("20"), 0);
            when(organization.currentStore().getId()).thenReturn(store);
            when(organization.currentStore().getTimezone()).thenReturn("Atlantic/Canary");
            when(organization.currentCompany().getId()).thenReturn(company);
            when(organization.currentUser(auth).getId()).thenReturn(operator);
            when(terminals.terminalId(auth)).thenReturn(terminal);
            when(debts.lockDebt(document, store, company, supplier)).thenReturn(Optional.of(debt));
            when(debts.detail(document, store, company, supplier)).thenReturn(Optional.of(debt));
            when(methods.findByIdAndEmpresaId(method.getId(), company)).thenReturn(Optional.of(method));
        }
    }
}
