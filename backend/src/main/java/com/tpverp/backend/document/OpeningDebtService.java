package com.tpverp.backend.document;

import com.tpverp.backend.organization.CurrentOrganization;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tpverp.backend.cash.CashDenominationCommand;
import com.tpverp.backend.cash.CashSessionService;
import com.tpverp.backend.cash.CashWithdrawalRequest;
import com.tpverp.backend.terminal.CurrentTerminal;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Operational settlement only. Never delegates to sales, loyalty, tax or stock services. */
@Service
public class OpeningDebtService {
    private final OpeningDebtRepository debts;
    private final PaymentMethodRepository methods;
    private final CurrentOrganization organization;
    private final CurrentTerminal terminals;
    private final Clock clock;
    private final CashSessionService cash;

    public OpeningDebtService(OpeningDebtRepository debts, PaymentMethodRepository methods,
            CurrentOrganization organization, CurrentTerminal terminals, Clock clock, CashSessionService cash) {
        this.debts = debts; this.methods = methods; this.organization = organization;
        this.terminals = terminals; this.clock = clock;
        this.cash = cash;
    }

    public record PaymentRequest(UUID requestId, UUID methodId, BigDecimal amount,
            String reference, LocalDate transferDate, List<CashDenominationCommand> denominations,
            String authorizerUsername,
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String authorizerPassword) {
        public PaymentRequest(UUID requestId, UUID methodId, BigDecimal amount, String reference, LocalDate transferDate) {
            this(requestId, methodId, amount, reference, transferDate, null, null, null);
        }
        @Override public String toString() {
            return "PaymentRequest[requestId=" + requestId + ", methodId=" + methodId
                    + ", amount=" + amount + ", authorizerPassword=<redacted>]";
        }
    }
    public record PaymentResult(UUID paymentId, OpeningDebtRepository.Debt debt) {}

    @Transactional(readOnly = true)
    public List<PaymentMethodController.PaymentMethodView> paymentMethods(boolean supplier, Authentication auth) {
        authorize(auth, supplier, true);
        return methods.findAllByEmpresaIdOrderByNombre(organization.currentCompany().getId()).stream()
                .filter(PaymentMethod::isActivo).filter(method -> method.isCash() || method.isTransfer())
                .map(PaymentMethodController.PaymentMethodView::from).toList();
    }

    @Transactional(readOnly = true)
    public List<OpeningDebtRepository.Debt> list(boolean supplier, int offset, int limit, Authentication auth) {
        return list(supplier, null, offset, limit, auth);
    }

    @Transactional(readOnly = true)
    public List<OpeningDebtRepository.Debt> list(boolean supplier, UUID partyId, int offset, int limit, Authentication auth) {
        authorize(auth, supplier, false);
        if (offset < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("DEBT_PAGE_INVALID");
        return debts.list(organization.currentStore().getId(), organization.currentCompany().getId(), supplier, partyId, offset, limit);
    }

    @Transactional
    public PaymentResult pay(boolean supplier, UUID documentId, PaymentRequest input, Authentication auth) {
        return pay(supplier, documentId, null, input, auth);
    }

    @Transactional
    public PaymentResult pay(boolean supplier, UUID documentId, UUID partyId, PaymentRequest input, Authentication auth) {
        authorize(auth, supplier, true);
        PaymentRequest request = validated(input);
        UUID store = organization.currentStore().getId(), company = organization.currentCompany().getId();
        UUID operator = organization.currentUser(auth).getId();
        debts.lockRequest(request.requestId());
        var debt = debts.lockDebt(documentId, store, company, supplier)
                .orElseThrow(() -> new IllegalArgumentException("DEBT_NOT_FOUND"));
        // Validate the card context even for idempotent retries, before returning debt or payment data.
        if (partyId != null && !partyId.equals(debt.partyId()))
            throw new IllegalArgumentException("DEBT_NOT_FOUND");
        var previous = debts.payment(request.requestId());
        if (previous.isPresent()) {
            var payment = previous.orElseThrow();
            if (!payment.documentId().equals(documentId) || !payment.methodId().equals(request.methodId())
                    || payment.amount().compareTo(request.amount()) != 0
                    || !Objects.equals(payment.reference(), request.reference())
                    || !Objects.equals(payment.transferDate(), request.transferDate()))
                throw new IllegalStateException("DEBT_PAYMENT_REQUEST_CONFLICT");
            return new PaymentResult(payment.id(), debt);
        }
        if (!Set.of("PENDIENTE", "PARCIAL").contains(debt.status())
                || debt.outstanding().compareTo(request.amount()) < 0)
            throw new IllegalStateException("DEBT_PAYMENT_EXCEEDS_OUTSTANDING");
        PaymentMethod method = methods.findByIdAndEmpresaId(request.methodId(), company)
                .filter(PaymentMethod::isActivo).orElseThrow(() -> new IllegalArgumentException("DEBT_PAYMENT_METHOD_INVALID"));
        // Card integration, vouchers and member balance need their own contracts; never simulate them here.
        if (!method.isCash() && !method.isTransfer()) throw new IllegalArgumentException("DEBT_PAYMENT_METHOD_UNSUPPORTED");
        if (method.isRequiereReferencia() && request.reference() == null)
            throw new IllegalArgumentException("DEBT_PAYMENT_REFERENCE_REQUIRED");
        if (method.isTransfer() && (request.reference() == null || request.transferDate() == null))
            throw new IllegalArgumentException("DEBT_TRANSFER_EVIDENCE_REQUIRED");
        if (method.isCash() && request.transferDate() != null) throw new IllegalArgumentException("DEBT_TRANSFER_DATE_INVALID");
        if (method.isTransfer() && request.transferDate().isAfter(LocalDate.now(clock.withZone(
                ZoneId.of(organization.currentStore().getTimezone())))))
            throw new IllegalArgumentException("message.payment.transfer_date_cannot_be_future");
        UUID terminal = terminals.terminalId(auth), cashSession = null;
        if (method.isCash()) {
            debts.lockCashClose(terminal);
            cashSession = debts.lockOpenCashSession(terminal, store)
                    .orElseThrow(() -> new IllegalStateException("DEBT_CASH_SESSION_REQUIRED"));
        }
        UUID paymentId = debts.insertPayment(debt, request.methodId(), request, operator,
                terminal, store, supplier ? null : cashSession, Instant.now(clock));
        if (supplier && cashSession != null) {
            cash.withdrawalForOpeningDebt(terminal, new CashWithdrawalRequest(request.amount(),
                    "Pago deuda de apertura", request.denominations(), true,
                    request.authorizerUsername(), request.authorizerPassword()), auth, documentId, paymentId);
        }
        return new PaymentResult(paymentId, debts.detail(documentId, store, company, supplier).orElseThrow());
    }

    static PaymentRequest validated(PaymentRequest input) {
        if (input == null || input.requestId() == null || input.methodId() == null || input.amount() == null)
            throw new IllegalArgumentException("DEBT_PAYMENT_REQUIRED");
        BigDecimal amount;
        try { amount = input.amount().setScale(2, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException e) { throw new IllegalArgumentException("DEBT_PAYMENT_PRECISION_INVALID"); }
        if (amount.signum() <= 0 || amount.precision() > 19) throw new IllegalArgumentException("DEBT_PAYMENT_AMOUNT_INVALID");
        String reference = input.reference() == null || input.reference().isBlank() ? null : input.reference().trim();
        if (reference != null && reference.length() > 128) throw new IllegalArgumentException("DEBT_PAYMENT_REFERENCE_INVALID");
        return new PaymentRequest(input.requestId(), input.methodId(), amount, reference, input.transferDate(),
                input.denominations(), input.authorizerUsername(), input.authorizerPassword());
    }
    static void authorize(Authentication auth, boolean supplier, boolean payment) {
        if (auth == null || !auth.isAuthenticated()) throw new AccessDeniedException("DEBT_ACCESS_DENIED");
        boolean admin = auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
        String permission = payment ? "CUSTOMER_RECEIVABLES_PAY" : "CUSTOMER_RECEIVABLES_READ";
        if (!admin && (supplier || auth.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals(permission))))
            throw new AccessDeniedException("DEBT_ACCESS_DENIED");
    }
}
