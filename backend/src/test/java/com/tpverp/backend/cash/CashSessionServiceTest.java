package com.tpverp.backend.cash;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tpverp.backend.audit.AuditResult;
import com.tpverp.backend.audit.AuditService;
import com.tpverp.backend.control.ControlAlertDetectionService;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Company;
import com.tpverp.backend.organization.Store;
import com.tpverp.backend.security.application.CorePermissionBootstrap;
import com.tpverp.backend.security.application.OperationalPermissionAuthorizationService.Authorization;
import com.tpverp.backend.security.domain.Permission;
import com.tpverp.backend.security.domain.Role;
import com.tpverp.backend.security.domain.UserAccount;
import com.tpverp.backend.security.domain.UserAccountRepository;
import com.tpverp.backend.security.sales.SaleOperationCode;
import com.tpverp.backend.security.sales.SaleOperationSecurityService;
import com.tpverp.backend.sync.SyncOperation;
import com.tpverp.backend.sync.SyncOutboundEventCommand;
import com.tpverp.backend.sync.SyncOutboxService;
import com.tpverp.backend.terminal.Terminal;
import com.tpverp.backend.terminal.TerminalRepository;
import com.tpverp.backend.terminal.TerminalType;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

class CashSessionServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-25T09:30:00Z");

    @Test
    void prepareForSalesBlocksWhenManualCashSessionIsRequired() {
        var fixture = serviceFixture();
        var config = new CashStoreConfig(fixture.store.getId());
        config.update(BigDecimal.ZERO, false, true, false, true);
        when(fixture.configs.findById(fixture.store.getId())).thenReturn(Optional.of(config));

        var readiness = fixture.service.prepareForSales(
                fixture.terminal.getId(),
                salesAuthentication(fixture.user));

        assertThat(readiness.cashSessionRequired()).isTrue();
        assertThat(readiness.open()).isFalse();
        assertThat(readiness.session()).isNull();
        assertThat(readiness.requireWithdrawalBreakdown()).isTrue();
        assertThat(readiness.withdrawalDenominations())
                .containsExactlyElementsOf(CashDenomination.valuesInEuroOrder());
        verify(fixture.sessions, never()).save(any(CashSession.class));
    }

    @Test
    void prepareForSalesAutomaticallyOpensFirstSessionWithZeroFund() {
        var fixture = serviceFixture();

        var readiness = fixture.service.prepareForSales(
                fixture.terminal.getId(),
                salesAuthentication(fixture.user));

        assertThat(readiness.cashSessionRequired()).isFalse();
        assertThat(readiness.open()).isTrue();
        assertThat(readiness.session().openingFund()).isEqualByComparingTo("0.00");
        verify(fixture.sessions).save(any(CashSession.class));
    }

    @Test
    void prepareForSalesAutomaticallyKeepsPreviousClosingFund() {
        var fixture = serviceFixture();
        var previous = closedSession(
                fixture.store.getId(),
                fixture.terminal.getId(),
                fixture.user.getId(),
                "37.50");
        when(fixture.sessions.findFirstByTerminalIdAndStatusOrderByClosedAtDesc(
                fixture.terminal.getId(),
                CashSessionStatus.CERRADA))
                .thenReturn(Optional.of(previous));

        var readiness = fixture.service.prepareForSales(
                fixture.terminal.getId(),
                salesAuthentication(fixture.user));

        assertThat(readiness.open()).isTrue();
        assertThat(readiness.session().openingFund()).isEqualByComparingTo("37.50");
    }

    @Test
    void salesReadinessReportsRequiredClosedSessionWithoutWriting() {
        var fixture = serviceFixture();
        var config = new CashStoreConfig(fixture.store.getId());
        config.update(BigDecimal.ZERO, false, true, false, true);
        when(fixture.configs.findById(fixture.store.getId())).thenReturn(Optional.of(config));

        var readiness = fixture.service.salesReadiness(
                fixture.terminal.getId(),
                salesAuthentication(fixture.user));

        assertThat(readiness.cashSessionRequired()).isTrue();
        assertThat(readiness.open()).isFalse();
        assertThat(readiness.session()).isNull();
        assertThat(readiness.requireWithdrawalBreakdown()).isTrue();
        assertThat(readiness.withdrawalDenominations())
                .containsExactlyElementsOf(CashDenomination.valuesInEuroOrder());
        verify(fixture.sessions, never()).save(any(CashSession.class));
        verify(fixture.movements, never()).save(any(CashMovement.class));
        verify(fixture.organization, never()).currentUser(any());
        verify(fixture.terminals, never()).findForCashSessionPreparation(any(), any());
    }

    @Test
    void salesReadinessReportsExistingOpenSessionWithoutWriting() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(),
                fixture.terminal.getId(),
                fixture.user.getId(),
                NOW,
                new BigDecimal("25.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(
                fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));

        var readiness = fixture.service.salesReadiness(
                fixture.terminal.getId(),
                salesAuthentication(fixture.user));

        assertThat(readiness.cashSessionRequired()).isFalse();
        assertThat(readiness.open()).isTrue();
        assertThat(readiness.session()).isNotNull();
        assertThat(readiness.session().id()).isEqualTo(session.getId());
        verify(fixture.sessions, never()).save(any(CashSession.class));
        verify(fixture.movements, never()).save(any(CashMovement.class));
        verify(fixture.organization, never()).currentUser(any());
    }

    @Test
    void secondMismatchClosesSessionAndStoresDiscrepancy() {
        var session = openSession();

        session.registerAttempt(
                UUID.randomUUID(), Instant.parse("2026-06-25T10:00:00Z"),
                new BigDecimal("93.333"), new BigDecimal("100.00"), new BigDecimal("1.00"));
        var second = session.registerAttempt(
                UUID.randomUUID(), Instant.parse("2026-06-25T10:05:00Z"),
                new BigDecimal("94.00"), new BigDecimal("100.00"), new BigDecimal("1.00"));

        assertThat(session.getStatus()).isEqualTo(CashSessionStatus.CERRADA);
        assertThat(session.getClosedAt()).isEqualTo(Instant.parse("2026-06-25T10:05:00Z"));
        assertThat(session.getDiscrepancy()).isEqualByComparingTo("-6.00");
        assertThat(second.closedSession()).isTrue();
        assertThat(second.getAttemptNumber()).isEqualTo(2);
        assertThat(second.getDiscrepancy()).isEqualByComparingTo("-6.00");
        assertThat(session.getAttempts()).extracting(CashReconciliationAttempt::getDiscrepancy)
                .containsExactly(new BigDecimal("-6.67"), new BigDecimal("-6.00"));
    }

    @Test
    void firstAttemptInsideToleranceClosesImmediately() {
        var session = openSession();

        var attempt = session.registerAttempt(
                UUID.randomUUID(), Instant.parse("2026-06-25T11:00:00Z"),
                new BigDecimal("99.51"), new BigDecimal("100.00"), new BigDecimal("0.50"));

        assertThat(session.getStatus()).isEqualTo(CashSessionStatus.CERRADA);
        assertThat(session.getDiscrepancy()).isEqualByComparingTo("-0.49");
        assertThat(attempt.closedSession()).isTrue();
        assertThat(session.getAttempts()).hasSize(1);
    }

    @Test
    void firstAttemptOutsideToleranceLeavesSessionOpen() {
        var session = openSession();

        var attempt = session.registerAttempt(
                UUID.randomUUID(), Instant.parse("2026-06-25T12:00:00Z"),
                new BigDecimal("98.99"), new BigDecimal("100.00"), new BigDecimal("1.00"));

        assertThat(session.getStatus()).isEqualTo(CashSessionStatus.ABIERTA);
        assertThat(session.getClosedAt()).isNull();
        assertThat(session.getDiscrepancy()).isNull();
        assertThat(attempt.closedSession()).isFalse();
        assertThat(session.getAttempts()).hasSize(1);
    }

    @Test
    void denominationsAreInExpectedEuroOrder() {
        assertThat(CashDenomination.valuesInEuroOrder()).containsExactlyElementsOf(List.of(
                new BigDecimal("100.00"),
                new BigDecimal("50.00"),
                new BigDecimal("20.00"),
                new BigDecimal("10.00"),
                new BigDecimal("5.00"),
                new BigDecimal("2.00"),
                new BigDecimal("1.00"),
                new BigDecimal("0.50"),
                new BigDecimal("0.20"),
                new BigDecimal("0.10"),
                new BigDecimal("0.05"),
                new BigDecimal("0.02"),
                new BigDecimal("0.01")));
    }

    @Test
    void registerAttemptRejectsNegativeDeclaredFund() {
        var session = openSession();

        assertThatThrownBy(() -> session.registerAttempt(
                UUID.randomUUID(), Instant.parse("2026-06-25T13:00:00Z"),
                new BigDecimal("-0.01"), new BigDecimal("100.00"), new BigDecimal("1.00")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declaredFund");
        assertThat(session.getStatus()).isEqualTo(CashSessionStatus.ABIERTA);
        assertThat(session.getAttempts()).isEmpty();
    }

    @Test
    void closeRejectsNegativeRetainedFund() {
        var session = openSession();

        assertThatThrownBy(() -> session.close(
                UUID.randomUUID(), Instant.parse("2026-06-25T13:30:00Z"),
                new BigDecimal("100.00"), new BigDecimal("-0.01"), BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("retainedFund");
        assertThat(session.getStatus()).isEqualTo(CashSessionStatus.ABIERTA);
    }

    @Test
    void movementDenominationRejectsZeroOrNegativeDenomination() {
        var movement = CashMovement.betweenSessions(
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("10.00"),
                Instant.parse("2026-06-25T14:00:00Z"), UUID.randomUUID(), null, null);

        assertThatThrownBy(() -> movement.addDenomination(BigDecimal.ZERO, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("denominacion");
        assertThatThrownBy(() -> movement.addDenomination(new BigDecimal("-0.01"), 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("denominacion");
    }

    @Test
    void sessionMovementDerivesStoreAndTerminalFromSession() {
        var session = openSession();

        var movement = CashMovement.sessionMovement(
                UUID.randomUUID(), UUID.randomUUID(), session, CashMovementType.ENTRADA,
                new BigDecimal("10.00"), Instant.parse("2026-06-25T14:30:00Z"),
                UUID.randomUUID(), null, null, null, null);

        assertThat(movement.getStoreId()).isEqualTo(session.getStoreId());
        assertThat(movement.getTerminalId()).isEqualTo(session.getTerminalId());
        assertThat(movement.getSessionId()).isEqualTo(session.getId());
    }

    @Test
    void sessionMovementRejectsBetweenSessionTypes() {
        var session = openSession();

        assertThatThrownBy(() -> CashMovement.sessionMovement(
                UUID.randomUUID(), UUID.randomUUID(), session, CashMovementType.ENTRADA_ENTRE_SESIONES,
                new BigDecimal("10.00"), Instant.parse("2026-06-25T14:45:00Z"),
                UUID.randomUUID(), null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("entre sesiones");
        assertThatThrownBy(() -> CashMovement.sessionMovement(
                UUID.randomUUID(), UUID.randomUUID(), session.getId(), CashMovementType.RETIRADA_ENTRE_SESIONES,
                new BigDecimal("10.00"), Instant.parse("2026-06-25T14:46:00Z"),
                UUID.randomUUID(), null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("entre sesiones");
    }

    @Test
    void firstManualCountOpensDirectlyAndPersistsEvidenceWithoutAdjustmentMovement() {
        var fixture=manualFixture();
        var result=fixture.service.open(new CashOpenRequest(fixture.terminal.getId(),new BigDecimal("37.50"),
                List.of(new CashDenominationCommand(new BigDecimal("0.50"),75))),salesAuthentication(fixture.user));
        assertThat(result.openingFund()).isEqualByComparingTo("37.50");
        var saved=ArgumentCaptor.forClass(CashSession.class);
        verify(fixture.sessions).save(saved.capture());
        assertThat(saved.getValue().getOpeningExpectedFund()).isEqualByComparingTo("0");
        assertThat(saved.getValue().getOpeningCountedFund()).isEqualByComparingTo("37.50");
        assertThat(saved.getValue().getOpeningDifference()).isEqualByComparingTo("37.50");
        assertThat(saved.getValue().getOpeningDenominations()).hasSize(1);
        verify(fixture.movements,never()).save(any());
        assertThat(result.expectedCash()).isNull();
        verify(fixture.terminals).findForCashSessionPreparation(fixture.terminal.getId(),fixture.store.getId());
    }

    @Test
    void manualShortageBecomesRealOpeningFundWithoutDoubleAdjustmentOrClosingDiscrepancy() {
        var fixture=manualFixture();
        var previous=closedSession(fixture.store.getId(),fixture.terminal.getId(),fixture.user.getId(),"100.00");
        when(fixture.sessions.findFirstByTerminalIdAndStatusOrderByClosedAtDesc(fixture.terminal.getId(),CashSessionStatus.CERRADA))
                .thenReturn(Optional.of(previous));
        var result=fixture.service.open(new CashOpenRequest(fixture.terminal.getId(),new BigDecimal("90.00"),List.of()),
                salesAndAccountingAuthentication(fixture.user));
        var saved=ArgumentCaptor.forClass(CashSession.class);
        verify(fixture.sessions).save(saved.capture());
        var session=saved.getValue();
        assertThat(result.availableCash()).isEqualByComparingTo("90");
        assertThat(session.getOpeningDifference()).isEqualByComparingTo("-10");
        var attempt=session.registerAttempt(fixture.user.getId(),NOW.plusSeconds(60),new BigDecimal("90"),
                new CashAmountCalculator(fixture.sessions,fixture.movements).availableCash(session),BigDecimal.ZERO);
        assertThat(attempt.closedSession()).isTrue();
        assertThat(session.getDiscrepancy()).isEqualByComparingTo("0");
        verify(fixture.movements,never()).save(any());
    }

    @Test
    void manualOpeningRejectsMissingNegativeAndExcessPrecisionCountsAndMismatchedBreakdown() {
        var fixture=manualFixture();
        for(var value : java.util.Arrays.asList(null,new BigDecimal("-0.001"),new BigDecimal("1.001"))) {
            assertThatThrownBy(()->fixture.service.open(new CashOpenRequest(fixture.terminal.getId(),value,List.of()),
                    salesAuthentication(fixture.user))).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(()->fixture.service.open(new CashOpenRequest(fixture.terminal.getId(),new BigDecimal("10"),
                List.of(new CashDenominationCommand(new BigDecimal("5"),1))),salesAuthentication(fixture.user)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no coincide");
        verify(fixture.sessions,never()).save(any());
    }

    @Test
    void automaticPolicyDoesNotAcceptClientSuppliedCountAndFirstOpenMayBeZero() {
        var fixture=serviceFixture();
        assertThatThrownBy(()->fixture.service.open(new CashOpenRequest(fixture.terminal.getId(),BigDecimal.TEN,List.of()),
                salesAuthentication(fixture.user))).isInstanceOf(IllegalArgumentException.class);
        assertThat(fixture.service.open(fixture.terminal.getId(),salesAuthentication(fixture.user)).openingFund())
                .isEqualByComparingTo("0");
    }

    private static ServiceFixture manualFixture() {
        var fixture=serviceFixture();
        var config=new CashStoreConfig(fixture.store.getId());
        config.update(BigDecimal.ZERO,false,false,false,true);
        when(fixture.configs.findById(fixture.store.getId())).thenReturn(Optional.of(config));
        return fixture;
    }

    @Test
    void opensWithPreviousRetainedFundPlusBetweenSessionMovements() {
        var fixture = serviceFixture();
        var previous = closedSession(fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), "100.00");
        var betweenSessionEntry = CashMovement.betweenSessions(
                fixture.store.getId(), fixture.terminal.getId(), new BigDecimal("25.00"),
                NOW.minusSeconds(60), fixture.user.getId(), null, "refuerzo");
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.empty());
        when(fixture.sessions.findFirstByTerminalIdAndStatusOrderByClosedAtDesc(
                fixture.terminal.getId(), CashSessionStatus.CERRADA))
                .thenReturn(Optional.of(previous));
        when(fixture.movements.findAllByTerminalIdAndSesionCajaIsNullOrderByCreadoEnAsc(fixture.terminal.getId()))
                .thenReturn(List.of(betweenSessionEntry));

        var opened = fixture.service.open(fixture.terminal.getId(), salesAuthentication(fixture.user));

        assertThat(opened.status()).isEqualTo(CashSessionStatus.ABIERTA);
        assertThat(opened.openingFund()).isEqualByComparingTo("125.00");
    }

    @Test
    void opensWithZeroFundFromClosedDemoHistory() {
        var fixture = serviceFixture();
        var previous = closedSession(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), "0.00");
        when(fixture.sessions.findByTerminalIdAndStatus(
                fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.empty());
        when(fixture.sessions.findFirstByTerminalIdAndStatusOrderByClosedAtDesc(
                fixture.terminal.getId(), CashSessionStatus.CERRADA))
                .thenReturn(Optional.of(previous));
        when(fixture.movements.findAllByTerminalIdAndSesionCajaIsNullOrderByCreadoEnAsc(
                fixture.terminal.getId()))
                .thenReturn(List.of());

        var opened = fixture.service.open(
                fixture.terminal.getId(), salesAuthentication(fixture.user));

        assertThat(opened.status()).isEqualTo(CashSessionStatus.ABIERTA);
        assertThat(opened.openingFund()).isEqualByComparingTo("0.00");
    }

    @Test
    void opensWithPreviousRetainedFundMinusBetweenSessionWithdrawal() {
        var fixture = serviceFixture();
        var previous = closedSession(fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), "100.00");
        var betweenSessionWithdrawal = CashMovement.betweenSessionWithdrawal(
                fixture.store.getId(), fixture.terminal.getId(), new BigDecimal("25.00"),
                NOW.minusSeconds(60), fixture.user.getId(), null, "retirada entre sesiones");
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.empty());
        when(fixture.sessions.findFirstByTerminalIdAndStatusOrderByClosedAtDesc(
                fixture.terminal.getId(), CashSessionStatus.CERRADA))
                .thenReturn(Optional.of(previous));
        when(fixture.movements.findAllByTerminalIdAndSesionCajaIsNullOrderByCreadoEnAsc(fixture.terminal.getId()))
                .thenReturn(List.of(betweenSessionWithdrawal));

        var opened = fixture.service.open(fixture.terminal.getId(), salesAuthentication(fixture.user));

        assertThat(opened.status()).isEqualTo(CashSessionStatus.ABIERTA);
        assertThat(opened.openingFund()).isEqualByComparingTo("75.00");
    }

    @Test
    void betweenSessionsCanRecordWithdrawal() {
        var fixture = serviceFixture();
        var previous = closedSession(fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), "50.00");
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.empty());
        when(fixture.sessions.findFirstByTerminalIdAndStatusOrderByClosedAtDesc(
                fixture.terminal.getId(), CashSessionStatus.CERRADA))
                .thenReturn(Optional.of(previous));
        when(fixture.movements.findAllByTerminalIdAndSesionCajaIsNullOrderByCreadoEnAsc(fixture.terminal.getId()))
                .thenReturn(List.of());

        var movement = fixture.service.betweenSessions(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(new BigDecimal("25.00"), "retirada entre sesiones", List.of(), true),
                accountingAuthentication(fixture.user));

        assertThat(movement.type()).isEqualTo(CashMovementType.RETIRADA_ENTRE_SESIONES);
        assertThat(movement.amount()).isEqualByComparingTo("25.00");
    }

    @Test
    void betweenSessionWithdrawalCannotExceedPendingOpeningFund() {
        var fixture = serviceFixture();
        var previous = closedSession(fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), "50.00");
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.empty());
        when(fixture.sessions.findFirstByTerminalIdAndStatusOrderByClosedAtDesc(
                fixture.terminal.getId(), CashSessionStatus.CERRADA))
                .thenReturn(Optional.of(previous));
        when(fixture.movements.findAllByTerminalIdAndSesionCajaIsNullOrderByCreadoEnAsc(fixture.terminal.getId()))
                .thenReturn(List.of());

        assertThatThrownBy(() -> fixture.service.betweenSessions(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(new BigDecimal("50.01"), "retirada entre sesiones", List.of(), true),
                accountingAuthentication(fixture.user)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("message.cash.withdrawal_exceeds_pending_opening_fund");
        verify(fixture.movements, never()).save(any(CashMovement.class));
    }

    @Test
    void betweenSessionRequiresConfigOrAccountingPermission() {
        var fixture = serviceFixture();

        assertThatThrownBy(() -> fixture.service.betweenSessions(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(new BigDecimal("10.00"), "entrada entre sesiones", List.of(), false),
                salesAuthentication(fixture.user)))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("configuracion de caja");
    }

    @Test
    void betweenSessionRejectsOpenSession() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("40.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));

        assertThatThrownBy(() -> fixture.service.betweenSessions(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(new BigDecimal("10.00"), "entrada entre sesiones", List.of(), false),
                accountingAuthentication(fixture.user)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("caja abierta");
    }

    @Test
    void requiredDenominationBreakdownRejectsTotalOnly() {
        var fixture = serviceFixture();
        var config = new CashStoreConfig(fixture.store.getId());
        ReflectionTestUtils.setField(config, "requireWithdrawalBreakdown", true);
        when(fixture.configs.findById(fixture.store.getId())).thenReturn(Optional.of(config));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> fixture.service.betweenSessions(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(new BigDecimal("10.00"), "retirada entre sesiones", List.of(), true),
                accountingAuthentication(fixture.user)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("desglose de denominaciones");
    }

    @Test
    void sessionWithdrawalCannotExceedExpectedCash() {
        var fixture = serviceFixture();
        fixture.user.getRol().conceder(new Permission(
                CorePermissionBootstrap.GESTION_CUENTAS, "accounting", "ACCOUNTING"));
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("40.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());
        when(fixture.passwordEncoder.matches("secret", fixture.user.getPasswordHash())).thenReturn(true);

        assertThatThrownBy(() -> fixture.service.withdrawal(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(
                        new BigDecimal("40.01"), "retirada", List.of(), false, null, "secret"),
                salesAndAccountingAuthentication(fixture.user)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("message.cash.withdrawal_exceeds_available_cash");
    }

    @Test
    void normalWithdrawalIgnoresBetweenSessionDirectionFlagAndStillWithdraws() {
        var fixture = serviceFixture();
        fixture.user.getRol().conceder(new Permission(
                CorePermissionBootstrap.GESTION_CUENTAS, "accounting", "ACCOUNTING"));
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("40.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());
        when(fixture.passwordEncoder.matches("secret", fixture.user.getPasswordHash())).thenReturn(true);

        var movement = fixture.service.withdrawal(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(
                        new BigDecimal("10.00"), "retirada", List.of(), true, null, "secret"),
                salesAndAccountingAuthentication(fixture.user));

        assertThat(movement.type()).isEqualTo(CashMovementType.RETIRADA);
        assertThat(movement.amount()).isEqualByComparingTo("10.00");
        assertThat(movement.userId()).isEqualTo(fixture.user.getId());
        assertThat(movement.authorizerUserId()).isEqualTo(fixture.user.getId());
    }

    @Test
    void withdrawalRejectsDenominationsOutsideTheConfiguredEuroSet() {
        var fixture = serviceFixture();
        fixture.user.getRol().conceder(new Permission(
                CorePermissionBootstrap.GESTION_CUENTAS, "accounting", "ACCOUNTING"));
        var config = new CashStoreConfig(fixture.store.getId());
        config.update(BigDecimal.ZERO, false, true, false, true);
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("40.00"));
        when(fixture.configs.findById(fixture.store.getId())).thenReturn(Optional.of(config));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));

        assertThatThrownBy(() -> fixture.service.withdrawal(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(
                        new BigDecimal("3.00"),
                        "Gasto de caja",
                        List.of(new CashDenominationCommand(new BigDecimal("3.00"), 1)),
                        true,
                        null,
                        "secret"),
                salesAndAccountingAuthentication(fixture.user)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("denominacion");
        verify(fixture.movements, never()).save(any(CashMovement.class));
    }

    @Test
    void sellerWithdrawalStoresDelegatedSalesManagerAuthorization() {
        var fixture = serviceFixture();
        var managerRole = new Role(fixture.store, "SALES_MANAGER");
        managerRole.conceder(new Permission(
                CorePermissionBootstrap.GESTION_VENTAS, "sales management", "DOCUMENTS"));
        var manager = user(fixture.store, "MANAGER", managerRole);
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("40.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());
        var authentication = salesAuthentication(fixture.user);
        when(fixture.operationSecurity.authorize(
                SaleOperationCode.CASH_MOVEMENT,
                "manager",
                "manager-secret",
                authentication))
                .thenReturn(new Authorization(fixture.user, manager, true));

        fixture.service.withdrawal(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(
                        new BigDecimal("10.00"),
                        "Ingreso en banco",
                        List.of(),
                        true,
                        "manager",
                        "manager-secret"),
                authentication);

        var movement = ArgumentCaptor.forClass(CashMovement.class);
        verify(fixture.movements).save(movement.capture());
        assertThat(movement.getValue().getUserId()).isEqualTo(fixture.user.getId());
        assertThat(movement.getValue().getAuthorizerUserId()).isEqualTo(manager.getId());
        assertThat(movement.getValue().getComment()).isEqualTo("Ingreso en banco");
        verify(fixture.operationSecurity).authorize(
                SaleOperationCode.CASH_MOVEMENT,
                "manager",
                "manager-secret",
                authentication);
    }

    @Test
    void privilegedWithdrawalRejectsWrongCurrentPasswordWithoutDelegating() {
        var fixture = serviceFixture();
        fixture.user.getRol().conceder(new Permission(
                CorePermissionBootstrap.GESTION_CUENTAS, "accounting", "ACCOUNTING"));
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("40.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        var authentication = salesAndAccountingAuthentication(fixture.user);
        when(fixture.operationSecurity.authorize(
                SaleOperationCode.CASH_MOVEMENT,
                null,
                "wrong",
                authentication))
                .thenThrow(new IllegalArgumentException("Contrasena incorrecta"));

        assertThatThrownBy(() -> fixture.service.withdrawal(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(
                        new BigDecimal("10.00"), "Gasto de caja", List.of(), true, null, "wrong"),
                authentication))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Contrasena");
        verify(fixture.movements, never()).save(any(CashMovement.class));
    }

    @Test
    void withdrawalRequiresAnAuditableReason() {
        var fixture = serviceFixture();

        assertThatThrownBy(() -> fixture.service.withdrawal(
                fixture.terminal.getId(),
                new CashWithdrawalRequest(
                        new BigDecimal("10.00"), " ", List.of(), true, null, "secret"),
                salesAndAccountingAuthentication(fixture.user)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("motivo");
        verify(fixture.movements, never()).save(any(CashMovement.class));
    }

    @Test
    void entryDuringSessionStoresTheAuthorizerResolvedByPolicy() {
        var fixture = serviceFixture();
        var manager = user(fixture.store, "MANAGER", new Role(fixture.store, "MANAGER"));
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("40.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        var authentication = salesAuthentication(fixture.user);
        when(fixture.operationSecurity.authorize(
                SaleOperationCode.CASH_MOVEMENT,
                "MANAGER",
                "secret",
                authentication))
                .thenReturn(new Authorization(fixture.user, manager, true));

        var movement = fixture.service.entry(
                fixture.terminal.getId(),
                new CashEntryRequest(new BigDecimal("10.00"), "entrada manual", "MANAGER", "secret", List.of()),
                authentication);

        assertThat(movement.userId()).isEqualTo(fixture.user.getId());
        assertThat(movement.authorizerUserId()).isEqualTo(manager.getId());
        verify(fixture.operationSecurity).authorize(
                SaleOperationCode.CASH_MOVEMENT,
                "MANAGER",
                "secret",
                authentication);
    }

    @Test
    void sellerStatusDoesNotExposeExpectedTotals() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("40.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of(
                CashMovement.sessionMovement(
                        fixture.store.getId(), fixture.terminal.getId(), session, CashMovementType.COBRO_EFECTIVO,
                        new BigDecimal("15.00"), NOW, fixture.user.getId(), null, null, null, null)));

        var status = fixture.service.status(fixture.terminal.getId(), salesAuthentication(fixture.user));

        assertThat(status.openingFund()).isEqualByComparingTo("40.00");
        assertThat(status.expectedCash()).isNull();
        assertThat(status.availableCash()).isNull();
    }

    @Test
    void accountingStatusCanSeeExpectedTotals() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("40.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of(
                CashMovement.sessionMovement(
                        fixture.store.getId(), fixture.terminal.getId(), session, CashMovementType.COBRO_EFECTIVO,
                        new BigDecimal("15.00"), NOW, fixture.user.getId(), null, null, null, null)));

        var status = fixture.service.status(fixture.terminal.getId(), accountingAuthentication(fixture.user));

        assertThat(status.openingFund()).isEqualByComparingTo("40.00");
        assertThat(status.expectedCash()).isEqualByComparingTo("55.00");
        assertThat(status.availableCash()).isEqualByComparingTo("55.00");
    }

    @Test
    void firstMismatchReturnsOpenSessionWithDiscrepancyOnly() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("100.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        var view = fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(new BigDecimal("90.00"), List.of(), BigDecimal.ZERO, "sobrante", List.of()),
                salesAuthentication(fixture.user));

        assertThat(view.status()).isEqualTo(CashSessionStatus.ABIERTA);
        assertThat(view.expectedCash()).isNull();
        assertThat(view.availableCash()).isNull();
        assertThat(view.retainedFund()).isNull();
        assertThat(view.discrepancy()).isNull();
        assertThat(view.reconciliationAttempt()).isEqualTo(1);
        assertThat(view.closedByAttempt()).isFalse();
        assertThat(session.getAttempts()).hasSize(1);
    }

    @Test
    void secondMismatchClosesAndStoresDiscrepancyWithoutExplanation() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("100.00"));
        session.registerAttempt(fixture.user.getId(), NOW.plusSeconds(60), new BigDecimal("90.00"),
                new BigDecimal("100.00"), BigDecimal.ZERO);
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        var view = fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(new BigDecimal("95.00"), List.of(), BigDecimal.ZERO, null, List.of()),
                salesAuthentication(fixture.user));

        assertThat(view.status()).isEqualTo(CashSessionStatus.CERRADA);
        assertThat(view.expectedCash()).isNull();
        assertThat(view.retainedFund()).isNull();
        assertThat(view.discrepancy()).isNull();
        assertThat(view.reconciliationAttempt()).isEqualTo(2);
        assertThat(view.closedByAttempt()).isTrue();
        assertThat(session.getDiscrepancy()).isEqualByComparingTo("-5.00");
        assertThat(session.getAttempts()).extracting(CashReconciliationAttempt::getAttemptNumber)
                .containsExactly(1, 2);
    }

    @Test
    void sellerCloseViewDoesNotExposeExpectedCash() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("100.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        var view = fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(new BigDecimal("100.00"), List.of(), BigDecimal.ZERO, null, List.of()),
                salesAuthentication(fixture.user));

        assertThat(view.status()).isEqualTo(CashSessionStatus.CERRADA);
        assertThat(view.expectedCash()).isNull();
        assertThat(view.availableCash()).isNull();
        assertThat(view.retainedFund()).isNull();
        assertThat(view.discrepancy()).isNull();
    }

    @Test
    void accountingCloseViewIncludesExpectedCash() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("100.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        var view = fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(new BigDecimal("100.00"), List.of(), BigDecimal.ZERO, null, List.of()),
                salesAndAccountingAuthentication(fixture.user));

        assertThat(view.status()).isEqualTo(CashSessionStatus.CERRADA);
        assertThat(view.expectedCash()).isEqualByComparingTo("100.00");
        assertThat(view.retainedFund()).isEqualByComparingTo("100.00");
        assertThat(view.discrepancy()).isEqualByComparingTo("0.00");
    }

    @Test
    void zeroClosingFundAcceptsEmptyMandatoryBreakdownAndPersistsIt() {
        var fixture=serviceFixture();
        var config=new CashStoreConfig(fixture.store.getId());
        config.update(BigDecimal.ZERO,false,true,true,true);
        when(fixture.configs.findById(fixture.store.getId())).thenReturn(Optional.of(config));
        var session=CashSession.open(fixture.store.getId(),fixture.terminal.getId(),fixture.user.getId(),NOW,BigDecimal.ZERO);
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(),CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        var result=fixture.service.close(fixture.terminal.getId(),
                new CashCloseRequest(BigDecimal.ZERO,List.of(),BigDecimal.ZERO,null,List.of()),salesAuthentication(fixture.user));
        assertThat(result.status()).isEqualTo(CashSessionStatus.CERRADA);
        assertThat(session.getRetainedFundDenominations()).isEmpty();
    }

    @Test
    void closedCashSessionEnqueuesSyncEvent() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("100.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(new BigDecimal("100.00"), List.of(), BigDecimal.ZERO, null, List.of()),
                salesAuthentication(fixture.user));

        var command = org.mockito.ArgumentCaptor.forClass(SyncOutboundEventCommand.class);
        verify(fixture.syncOutbox).enqueue(command.capture());
        assertThat(command.getValue().companyId()).isEqualTo(fixture.store.getEmpresa().getId());
        assertThat(command.getValue().storeId()).isEqualTo(fixture.store.getId());
        assertThat(command.getValue().terminalId()).isEqualTo(fixture.terminal.getId());
        assertThat(command.getValue().entityType()).isEqualTo("CIERRE_CAJA");
        assertThat(command.getValue().entityId()).isEqualTo(session.getId());
        assertThat(command.getValue().operation()).isEqualTo(SyncOperation.CERRAR);
        assertThat(command.getValue().payload())
                .containsEntry("estado", "CERRADA")
                .containsEntry("efectivoTeorico", "100.00")
                .containsEntry("fondoDejado", "100.00")
                .containsEntry("descuadre", "0.00");
    }

    @Test
    void firstMismatchDoesNotEnqueueSyncEventWhileSessionRemainsOpen() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("100.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(new BigDecimal("90.00"), List.of(), BigDecimal.ZERO, null, List.of()),
                salesAuthentication(fixture.user));

        verify(fixture.syncOutbox, never()).enqueue(any());
    }

    @Test
    void finalWithdrawalAffectsExpectedCashBeforeCounting() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("100.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        var view = fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(new BigDecimal("80.00"), List.of(new CashDenominationCommand(new BigDecimal("20.00"),4)), new BigDecimal("20.00"), "retirada cierre",
                        List.of(new CashDenominationCommand(new BigDecimal("20.00"), 1))),
                salesAndAccountingAuthentication(fixture.user));

        assertThat(view.status()).isEqualTo(CashSessionStatus.CERRADA);
        assertThat(session.getRetainedFundDenominations()).containsExactly(new CashDenominationCommand(new BigDecimal("20.00"),4));
        assertThat(view.expectedCash()).isEqualByComparingTo("80.00");
        assertThat(view.discrepancy()).isEqualByComparingTo("0.00");
        verify(fixture.movements).save(any(CashMovement.class));
    }

    @Test
    void finalWithdrawalCannotExceedAvailableCash() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("22.28"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        assertThatThrownBy(() -> fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(
                        new BigDecimal("10.00"), List.of(), new BigDecimal("100.00"), null, List.of()),
                salesAndAccountingAuthentication(fixture.user)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("message.cash.withdrawal_exceeds_available_cash");
        verify(fixture.movements, never()).save(any(CashMovement.class));
        verify(fixture.closeOperations, never()).saveAndFlush(any(CashCloseOperation.class));
    }

    @Test
    void finalWithdrawalIsRecordedOnceAcrossBothReconciliationAttempts() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("100.00"));
        var idempotencyKey = UUID.randomUUID();
        var storedMovement = new AtomicReference<CashMovement>();
        var storedOperation = new AtomicReference<CashCloseOperation>();
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId()))
                .thenAnswer(ignored -> storedMovement.get() == null
                        ? List.of()
                        : List.of(storedMovement.get()));
        when(fixture.movements.save(any(CashMovement.class))).thenAnswer(invocation -> {
            var movement = invocation.getArgument(0, CashMovement.class);
            storedMovement.set(movement);
            return movement;
        });
        when(fixture.sessions.findById(session.getId())).thenReturn(Optional.of(session));
        when(fixture.closeOperations.findById(idempotencyKey))
                .thenAnswer(ignored -> Optional.ofNullable(storedOperation.get()));
        when(fixture.closeOperations.saveAndFlush(any(CashCloseOperation.class)))
                .thenAnswer(invocation -> {
                    var operation = invocation.getArgument(0, CashCloseOperation.class);
                    storedOperation.set(operation);
                    return operation;
                });

        var first = fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(
                        new BigDecimal("70.00"),
                        List.of(),
                        new BigDecimal("20.00"),
                        "retirada cierre",
                        List.of(),
                        idempotencyKey,
                        null,
                        null),
                salesAuthentication(fixture.user));
        var second = fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(
                        new BigDecimal("80.00"),
                        List.of(),
                        new BigDecimal("20.00"),
                        "retirada cierre",
                        List.of(),
                        idempotencyKey,
                        null,
                        null),
                salesAuthentication(fixture.user));

        assertThat(first.status()).isEqualTo(CashSessionStatus.ABIERTA);
        assertThat(second.status()).isEqualTo(CashSessionStatus.CERRADA);
        assertThat(second.reconciliationAttempt()).isEqualTo(2);
        assertThat(session.getExpectedCash()).isEqualByComparingTo("80.00");
        verify(fixture.movements, times(1)).save(any(CashMovement.class));
        verify(fixture.closeOperations, times(1))
                .saveAndFlush(any(CashCloseOperation.class));
        verify(fixture.closeOperations, times(2))
                .lock("cash-close-terminal:" + fixture.terminal.getId());
    }

    @Test
    void reusedFinalWithdrawalKeyRejectsAnIncompatiblePayload() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("100.00"));
        var idempotencyKey = UUID.randomUUID();
        var storedMovement = new AtomicReference<CashMovement>();
        var storedOperation = new AtomicReference<CashCloseOperation>();
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId()))
                .thenAnswer(ignored -> storedMovement.get() == null
                        ? List.of()
                        : List.of(storedMovement.get()));
        when(fixture.movements.save(any(CashMovement.class))).thenAnswer(invocation -> {
            var movement = invocation.getArgument(0, CashMovement.class);
            storedMovement.set(movement);
            return movement;
        });
        when(fixture.sessions.findById(session.getId())).thenReturn(Optional.of(session));
        when(fixture.closeOperations.findById(idempotencyKey))
                .thenAnswer(ignored -> Optional.ofNullable(storedOperation.get()));
        when(fixture.closeOperations.saveAndFlush(any(CashCloseOperation.class)))
                .thenAnswer(invocation -> {
                    var operation = invocation.getArgument(0, CashCloseOperation.class);
                    storedOperation.set(operation);
                    return operation;
                });

        fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(
                        new BigDecimal("70.00"),
                        List.of(),
                        new BigDecimal("20.00"),
                        "retirada cierre",
                        List.of(),
                        idempotencyKey,
                        null,
                        null),
                salesAuthentication(fixture.user));

        assertThatThrownBy(() -> fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(
                        new BigDecimal("80.00"),
                        List.of(),
                        new BigDecimal("10.00"),
                        "retirada cierre",
                        List.of(),
                        idempotencyKey,
                        null,
                        null),
                salesAuthentication(fixture.user)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retirada final original");
        assertThat(session.getAttempts()).hasSize(1);
        verify(fixture.movements, times(1)).save(any(CashMovement.class));
    }

    @Test
    void replaysEachDurableReconciliationAttemptWithoutConsumingAnotherAttempt() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("100.00"));
        var operationId = UUID.randomUUID();
        var firstAttemptId = UUID.randomUUID();
        var secondAttemptId = UUID.randomUUID();
        var storedOperation = new AtomicReference<CashCloseOperation>();
        var storedMovement = new AtomicReference<CashMovement>();
        when(fixture.sessions.findByTerminalIdAndStatus(
                fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.sessions.findById(session.getId())).thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId()))
                .thenAnswer(ignored -> storedMovement.get() == null
                        ? List.of()
                        : List.of(storedMovement.get()));
        when(fixture.movements.save(any(CashMovement.class))).thenAnswer(invocation -> {
            var movement = invocation.getArgument(0, CashMovement.class);
            storedMovement.set(movement);
            return movement;
        });
        when(fixture.closeOperations.findById(operationId))
                .thenAnswer(ignored -> Optional.ofNullable(storedOperation.get()));
        when(fixture.closeOperations.saveAndFlush(any(CashCloseOperation.class)))
                .thenAnswer(invocation -> {
                    var operation = invocation.getArgument(0, CashCloseOperation.class);
                    storedOperation.set(operation);
                    return operation;
                });
        when(fixture.reconciliationAttempts
                .findByCloseOperationIdAndIdempotencyKey(eq(operationId), any()))
                .thenAnswer(invocation -> session.getAttempts().stream()
                        .filter(attempt -> invocation.getArgument(1).equals(attempt.getIdempotencyKey()))
                        .findFirst());
        when(fixture.reconciliationAttempts
                .findFirstByCloseOperationIdOrderByAttemptNumberDesc(operationId))
                .thenAnswer(ignored -> session.getAttempts().stream()
                        .max(java.util.Comparator.comparingInt(
                                CashReconciliationAttempt::getAttemptNumber)));

        var firstRequest = new CashCloseRequest(
                new BigDecimal("70.00"), List.of(), new BigDecimal("20.00"),
                "retirada cierre", List.of(), operationId, firstAttemptId, null, null);
        var first = fixture.service.close(
                fixture.terminal.getId(), firstRequest, salesAuthentication(fixture.user));
        var firstReplay = fixture.service.close(
                fixture.terminal.getId(), firstRequest, salesAuthentication(fixture.user));
        var secondRequest = new CashCloseRequest(
                new BigDecimal("80.00"), List.of(), new BigDecimal("20.00"),
                "retirada cierre", List.of(), operationId, secondAttemptId, null, null);
        var second = fixture.service.close(
                fixture.terminal.getId(), secondRequest, salesAuthentication(fixture.user));
        var secondReplay = fixture.service.close(
                fixture.terminal.getId(), secondRequest, salesAuthentication(fixture.user));
        var recovered = fixture.service.closeOperation(
                fixture.terminal.getId(), operationId, salesAuthentication(fixture.user));

        assertThat(first.status()).isEqualTo(CashSessionStatus.ABIERTA);
        assertThat(firstReplay).isEqualTo(first);
        assertThat(second.status()).isEqualTo(CashSessionStatus.CERRADA);
        assertThat(secondReplay).isEqualTo(second);
        assertThat(session.getAttempts()).hasSize(2);
        assertThat(recovered.status()).isEqualTo(CashCloseOperationStatus.CERRADA);
        assertThat(recovered.latestReconciliationAttemptId()).isEqualTo(secondAttemptId);
        assertThat(recovered.result()).isEqualTo(second);
        verify(fixture.movements, times(1)).save(any(CashMovement.class));
        verify(fixture.audit, times(2)).record(
                eq("CASH_SESSION_CLOSE_ATTEMPT"), eq(AuditResult.EXITO), any());
    }

    @Test
    void rejectsReusingAnAttemptIdWithDifferentDeclaredCash() {
        var fixture = serviceFixture();
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("100.00"));
        var operationId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        var storedOperation = new AtomicReference<CashCloseOperation>();
        when(fixture.sessions.findByTerminalIdAndStatus(
                fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.sessions.findById(session.getId())).thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());
        when(fixture.closeOperations.findById(operationId))
                .thenAnswer(ignored -> Optional.ofNullable(storedOperation.get()));
        when(fixture.closeOperations.saveAndFlush(any(CashCloseOperation.class)))
                .thenAnswer(invocation -> {
                    var operation = invocation.getArgument(0, CashCloseOperation.class);
                    storedOperation.set(operation);
                    return operation;
                });
        when(fixture.reconciliationAttempts
                .findByCloseOperationIdAndIdempotencyKey(operationId, attemptId))
                .thenAnswer(ignored -> session.getAttempts().stream().findFirst());

        fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(
                        new BigDecimal("70.00"), List.of(), BigDecimal.ZERO, null,
                        List.of(), operationId, attemptId, null, null),
                salesAuthentication(fixture.user));

        assertThatThrownBy(() -> fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(
                        new BigDecimal("75.00"), List.of(), BigDecimal.ZERO, null,
                        List.of(), operationId, attemptId, null, null),
                salesAuthentication(fixture.user)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("arqueo pertenece a otra solicitud");
        assertThat(session.getAttempts()).hasSize(1);
    }

    @Test
    void closeUsesConfiguredPolicyAndAuditsOperatorAndAuthorizer() {
        var fixture = serviceFixture();
        var manager = user(fixture.store, "MANAGER", new Role(fixture.store, "MANAGER"));
        var authentication = salesAuthentication(fixture.user);
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("100.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());
        when(fixture.operationSecurity.authorize(
                SaleOperationCode.CLOSE_CASH_SESSION,
                "manager",
                "secret",
                authentication))
                .thenReturn(new Authorization(fixture.user, manager, true));

        fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(
                        new BigDecimal("80.00"),
                        List.of(),
                        new BigDecimal("20.00"),
                        "retirada cierre",
                        List.of(new CashDenominationCommand(new BigDecimal("20.00"), 1)),
                        "manager",
                        "secret"),
                authentication);

        var movement = ArgumentCaptor.forClass(CashMovement.class);
        verify(fixture.movements).save(movement.capture());
        assertThat(movement.getValue().getUserId()).isEqualTo(fixture.user.getId());
        assertThat(movement.getValue().getAuthorizerUserId()).isEqualTo(manager.getId());
        verify(fixture.operationSecurity).authorize(
                SaleOperationCode.CLOSE_CASH_SESSION,
                "manager",
                "secret",
                authentication);
        @SuppressWarnings("rawtypes")
        var details = ArgumentCaptor.forClass(Map.class);
        verify(fixture.audit).record(
                eq("CASH_SESSION_CLOSE_ATTEMPT"),
                eq(AuditResult.EXITO),
                details.capture());
        assertThat(details.getValue())
                .containsEntry("operatorId", fixture.user.getId().toString())
                .containsEntry("authorizerId", manager.getId().toString())
                .containsEntry("delegated", true)
                .containsEntry("closed", true);
        verify(fixture.controlAlerts).detectCashSessionDiscrepancy(
                eq(session.getId()),
                eq(fixture.store.getId()),
                eq(fixture.terminal.getId()),
                eq(new BigDecimal("80.00")),
                eq(new BigDecimal("80.00")),
                eq(new BigDecimal("0.00")),
                eq(new BigDecimal("0.00")),
                eq(1),
                eq(true),
                eq(manager.getId()),
                eq(manager.getUserName()),
                eq(true),
                eq(authentication));
    }

    @Test
    void closeRequiresBreakdownWhenConfigured() {
        var fixture = serviceFixture();
        var config = new CashStoreConfig(fixture.store.getId());
        ReflectionTestUtils.setField(config, "requireClosingBreakdown", true);
        when(fixture.configs.findById(fixture.store.getId())).thenReturn(Optional.of(config));
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW, new BigDecimal("100.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        assertThatThrownBy(() -> fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(new BigDecimal("100.00"), List.of(), BigDecimal.ZERO, null, List.of()),
                salesAuthentication(fixture.user)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("desglose de denominaciones");
    }

    @Test
    void closingOnNextDateMarksSessionAsLateClosing() {
        var fixture = serviceFixture(Instant.parse("2026-06-26T00:30:00Z"));
        var session = CashSession.open(
                fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(),
                Instant.parse("2026-06-25T23:30:00Z"), new BigDecimal("100.00"));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());

        fixture.service.close(
                fixture.terminal.getId(),
                new CashCloseRequest(new BigDecimal("100.00"), List.of(), BigDecimal.ZERO, null, List.of()),
                salesAuthentication(fixture.user));

        assertThat(session.isLateClosing()).isTrue();
    }

    private CashSession openSession() {
        return CashSession.open(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-06-25T09:00:00Z"),
                new BigDecimal("50.004"));
    }

    @Test
    void openingDebtWithdrawalPreservesCashPolicyBreakdownBalanceAndDocumentLink() {
        var fixture = serviceFixture();
        var session = CashSession.open(fixture.store.getId(), fixture.terminal.getId(), fixture.user.getId(), NOW,
                new BigDecimal("40.00"));
        var config = new CashStoreConfig(fixture.store.getId());
        config.update(BigDecimal.ZERO, false, true, false, true);
        when(fixture.configs.findById(fixture.store.getId())).thenReturn(Optional.of(config));
        when(fixture.sessions.findByTerminalIdAndStatus(fixture.terminal.getId(), CashSessionStatus.ABIERTA))
                .thenReturn(Optional.of(session));
        when(fixture.movements.findAllBySesionCajaId(session.getId())).thenReturn(List.of());
        var auth = salesAuthentication(fixture.user);
        UUID document = UUID.randomUUID(), payment = UUID.randomUUID();
        assertThatThrownBy(() -> fixture.service.withdrawalForOpeningDebt(fixture.terminal.getId(),
                new CashWithdrawalRequest(new BigDecimal("10"), "Debt", List.of(), true, "manager", "secret"),
                auth, document, payment)).hasMessageContaining("desglose");
        assertThatThrownBy(() -> fixture.service.withdrawalForOpeningDebt(fixture.terminal.getId(),
                new CashWithdrawalRequest(new BigDecimal("50"), "Debt",
                        List.of(new CashDenominationCommand(new BigDecimal("50"), 1)), true, "manager", "secret"),
                auth, document, payment)).hasMessageContaining("withdrawal_exceeds_available_cash");
        when(fixture.operationSecurity.authorize(SaleOperationCode.CASH_MOVEMENT, "manager", "wrong", auth))
                .thenThrow(new IllegalArgumentException("Contrasena incorrecta"));
        var denominations = List.of(new CashDenominationCommand(new BigDecimal("10"), 1));
        assertThatThrownBy(() -> fixture.service.withdrawalForOpeningDebt(fixture.terminal.getId(),
                new CashWithdrawalRequest(new BigDecimal("10"), "Debt", denominations, true, "manager", "wrong"),
                auth, document, payment)).hasMessageContaining("Contrasena");
        verify(fixture.movements, never()).save(any(CashMovement.class));
        fixture.service.withdrawalForOpeningDebt(fixture.terminal.getId(),
                new CashWithdrawalRequest(new BigDecimal("10"), "Debt", denominations, true, "manager", "secret"),
                auth, document, payment);
        var saved = ArgumentCaptor.forClass(CashMovement.class);
        verify(fixture.movements).save(saved.capture());
        assertThat(saved.getValue().getDocumentId()).isEqualTo(document);
        assertThat(saved.getValue().getDocumentoPagoId()).isEqualTo(payment);
        assertThat(saved.getValue().getType()).isEqualTo(CashMovementType.RETIRADA);
        assertThat(saved.getValue().totalDenominations()).isEqualByComparingTo("10");
        verify(fixture.operationSecurity, times(2)).authorize(SaleOperationCode.CASH_MOVEMENT, "manager", "secret", auth);
    }

    private static ServiceFixture serviceFixture() {
        return serviceFixture(NOW);
    }

    private static ServiceFixture serviceFixture(Instant now) {
        var store = store("001");
        var user = user(store, "SELLER", salesRole(store));
        var terminal = new Terminal(store, "TPV 1", TerminalType.TERMINAL_VENTA, "hash");
        var sessions = mock(CashSessionRepository.class);
        var movements = mock(CashMovementRepository.class);
        var closeOperations = mock(CashCloseOperationRepository.class);
        var reconciliationAttempts = mock(CashReconciliationAttemptRepository.class);
        var configs = mock(CashStoreConfigRepository.class);
        var terminals = mock(TerminalRepository.class);
        var organization = mock(CurrentOrganization.class);
        var users = mock(UserAccountRepository.class);
        var passwordEncoder = mock(PasswordEncoder.class);
        var operationSecurity = mock(SaleOperationSecurityService.class);
        var syncOutbox = mock(SyncOutboxService.class);
        var audit = mock(AuditService.class);
        var controlAlerts = mock(ControlAlertDetectionService.class);
        when(terminals.findByIdAndTiendaId(terminal.getId(), store.getId())).thenReturn(Optional.of(terminal));
        when(terminals.findForCashSessionPreparation(terminal.getId(), store.getId()))
                .thenReturn(Optional.of(terminal));
        when(organization.currentStore()).thenReturn(store);
        when(organization.currentUser(any())).thenReturn(user);
        when(configs.findById(store.getId())).thenReturn(Optional.of(new CashStoreConfig(store.getId())));
        when(sessions.save(any(CashSession.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(movements.save(any(CashMovement.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(closeOperations.saveAndFlush(any(CashCloseOperation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(closeOperations.save(any(CashCloseOperation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(operationSecurity.authorize(any(SaleOperationCode.class), any(), any(), any()))
                .thenReturn(new Authorization(user, user, false));
        var permissions = new CashPermissionService(users, passwordEncoder, organization);
        var calculator = new CashAmountCalculator(sessions, movements);
        var service = new CashSessionService(
                sessions, movements, closeOperations, reconciliationAttempts,
                configs, terminals, organization, permissions, operationSecurity,
                calculator, syncOutbox, audit, controlAlerts, Clock.fixed(now, ZoneOffset.UTC));
        return new ServiceFixture(
                service, sessions, movements, closeOperations, reconciliationAttempts,
                configs, terminals, organization, users, passwordEncoder,
                operationSecurity, syncOutbox, audit, controlAlerts, store, user, terminal);
    }

    private static CashSession closedSession(UUID storeId, UUID terminalId, UUID userId, String retainedFund) {
        var session = CashSession.open(storeId, terminalId, userId, NOW.minusSeconds(3600), new BigDecimal("10.00"));
        session.close(
                userId, NOW.minusSeconds(1800), new BigDecimal("120.00"),
                new BigDecimal(retainedFund), BigDecimal.ZERO);
        return session;
    }

    private static UsernamePasswordAuthenticationToken salesAuthentication(UserAccount user) {
        return new UsernamePasswordAuthenticationToken(
                user, "token", List.of(new SimpleGrantedAuthority(CorePermissionBootstrap.VENTA)));
    }

    private static UsernamePasswordAuthenticationToken accountingAuthentication(UserAccount user) {
        return new UsernamePasswordAuthenticationToken(
                user, "token", List.of(new SimpleGrantedAuthority(CorePermissionBootstrap.GESTION_CUENTAS)));
    }

    private static UsernamePasswordAuthenticationToken salesAndAccountingAuthentication(UserAccount user) {
        return new UsernamePasswordAuthenticationToken(
                user, "token", List.of(
                        new SimpleGrantedAuthority(CorePermissionBootstrap.VENTA),
                        new SimpleGrantedAuthority(CorePermissionBootstrap.GESTION_CUENTAS)));
    }

    private static Role salesRole(Store store) {
        var role = new Role(store, "SELLER");
        role.conceder(new Permission(CorePermissionBootstrap.VENTA, "sales", "DOCUMENTS"));
        return role;
    }

    private static UserAccount user(Store store, String name, Role role) {
        return new UserAccount(store, name, "hash-" + name, role);
    }

    private static Store store(String code) {
        var address = Map.of(
                "linea1", "Calle 1", "ciudad", "Las Palmas",
                "codigoPostal", "35001", "provincia", "Las Palmas", "pais", "ES");
        return new Store(
                new Company("B00000000", "Company", address),
                code, "Store", address, UUID.randomUUID().toString(),
                "Atlantic/Canary", "EUR", "es-ES");
    }

    private record ServiceFixture(
            CashSessionService service,
            CashSessionRepository sessions,
            CashMovementRepository movements,
             CashCloseOperationRepository closeOperations,
             CashReconciliationAttemptRepository reconciliationAttempts,
            CashStoreConfigRepository configs,
            TerminalRepository terminals,
            CurrentOrganization organization,
            UserAccountRepository users,
            PasswordEncoder passwordEncoder,
            SaleOperationSecurityService operationSecurity,
            SyncOutboxService syncOutbox,
            AuditService audit,
            ControlAlertDetectionService controlAlerts,
            Store store,
            UserAccount user,
            Terminal terminal) {
    }
}
