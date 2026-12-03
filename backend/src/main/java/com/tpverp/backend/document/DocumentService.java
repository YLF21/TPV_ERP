package com.tpverp.backend.document;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import com.tpverp.backend.cash.CashPaymentRecorder;
import com.tpverp.backend.audit.AuditResult;
import com.tpverp.backend.audit.AuditService;
import com.tpverp.backend.catalog.DiscountType;
import com.tpverp.backend.catalog.Product;
import com.tpverp.backend.catalog.ProductQuantityPolicy;
import com.tpverp.backend.catalog.ProductRepository;
import com.tpverp.backend.catalog.ProductType;
import com.tpverp.backend.control.ControlAlertDetectionService;
import com.tpverp.backend.inventory.StockSettingsService;
import com.tpverp.backend.document.template.DocumentTemplateType;
import com.tpverp.backend.document.template.TicketJasperRenderer;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.party.CustomerRepository;
import com.tpverp.backend.party.MemberLoyaltyService;
import com.tpverp.backend.promotion.Promotion;
import com.tpverp.backend.promotion.AuthoritativePromotionPricing;
import com.tpverp.backend.promotion.CouponRejectReason;
import com.tpverp.backend.promotion.PromotionCatalogGateway;
import com.tpverp.backend.promotion.PromotionCustomerSegment;
import com.tpverp.backend.promotion.PromotionEngine;
import com.tpverp.backend.promotion.PromotionEvaluationLine;
import com.tpverp.backend.promotion.PromotionEvaluationRequest;
import com.tpverp.backend.promotion.PromotionRepository;
import com.tpverp.backend.promotion.PromotionScope;
import com.tpverp.backend.promotion.PromotionStatus;
import com.tpverp.backend.promotion.PromotionTarget;
import com.tpverp.backend.promotion.PromotionTargetRepository;
import com.tpverp.backend.promotion.PromotionTargetType;
import com.tpverp.backend.promotion.PromotionType;
import com.tpverp.backend.promotion.PromotionalCouponBenefitType;
import com.tpverp.backend.promotion.PromotionalCouponService;
import com.tpverp.backend.security.application.PermissionChecks;
import com.tpverp.backend.security.application.CorePermissionBootstrap;
import com.tpverp.backend.security.sales.SaleOperationCode;
import com.tpverp.backend.security.sales.SaleOperationSecurityService;
import com.tpverp.backend.sync.SyncOperation;
import com.tpverp.backend.terminal.CurrentTerminal;
import com.tpverp.backend.terminal.PaymentCardMode;
import com.tpverp.backend.terminal.PaymentTerminalOperationStatus;
import com.tpverp.backend.terminal.PaymentTerminalProvider;
import com.tpverp.backend.terminal.PaymentTerminalRefundLineSelection;
import com.tpverp.backend.terminal.StorePaymentConfiguration;
import com.tpverp.backend.terminal.StorePaymentConfigurationRepository;
import com.tpverp.backend.terminal.TerminalPaymentConfigurationRepository;
import com.tpverp.backend.verifactu.FiscalQrImageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DocumentService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentService.class);

    private static final EnumSet<CommercialDocumentType> DELIVERY_NOTES = EnumSet.of(
            CommercialDocumentType.ALBARAN_VENTA);
    private static final EnumSet<CommercialDocumentType> SALES_DELIVERY_NOTES = EnumSet.of(
            CommercialDocumentType.ALBARAN_VENTA);
    private static final EnumSet<CommercialDocumentType> INVOICES = EnumSet.of(
            CommercialDocumentType.FACTURA_VENTA, CommercialDocumentType.RECTIFICATIVA_VENTA);
    private static final EnumSet<CommercialDocumentType> SALES_INVOICES = EnumSet.of(
            CommercialDocumentType.FACTURA_VENTA, CommercialDocumentType.RECTIFICATIVA_VENTA);
    private static final EnumSet<CommercialDocumentType> PROMOTION_SALES_DOCUMENTS = EnumSet.of(
            CommercialDocumentType.TICKET,
            CommercialDocumentType.FACTURA_VENTA,
            CommercialDocumentType.ALBARAN_VENTA);
    private static final String MEMBER_BALANCE_METHOD = "SALDO_MIEMBRO";
    private static final String RETURN_CREDIT_METHOD = "CREDITO_DEVOLUCION";
    private static final String VOUCHER_METHOD = "VALE";

    private final CommercialDocumentRepository documents;
    private final DocumentCounterRepository counters;
    private final PaymentMethodRepository paymentMethods;
    private final DocumentRelationRepository relations;
    private final CustomerReceivablePaymentReservationRepository receivablePaymentReservations;
    private final StockDocumentGateway stockGateway;
    private final CurrentOrganization organization;
    private final CustomerRepository customers;
    private final ProductRepository products;
    private final DocumentFiscalIntegration fiscalIntegration;
    private final VoucherService vouchers;
    private final CurrentTerminal currentTerminal;
    private final StorePaymentConfigurationRepository storePaymentConfigurations;
    private final TerminalPaymentConfigurationRepository terminalPaymentConfigurations;
    private final CashPaymentRecorder cashPayments;
    private final MemberLoyaltyService memberLoyalty;
    private final DocumentSyncPublisher documentSync;
    private final PromotionRepository promotions;
    private final PromotionTargetRepository promotionTargets;
    private final PromotionEngine promotionEngine;
    private final PromotionalCouponService promotionalCoupons;
    private final AuthoritativePromotionPricing promotionPricing;
    private final PromotionCatalogGateway promotionCatalog;
    private final StockSettingsService stockSettings;
    private final ControlAlertDetectionService controlAlerts;
    private final DocumentOperationalEventRecorder operationalEvents;
    private final TicketCancellationOperationRepository ticketCancellations;
    private final SaleOperationSecurityService saleOperationSecurity;
    private final DocumentSerialNumberGuard serialNumberGuard;
    private final Clock clock;
    private AuditService audit;
    private InvoicePresentationSnapshotFactory invoicePrintSnapshots;
    private SalesInvoiceRectificationRepository salesInvoiceRectifications;
    private TicketJasperRenderer ticketJasperRenderer;
    private com.tpverp.backend.supervision.PrintFailureReporter printFailures;

    @org.springframework.beans.factory.annotation.Autowired
    void setPrintFailureReporter(com.tpverp.backend.supervision.PrintFailureReporter printFailures) {
        this.printFailures = printFailures;
    }
    private DocumentFiscalQrService fiscalQr;
    private FiscalQrImageService fiscalQrImages;

    public DocumentService(
            CommercialDocumentRepository documents,
            DocumentCounterRepository counters,
            PaymentMethodRepository paymentMethods,
            DocumentRelationRepository relations,
            CustomerReceivablePaymentReservationRepository receivablePaymentReservations,
            StockDocumentGateway stockGateway,
            CurrentOrganization organization,
            CustomerRepository customers,
            ProductRepository products,
            DocumentFiscalIntegration fiscalIntegration,
            VoucherService vouchers,
            CurrentTerminal currentTerminal,
            StorePaymentConfigurationRepository storePaymentConfigurations,
            TerminalPaymentConfigurationRepository terminalPaymentConfigurations,
            CashPaymentRecorder cashPayments,
            MemberLoyaltyService memberLoyalty,
            DocumentSyncPublisher documentSync,
            PromotionRepository promotions,
            PromotionTargetRepository promotionTargets,
            PromotionEngine promotionEngine,
            PromotionalCouponService promotionalCoupons,
            AuthoritativePromotionPricing promotionPricing,
            PromotionCatalogGateway promotionCatalog,
            StockSettingsService stockSettings,
            ControlAlertDetectionService controlAlerts,
            DocumentOperationalEventRecorder operationalEvents,
            TicketCancellationOperationRepository ticketCancellations,
            SaleOperationSecurityService saleOperationSecurity,
            Clock clock) {
        this.documents = documents;
        this.counters = counters;
        this.paymentMethods = paymentMethods;
        this.relations = relations;
        this.receivablePaymentReservations = receivablePaymentReservations;
        this.stockGateway = stockGateway;
        this.organization = organization;
        this.customers = customers;
        this.products = products;
        this.fiscalIntegration = fiscalIntegration;
        this.vouchers = vouchers;
        this.currentTerminal = currentTerminal;
        this.storePaymentConfigurations = storePaymentConfigurations;
        this.terminalPaymentConfigurations = terminalPaymentConfigurations;
        this.cashPayments = cashPayments;
        this.memberLoyalty = memberLoyalty;
        this.documentSync = documentSync;
        this.promotions = promotions;
        this.promotionTargets = promotionTargets;
        this.promotionEngine = promotionEngine;
        this.promotionalCoupons = promotionalCoupons;
        this.promotionPricing = promotionPricing;
        this.promotionCatalog = promotionCatalog;
        this.stockSettings = stockSettings;
        this.controlAlerts = controlAlerts;
        this.operationalEvents = operationalEvents;
        this.ticketCancellations = ticketCancellations;
        this.saleOperationSecurity = saleOperationSecurity;
        this.serialNumberGuard = new DocumentSerialNumberGuard(documents, products);
        this.clock = clock;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setAuditService(AuditService audit) {
        this.audit = audit;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTicketJasperRenderer(TicketJasperRenderer ticketJasperRenderer) {
        this.ticketJasperRenderer = ticketJasperRenderer;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setFiscalQrServices(
            DocumentFiscalQrService fiscalQr,
            FiscalQrImageService fiscalQrImages) {
        this.fiscalQr = fiscalQr;
        this.fiscalQrImages = fiscalQrImages;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setInvoicePrintSnapshots(InvoicePresentationSnapshotFactory invoicePrintSnapshots) {
        this.invoicePrintSnapshots = invoicePrintSnapshots;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setSalesInvoiceRectifications(
            SalesInvoiceRectificationRepository salesInvoiceRectifications) {
        this.salesInvoiceRectifications = salesInvoiceRectifications;
    }

    @Transactional
    public CommercialDocument createDeliveryNote(
            DocumentCommand command, Authentication authentication) {
        requireType(command, DELIVERY_NOTES);
        requireDocumentWritePermission(
                command.tipo(), authentication, CorePermissionBootstrap.DELIVERY_NOTES_WRITE);
        var draft = createDraft(command, authentication);
        applyRequestedLegacyGlobalDiscount(
                draft, resolvedDocumentPercent(command), authentication);
        var saved = documents.save(draft);
        recordCreated(saved);
        return saved;
    }

    @Transactional
    public CommercialDocument createAndConfirmDeliveryNote(
            DocumentCommand command, Authentication authentication) {
        var draft = createDeliveryNote(command, authentication);
        return confirm(draft.getId(), authentication,
                captureManualControlSnapshot(command, draft, 0, 0));
    }

    @Transactional(readOnly = true)
    CommercialDocument quotePendingSale(
            DocumentCommand command, LocalDate dueDate, Authentication authentication) {
        requirePendingSaleType(command);
        var customer = requireActiveCustomer(command.clienteId());
        var context = promotionPricing.customerContext(
                organization.currentCompany().getId(), customer.getId());
        var document = createDraft(command, authentication, context);
        applyDirectPromotions(document, promotionContext(document, context));
        applyDocumentReductions(document, resolvedDocumentPercent(command),
                null, null, authentication, context);
        document.setDueDate(Objects.requireNonNull(dueDate, "dueDate"));
        validatePendingSaleCustomer(document, customer);
        return document;
    }

    void validateSerialNumbersBeforePayment(CommercialDocument document) {
        serialNumberGuard.validate(document, true);
    }

    void validateSerialNumbersBeforePayment(
            CommercialDocument document, List<DocumentLineCommand> frozenLines) {
        serialNumberGuard.validateSnapshot(document, true, frozenLines);
    }

    @Transactional
    CommercialDocument createPendingSale(
            DocumentCommand command,
            LocalDate dueDate,
            List<PaymentCommand> payments,
            Authentication authentication) {
        var document = quotePendingSale(command, dueDate, authentication);
        return completePreparedPendingSale(document, payments, authentication,
                captureManualControlSnapshot(command, document, 0, 0));
    }

    private CommercialDocument completePreparedPendingSale(
            CommercialDocument document,
            List<PaymentCommand> payments,
            Authentication authentication,
            ControlAlertDetectionService.ManualDiscountSnapshot manualControl) {
        var customer = requireActiveCustomer(document.getClienteId());
        var promotions = promotionContext(document);
        var commands = List.copyOf(payments == null ? List.of() : payments);
        requirePositiveUniquePayments(commands);
        requirePaymentTotalAtMost(commands, document.getTotal());
        var terminalId = currentTerminal.terminalId(authentication);
        var resolved = commands.stream()
                .map(payment -> resolvePayment(document, payment, terminalId))
                .toList();
        requirePaymentTotalAtMost(resolved, document.getTotal());
        validatePendingSaleCustomer(document, customer);
        if (!resolved.isEmpty()) {
            appendPayments(document, resolved);
            if (document.getPagos().stream().noneMatch(DocumentPayment::isPrincipal)) {
                throw new IllegalArgumentException("se requiere un pago principal");
            }
        }
        boolean appliesStock = requiresStock(document) || document.isOrigenStock();
        serialNumberGuard.lockAndValidate(document, appliesStock);
        document.confirm(nextNumber(document),
                organization.currentUser(authentication).getId(), Instant.now(clock), false);
        captureInvoicePrintSnapshot(document);
        documents.saveAndFlush(document);
        document.setStockOrigin(appliesStock && stockGateway.confirm(document));
        document.updatePaymentStatus();
        var saved = documents.save(document);
        cashPayments.recordDocumentPayments(terminalId, saved);
        if (!resolved.isEmpty()) {
            memberLoyalty.recordPaidSale(saved, loyaltyAccrual(
                    saved, loyaltyAccrualCommandTotal(resolved)));
        }
        generatePromotionalCoupons(saved, promotions);
        fiscalIntegration.registerAlta(saved, false);
        enqueueConfirmedDocument(saved, terminalId);
        controlAlerts.detectConfirmedDocument(saved, manualControl, terminalId, authentication);
        return saved;
    }

    @Transactional
    CommercialDocument createPendingSaleDraft(
            DocumentCommand command,
            LocalDate dueDate,
            Authentication authentication) {
        requirePendingSaleType(command);
        requireDocumentWritePermission(
                command.tipo(), authentication,
                command.tipo() == CommercialDocumentType.FACTURA_VENTA
                        ? CorePermissionBootstrap.INVOICES_WRITE
                        : CorePermissionBootstrap.DELIVERY_NOTES_WRITE);
        var document = quotePendingSale(command, dueDate, authentication);
        var saved = documents.save(document);
        recordCreated(saved);
        return saved;
    }

    private static void requirePendingSaleType(DocumentCommand command) {
        Objects.requireNonNull(command, "command");
        if (command.tipo() != CommercialDocumentType.ALBARAN_VENTA
                && command.tipo() != CommercialDocumentType.FACTURA_VENTA) {
            throw new IllegalArgumentException("message.document.invalid_pending_sale_type");
        }
    }

    private static void validatePendingSaleCustomer(
            CommercialDocument document,
            com.tpverp.backend.party.Customer customer) {
        if (document.getTipo() == CommercialDocumentType.FACTURA_VENTA
                && !customer.hasCompleteFiscalData()) {
            throw new IllegalStateException(
                    "El cliente no tiene datos fiscales completos");
        }
    }

    private com.tpverp.backend.party.Customer requireActiveCustomer(UUID customerId) {
        var customer = customers.findByIdAndCompanyId(
                        Objects.requireNonNull(customerId, "clienteId"),
                        organization.currentCompany().getId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "message.document.active_customer_not_found"));
        if (!customer.isActive()) {
            throw new IllegalStateException("message.document.customer_inactivo");
        }
        return customer;
    }

    @Transactional(readOnly = true)
    public List<CommercialDocument> listDeliveryNotes() {
        return listDeliveryNotes(true);
    }

    @Transactional(readOnly = true)
    public List<CommercialDocument> listDeliveryNotes(boolean includePurchaseDocuments) {
        return listDeliveryNotes(true, includePurchaseDocuments);
    }

    @Transactional(readOnly = true)
    public List<CommercialDocument> listDeliveryNotes(
            boolean includeSalesDocuments,
            boolean includePurchaseDocuments) {
        return documents.findAllByStoreAndTypesOrderByRecency(
                organization.currentStore().getId(),
                includeSalesDocuments ? SALES_DELIVERY_NOTES : EnumSet.noneOf(CommercialDocumentType.class));
    }

    // Confirms, numbers, and records stock in one transaction.
    @Transactional
    public CommercialDocument confirm(UUID id, Authentication authentication) {
        return confirm(id, authentication, null);
    }

    private CommercialDocument confirm(
            UUID id, Authentication authentication,
            ControlAlertDetectionService.ManualDiscountSnapshot originalManualControl) {
        var document = find(id);
        requireDocumentWritePermission(
                document.getTipo(), authentication, confirmPermission(document.getTipo()));
        var rectification = fiscalIntegration.validateBeforeConfirmation(document);
        var userId = organization.currentUser(authentication).getId();
        validateConfirmation(document);
        // A persisted line discount may come from member pricing. Only the global discount
        // remains unambiguously manual when a draft is confirmed in a later request.
        var manualDiscounts = originalManualControl != null ? originalManualControl
                : ControlAlertDetectionService.ManualDiscountSnapshot.globalOnly(
                        persistedManualDocumentPercent(document));
        PromotionContext promotionContext;
        if (document.getDescuentoGlobal().signum() > 0) {
            promotionContext = applyRequestedLegacyGlobalDiscount(
                    document, document.getDescuentoGlobal(), authentication);
        } else {
            promotionContext = promotionContext(document);
            applyDirectPromotions(document, promotionContext);
        }
        validateInactiveSaleProducts(document);
        // Confirmation resets stockOrigin; this flag must be read first.
        var requiresStock = requiresStock(document) || document.isOrigenStock();
        Instant confirmedAt = Instant.now(clock);
        var terminalId = currentTerminalOrNull(authentication);
        if (document.getTerminalOrigenId() == null) {
            document.assignOriginTerminal(terminalId);
        }
        serialNumberGuard.lockAndValidate(document, requiresStock);
        document.confirm(nextNumber(document), userId, confirmedAt, false);
        captureInvoicePrintSnapshot(document);
        document.setStockOrigin(requiresStock && stockGateway.confirm(document));
        var saved = documents.save(document);
        operationalEvents.record(saved, DocumentOperationalEventType.CONFIRMADO,
                userId, terminalId, confirmedAt);
        if (rectification != null) {
            var original = find(rectification.getOriginalDocumentId());
            operationalEvents.record(original, DocumentOperationalEventType.RECTIFICADO,
                    userId, terminalId, confirmedAt,
                    Map.of("documentoRelacionadoId", saved.getId().toString()));
        }
        generatePromotionalCoupons(saved, promotionContext);
        fiscalIntegration.registerAlta(saved, false);
        enqueueConfirmedDocument(saved, terminalId);
        controlAlerts.detectConfirmedDocument(saved, manualDiscounts, terminalId, authentication);
        return saved;
    }

    // Creates and confirms the ticket in one transaction.
    @Transactional(readOnly = true)
    public CommercialDocument quoteTicket(
            DocumentCommand command,
            Authentication authentication) {
        return quoteTicket(command, null, authentication);
    }

    @Transactional(readOnly = true)
    public CommercialDocument quoteTicket(
            DocumentCommand command,
            String promotionalCouponCode,
            Authentication authentication) {
        return quoteTicket(command, promotionalCouponCode, null, authentication);
    }

    @Transactional(readOnly = true)
    public CommercialDocument quoteTicket(
            DocumentCommand command,
            String promotionalCouponCode,
            BigDecimal checkoutDiscountAmount,
            Authentication authentication) {
        return quoteTicket(command, promotionalCouponCode, checkoutDiscountAmount,
                null, authentication);
    }

    @Transactional(readOnly = true)
    public CommercialDocument quoteTicket(
            DocumentCommand command,
            String promotionalCouponCode,
            BigDecimal checkoutDiscountAmount,
            BigDecimal memberBalanceAmount,
            Authentication authentication) {
        return quoteTicket(command, promotionalCouponCode, checkoutDiscountAmount,
                memberBalanceAmount, null, authentication);
    }

    @Transactional(readOnly = true)
    public CommercialDocument quoteTicket(
            DocumentCommand command,
            String promotionalCouponCode,
            BigDecimal checkoutDiscountAmount,
            BigDecimal memberBalanceAmount,
            BigDecimal documentDiscountPercent,
            Authentication authentication) {
        if (command.tipo() != CommercialDocumentType.TICKET) {
            throw new IllegalArgumentException("message.document.invalid_ticket_type");
        }
        var customer = pricingCustomer(command);
        var ticket = createDraft(command, authentication, customer);
        applyDirectPromotions(ticket, promotionContext(ticket, customer));
        applyPromotionalCouponPreview(
                ticket, customer, promotionalCouponCode, authentication);
        applyDocumentReductions(ticket,
                resolvedDocumentPercent(command, documentDiscountPercent),
                memberBalanceAmount, checkoutDiscountAmount, authentication, customer, false);
        validateInactiveSaleProducts(ticket);
        return ticket;
    }

    // Creates and confirms the ticket in one transaction.
    @Transactional
    public CommercialDocument createTicket(
            DocumentCommand command,
            List<PaymentCommand> payments,
            Authentication authentication) {
        return createTicket(command, payments, null, authentication);
    }

    @Transactional
    public CommercialDocument createTicket(
            DocumentCommand command,
            List<PaymentCommand> payments,
            String promotionalCouponCode,
            Authentication authentication) {
        return createTicket(command, payments, promotionalCouponCode, null, authentication);
    }

    @Transactional
    public CommercialDocument createTicket(
            DocumentCommand command,
            List<PaymentCommand> payments,
            String promotionalCouponCode,
            BigDecimal checkoutDiscountAmount,
            Authentication authentication) {
        return createTicket(command, payments, promotionalCouponCode,
                checkoutDiscountAmount, null, authentication);
    }

    @Transactional
    public CommercialDocument createTicket(
            DocumentCommand command,
            List<PaymentCommand> payments,
            String promotionalCouponCode,
            BigDecimal checkoutDiscountAmount,
            BigDecimal memberBalanceAmount,
            Authentication authentication) {
        return createTicket(command, payments, promotionalCouponCode,
                checkoutDiscountAmount, memberBalanceAmount, null, authentication);
    }

    @Transactional
    public CommercialDocument createTicket(
            DocumentCommand command,
            List<PaymentCommand> payments,
            String promotionalCouponCode,
            BigDecimal checkoutDiscountAmount,
            BigDecimal memberBalanceAmount,
            BigDecimal documentDiscountPercent,
            Authentication authentication) {
        if (command.tipo() != CommercialDocumentType.TICKET) {
            throw new IllegalArgumentException("message.document.invalid_ticket_type");
        }
        var customer = pricingCustomer(command);
        var ticket = createDraft(command, authentication, customer);
        var manualDiscounts = captureManualControlSnapshot(command, ticket,
                resolvedDocumentPercent(command, documentDiscountPercent), 0, 0);
        var promotionContext = promotionContext(ticket, customer);
        applyDirectPromotions(ticket, promotionContext);
        if (hasText(promotionalCouponCode)) {
            // A redeemed amount coupon may create a replacement coupon whose source document
            // is this ticket. Persist the draft first so every FK remains valid on flush.
            documents.saveAndFlush(ticket);
            applyPromotionalCouponRedemption(
                    ticket, customer, promotionalCouponCode, authentication);
        }
        applyDocumentReductions(ticket,
                resolvedDocumentPercent(command, documentDiscountPercent),
                memberBalanceAmount, checkoutDiscountAmount, authentication, customer);
        validateInactiveSaleProducts(ticket);
        if (ticket.getTotal().signum() > 0) {
            requirePaymentsPresent(payments);
            requirePaymentTotal(payments, ticket.getTotal(), "los pagos deben cuadrar con el total del ticket");
        } else if (payments != null && !payments.isEmpty()) {
            throw new IllegalArgumentException("un ticket sin importe a cobrar no admite pagos entrantes");
        }
        var terminalId = currentTerminal.terminalId(authentication);
        ticket.assignOriginTerminal(terminalId);
        serialNumberGuard.lockAndValidate(ticket, true);
        ticket.confirm(
                nextNumber(ticket),
                organization.currentUser(authentication).getId(),
                Instant.now(clock),
                false);
        captureInvoicePrintSnapshot(ticket);
        // Loyalty payment movements (including CREDITO_DEVOLUCION) reference
        // the confirmed document. Make the parent row visible to the FK
        // before resolving those payments, while keeping the whole operation
        // in this transaction.
        documents.saveAndFlush(ticket);
        if (ticket.getTotal().signum() > 0) {
            addPayments(ticket, payments, "los pagos deben cuadrar con el total del ticket", terminalId);
        }
        // Stock movements reference the document, so its row must exist before the gateway inserts them.
        documents.saveAndFlush(ticket);
        consumeMemberBalance(ticket, currentMemberBalanceTotal(ticket, null));
        recordCreated(ticket);
        recordConfirmed(ticket, terminalId);
        ticket.setStockOrigin(stockGateway.confirm(ticket));
        var saved = documents.save(ticket);
        cashPayments.recordDocumentPayments(terminalId, saved);
        memberLoyalty.recordPaidSale(saved, loyaltyAccrual(
                saved, loyaltyAccrualPaymentTotal(saved.getPagos())));
        if (saved.getTotal().signum() < 0) {
            vouchers.issueFromNegativeTicket(saved);
        }
        generatePromotionalCoupons(saved, promotionContext);
        fiscalIntegration.registerAlta(saved, false);
        enqueueConfirmedDocument(saved, terminalId);
        controlAlerts.detectConfirmedDocument(saved, manualDiscounts, terminalId, authentication);
        return saved;
    }

    /** Confirms an already authorized card sale from its immutable fiscal snapshot. */
    @Transactional
    public CommercialDocument createApprovedCardTicketFromSnapshot(
            ApprovedCardTicketSnapshot snapshot,
            List<PaymentCommand> payments,
            Authentication authentication) {
        Objects.requireNonNull(snapshot, "snapshot");
        // The authorized snapshot has already been priced and can contain member benefits.
        // Do not classify its line discounts as manual without the original client command.
        var manualDiscounts = snapshotManualDiscounts(snapshot);
        var store = organization.currentStore();
        if (!store.getId().equals(snapshot.storeId())) {
            throw new IllegalStateException("La instantanea pertenece a otra tienda");
        }
        var ticket = new CommercialDocument(snapshot.storeId(), snapshot.warehouseId(),
                CommercialDocumentType.TICKET, snapshot.date(),
                organization.currentUser(authentication).getId(), snapshot.globalDiscount(),
                snapshot.wholesaleMode());
        ticket.setParties(snapshot.customerId(), null, null);
        ticket.setCustomerContact(snapshot.customerContact());
        ticket.setInternalComment(snapshot.internalComment());
        for (var line : snapshot.lines()) {
            ticket.addLine(line.toEntity(ticket));
        }
        snapshot.restoreAdjustments(ticket);
        if (ticket.getBaseTotal().compareTo(Money.euros(snapshot.baseTotal())) != 0
                || ticket.getImpuestoTotal().compareTo(Money.euros(snapshot.taxTotal())) != 0
                || ticket.getTotal().compareTo(Money.euros(snapshot.total())) != 0) {
            throw new IllegalStateException("La instantanea fiscal no cuadra con sus lineas");
        }
        if (ticket.getTotal().signum() > 0) {
            requirePaymentsPresent(payments);
            requirePaymentTotal(payments, ticket.getTotal(), "los pagos deben cuadrar con el total autorizado");
        } else if (payments != null && !payments.isEmpty()) {
            throw new IllegalArgumentException("un ticket sin importe a cobrar no admite pagos entrantes");
        }
        validateAndConsumeSnapshotCoupon(
                ticket, authentication, snapshot.historicalReplay());
        var terminalId = currentTerminal.terminalId(authentication);
        ticket.assignOriginTerminal(terminalId);
        serialNumberGuard.lockAndValidateSnapshot(ticket, true, snapshot.lines(), true);
        var ticketNumber = nextNumber(ticket);
        ticket.confirm(ticketNumber, organization.currentUser(authentication).getId(), Instant.now(clock), false);
        captureInvoicePrintSnapshot(ticket);
        // resolvePayment may create a loyalty movement linked to this ticket;
        // flush the confirmed parent before that FK-bearing work.
        // merge returns the managed graph; serial collections can advance line versions.
        ticket = documents.saveAndFlush(ticket);
        if (ticket.getTotal().signum() > 0) {
            addPayments(ticket, payments, "los pagos deben cuadrar con el total autorizado", terminalId);
        }
        documents.saveAndFlush(ticket);
        consumeMemberBalance(ticket, currentMemberBalanceTotal(
                ticket, snapshot.historicalReplay()));
        recordCreated(ticket);
        recordConfirmed(ticket, terminalId);
        ticket.setStockOrigin(stockGateway.confirm(ticket));
        var saved = documents.save(ticket);
        cashPayments.recordDocumentPayments(terminalId, saved);
        memberLoyalty.recordPaidSale(saved, loyaltyAccrual(
                saved, loyaltyAccrualPaymentTotal(saved.getPagos()),
                snapshot.historicalReplay(), snapshot.lines()));
        markHistoricalReplayCurrentPromotions(saved, snapshot.historicalReplay());
        generateHistoricalReplayCurrentCoupons(saved, snapshot.historicalReplay());
        fiscalIntegration.registerAlta(saved, false);
        enqueueConfirmedDocument(saved, terminalId);
        controlAlerts.detectConfirmedDocument(saved, manualDiscounts, terminalId, authentication);
        recordHistoricalReplay(saved, snapshot, terminalId);
        return saved;
    }

    /**
     * Confirms the sale side of an exchange. Return-origin lines remain only in
     * the rectification; the customer-facing receipt is assembled from both
     * related documents.
     */
    @Transactional
    public CommercialDocument createApprovedExchangeSaleFromSnapshot(
            ApprovedCardTicketSnapshot snapshot,
            List<PaymentCommand> payments,
            CommercialDocument refund,
            Authentication authentication) {
        var saleSnapshot = exchangeSaleSnapshot(snapshot, refund, authentication);
        var sale = createApprovedCardTicketFromSnapshot(saleSnapshot, payments, authentication);
        relations.save(new DocumentRelation(sale, refund, DocumentRelationType.COMPENSA));
        return sale;
    }

    @Transactional
    CommercialDocument createPendingExchangeSaleFromSnapshot(
            ApprovedCardTicketSnapshot snapshot,
            List<PaymentCommand> payments,
            CommercialDocument refund,
            Authentication authentication) {
        var saleSnapshot = exchangeSaleSnapshot(snapshot, refund, authentication);
        var sale = createPendingTicketFromSnapshot(saleSnapshot, payments, authentication);
        relations.save(new DocumentRelation(sale, refund, DocumentRelationType.COMPENSA));
        return sale;
    }

    private ApprovedCardTicketSnapshot exchangeSaleSnapshot(
            ApprovedCardTicketSnapshot snapshot,
            CommercialDocument refund,
            Authentication authentication) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(refund, "refund");
        var sale = new CommercialDocument(
                snapshot.storeId(), snapshot.warehouseId(), CommercialDocumentType.TICKET,
                snapshot.date(), organization.currentUser(authentication).getId(),
                snapshot.globalDiscount());
        sale.setParties(snapshot.customerId(), null, null);
        sale.setCustomerContact(snapshot.customerContact());
        sale.setInternalComment(snapshot.internalComment());
        var snapshotToSalePositions = new HashMap<Integer, Integer>();
        for (int index = 0; index < snapshot.lines().size(); index++) {
            var line = snapshot.lines().get(index);
            if (line.originalDocumentLineId() == null
                    && line.lineType() != DocumentLineType.RETURN_ADJUSTMENT) {
                sale.addLine(line.toEntity(sale));
                snapshotToSalePositions.put(index + 1, sale.getLineas().size());
            }
        }
        if (sale.getLineas().isEmpty() || sale.getTotal().signum() <= 0) {
            throw new IllegalArgumentException("exchange_requires_positive_sale_lines");
        }
        var expectedSaleTotal = Money.euros(snapshot.total().subtract(refund.getTotal()));
        if (sale.getTotal().compareTo(expectedSaleTotal) != 0) {
            throw new IllegalStateException("exchange_checkout_valuation_changed");
        }
        var saleAdjustments = snapshot.adjustments().stream()
                .map(adjustment -> adjustment.remapPositions(snapshotToSalePositions))
                .filter(Objects::nonNull)
                .toList();
        return new ApprovedCardTicketSnapshot(
                snapshot.storeId(), snapshot.warehouseId(), snapshot.date(),
                snapshot.customerId(), snapshot.wholesaleMode(), snapshot.paymentMethodId(),
                snapshot.globalDiscount(),
                sale.getBaseTotal(), sale.getImpuestoTotal(), sale.getTotal(),
                sale.getLineas().stream().map(DocumentLineCommand::from).toList(),
                snapshot.internalComment(), null, saleAdjustments,
                snapshot.manualControl() == null ? null
                        : snapshot.manualControl().remapPositions(snapshotToSalePositions), snapshot.customerContact());
    }

    @Transactional
    CommercialDocument createPendingTicketFromSnapshot(
            ApprovedCardTicketSnapshot snapshot,
            List<PaymentCommand> payments,
            Authentication authentication) {
        Objects.requireNonNull(snapshot, "snapshot");
        var customer = requireActiveCustomer(Objects.requireNonNull(
                snapshot.customerId(), "pending ticket customer"));
        var manualDiscounts = snapshotManualDiscounts(snapshot);
        var store = organization.currentStore();
        if (!store.getId().equals(snapshot.storeId())) {
            throw new IllegalStateException("La instantanea pertenece a otra tienda");
        }
        var ticket = new CommercialDocument(snapshot.storeId(), snapshot.warehouseId(),
                CommercialDocumentType.TICKET, snapshot.date(),
                organization.currentUser(authentication).getId(), snapshot.globalDiscount(),
                snapshot.wholesaleMode());
        ticket.setParties(customer.getId(), null, null);
        ticket.setCustomerContact(snapshot.customerContact());
        ticket.setInternalComment(snapshot.internalComment());
        snapshot.lines().forEach(line -> ticket.addLine(line.toEntity(ticket)));
        snapshot.restoreAdjustments(ticket);
        validateInactiveSaleProducts(ticket, snapshot.historicalReplay());
        if (ticket.getBaseTotal().compareTo(Money.euros(snapshot.baseTotal())) != 0
                || ticket.getImpuestoTotal().compareTo(Money.euros(snapshot.taxTotal())) != 0
                || ticket.getTotal().compareTo(Money.euros(snapshot.total())) != 0) {
            throw new IllegalStateException("La instantanea fiscal no cuadra con sus lineas");
        }
        var commands = List.copyOf(payments == null ? List.of() : payments);
        requirePositiveUniquePayments(commands);
        requirePaymentTotalAtMost(commands, ticket.getTotal());
        validateAndConsumeSnapshotCoupon(
                ticket, authentication, snapshot.historicalReplay());
        var terminalId = currentTerminal.terminalId(authentication);
        var resolved = commands.stream()
                .map(payment -> resolvePayment(ticket, payment, terminalId))
                .toList();
        requirePaymentTotalAtMost(resolved, ticket.getTotal());
        if (!resolved.isEmpty()) {
            appendPayments(ticket, resolved);
            if (ticket.getPagos().stream().noneMatch(DocumentPayment::isPrincipal)) {
                throw new IllegalArgumentException("se requiere un pago principal");
            }
        }
        ticket.setDueDate(ticket.getFecha().plusDays(customer.getPaymentTermDays()));
        ticket.markTicketReceivable();
        ticket.assignOriginTerminal(terminalId);
        serialNumberGuard.lockAndValidate(ticket, true);
        var ticketNumber = nextNumber(ticket);
        ticket.confirm(ticketNumber, organization.currentUser(authentication).getId(),
                Instant.now(clock), false);
        captureInvoicePrintSnapshot(ticket);
        documents.saveAndFlush(ticket);
        recordCreated(ticket);
        recordConfirmed(ticket, terminalId);
        ticket.setStockOrigin(stockGateway.confirm(ticket));
        ticket.updatePaymentStatus();
        var saved = documents.save(ticket);
        cashPayments.recordDocumentPayments(terminalId, saved);
        if (!resolved.isEmpty()) {
            memberLoyalty.recordPaidSale(saved, loyaltyAccrual(
                    saved, loyaltyAccrualCommandTotal(resolved),
                    snapshot.historicalReplay(), snapshot.lines()));
        }
        markHistoricalReplayCurrentPromotions(saved, snapshot.historicalReplay());
        generateHistoricalReplayCurrentCoupons(saved, snapshot.historicalReplay());
        fiscalIntegration.registerAlta(saved, false);
        enqueueConfirmedDocument(saved, terminalId);
        controlAlerts.detectConfirmedDocument(saved, manualDiscounts, terminalId, authentication);
        recordHistoricalReplay(saved, snapshot, terminalId);
        return saved;
    }

    private void applyPromotionalCouponPreview(
            CommercialDocument ticket,
            AuthoritativePromotionPricing.CustomerContext customer,
            String code,
            Authentication authentication) {
        if (!hasText(code)) {
            return;
        }
        var eligiblePending = couponEligiblePendingAmount(ticket);
        if (eligiblePending.signum() <= 0) {
            throw new IllegalArgumentException("coupon_document_without_eligible_lines");
        }
        var evaluation = promotionalCoupons.evaluate(couponRedemptionCommand(
                ticket, customer, code, eligiblePending, authentication));
        requireAcceptedCoupon(evaluation.rejectionReason());
        addPromotionalCouponLines(
                ticket,
                evaluation.couponId(),
                evaluation.promotionId(),
                evaluation.codeLast4(),
                evaluation.discountAmount(), discountEligibleProductIds(ticket));
    }

    private void applyPromotionalCouponRedemption(
            CommercialDocument ticket,
            AuthoritativePromotionPricing.CustomerContext customer,
            String code,
            Authentication authentication) {
        var eligiblePending = couponEligiblePendingAmount(ticket);
        if (eligiblePending.signum() <= 0) {
            throw new IllegalArgumentException("coupon_document_without_eligible_lines");
        }
        var result = promotionalCoupons.redeem(couponRedemptionCommand(
                ticket, customer, code, eligiblePending, authentication));
        requireAcceptedCoupon(result.rejectionReason());
        addPromotionalCouponLines(
                ticket,
                result.couponId(),
                result.promotionId(),
                result.codeLast4(),
                result.redeemedAmount(), discountEligibleProductIds(ticket));
    }

    static ControlAlertDetectionService.ManualDiscountSnapshot snapshotManualDiscounts(
            ApprovedCardTicketSnapshot snapshot) {
        if (snapshot.manualControl() != null) return snapshot.manualControl();
        var replay = snapshot.historicalReplay();
        if (replay == null || replay.historicalLineCount() == null) {
            var manualPercent = replay == null
                    ? snapshot.adjustments().stream()
                            .filter(adjustment -> "MANUAL_PERCENT".equals(adjustment.type()))
                            .map(DocumentAdjustmentSnapshot::percent)
                            .reduce(snapshot.globalDiscount(), BigDecimal::max)
                    : snapshot.globalDiscount();
            return ControlAlertDetectionService.ManualDiscountSnapshot.globalOnly(
                    manualPercent);
        }
        return new ControlAlertDetectionService.ManualDiscountSnapshot(
                BigDecimal.ZERO,
                replay.currentManualLineDiscounts().stream()
                        .map(line -> new ControlAlertDetectionService.ManualLineDiscount(
                                line.position(), line.productId(), line.discountPercent()))
                        .toList());
    }

    ControlAlertDetectionService.ManualDiscountSnapshot captureManualControlSnapshot(
            DocumentCommand command, CommercialDocument priced,
            int ignoredLeadingLines, int positionOffset) {
        return captureManualControlSnapshot(command, priced, resolvedDocumentPercent(command),
                ignoredLeadingLines, positionOffset);
    }

    private ControlAlertDetectionService.ManualDiscountSnapshot captureManualControlSnapshot(
            DocumentCommand command, CommercialDocument priced, BigDecimal manualPercent,
            int ignoredLeadingLines, int positionOffset) {
        var requested = command.lineas();
        var current = requested.subList(ignoredLeadingLines, requested.size());
        var positions = new HashMap<Integer, Integer>();
        for (int index = 0; index < current.size(); index++) {
            positions.put(index + 1, positionOffset + ignoredLeadingLines + index + 1);
        }
        var requestedDiscounts = ControlAlertDetectionService.ManualDiscountSnapshot
                .from(manualPercent, current).remapPositions(positions);
        var appliedLines = priced.getLineas().stream()
                .collect(java.util.stream.Collectors.toMap(DocumentLine::getPosicion, line -> line));
        // Catalogue restrictions may reject an entered discount. Preserve only
        // accepted manual evidence; automatic benefits never supply its percent.
        var discounts = new ControlAlertDetectionService.ManualDiscountSnapshot(manualPercent,
                requestedDiscounts.lines().stream().filter(line -> {
                    var applied = appliedLines.get(line.position());
                    return applied != null && line.productId().equals(applied.getProductoId())
                            && (line.discountPercent().signum() == 0 || applied.getDescuento().signum() > 0);
                }).toList());
        var changedProductIds = current.stream()
                .filter(line -> line.productoId() != null && line.temporaryPriceOverride()
                        && line.originalDocumentLineId() == null && !line.historicalOpenPriceOverride())
                .map(DocumentLineCommand::productoId).distinct().toList();
        if (changedProductIds.isEmpty()) return discounts;
        var catalog = products.findAllByStoreIdAndIdIn(priced.getTiendaId(), changedProductIds).stream()
                .collect(java.util.stream.Collectors.toMap(Product::getId, product -> product));
        var customer = pricingCustomer(command);
        var changes = new java.util.ArrayList<ControlAlertDetectionService.ManualPriceChange>();
        for (int index = 0; index < current.size(); index++) {
            var line = current.get(index);
            if (!line.temporaryPriceOverride() || line.originalDocumentLineId() != null
                    || line.historicalOpenPriceOverride()) continue;
            var product = catalog.get(line.productoId());
            if (product == null || product.getDiscountType() == DiscountType.NONE) continue;
            var position = positions.get(index + 1);
            var applied = appliedLines.get(position);
            if (applied == null || !line.productoId().equals(applied.getProductoId())) continue;
            var originalPrice = promotionPricing.basePrice(
                    product, command.fecha(), customer, command.wholesaleMode());
            if (originalPrice.signum() > 0
                    && originalPrice.compareTo(applied.getPrecioUnitario()) != 0) {
                changes.add(new ControlAlertDetectionService.ManualPriceChange(
                        position, product.getId(), originalPrice, applied.getPrecioUnitario()));
            }
        }
        return new ControlAlertDetectionService.ManualDiscountSnapshot(
                discounts.globalDiscountPercent(), discounts.lines(), changes);
    }

    private void validateAndConsumeSnapshotCoupon(
            CommercialDocument ticket,
            Authentication authentication,
            HistoricalTicketReplayMetadata historicalReplay) {
        var allCouponLines = ticket.getLineas().stream()
                .filter(line -> line.getLineType() == DocumentLineType.PROMOTIONAL_COUPON)
                .toList();
        if (historicalReplay != null && !allCouponLines.isEmpty()
                && historicalReplay.historicalLineCount() == null) {
            throw new IllegalStateException("coupon_authorized_snapshot_mismatch");
        }
        var consumableCouponLines = historicalReplay == null
                ? allCouponLines
                : allCouponLines.stream()
                        .filter(line -> line.getPosicion()
                                > historicalReplay.historicalLineCount())
                        .toList();
        if (consumableCouponLines.stream()
                .anyMatch(line -> line.getPromotionalCouponId() == null)) {
            throw new IllegalStateException("coupon_authorized_snapshot_mismatch");
        }
        var couponLines = consumableCouponLines.stream()
                .filter(line -> line.getPromotionalCouponId() != null)
                .toList();
        if (couponLines.isEmpty()) {
            return;
        }
        var couponIds = couponLines.stream()
                .map(DocumentLine::getPromotionalCouponId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (couponIds.size() != 1) {
            throw new IllegalStateException("coupon_authorized_snapshot_mismatch");
        }
        var customer = promotionPricing.customerContext(
                organization.currentCompany().getId(), ticket.getClienteId());
        var couponDiscount = Money.euros(couponLines.stream()
                .map(DocumentLine::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .abs());
        var pendingBeforeCoupon = Money.euros(ticket.getTotal().add(couponDiscount));
        if (historicalReplay != null) {
            if (historicalReplay.historicalLineCount() == null
                    || historicalReplay.historicalTotal() == null
                    || historicalReplay.currentPendingBeforeCoupon() == null) {
                throw new IllegalStateException("coupon_authorized_snapshot_mismatch");
            }
            var currentPendingAfterCheckoutBeforeCoupon = Money.euros(
                    ticket.getTotal().subtract(historicalReplay.historicalTotal())
                            .add(couponDiscount));
            var currentCheckoutDiscount = Money.euros(ticket.getLineas().stream()
                    .filter(line -> line.getPosicion()
                            > historicalReplay.historicalLineCount())
                    .filter(line -> line.getLineType()
                            == DocumentLineType.MANUAL_DISCOUNT)
                    .map(DocumentLine::getTotal)
                    .filter(total -> total.signum() < 0)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .abs());
            pendingBeforeCoupon = Money.euros(
                    currentPendingAfterCheckoutBeforeCoupon.add(currentCheckoutDiscount));
            if (pendingBeforeCoupon.compareTo(
                    Money.euros(historicalReplay.currentPendingBeforeCoupon())) != 0) {
                throw new IllegalStateException("coupon_authorized_snapshot_mismatch");
            }
        }
        // Persist the draft before redeeming: partial amount coupons generate a replacement
        // coupon with a FK to this document. Any later failure rolls the transaction back.
        documents.saveAndFlush(ticket);
        var result = promotionalCoupons.redeemAuthorized(new PromotionalCouponService.AuthorizedRedemptionCommand(
                organization.currentCompany().getId(),
                ticket.getTiendaId(),
                ticket.getId(),
                organization.currentUser(authentication).getId(),
                currentTerminal.terminalId(authentication),
                customer.customerId(),
                customer.memberId(),
                customer.memberCategoryId(),
                couponIds.getFirst(),
                pendingBeforeCoupon));
        // The snapshot was already authorized before this best-effort consumption.
        // If another authorized operation consumed the coupon first, keep this
        // immutable fiscal result instead of invalidating an approved payment.
        if (result.rejectionReason() == CouponRejectReason.USED) {
            return;
        }
        requireAcceptedCoupon(result.rejectionReason());
        var promotionIds = couponLines.stream().map(DocumentLine::getPromotionId).distinct().toList();
        if (promotionIds.size() != 1
                || !Objects.equals(couponIds.getFirst(), result.couponId())
                || !Objects.equals(promotionIds.getFirst(), result.promotionId())
                || couponDiscount.compareTo(result.redeemedAmount()) != 0) {
            throw new IllegalStateException("coupon_authorized_snapshot_mismatch");
        }
    }

    void recordHistoricalReplay(
            CommercialDocument ticket,
            ApprovedCardTicketSnapshot snapshot,
            UUID terminalId) {
        if (snapshot.historicalReplay() == null || audit == null) {
            return;
        }
        var replay = snapshot.historicalReplay();
        audit.record("PREVIOUS_TICKET_IMPORTED", AuditResult.EXITO, Map.of(
                "sourceTicketId", replay.sourceTicketId().toString(),
                "sourceTicketNumber", replay.sourceTicketNumber(),
                "sourceFingerprint", replay.sourceFingerprint(),
                "newTicketId", ticket.getId().toString(),
                "newTicketNumber", ticket.getNumero(),
                "terminalId", terminalId.toString()));
    }

    private PromotionalCouponService.RedemptionCommand couponRedemptionCommand(
            CommercialDocument ticket,
            AuthoritativePromotionPricing.CustomerContext customer,
            String code,
            BigDecimal pendingAmount,
            Authentication authentication) {
        return new PromotionalCouponService.RedemptionCommand(
                organization.currentCompany().getId(),
                ticket.getTiendaId(),
                ticket.getId(),
                organization.currentUser(authentication).getId(),
                currentTerminal.terminalId(authentication),
                customer.customerId(),
                customer.memberId(),
                customer.memberCategoryId(),
                code.trim(),
                Money.euros(pendingAmount));
    }

    private static void requireAcceptedCoupon(CouponRejectReason reason) {
        if (reason != null) {
            throw new IllegalArgumentException("coupon_" + reason.name().toLowerCase(java.util.Locale.ROOT));
        }
    }

    static void addPromotionalCouponLines(
            CommercialDocument ticket,
            UUID couponId,
            UUID promotionId,
            String codeLast4,
            BigDecimal discountAmount,
            java.util.Set<UUID> eligibleProductIds) {
        var fiscalNets = DocumentPercentDiscountAllocator.finalEligibleFiscalNets(
                ticket, eligibleProductIds);
        if (fiscalNets.isEmpty()) {
            throw new IllegalStateException("coupon_document_without_eligible_lines");
        }
        var eligibleTotal = Money.euros(fiscalNets.values().stream()
                .map(DocumentPercentDiscountAllocator.FiscalNet::total)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        var remaining = Money.euros(discountAmount);
        if (remaining.signum() <= 0 || remaining.compareTo(eligibleTotal) > 0) {
            throw new IllegalArgumentException("coupon_discount_exceeds_eligible_total");
        }
        var allocations = Money.allocateByLargestRemainder(
                remaining,
                fiscalNets.values().stream()
                        .map(DocumentPercentDiscountAllocator.FiscalNet::total)
                        .toList());
        var position = ticket.getLineas().stream().mapToInt(DocumentLine::getPosicion)
                .max().orElse(0) + 1;
        var index = 0;
        for (var entry : fiscalNets.entrySet()) {
            var allocated = allocations.get(index++);
            if (allocated.signum() <= 0) {
                continue;
            }
            var key = entry.getKey();
            ticket.addLine(DocumentLine.special(
                    ticket,
                    position++,
                    "CUPON ****" + codeLast4,
                    allocated.negate(),
                    true,
                    key.regime(),
                    key.percentage(),
                    promotionId,
                    null,
                    couponId));
            remaining = Money.euros(remaining.subtract(allocated));
        }
        if (remaining.signum() != 0) {
            throw new IllegalStateException("coupon_discount_allocation_mismatch");
        }
    }

    private void applyDocumentReductions(
            CommercialDocument ticket,
            BigDecimal documentDiscountPercent,
            BigDecimal memberBalanceAmount,
            BigDecimal checkoutDiscountAmount,
            Authentication authentication,
            AuthoritativePromotionPricing.CustomerContext customerContext) {
        applyDocumentReductions(ticket, documentDiscountPercent, memberBalanceAmount,
                checkoutDiscountAmount, authentication, customerContext, true);
    }

    private void applyDocumentReductions(
            CommercialDocument ticket,
            BigDecimal documentDiscountPercent,
            BigDecimal memberBalanceAmount,
            BigDecimal checkoutDiscountAmount,
            Authentication authentication,
            AuthoritativePromotionPricing.CustomerContext customerContext,
            boolean validateMemberBalance) {
        var memberBalance = memberBalanceAmount == null
                ? BigDecimal.ZERO.setScale(Money.SCALE)
                : Money.euros(memberBalanceAmount);
        var checkoutDiscount = checkoutDiscountAmount == null
                ? BigDecimal.ZERO.setScale(Money.SCALE)
                : Money.euros(checkoutDiscountAmount);
        var documentPercent = documentDiscountPercent == null
                ? BigDecimal.ZERO : Money.validPercentage(documentDiscountPercent);
        boolean memberPercent = documentPercent.signum() == 0 && ticket.getClienteId() != null;
        if (memberPercent) {
            documentPercent = Money.validPercentage(customerContext.categoryDiscountPercent());
        }
        if (documentPercent.signum() == 0 && memberBalance.signum() == 0
                && checkoutDiscount.signum() == 0) {
            return;
        }
        var eligibleProductIds = discountEligibleProductIds(ticket);
        if (memberPercent && documentPercent.signum() > 0
                && DocumentPercentDiscountAllocator
                        .finalEligibleFiscalNets(ticket, eligibleProductIds)
                        .isEmpty()) {
            // A pure return (or a fully offset eligible base) has no positive
            // fiscal net to which the automatic member discount can apply.
            // Manual percentages must still reach the allocator and retain its
            // rejection for the same document shape.
            memberPercent = false;
            documentPercent = BigDecimal.ZERO;
        }
        applyDocumentPercentAdjustment(
                ticket, documentPercent, memberPercent, authentication,
                customerContext, eligibleProductIds);
        if (memberBalance.signum() > 0) {
            if (validateMemberBalance) {
                memberLoyalty.validateBalanceForCheckout(
                        ticket.getClienteId(), memberBalance);
            }
            CheckoutDiscountAllocator.applyMemberBalance(
                    ticket, memberBalance, eligibleProductIds);
        }
        if (checkoutDiscount.signum() > 0) {
            CheckoutDiscountAllocator.apply(
                    ticket, checkoutDiscount, eligibleProductIds);
        }
    }

    private boolean applyDocumentPercentAdjustment(
            CommercialDocument document,
            BigDecimal requestedPercent,
            boolean memberPercent,
            Authentication authentication,
            AuthoritativePromotionPricing.CustomerContext customerContext,
            java.util.Set<UUID> eligibleProductIds) {
        if (requestedPercent == null || requestedPercent.signum() == 0
                || memberPercent && eligibleProductIds.isEmpty()) {
            return false;
        }
        var percent = Money.validPercentage(requestedPercent);
        var adjustmentLineCount = document.getLineas().stream()
                .filter(line -> line.getLineType() == DocumentLineType.DOCUMENT_DISCOUNT)
                .count();
        var eligibleBase = DocumentPercentDiscountAllocator.apply(
                document, percent, eligibleProductIds);
        var documentDiscountLines = document.getLineas().stream()
                .filter(line -> line.getLineType() == DocumentLineType.DOCUMENT_DISCOUNT)
                .skip(adjustmentLineCount)
                .toList();
        var amount = Money.euros(documentDiscountLines.stream()
                .map(DocumentLine::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .negate());
        var context = memberPercent
                ? customerContext
                : AuthoritativePromotionPricing.CustomerContext.anonymous();
        var adjustment = new DocumentAdjustment(
                document,
                memberPercent ? "MEMBER_PERCENT" : "MANUAL_PERCENT",
                document.getAjustes().size() + 1,
                percent,
                eligibleBase,
                amount,
                authentication == null
                        ? null
                        : organization.currentUser(authentication).getId(),
                Instant.now(clock),
                context.memberId(),
                context.memberCategoryId(),
                context.memberCategoryName());
        document.addAdjustment(adjustment);
        documentDiscountLines.forEach(line -> line.linkDocumentAdjustment(
                adjustment.getId(), line.getSourceLineId()));
        return percent.compareTo(BigDecimal.valueOf(100)) == 0;
    }

    private PromotionContext applyRequestedLegacyGlobalDiscount(
            CommercialDocument document,
            BigDecimal requestedPercent,
            Authentication authentication) {
        if (!PROMOTION_SALES_DOCUMENTS.contains(document.getTipo())
                || requestedPercent == null
                || requestedPercent.signum() == 0) {
            return PromotionContext.empty();
        }
        var percent = Money.validPercentage(requestedPercent);
        if (document.getDescuentoGlobal().signum() > 0) {
            percent = document.detachGlobalDiscountForMaterialization();
        }
        var context = promotionContext(document);
        applyDirectPromotions(document, context);
        applyDocumentPercentAdjustment(
                document,
                percent,
                false,
                authentication,
                AuthoritativePromotionPricing.CustomerContext.anonymous(),
                discountEligibleProductIds(document));
        return context;
    }

    private static BigDecimal resolvedDocumentPercent(DocumentCommand command) {
        return resolvedDocumentPercent(command, command.documentDiscountPercent());
    }

    private static BigDecimal persistedManualDocumentPercent(
            CommercialDocument document) {
        return persistedMaterializedManualPercent(document)
                .max(document.getDescuentoGlobal());
    }

    private static BigDecimal persistedMaterializedManualPercent(
            CommercialDocument document) {
        return document.getAjustes().stream()
                .filter(adjustment -> "MANUAL_PERCENT".equals(adjustment.getTipo()))
                .map(DocumentAdjustment::getPorcentaje)
                .reduce(BigDecimal.ZERO, BigDecimal::max);
    }

    private static BigDecimal resolvedDocumentPercent(
            DocumentCommand command,
            BigDecimal explicitPercent) {
        return resolvedDocumentPercent(command.descuentoGlobal(), explicitPercent);
    }

    private static BigDecimal resolvedDocumentPercent(
            BigDecimal legacyPercent,
            BigDecimal explicitPercent) {
        var legacy = Money.validPercentage(legacyPercent);
        var current = explicitPercent == null
                ? BigDecimal.ZERO
                : Money.validPercentage(explicitPercent);
        if (legacy.signum() > 0 && current.signum() > 0) {
            throw new IllegalArgumentException(
                    "document_discount_percent_duplicated");
        }
        return current.signum() > 0 ? current : legacy;
    }

    private java.util.Set<UUID> discountEligibleProductIds(
            CommercialDocument ticket) {
        var ids = ticket.getLineas().stream()
                .filter(line -> line.getLineType() == DocumentLineType.PRODUCT)
                .map(DocumentLine::getProductoId)
                .distinct()
                .toList();
        return products.findAllByStoreIdAndIdIn(ticket.getTiendaId(), ids).stream()
                .filter(product -> product.getDiscountType() != DiscountType.NONE)
                .map(Product::getId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private void consumeMemberBalance(
            CommercialDocument ticket,
            BigDecimal amount) {
        if (amount == null || Money.euros(amount).signum() == 0) {
            return;
        }
        memberLoyalty.consumeBalanceForSaleReduction(ticket, amount);
    }

    private static BigDecimal currentMemberBalanceTotal(
            CommercialDocument ticket,
            HistoricalTicketReplayMetadata historicalReplay) {
        var historicalLineCount = historicalReplay == null
                || historicalReplay.historicalLineCount() == null
                        ? 0 : historicalReplay.historicalLineCount();
        return Money.euros(ticket.getLineas().stream()
                .filter(line -> line.getPosicion() > historicalLineCount)
                .filter(line -> line.getLineType() == DocumentLineType.MEMBER_BALANCE)
                .map(DocumentLine::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .negate());
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /** Creates the fiscal/commercial reversal after the acquirer approved a full card refund. */
    @Transactional
    public CommercialDocument createApprovedCardRefund(
            UUID originalDocumentId, BigDecimal approvedAmount, Authentication authentication) {
        return createApprovedCardRefund(UUID.randomUUID(), originalDocumentId, approvedAmount, List.of(), authentication);
    }

    @Transactional
    public CommercialDocument createApprovedCardRefund(UUID operationId,
            UUID originalDocumentId, BigDecimal approvedAmount, Authentication authentication) {
        return createApprovedCardRefund(operationId, originalDocumentId, approvedAmount, List.of(), authentication);
    }

    @Transactional(readOnly = true)
    public List<CardRefundLineOption> cardRefundLineOptions(UUID originalDocumentId) {
        var original = find(Objects.requireNonNull(originalDocumentId, "originalDocumentId"));
        requireRefundableDocument(original);
        var factor = BigDecimal.ONE.subtract(original.getDescuentoGlobal().movePointLeft(2));
        var returnProducts = products.findAllByStoreIdAndIdIn(
                        original.getTiendaId(),
                        original.getLineas().stream()
                                .map(DocumentLine::getProductoId)
                                .filter(Objects::nonNull)
                                .distinct()
                                .toList())
                .stream()
                .collect(java.util.stream.Collectors.toMap(Product::getId, product -> product));
        return original.getLineas().stream().map(line -> {
            var purchased = line.getCantidad().abs();
            var refunded = documents.confirmedRefundedQuantity(line.getId());
            var available = purchased.subtract(refunded == null ? BigDecimal.ZERO : refunded).max(BigDecimal.ZERO)
                    .setScale(3, Money.ROUNDING);
            var availableTotal = purchased.signum() == 0 ? BigDecimal.ZERO : Money.euros(
                    line.getTotal().multiply(factor).multiply(available)
                            .divide(purchased, Money.SCALE + 4, Money.ROUNDING)).abs();
            var returnedSerials = documents.confirmedRefundedSerialNumbers(line.getId()).stream()
                    .map(DocumentService::normalizedSerial)
                    .collect(java.util.stream.Collectors.toSet());
            var refundableSerials = line.getSerialNumbers().stream()
                    .filter(serial -> !returnedSerials.contains(normalizedSerial(serial)))
                    .toList();
            if (!line.getSerialNumbers().isEmpty()) {
                available = BigDecimal.valueOf(refundableSerials.size()).setScale(3, Money.ROUNDING);
                availableTotal = purchased.signum() == 0 ? BigDecimal.ZERO : Money.euros(
                        line.getTotal().multiply(factor).multiply(available)
                                .divide(purchased, Money.SCALE + 4, Money.ROUNDING)).abs();
            }
            var product = returnProducts.get(line.getProductoId());
            return new CardRefundLineOption(line.getId(), line.getCodigo(),
                    product == null ? null : product.getBarcode(),
                    product == null ? null : product.getBarcode2(),
                    line.getNombre(), line.getLineType(),
                    purchased, available, line.getPrecioUnitario(), availableTotal,
                    line.getSerialNumbers(), refundableSerials, line.getProductoId(),
                    line.getDescuento(), line.isImpuestosIncluidos(),
                    line.getRegimenImpuesto(), line.getPorcentajeImpuesto(),
                    product == null || product.getProductType() == null
                            ? ProductType.UNIT
                            : product.getProductType());
        }).filter(option -> option.refundableQuantity().signum() > 0).toList();
    }

    @Transactional(readOnly = true)
    public CommercialDocument ticketForReturnByNumber(String ticketNumber) {
        var ticket = loadDetailedTicketByNumber(ticketNumber);
        requireRefundableDocument(ticket);
        return ticket;
    }

    @Transactional(readOnly = true)
    public Optional<CommercialDocument> findTicketForReturnByNumber(String ticketNumber) {
        if (ticketNumber == null || ticketNumber.isBlank()) {
            throw new IllegalArgumentException("El codigo de ticket es obligatorio");
        }
        var storeId = organization.currentStore().getId();
        return documents.findByTiendaIdAndTipoAndNumeroIgnoreCase(
                        storeId,
                        CommercialDocumentType.TICKET,
                        ticketNumber.trim())
                .map(ticket -> {
                    initializeDetailedCollections(ticket, storeId);
                    requireRefundableDocument(ticket);
                    return ticket;
                });
    }

    @Transactional(readOnly = true)
    public CommercialDocument invoiceForReturnByNumber(String invoiceNumber) {
        var invoice = loadDetailedSalesInvoiceByNumber(invoiceNumber);
        requireRefundableDocument(invoice);
        return invoice;
    }

    @Transactional(readOnly = true)
    public CommercialDocument returnPaymentSource(UUID sourceDocumentId) {
        var source = findDetailed(sourceDocumentId);
        if (source.getTipo() == CommercialDocumentType.FACTURA_VENTA
                && source.isSettledByOrigin()) {
            var origin = findOriginTicket(source.getId())
                    .orElseThrow(() -> new IllegalStateException(
                            "La factura no conserva el ticket origen de sus pagos"));
            initializeDetailedCollections(origin, source.getTiendaId());
            return origin;
        }
        return source;
    }

    @Transactional(readOnly = true)
    public CommercialDocument detailedTicketByNumber(String ticketNumber) {
        return loadDetailedTicketByNumber(ticketNumber);
    }

    @Transactional(readOnly = true)
    public CommercialDocument findDetailed(UUID id) {
        var storeId = organization.currentStore().getId();
        var document = documents.findByIdAndTiendaId(
                        Objects.requireNonNull(id, "id"), storeId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "documento no encontrado"));
        initializeDetailedCollections(document, storeId);
        // Detail labels use the persisted adjustment origin after this read-only transaction.
        document.getAjustes();
        return document;
    }

    @Transactional(readOnly = true)
    public Optional<CommercialDocument> findOriginTicket(UUID documentId) {
        var storeId = organization.currentStore().getId();
        return relations.findOriginId(
                        Objects.requireNonNull(documentId, "documentId"),
                        DocumentRelationType.FACTURA_DE)
                .flatMap(originId -> documents.findByIdAndTiendaId(originId, storeId))
                .filter(origin -> origin.getTipo() == CommercialDocumentType.TICKET);
    }

    @Transactional(readOnly = true)
    public void validateApprovedCardRefund(UUID originalDocumentId, BigDecimal approvedAmount,
            List<PaymentTerminalRefundLineSelection> selections) {
        var original = find(Objects.requireNonNull(originalDocumentId, "originalDocumentId"));
        var plan = refundPlan(original, approvedAmount, selections);
        buildRefundPreview(original, plan);
    }

    @Transactional
    public CommercialDocument createApprovedCardRefund(UUID operationId,
            UUID originalDocumentId, BigDecimal approvedAmount,
            List<PaymentTerminalRefundLineSelection> selections, Authentication authentication) {
        return createApprovedReturn(operationId, originalDocumentId, approvedAmount, selections,
                operationId, authentication);
    }

    /**
     * Creates exactly one fiscal return for cash, card or a mixed payout. The request id
     * makes retries safe even when no payment-terminal operation exists.
     */
    @Transactional
    public CommercialDocument createApprovedReturn(
            UUID requestId,
            UUID originalDocumentId,
            BigDecimal approvedAmount,
            List<PaymentTerminalRefundLineSelection> selections,
            UUID paymentTerminalRefundOperationId,
            Authentication authentication) {
        return createApprovedReturn(
                requestId,
                originalDocumentId,
                approvedAmount,
                selections,
                paymentTerminalRefundOperationId,
                null,
                authentication);
    }

    @Transactional
    public CommercialDocument createApprovedReturn(
            UUID requestId,
            UUID originalDocumentId,
            BigDecimal approvedAmount,
            List<PaymentTerminalRefundLineSelection> selections,
            UUID paymentTerminalRefundOperationId,
            TicketReturnValuationService.Valuation valuation,
            Authentication authentication) {
        var canonicalRequestId = Objects.requireNonNull(requestId, "requestId");
        var replay = findApprovedReturnReplay(canonicalRequestId, originalDocumentId,
                approvedAmount, selections);
        if (replay.isPresent()) return replay.orElseThrow();
        if (paymentTerminalRefundOperationId != null) {
            var terminalReplay = documents.findByPaymentTerminalRefundOperationId(paymentTerminalRefundOperationId);
            if (terminalReplay.isPresent()) return terminalReplay.orElseThrow();
        }
        var original = documents.findLockedRefundSource(Objects.requireNonNull(originalDocumentId, "originalDocumentId"),
                organization.currentStore().getId()).orElseThrow(() -> new IllegalArgumentException("Documento no encontrado"));
        var plan = refundPlan(
                original,
                approvedAmount,
                selections,
                valuation == null ? List.of() : valuation.taxAdjustments(),
                valuation != null);
        var invoiceReturn = original.getTipo() == CommercialDocumentType.FACTURA_VENTA;
        var refund = new CommercialDocument(original.getTiendaId(), original.getAlmacenId(),
                invoiceReturn
                        ? CommercialDocumentType.RECTIFICATIVA_VENTA
                        : CommercialDocumentType.TICKET,
                currentBusinessDate(),
                organization.currentUser(authentication).getId(), original.getDescuentoGlobal(),
                original.isWholesaleMode());
        var terminalId = currentTerminal.terminalId(authentication);
        refund.assignOriginTerminal(terminalId);
        refund.setParties(original.getClienteId(), null, null);
        refund.setCustomerContact(original.getCustomerContact());
        refund.identifyReturnRequest(canonicalRequestId);
        if (paymentTerminalRefundOperationId != null) {
            refund.identifyPaymentTerminalRefund(paymentTerminalRefundOperationId);
        }
        for (var selected : plan.lines()) refund.addLine(refundLine(refund, selected));
        for (var adjustment : plan.adjustments()) {
            refund.addLine(returnAdjustmentLine(refund, adjustment));
        }
        if (refund.getTotal().compareTo(plan.amount().negate()) != 0) {
            throw new IllegalStateException("La instantanea fiscal de devolucion no cuadra");
        }
        refund.confirm(nextNumber(refund), organization.currentUser(authentication).getId(), Instant.now(clock), false);
        if (invoiceReturn) {
            captureInvoicePrintSnapshot(refund);
        } else if (original.getTicketPrintFiscalProfile() != null) {
            refund.captureTicketPrintFiscalProfile(original.getTicketPrintFiscalProfile());
        }
        documents.saveAndFlush(refund);
        recordCreated(refund);
        recordConfirmed(refund, terminalId);
        refund.setStockOrigin(stockGateway.confirm(refund));
        var saved = documents.save(refund);
        relations.save(new DocumentRelation(saved, original, DocumentRelationType.RECTIFICA));
        if (invoiceReturn) {
            if (salesInvoiceRectifications == null) {
                throw new IllegalStateException(
                        "El registro de facturas rectificativas no esta disponible");
            }
            var fullResolution = resolvesEntireOperation(original, plan);
            salesInvoiceRectifications.save(new SalesInvoiceRectification(
                    saved.getId(),
                    original.getId(),
                    fullResolution
                            ? SalesInvoiceRectificationReason.OPERATION_CANCELLATION
                            : SalesInvoiceRectificationReason.GOODS_RETURN,
                    fullResolution
                            ? "Resolucion completa de la operacion registrada desde APP VENTA"
                            : "Devolucion de mercancia registrada desde APP VENTA",
                    Instant.now(clock)));
        }
        operationalEvents.record(original, DocumentOperationalEventType.RECTIFICADO,
                organization.currentUser(authentication).getId(), terminalId, Instant.now(clock),
                Map.of("documentoRelacionadoId", saved.getId().toString()));
        if (invoiceReturn) {
            fiscalIntegration.registerAlta(saved, false);
        } else {
            fiscalIntegration.registerTicketRectification(saved, original);
        }
        if (valuation != null) {
            var loyaltyOriginal = invoiceReturn && original.isSettledByOrigin()
                    ? findOriginTicket(original.getId()).orElse(original)
                    : original;
            memberLoyalty.reverseConfirmedReturn(
                    loyaltyOriginal,
                    saved,
                    valuation.cumulativeRefundableAmount(),
                    valuation.cumulativeEligibleRefundableAmount());
        }
        enqueueConfirmedDocument(saved, terminalId);
        return saved;
    }

    @Transactional(readOnly = true)
    public Optional<CommercialDocument> findApprovedReturnReplay(
            UUID requestId, UUID originalDocumentId, BigDecimal amount,
            List<PaymentTerminalRefundLineSelection> selections) {
        var existing = documents.findByReturnRequestId(Objects.requireNonNull(requestId, "requestId"));
        if (existing.isEmpty()) return Optional.empty();
        var refund = existing.orElseThrow();
        if (!organization.currentStore().getId().equals(refund.getTiendaId())
                || !relations.existsByDocumento_IdAndOrigen_IdAndTipo(
                        refund.getId(), originalDocumentId, DocumentRelationType.RECTIFICA)
                || refund.getEstado() == DocumentStatus.BORRADOR
                || refund.getEstado() == DocumentStatus.ANULADO
                || refund.getTotal().compareTo(Money.euros(amount).negate()) != 0) {
            throw new IllegalStateException("return_request_idempotency_conflict");
        }
        var detailed = findDetailed(refund.getId());
        var requested = selections == null ? List.<PaymentTerminalRefundLineSelection>of() : selections;
        if (requested.isEmpty()) {
            requested = findDetailed(originalDocumentId).getLineas().stream()
                    .map(line -> new PaymentTerminalRefundLineSelection(
                            line.getId(), line.getCantidad().abs(), line.getSerialNumbers()))
                    .toList();
        }
        var persisted = detailed.getLineas().stream()
                .filter(line -> line.getOriginalDocumentLineId() != null)
                .map(line -> new PaymentTerminalRefundLineSelection(
                        line.getOriginalDocumentLineId(), line.getCantidad().abs(), line.getSerialNumbers()))
                .toList();
        if (!PaymentTerminalRefundLineSelection.canonical(requested)
                .equals(PaymentTerminalRefundLineSelection.canonical(persisted))) {
            throw new IllegalStateException("return_request_idempotency_conflict");
        }
        return Optional.of(detailed);
    }

    private boolean resolvesEntireOperation(
            CommercialDocument original, RefundPlan plan) {
        var selectedByLine = plan.lines().stream().collect(
                java.util.stream.Collectors.toMap(
                        selected -> selected.source().getId(),
                        SelectedRefundLine::quantity,
                        BigDecimal::add));
        for (var source : original.getLineas()) {
            if (source.getLineType() != DocumentLineType.PRODUCT) {
                continue;
            }
            var alreadyRefunded = Optional.ofNullable(
                    documents.confirmedRefundedQuantity(source.getId()))
                    .orElse(BigDecimal.ZERO);
            var available = source.getCantidad().abs()
                    .subtract(alreadyRefunded)
                    .max(BigDecimal.ZERO);
            if (selectedByLine.getOrDefault(source.getId(), BigDecimal.ZERO)
                    .compareTo(available) != 0) {
                return false;
            }
        }
        var alreadyReturned = Optional.ofNullable(
                documents.confirmedReturnAmount(original.getId()))
                .orElse(BigDecimal.ZERO);
        var remainingAmount = Money.euros(
                original.getTotal().subtract(alreadyReturned));
        return plan.amount().compareTo(remainingAmount) == 0;
    }

    private RefundPlan refundPlan(CommercialDocument original, BigDecimal approvedAmount,
            List<PaymentTerminalRefundLineSelection> requested) {
        return refundPlan(original, approvedAmount, requested, List.of(), false);
    }

    private RefundPlan refundPlan(
            CommercialDocument original,
            BigDecimal approvedAmount,
            List<PaymentTerminalRefundLineSelection> requested,
            List<TicketReturnValuationService.TaxAdjustment> adjustments,
            boolean historicalValuation) {
        requireRefundableDocument(original);
        var amount = Money.euros(approvedAmount);
        if (amount.signum() < 0 || (amount.signum() == 0 && !historicalValuation)) {
            throw new IllegalArgumentException(
                    "El importe de devolucion debe ser positivo");
        }
        var selections = requested == null ? List.<PaymentTerminalRefundLineSelection>of() : List.copyOf(requested);
        if (historicalValuation && selections.isEmpty()) {
            throw new IllegalArgumentException(
                    "La devolucion historica requiere desglose de lineas");
        }
        if (selections.isEmpty()) {
            if (amount.compareTo(original.getTotal()) != 0) {
                throw new IllegalArgumentException("La devolucion parcial requiere desglose explicito de lineas y cantidades");
            }
            var plan = new RefundPlan(amount, original.getLineas().stream()
                    .map(line -> new SelectedRefundLine(
                            line, line.getCantidad().abs(), line.getSerialNumbers())).toList(),
                    List.copyOf(adjustments));
            buildRefundPreview(original, plan);
            return plan;
        }
        PaymentTerminalRefundLineSelection.canonical(selections);
        var productTypes = productTypesFor(original);
        var source = original.getLineas().stream().collect(java.util.stream.Collectors.toMap(DocumentLine::getId, line -> line));
        var selected = new java.util.ArrayList<SelectedRefundLine>();
        for (var request : selections) {
            var line = source.get(request.lineId());
            if (line == null) throw new IllegalArgumentException("La linea seleccionada no pertenece al documento original");
            if (line.getLineType() == DocumentLineType.PRODUCT) {
                ProductQuantityPolicy.requireValid(
                        productTypes.getOrDefault(line.getProductoId(), ProductType.UNIT),
                        request.quantity());
            }
            var purchased = line.getCantidad().abs();
            var refunded = documents.confirmedRefundedQuantity(line.getId());
            var available = purchased.subtract(refunded == null ? BigDecimal.ZERO : refunded);
            if (request.quantity().compareTo(available) > 0) {
                throw new IllegalArgumentException("La cantidad supera el saldo reembolsable de la linea " + line.getCodigo());
            }
            if (line.getLineType() != DocumentLineType.PRODUCT && request.quantity().compareTo(purchased) != 0) {
                throw new IllegalArgumentException("Las promociones y cupones solo admiten devolucion completa");
            }
            var requestedSerials = request.serialNumbers() == null ? List.<String>of() : request.serialNumbers();
            validateRefundSerialNumbers(line, request.quantity(), requestedSerials);
            selected.add(new SelectedRefundLine(line, request.quantity(), requestedSerials));
        }
        var plan = new RefundPlan(
                amount, List.copyOf(selected), List.copyOf(adjustments));
        buildRefundPreview(original, plan);
        return plan;
    }

    private Map<UUID, ProductType> productTypesFor(CommercialDocument document) {
        var productIds = document.getLineas().stream()
                .map(DocumentLine::getProductoId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (productIds.isEmpty()) {
            return Map.of();
        }
        return products.findAllByStoreIdAndIdIn(document.getTiendaId(), productIds).stream()
                .filter(product -> product.getProductType() != null)
                .collect(java.util.stream.Collectors.toMap(
                        Product::getId, Product::getProductType));
    }

    private void requireRefundableDocument(CommercialDocument original) {
        if (original.getTipo() != CommercialDocumentType.TICKET
                && original.getTipo() != CommercialDocumentType.FACTURA_VENTA) {
            throw new IllegalStateException(
                    "El documento no admite devoluciones de venta");
        }
        if (original.getEstado() == DocumentStatus.BORRADOR || original.getEstado() == DocumentStatus.ANULADO) {
            throw new IllegalStateException("El documento original no admite devolucion");
        }
        if (original.getTipo() == CommercialDocumentType.FACTURA_VENTA
                && original.getEstado() != DocumentStatus.PAGADO) {
            throw new IllegalStateException(
                    "La factura pendiente debe compensar primero su cuenta a cobrar");
        }
        if (relations.existsByOrigen_IdAndTipo(
                original.getId(), DocumentRelationType.FACTURA_DE)) {
            throw new IllegalStateException(
                    "El ticket facturado debe corregirse mediante factura rectificativa");
        }
    }

    private void buildRefundPreview(CommercialDocument original, RefundPlan plan) {
        var preview = new CommercialDocument(original.getTiendaId(), original.getAlmacenId(),
                original.getTipo() == CommercialDocumentType.FACTURA_VENTA
                        ? CommercialDocumentType.RECTIFICATIVA_VENTA
                        : CommercialDocumentType.TICKET,
                currentBusinessDate(), UUID.randomUUID(), original.getDescuentoGlobal(),
                original.isWholesaleMode());
        for (var selected : plan.lines()) preview.addLine(refundLine(preview, selected));
        for (var adjustment : plan.adjustments()) {
            preview.addLine(returnAdjustmentLine(preview, adjustment));
        }
        if (preview.getTotal().compareTo(plan.amount().negate()) != 0) {
            throw new IllegalArgumentException("El importe no coincide con el desglose fiscal seleccionado");
        }
    }

    private DocumentLine refundLine(CommercialDocument refund, SelectedRefundLine selected) {
        var source = selected.source();
        DocumentLine line;
        if (source.getLineType() == DocumentLineType.PRODUCT) {
            var command = DocumentLineCommand.from(source);
            line = new DocumentLineCommand(command.productoId(), selected.quantity().negate(), command.codigo(),
                    command.nombre(), command.tarifa(), command.precioUnitario(), command.descuento(),
                    command.impuestosIncluidos(), command.regimenImpuesto(), command.porcentajeImpuesto(),
                    command.lineType(), command.promotionId(), command.promotionVersionId(),
                    command.promotionalCouponId(), selected.serialNumbers())
                    .withBarcode(command.barcode())
                    .withQuantityPriceSnapshot(command.quantityPriceSnapshot())
                    .toEntity(refund);
        } else if (source.getLineType() == DocumentLineType.QUANTITY_PRICE) {
            line = DocumentLine.quantityPrice(refund, refund.getLineas().size() + 1, source.getNombre(),
                    source.getPrecioUnitario().negate(), source.isImpuestosIncluidos(), source.getRegimenImpuesto(),
                    source.getPorcentajeImpuesto(), source.getBase().negate(), source.getImpuesto().negate(),
                    source.getTotal().negate());
            line.assignPromotionEngineVersion(source.getPromotionEngineVersion());
        } else {
            line = DocumentLine.special(refund, refund.getLineas().size() + 1, source.getNombre(),
                    source.getPrecioUnitario().negate(), source.isImpuestosIncluidos(), source.getRegimenImpuesto(),
                    source.getPorcentajeImpuesto(), source.getPromotionId(), source.getPromotionVersionId(),
                    source.getPromotionalCouponId());
        }
        line.identifyRefundOf(source.getId());
        return line;
    }

    private static DocumentLine returnAdjustmentLine(
            CommercialDocument refund,
            TicketReturnValuationService.TaxAdjustment adjustment) {
        var globalFactor = BigDecimal.ONE.subtract(
                refund.getDescuentoGlobal().movePointLeft(2));
        if (globalFactor.signum() <= 0) {
            throw new IllegalStateException(
                    "No se puede aplicar un ajuste a una venta con descuento global del 100%");
        }
        var amountBeforeGlobal = Money.euros(adjustment.amount()
                .divide(globalFactor, Money.SCALE + 6, Money.ROUNDING));
        return DocumentLine.returnAdjustment(
                refund,
                refund.getLineas().size() + 1,
                "AJUSTE HISTORICO DE DEVOLUCION",
                amountBeforeGlobal,
                adjustment.taxesIncluded(),
                adjustment.taxRegime(),
                adjustment.taxPercentage());
    }

    public record CardRefundLineOption(UUID lineId, String code, String barcode, String barcode2,
            String name, DocumentLineType lineType,
            BigDecimal purchasedQuantity, BigDecimal refundableQuantity, BigDecimal unitPrice,
            BigDecimal refundableTotal, List<String> serialNumbers,
            List<String> refundableSerialNumbers, UUID productId, BigDecimal discount,
            boolean taxesIncluded, String taxRegime, BigDecimal taxPercentage,
            ProductType productType) {
        public CardRefundLineOption(UUID lineId, String code, String name, DocumentLineType lineType,
                BigDecimal purchasedQuantity, BigDecimal refundableQuantity, BigDecimal unitPrice,
                BigDecimal refundableTotal) {
            this(lineId, code, null, null, name, lineType, purchasedQuantity, refundableQuantity,
                    unitPrice, refundableTotal, List.of(), List.of(), null,
                    BigDecimal.ZERO, true, "IVA", BigDecimal.ZERO, ProductType.UNIT);
        }
    }
    private record SelectedRefundLine(
            DocumentLine source,
            BigDecimal quantity,
            List<String> serialNumbers) { }
    private record RefundPlan(
            BigDecimal amount,
            List<SelectedRefundLine> lines,
            List<TicketReturnValuationService.TaxAdjustment> adjustments) { }

    private void validateRefundSerialNumbers(
            DocumentLine line,
            BigDecimal quantity,
            List<String> requestedSerials) {
        if (line.getSerialNumbers().isEmpty()) {
            if (!requestedSerials.isEmpty()) {
                throw new IllegalArgumentException(
                        "La linea " + line.getCodigo() + " no tiene numeros de serie");
            }
            return;
        }
        if (quantity.stripTrailingZeros().scale() > 0
                || quantity.intValueExact() != requestedSerials.size()) {
            throw new IllegalArgumentException(
                    "La cantidad devuelta debe coincidir con los S/N seleccionados de " + line.getCodigo());
        }
        var available = new java.util.HashMap<String, String>();
        var returned = documents.confirmedRefundedSerialNumbers(line.getId()).stream()
                .map(DocumentService::normalizedSerial)
                .collect(java.util.stream.Collectors.toSet());
        line.getSerialNumbers().forEach(serial -> {
            if (!returned.contains(normalizedSerial(serial))) {
                available.put(normalizedSerial(serial), serial);
            }
        });
        var unique = new java.util.HashSet<String>();
        for (var serial : requestedSerials) {
            var normalized = normalizedSerial(serial);
            if (!unique.add(normalized) || !available.containsKey(normalized)) {
                throw new IllegalArgumentException(
                        "El S/N " + serial + " no esta disponible para devolver");
            }
        }
    }

    private static String normalizedSerial(String value) {
        return value == null ? "" : value.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private PromotionContext promotionContext(CommercialDocument document) {
        if (!PROMOTION_SALES_DOCUMENTS.contains(document.getTipo())) {
            return PromotionContext.empty();
        }
        var customer = promotionPricing.customerContext(
                organization.currentCompany().getId(), document.getClienteId());
        return promotionContext(document, customer);
    }

    private PromotionContext promotionContext(
            CommercialDocument document,
            AuthoritativePromotionPricing.CustomerContext customer) {
        if (!PROMOTION_SALES_DOCUMENTS.contains(document.getTipo())) {
            return PromotionContext.empty();
        }
        var active = activePromotions(document, customer);
        return new PromotionContext(
                active,
                promotionTargets(active),
                promotionEvaluationLines(document),
                customer);
    }

    private void applyDirectPromotions(
            CommercialDocument document,
            PromotionContext context) {
        if (!PROMOTION_SALES_DOCUMENTS.contains(document.getTipo())) {
            return;
        }
        if (!document.getAjustes().isEmpty()
                || document.getLineas().stream()
                .anyMatch(line -> line.getLineType() != DocumentLineType.PRODUCT)) {
            // Client input is restricted to PRODUCT in createDraft. Any persisted
            // automatic line therefore means this draft already froze its pricing.
            return;
        }
        var active = context.promotions().stream()
                .filter(DocumentService::isDirectLinePromotion)
                .toList();
        if (context.lines().isEmpty()) {
            return;
        }
        var quantityPrices = document.getLineas().stream()
                .filter(line -> line.getQuantityPriceSnapshot() != null)
                .collect(java.util.stream.Collectors.toMap(
                        DocumentLine::getPosicion, DocumentLine::getQuantityPriceSnapshot));
        var request = new PromotionEvaluationRequest(
                context.lines(),
                active,
                context.targets(), quantityPrices);
        var preview = promotionEngine.preview(request);
        var engineVersion = PromotionEngine.versionFor(request);
        document.getLineas().stream()
                .filter(line -> line.getQuantityPriceSnapshot() != null)
                .forEach(line -> line.assignPromotionEngineVersion(engineVersion));
        var position = document.getLineas().stream()
                .mapToInt(DocumentLine::getPosicion)
                .max()
                .orElse(0) + 1;
        for (var benefit : preview.appliedPromotions()) {
            var promotionLine = PromotionEngine.benefitLine(document, position++, benefit);
            promotionLine.assignPromotionAffectedPositions(benefit.affectedPositions());
            promotionLine.assignPromotionEngineVersion(engineVersion);
            document.addLine(promotionLine);
            active.stream()
                    .filter(promotion -> promotion.id().equals(benefit.promotionVersionId()))
                    .findFirst()
                    .ifPresent(Promotion::markUsed);
        }
    }

    private List<PromotionTarget> promotionTargets(List<Promotion> active) {
        var promotionIds = active.stream().map(Promotion::id).toList();
        if (promotionIds.isEmpty()) {
            return List.of();
        }
        return promotionTargets.findByPromocionIdIn(promotionIds);
    }

    private Map<UUID, Product> productMap(CommercialDocument document, List<DocumentLine> productLines) {
        var ids = productLines.stream()
                .map(DocumentLine::getProductoId)
                .distinct()
                .toList();
        var result = new HashMap<UUID, Product>();
        products.findAllByStoreIdAndIdIn(document.getTiendaId(), ids)
                .forEach(product -> result.put(product.getId(), product));
        return result;
    }

    private static PromotionEvaluationLine evaluationLine(
            CommercialDocument document,
            DocumentLine line,
            Product product) {
        if (product == null) {
            throw new IllegalStateException("Producto de linea no encontrado en la tienda");
        }
        var globalFactor = BigDecimal.ONE.subtract(document.getDescuentoGlobal().movePointLeft(2));
        var payableUnitAmount = line.getTotal().multiply(globalFactor)
                .divide(line.getCantidad(), 6, Money.ROUNDING);
        return new PromotionEvaluationLine(
                line.getPosicion(),
                line.getProductoId(),
                product.getFamilyId(),
                product.getSubfamilyId(),
                line.getCantidad(),
                line.getPrecioUnitario(),
                line.isImpuestosIncluidos(),
                line.getRegimenImpuesto(),
                line.getPorcentajeImpuesto(),
                line.getDescuento().signum() > 0 || document.getDescuentoGlobal().signum() > 0,
                product.getDiscountType() != DiscountType.NONE,
                payableUnitAmount);
    }

    private void generatePromotionalCoupons(
            CommercialDocument document,
            PromotionContext context) {
        if (!PROMOTION_SALES_DOCUMENTS.contains(document.getTipo())) {
            return;
        }
        var couponPromotions = context.promotions().stream()
                .filter(DocumentService::isCouponPromotion)
                .toList();
        couponPromotions.stream()
                .filter(promotion -> matchesAnyEligibleLine(
                        promotion, context.lines(), context.targets()))
                .map(promotion -> couponCommand(document, promotion, context))
                .flatMap(Optional::stream)
                .forEach(promotionalCoupons::generateAfterTicketConfirmation);
    }

    /**
     * Freezes coupon benefits produced by the newly scanned segment of a historical
     * replay. Historical lines are deliberately excluded so their coupons are never
     * issued a second time.
     */
    List<HistoricalTicketReplayMetadata.GeneratedCoupon>
            historicalReplayGeneratedCoupons(
                    CommercialDocument combined,
                    int historicalLineCount,
                    List<DocumentLineCommand> requestedCurrentLines) {
        if (historicalLineCount < 0
                || historicalLineCount > combined.getLineas().size()) {
            throw new IllegalArgumentException(
                    "historicalLineCount fuera de rango");
        }
        var current = new CommercialDocument(
                combined.getTiendaId(),
                combined.getAlmacenId(),
                combined.getTipo(),
                combined.getFecha(),
                combined.getCreadoPor(),
                BigDecimal.ZERO);
        current.setParties(combined.getClienteId(), null, null);
        combined.getLineas().stream()
                .filter(line -> line.getPosicion() > historicalLineCount)
                .map(DocumentLineCommand::from)
                .forEach(line -> current.addLine(line.toEntity(current)));
        if (current.getLineas().stream().noneMatch(line ->
                line.getLineType() == DocumentLineType.PRODUCT
                        && line.getCantidad().signum() > 0)) {
            return List.of();
        }
        var beforeAutomaticAndCheckoutDiscounts = new CommercialDocument(
                combined.getTiendaId(),
                combined.getAlmacenId(),
                combined.getTipo(),
                combined.getFecha(),
                combined.getCreadoPor(),
                BigDecimal.ZERO);
        beforeAutomaticAndCheckoutDiscounts.setParties(
                combined.getClienteId(), null, null);
        List.copyOf(requestedCurrentLines == null ? List.of() : requestedCurrentLines)
                .forEach(line -> beforeAutomaticAndCheckoutDiscounts.addLine(
                        line.toEntity(beforeAutomaticAndCheckoutDiscounts)));
        var evaluatedContext = promotionContext(beforeAutomaticAndCheckoutDiscounts);
        return evaluatedContext.promotions().stream()
                .filter(DocumentService::isCouponPromotion)
                .filter(promotion -> matchesAnyEligibleLine(
                        promotion, evaluatedContext.lines(), evaluatedContext.targets()))
                .map(promotion -> generatedCouponSnapshot(
                        current, promotion, evaluatedContext))
                .flatMap(Optional::stream)
                .toList();
    }

    private void generateHistoricalReplayCurrentCoupons(
            CommercialDocument document,
            HistoricalTicketReplayMetadata replay) {
        if (replay == null || replay.currentGeneratedCoupons().isEmpty()) {
            return;
        }
        for (var coupon : replay.currentGeneratedCoupons()) {
            promotionalCoupons.generateAfterTicketConfirmation(
                    new PromotionalCouponService.CreationCommand(
                            organization.currentCompany().getId(),
                            document.getTiendaId(),
                            coupon.promotionId(),
                            document.getId(),
                            document.getClienteId(),
                            coupon.memberId(),
                            coupon.customerSegment(),
                            coupon.memberCategoryId(),
                            coupon.benefitType(),
                            coupon.amount(),
                            coupon.percent(),
                            coupon.maximumDiscount(),
                            coupon.minimumAmount(),
                            coupon.validFrom(),
                            coupon.validUntil()));
            promotions.findById(coupon.promotionId())
                    .ifPresent(Promotion::markUsed);
        }
    }

    /**
     * Direct promotions were evaluated while the current segment was quoted. The
     * immutable replay snapshot must persist their usage at confirmation time, but
     * must never mark promotions that only belong to the historical segment.
     */
    void markHistoricalReplayCurrentPromotions(
            CommercialDocument document,
            HistoricalTicketReplayMetadata replay) {
        if (replay == null || replay.historicalLineCount() == null) {
            return;
        }
        document.getLineas().stream()
                .filter(line -> line.getPosicion() > replay.historicalLineCount())
                .filter(line -> line.getLineType() == DocumentLineType.PROMOTION)
                .map(DocumentLine::getPromotionVersionId)
                .filter(Objects::nonNull)
                .distinct()
                .map(promotions::findById)
                .flatMap(Optional::stream)
                .forEach(Promotion::markUsed);
    }

    private Optional<PromotionalCouponService.CreationCommand> couponCommand(
            CommercialDocument document,
            Promotion promotion,
            PromotionContext context) {
        var snapshot = generatedCouponSnapshot(document, promotion, context);
        if (snapshot.isEmpty()) {
            return Optional.empty();
        }
        var generated = snapshot.orElseThrow();
        promotion.markUsed();
        return Optional.of(new PromotionalCouponService.CreationCommand(
                organization.currentCompany().getId(),
                document.getTiendaId(),
                generated.promotionId(),
                document.getId(),
                document.getClienteId(),
                generated.memberId(),
                generated.customerSegment(),
                generated.memberCategoryId(),
                generated.benefitType(),
                generated.amount(),
                generated.percent(),
                generated.maximumDiscount(),
                generated.minimumAmount(),
                generated.validFrom(),
                generated.validUntil()));
    }

    private Optional<HistoricalTicketReplayMetadata.GeneratedCoupon>
            generatedCouponSnapshot(
                    CommercialDocument document,
                    Promotion promotion,
                    PromotionContext context) {
        if (!isCouponPromotion(promotion)) {
            return Optional.empty();
        }
        var minimum = promotion.minimumAmount();
        var finalPayable = document.getTotal().max(BigDecimal.ZERO);
        if (minimum != null && finalPayable.compareTo(minimum) < 0) {
            return Optional.empty();
        }
        var benefitType = couponBenefitType(promotion);
        if (benefitType.isEmpty()) {
            return Optional.empty();
        }
        var validFrom = couponValidFrom(document.getFecha(), promotion);
        var validUntil = couponValidUntil(validFrom, promotion);
        if (validUntil == null || validUntil.isBefore(validFrom)) {
            return Optional.empty();
        }
        return Optional.of(new HistoricalTicketReplayMetadata.GeneratedCoupon(
                promotion.id(),
                context.customer().memberId(),
                promotion.customerSegment(),
                promotion.memberCategoryId(),
                benefitType.get(),
                promotion.couponAmount(),
                promotion.couponPercent(),
                promotion.couponMaximumDiscount(),
                promotion.couponMinimumAmount(),
                atStartOfDay(validFrom),
                atStartOfDay(validUntil)));
    }

    private static Optional<PromotionalCouponBenefitType> couponBenefitType(Promotion promotion) {
        if (promotion.couponAmount() != null) {
            return Optional.of(PromotionalCouponBenefitType.AMOUNT);
        }
        if (promotion.couponPercent() != null) {
            return Optional.of(PromotionalCouponBenefitType.PERCENT);
        }
        return Optional.empty();
    }

    private LocalDate couponValidFrom(LocalDate documentDate, Promotion promotion) {
        if (promotion.couponValidFromDate() != null) {
            return promotion.couponValidFromDate();
        }
        if (promotion.couponValidFromDays() != null) {
            return documentDate.plusDays(promotion.couponValidFromDays());
        }
        return documentDate;
    }

    private LocalDate couponValidUntil(LocalDate validFrom, Promotion promotion) {
        if (promotion.couponValidUntilDate() != null) {
            return promotion.couponValidUntilDate();
        }
        if (promotion.couponValidDays() != null) {
            return validFrom.plusDays(promotion.couponValidDays());
        }
        return null;
    }

    private Instant atStartOfDay(LocalDate date) {
        return date.atStartOfDay(clock.getZone()).toInstant();
    }

    private List<Promotion> activePromotions(
            CommercialDocument document,
            AuthoritativePromotionPricing.CustomerContext customer) {
        var documentDate = document.getFecha();
        return promotions.findByEmpresaIdAndEstado(
                        organization.currentCompany().getId(), PromotionStatus.ACTIVE).stream()
                .filter(promotion -> appliesOnDate(promotion, documentDate))
                .filter(promotion -> promotionPricing.matchesSegment(promotion, customer))
                .toList();
    }

    private List<PromotionEvaluationLine> promotionEvaluationLines(CommercialDocument document) {
        var productLines = document.getLineas().stream()
                .filter(line -> line.getLineType() == DocumentLineType.PRODUCT)
                .filter(line -> line.getCantidad().signum() > 0)
                .toList();
        if (productLines.isEmpty()) {
            return List.of();
        }
        var productsById = productMap(document, productLines);
        return productLines.stream()
                .filter(line -> {
                    var product = productsById.get(line.getProductoId());
                    return product != null && !"0".equals(product.getCode());
                })
                .map(line -> evaluationLine(document, line, productsById.get(line.getProductoId())))
                .toList();
    }

    private static boolean matchesAnyEligibleLine(
            Promotion promotion,
            List<PromotionEvaluationLine> lines,
            List<PromotionTarget> targets) {
        var promotionTargets = targets.stream()
                .filter(target -> target.promotionId().equals(promotion.id()))
                .toList();
        if (promotionTargets.isEmpty()) {
            return promotion.scope() == PromotionScope.SALE
                    && lines.stream().anyMatch(line -> line.discountable() && !line.manualDiscount());
        }
        return lines.stream()
                .filter(PromotionEvaluationLine::discountable)
                .filter(line -> !line.manualDiscount())
                .anyMatch(line -> promotionTargets.stream().anyMatch(target ->
                        (target.type() == PromotionTargetType.PRODUCT
                                && target.targetId().equals(line.productId()))
                                || (target.type() == PromotionTargetType.FAMILY
                                && target.targetId().equals(line.familyId()))
                                || (target.type() == PromotionTargetType.SUBFAMILY
                                && target.targetId().equals(line.subfamilyId()))));
    }

    private static boolean appliesOnDate(Promotion promotion, LocalDate date) {
        return !date.isBefore(promotion.startDate())
                && (promotion.endDate() == null || !date.isAfter(promotion.endDate()));
    }

    private static boolean isDirectLinePromotion(Promotion promotion) {
        return (promotion.scope() == PromotionScope.SALE
                || promotion.scope() == PromotionScope.PRODUCT_LIST
                || promotion.scope() == PromotionScope.FAMILY
                || promotion.scope() == PromotionScope.SUBFAMILY)
                && promotion.type() != PromotionType.PURCHASE_THRESHOLD_COUPON;
    }

    private static boolean isCouponPromotion(Promotion promotion) {
        return promotion.generatesCoupon()
                || promotion.type() == PromotionType.PURCHASE_THRESHOLD_COUPON;
    }

    private record PromotionContext(
            List<Promotion> promotions,
            List<PromotionTarget> targets,
            List<PromotionEvaluationLine> lines,
            AuthoritativePromotionPricing.CustomerContext customer) {

        private static PromotionContext empty() {
            return new PromotionContext(
                    List.of(), List.of(), List.of(),
                    AuthoritativePromotionPricing.CustomerContext.anonymous());
        }
    }

    private void enqueueConfirmedDocument(CommercialDocument document, UUID terminalId) {
        enqueueDocumentEvent(document, terminalId, SyncOperation.CONFIRMAR);
    }

    private void enqueueDocumentEvent(
            CommercialDocument document, UUID terminalId, SyncOperation operation) {
        documentSync.schedule(organization.currentCompany().getId(), document, terminalId, operation);
    }

    @Transactional(readOnly = true)
    public CommercialDocument loadForPrint(UUID id) {
        return find(id);
    }

    @Transactional(readOnly = true)
    public TicketPrintView loadTicketPrintView(UUID id) {
        var sale = loadForPrint(id);
        return relations.findOriginId(sale.getId(), DocumentRelationType.COMPENSA)
                .map(this::loadForPrint)
                .map(refund -> ticketPrintViewFromExchange(sale, refund))
                .orElseGet(() -> ticketPrintView(sale));
    }

    private BigDecimal couponEligiblePendingAmount(CommercialDocument ticket) {
        var eligible = discountEligibleProductIds(ticket);
        return Money.euros(DocumentPercentDiscountAllocator
                .finalEligibleFiscalNets(ticket, eligible)
                .values().stream()
                .map(DocumentPercentDiscountAllocator.FiscalNet::total)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    @Transactional(readOnly = true)
    public Optional<CommercialDocument> findCompensatingOrigin(UUID saleDocumentId) {
        return relations.findOriginId(
                        Objects.requireNonNull(saleDocumentId, "saleDocumentId"),
                        DocumentRelationType.COMPENSA)
                .map(this::loadForPrint);
    }

    @Transactional(readOnly = true)
    public TicketPrintView loadRenderedTicketPrintView(UUID id) {
        var sale = loadForPrint(id);
        // Compatibility endpoint: old clients cannot consume a print set, so
        // they receive at least the fiscal replacement sale, never the
        // non-fiscal combined exchange summary.
        return renderTicketPrintView(sale, ticketPrintView(sale));
    }

    @Transactional(readOnly = true)
    public TicketPrintSet loadLatestTerminalTicketPrintSet(Authentication authentication) {
        var ticketId = documents.findLatestIssuedTicketIds(
                        organization.currentStore().getId(),
                        currentTerminal.terminalId(authentication),
                        org.springframework.data.domain.PageRequest.of(0, 1))
                .stream()
                .findFirst()
                .orElseThrow(TicketNotFoundException::new);
        // Do not fall back to an older ticket when the latest cannot be printed.
        return loadRenderedTicketPrintSet(ticketId);
    }

    /**
     * Reconstructs the complete printable set for a ticket. In a compensating
     * exchange the rectification is intentionally returned first, followed by
     * the replacement sale; the combined view is informational and must never
     * be sent to a fiscal printer automatically.
     */
    @Transactional(readOnly = true)
    public TicketPrintSet loadRenderedTicketPrintSet(UUID id) {
        var sale = loadForPrint(id);
        return relations.findOriginId(sale.getId(), DocumentRelationType.COMPENSA)
                .map(this::loadForPrint)
                .map(refund -> new TicketPrintSet(
                        renderTicketPrintView(sale, ticketPrintView(sale)),
                        List.of(renderTicketPrintView(refund, ticketPrintView(refund))),
                        ticketPrintViewFromExchange(sale, refund)))
                .orElseGet(() -> new TicketPrintSet(
                        renderTicketPrintView(sale, ticketPrintView(sale)),
                        List.of(),
                        null));
    }

    public record TicketPrintSet(
            TicketPrintView printTicket,
            List<TicketPrintView> additionalPrintTickets,
            TicketPrintView nonFiscalSummary) {

        public TicketPrintSet {
            Objects.requireNonNull(printTicket, "printTicket");
            additionalPrintTickets = additionalPrintTickets == null
                    ? List.of()
                    : List.copyOf(additionalPrintTickets);
            if (nonFiscalSummary != null && !nonFiscalSummary.nonFiscalSummary()) {
                throw new IllegalArgumentException(
                        "nonFiscalSummary must be explicitly marked as non-fiscal");
            }
        }
    }

    public TicketPrintView renderTicketPrintView(
            CommercialDocument document, TicketPrintView view) {
        if (view != null && view.nonFiscalSummary()) {
            // A compensating exchange is represented fiscally by the negative
            // rectification and the replacement sale. The combined customer
            // summary must never inherit either document's QR or Jasper raster.
            return view;
        }
        var printable = withFiscalQr(view);
        if (ticketJasperRenderer == null) {
            return printable;
        }
        try {
            var rendered = ticketJasperRenderer.renderForPrint(document);
            return printable.withRenderedDocument(rendered.pdf(), rendered.png());
        } catch (RuntimeException exception) {
            if (printFailures != null) printFailures.record(exception);
            LOGGER.warn("Configured ticket rendering failed for document {}",
                    document.getId(), exception);
            return printable;
        }
    }

    public TicketPrintView ticketPrintView(CommercialDocument document) {
        return TicketPrintView.from(document);
    }

    public TicketPrintView ticketPrintView(
            CommercialDocument document, List<RefundTender> refundPayouts) {
        return TicketPrintView.from(document, refundPayouts);
    }

    public TicketPrintView ticketPrintViewFromExchange(
            CommercialDocument sale, CommercialDocument refund) {
        return TicketPrintView.fromExchange(sale, refund);
    }

    /** Preflight used by print routes that render directly from the database. */
    public void requireFiscalQrReadyForPrint(UUID documentId) {
        resolveFiscalQrImage(documentId);
    }

    private TicketPrintView withFiscalQr(TicketPrintView view) {
        if (view == null || view.documentId() == null) {
            return view;
        }
        if (view.nonFiscalSummary()) {
            return view;
        }
        var fiscalQrImage = resolveFiscalQrImage(view.documentId());
        return fiscalQrImage
                .map(qr -> view.withFiscalQr(qr.url(), qr.dataUrl(), qr.fiscal()))
                .orElse(view);
    }

    private Optional<ResolvedFiscalQrImage> resolveFiscalQrImage(UUID documentId) {
        if (fiscalQr == null || fiscalQrImages == null) {
            throw new IllegalStateException("fiscal_qr_printing_services_unavailable");
        }
        var fiscalData = fiscalQr.resolveForPrint(documentId);
        if (fiscalData.isEmpty()) {
            return Optional.empty();
        }
        try {
            var url = fiscalData.orElseThrow().url();
            var image = fiscalQrImages.png(url, 240);
            var bytes = image.bytes();
            if (!"image/png".equals(image.contentType()) || !isPng(bytes)) {
                throw new IllegalStateException("invalid_fiscal_qr_png");
            }
            var dataUrl = "data:image/png;base64,"
                    + java.util.Base64.getEncoder().encodeToString(bytes);
            return Optional.of(new ResolvedFiscalQrImage(
                    url,
                    dataUrl,
                    fiscalData.orElseThrow().hasFrozenMetadata()
                            ? fiscalData.orElseThrow().toView() : null));
        } catch (RuntimeException exception) {
            if (exception instanceof FiscalQrUnavailableException unavailable) {
                throw unavailable;
            }
            throw new FiscalQrUnavailableException(
                    documentId,
                    FiscalQrUnavailableException.Reason.IMAGE_GENERATION_FAILED,
                    exception);
        }
    }

    private static boolean isPng(byte[] value) {
        byte[] signature = new byte[] {
                (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        if (value == null || value.length < signature.length) {
            return false;
        }
        for (int index = 0; index < signature.length; index++) {
            if (value[index] != signature[index]) {
                return false;
            }
        }
        return true;
    }

    private record ResolvedFiscalQrImage(
            String url, String dataUrl, FiscalPrintView fiscal) {}

    @Transactional(readOnly = true)
    public List<CommercialDocument> listTickets() {
        return documents.findAllByStoreAndTypesOrderByRecency(
                organization.currentStore().getId(), List.of(CommercialDocumentType.TICKET));
    }

    // Cancels the ticket and requests stock reversal only if it was originally applied.
    @Transactional
    public CommercialDocument cancelTicket(
            UUID id, Authentication authentication, String reason) {
        var ticket = find(id);
        if (ticket.getTipo() != CommercialDocumentType.TICKET) {
            throw new IllegalArgumentException("el documento no es un ticket");
        }
        if (relations.existsByOrigen_IdAndTipo(
                ticket.getId(), DocumentRelationType.FACTURA_DE)) {
            throw new IllegalStateException(
                    "el ticket facturado debe corregirse con factura rectificativa");
        }
        if (vouchers.hasVoucherImpact(ticket)) {
            throw new IllegalStateException(
                    "el ticket con vale debe corregirse con un documento rectificativo");
        }
        var userId = organization.currentUser(authentication).getId();
        var terminalId = currentTerminalOrNull(authentication);
        var cancelledAt = Instant.now(clock);
        ticket.cancel(userId, cancelledAt, reason);
        if (ticket.isOrigenStock()) {
            stockGateway.cancel(ticket);
        }
        var saved = documents.save(ticket);
        operationalEvents.record(saved, DocumentOperationalEventType.ANULADO,
                userId, terminalId, cancelledAt, Map.of("motivo", reason.trim()));
        fiscalIntegration.registerTicketCancellation(saved);
        enqueueDocumentEvent(saved, terminalId, SyncOperation.ANULAR);
        controlAlerts.detectTicketCancelled(saved, terminalId, authentication);
        return saved;
    }

    @Transactional(readOnly = true)
    public TicketCancellationValidation validateTicketCancellation(UUID id) {
        var ticket = findDetailed(id);
        requireCancellableTicket(ticket);
        var voucherPlan = vouchers.cancellationPlan(ticket);
        memberLoyalty.validateTicketCancellation(ticket);
        var manualReferences = ticket.getPagos().stream()
                .filter(DocumentService::requiresManualCancellationReference)
                .map(payment -> new ManualCancellationReference(
                        payment.getId(),
                        payment.getMetodoPago().getNombre(),
                        payment.getImporte()))
                .toList();
        var cashAmount = ticket.getPagos().stream()
                .filter(payment -> !isReturnCreditPayment(payment))
                .filter(payment -> payment.getMetodoPago().isCash())
                .map(DocumentPayment::getImporte)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        var integratedCardPayments = ticket.getPagos().stream()
                .filter(payment -> payment.getCardMode()
                        == com.tpverp.backend.terminal.PaymentCardMode.INTEGRATED)
                .map(payment -> new IntegratedCardCancellation(
                        payment.getId(), payment.getImporte()))
                .toList();
        return new TicketCancellationValidation(
                ticket,
                voucherPlan,
                manualReferences,
                integratedCardPayments,
                Money.euros(cashAmount),
                ticket.getPagos().stream()
                        .filter(payment -> !isReturnCreditPayment(payment))
                        .anyMatch(payment -> payment.getMetodoPago().isCash()
                                && payment.getMetodoPago().isAbreCajaRegistradora()));
    }

    @Transactional
    public TicketCancellationApplied applyCompensatedTicketCancellation(
            UUID id,
            Authentication authentication,
            String reason,
            UUID authorizerUserId,
            String authorizerUserName,
            boolean delegated,
            Map<String, String> manualCompensations) {
        var storeId = organization.currentStore().getId();
        var ticket = documents.findLockedDocument(id, storeId)
                .orElseThrow(() -> new IllegalArgumentException("documento no encontrado"));
        requireCancellableTicket(ticket);
        var validation = validateCancellationDetails(ticket);
        requireManualCancellationReferences(
                validation.manualReferences(), manualCompensations);
        var cancelledAt = Instant.now(clock);
        var returnCreditAmount = returnCreditPaymentTotal(ticket);
        var voucherResult = vouchers.compensateCancellation(ticket, authorizerUserId);
        memberLoyalty.compensateTicketCancellation(ticket);
        if (returnCreditAmount.signum() > 0) {
            memberLoyalty.restoreReturnCreditAfterTicketCancellation(
                    ticket,
                    returnCreditAmount,
                    vouchers.expirationInstantFor(
                            ticket.getTiendaId(), cancelledAt));
        }
        var terminalId = currentTerminal.terminalId(authentication);
        cashPayments.recordTicketCancellation(
                terminalId, ticket, validation.cashAmount(), authorizerUserId);
        var operator = organization.currentUser(authentication);
        ticket.cancel(operator.getId(), cancelledAt, reason);
        if (ticket.isOrigenStock()) {
            stockGateway.cancel(ticket);
        }
        var saved = documents.save(ticket);
        var eventData = new LinkedHashMap<String, Object>();
        eventData.put("motivo", reason.trim());
        eventData.put("operadorUsuarioId", operator.getId().toString());
        eventData.put("autorizadorUsuarioId", authorizerUserId.toString());
        eventData.put("autorizadorUsuario", authorizerUserName);
        eventData.put("autorizacionDelegada", delegated);
        eventData.put("compensacionesManuales",
                manualCompensations == null ? Map.of() : manualCompensations);
        operationalEvents.record(saved, DocumentOperationalEventType.ANULADO,
                operator.getId(), terminalId, cancelledAt, eventData);
        fiscalIntegration.registerTicketCancellation(saved);
        enqueueDocumentEvent(saved, terminalId, SyncOperation.ANULAR);
        controlAlerts.detectTicketCancelled(
                saved, terminalId, authorizerUserId, authorizerUserName,
                delegated, authentication);
        return new TicketCancellationApplied(
                saved,
                voucherResult,
                validation.cashAmount(),
                validation.openCashDrawer());
    }

    private TicketCancellationValidation validateCancellationDetails(
            CommercialDocument ticket) {
        var voucherPlan = vouchers.cancellationPlan(ticket);
        memberLoyalty.validateTicketCancellation(ticket);
        var manualReferences = ticket.getPagos().stream()
                .filter(DocumentService::requiresManualCancellationReference)
                .map(payment -> new ManualCancellationReference(
                        payment.getId(),
                        payment.getMetodoPago().getNombre(),
                        payment.getImporte()))
                .toList();
        var integrated = ticket.getPagos().stream()
                .filter(payment -> payment.getCardMode()
                        == com.tpverp.backend.terminal.PaymentCardMode.INTEGRATED)
                .map(payment -> new IntegratedCardCancellation(
                        payment.getId(), payment.getImporte()))
                .toList();
        var cashAmount = ticket.getPagos().stream()
                .filter(payment -> !isReturnCreditPayment(payment))
                .filter(payment -> payment.getMetodoPago().isCash())
                .map(DocumentPayment::getImporte)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new TicketCancellationValidation(
                ticket, voucherPlan, manualReferences, integrated,
                Money.euros(cashAmount),
                ticket.getPagos().stream()
                        .filter(payment -> !isReturnCreditPayment(payment))
                        .anyMatch(payment -> payment.getMetodoPago().isCash()
                                && payment.getMetodoPago().isAbreCajaRegistradora()));
    }

    private void requireCancellableTicket(CommercialDocument ticket) {
        if (ticket.getTipo() != CommercialDocumentType.TICKET
                || ticket.getEstado() != DocumentStatus.CONFIRMADO) {
            throw new IllegalStateException("solo se puede anular un ticket confirmado");
        }
        if (relations.existsByOrigen_IdAndTipo(
                ticket.getId(), DocumentRelationType.FACTURA_DE)) {
            throw new IllegalStateException(
                    "el ticket facturado debe corregirse con factura rectificativa");
        }
        if (relations.existsByOrigen_IdAndTipo(
                ticket.getId(), DocumentRelationType.RECTIFICA)) {
            throw new TicketHasPreviousReturnsException();
        }
    }

    private static boolean requiresManualCancellationReference(
            DocumentPayment payment) {
        return !isReturnCreditPayment(payment)
                && payment.getMetodoPago().isRequiereReferencia()
                && (payment.getCardMode()
                                == com.tpverp.backend.terminal.PaymentCardMode.MANUAL
                        || "TRANSFERENCIA".equalsIgnoreCase(
                                payment.getMetodoPago().getNombre()));
    }

    private static boolean isReturnCreditPayment(DocumentPayment payment) {
        return RETURN_CREDIT_METHOD.equalsIgnoreCase(
                payment.getMetodoPago().getNombre());
    }

    private static BigDecimal returnCreditPaymentTotal(CommercialDocument ticket) {
        return Money.euros(ticket.getPagos().stream()
                .filter(DocumentService::isReturnCreditPayment)
                .map(DocumentPayment::getImporte)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private static void requireManualCancellationReferences(
            List<ManualCancellationReference> requirements,
            Map<String, String> references) {
        var values = references == null ? Map.<String, String>of() : references;
        for (var requirement : requirements) {
            var reference = values.get(requirement.paymentId().toString());
            if (reference == null || reference.isBlank()) {
                throw new IllegalArgumentException(
                        "la referencia de devoluciÃ³n es obligatoria para "
                                + requirement.paymentMethod());
            }
        }
    }

    // Converts a confirmed ticket into an F3 invoice without duplicating stock or cash movements.
    @Transactional
    public CommercialDocument convertTicketToInvoice(
            UUID ticketId,
            UUID customerId,
            String authorizerUsername,
            String authorizerPassword,
            Authentication authentication) {
        var ticket = documents.findLockedDocument(
                        ticketId, organization.currentStore().getId())
                .orElseThrow(() -> new IllegalArgumentException("documento no encontrado"));
        if (ticketCancellations.hasActiveCancellation(ticketId)) {
            throw new IllegalStateException(
                    "el ticket tiene una anulaciÃ³n en curso");
        }
        if (ticket.getTipo() != CommercialDocumentType.TICKET
                || ticket.getEstado() != DocumentStatus.CONFIRMADO) {
            throw new IllegalStateException("solo se puede facturar un ticket confirmado");
        }
        var existingInvoiceId = relations.findDocumentIdByOriginIdAndType(
                ticket.getId(), DocumentRelationType.FACTURA_DE);
        if (existingInvoiceId.isPresent()) {
            var existingInvoice = documents.findLockedDocument(
                            existingInvoiceId.orElseThrow(), organization.currentStore().getId())
                    .orElseThrow(() -> new IllegalStateException(
                            "la factura vinculada al ticket no esta disponible"));
            if (!Objects.equals(existingInvoice.getClienteId(), customerId)) {
                throw new TicketAlreadyInvoicedException();
            }
            return existingInvoice;
        }
        if (relations.existsByOrigen_IdAndTipo(ticket.getId(), DocumentRelationType.RECTIFICA)) {
            throw new IllegalStateException(
                    "el ticket tiene devoluciones y no puede convertirse directamente en factura");
        }
        var invoice = invoiceFromTicket(ticket, customerId, authentication);
        var terminalId = currentTerminalOrNull(authentication);
        invoice.assignOriginTerminal(terminalId);
        validateConfirmation(invoice);
        var authorization = saleOperationSecurity.authorize(
                SaleOperationCode.CONVERT_TICKET_TO_INVOICE,
                authorizerUsername,
                authorizerPassword,
                authentication);
        invoice.confirm(nextNumber(invoice), organization.currentUser(authentication).getId(),
                Instant.now(clock), false);
        invoice.settleFromPaidTicket(ticket);
        captureInvoicePrintSnapshot(invoice);
        var saved = documents.save(invoice);
        recordCreated(saved);
        recordConfirmed(saved, terminalId);
        relations.save(new DocumentRelation(saved, ticket, DocumentRelationType.FACTURA_DE));
        var eventData = new LinkedHashMap<String, Object>();
        eventData.put("documentoRelacionadoId", saved.getId().toString());
        eventData.put("operatorUserId", authorization.operator().getId().toString());
        eventData.put("operatorUsername", authorization.operator().getUserName());
        eventData.put("authorizerUserId", authorization.authorizer().getId().toString());
        eventData.put("authorizerUsername", authorization.authorizer().getUserName());
        eventData.put("delegated", authorization.delegated());
        operationalEvents.record(ticket, DocumentOperationalEventType.CONVERTIDO,
                authorization.operator().getId(), terminalId, Instant.now(clock),
                Map.copyOf(eventData));
        fiscalIntegration.registerInvoiceFromTicket(saved, ticket);
        enqueueConfirmedDocument(saved, terminalId);
        return saved;
    }

    private void captureInvoicePrintSnapshot(CommercialDocument document) {
        if (document.getTipo() == CommercialDocumentType.TICKET) {
            if (invoicePrintSnapshots != null && document.getTicketPrintFiscalProfile() == null) {
                document.captureTicketPrintFiscalProfile(invoicePrintSnapshots.currentFiscalProfile());
            }
            return;
        }
        if (invoicePrintSnapshots != null
                && (document.getTipo() == CommercialDocumentType.FACTURA_VENTA
                || document.getTipo() == CommercialDocumentType.RECTIFICATIVA_VENTA
                || document.getTipo() == CommercialDocumentType.ALBARAN_VENTA)
                && document.getInvoicePrintSnapshot() == null) {
            var templateType = switch (document.getTipo()) {
                case ALBARAN_VENTA -> DocumentTemplateType.ALBARAN_VENTA;
                default -> DocumentTemplateType.FACTURA_VENTA;
            };
            document.captureInvoicePrintSnapshot(
                    invoicePrintSnapshots.create(templateType));
        }
    }

    public record ManualCancellationReference(
            UUID paymentId,
            String paymentMethod,
            BigDecimal amount) {
    }

    public record IntegratedCardCancellation(
            UUID paymentId,
            BigDecimal amount) {
    }

    public record TicketCancellationValidation(
            CommercialDocument ticket,
            VoucherService.VoucherCancellationPlan vouchers,
            List<ManualCancellationReference> manualReferences,
            List<IntegratedCardCancellation> integratedCardPayments,
            BigDecimal cashAmount,
            boolean openCashDrawer) {
    }

    public record TicketCancellationApplied(
            CommercialDocument ticket,
            VoucherService.VoucherCancellationResult vouchers,
            BigDecimal cashAmount,
            boolean openCashDrawer) {
    }

    @Transactional
    public CommercialDocument createInvoice(
            DocumentCommand command, Authentication authentication) {
        requireType(command, INVOICES);
        if (command.tipo() == CommercialDocumentType.RECTIFICATIVA_VENTA) {
            throw new IllegalArgumentException(
                    "Use el flujo especifico de factura rectificativa de venta");
        }
        requireDocumentWritePermission(
                command.tipo(), authentication, CorePermissionBootstrap.INVOICES_WRITE);
        var draft = createDraft(command, authentication);
        applyRequestedLegacyGlobalDiscount(
                draft, resolvedDocumentPercent(command), authentication);
        var saved = documents.save(draft);
        recordCreated(saved);
        return saved;
    }

    @Transactional(readOnly = true)
    CommercialDocument pendingSaleDraft(
            UUID id, Long expectedVersion, Authentication authentication) {
        var draft = documents.findByIdAndTiendaId(
                        Objects.requireNonNull(id, "id"),
                        organization.currentStore().getId())
                .orElseThrow(() -> new IllegalArgumentException("documento no encontrado"));
        requireEditablePendingSaleDraft(draft, expectedVersion, authentication);
        return draft;
    }

    @Transactional
    CommercialDocument updatePendingSaleDraft(
            UUID id,
            Long expectedVersion,
            DocumentCommand command,
            LocalDate dueDate,
            Authentication authentication) {
        var draft = lockPendingSaleDraft(id, expectedVersion, authentication);
        replacePendingSaleDraft(draft, command, dueDate, authentication);
        var saved = documents.saveAndFlush(draft);
        operationalEvents.record(saved, DocumentOperationalEventType.MODIFICADO,
                organization.currentUser(authentication).getId(),
                currentTerminalOrNull(authentication), Instant.now(clock));
        return saved;
    }

    @Transactional
    CommercialDocument completePendingSaleDraft(
            UUID id,
            Long expectedVersion,
            DocumentCommand replacement,
            LocalDate dueDate,
            List<PaymentCommand> payments,
            Authentication authentication) {
        var draft = lockPendingSaleDraft(id, expectedVersion, authentication);
        if (replacement != null) {
            replacePendingSaleDraft(draft, replacement, dueDate, authentication);
            operationalEvents.record(draft, DocumentOperationalEventType.MODIFICADO,
                    organization.currentUser(authentication).getId(),
                    currentTerminalOrNull(authentication), Instant.now(clock));
        }
        var manualControl = replacement == null
                ? ControlAlertDetectionService.ManualDiscountSnapshot.globalOnly(
                        persistedManualDocumentPercent(draft))
                : captureManualControlSnapshot(replacement, draft, 0, 0);
        return completePreparedPendingSale(draft, payments, authentication, manualControl);
    }

    boolean pendingSaleDraftMatches(
            CommercialDocument draft,
            CustomerPendingSaleController.CreateRequest request) {
        if (!Objects.equals(draft.getAlmacenId(), request.warehouseId())
                || draft.getTipo() != request.type()
                || !Objects.equals(draft.getFecha(), request.date())
                || !Objects.equals(draft.getClienteId(), request.customerId())
                || (request.customerAddressId() != null && !Objects.equals(draft.getCustomerAddressId(), request.customerAddressId()))
                || !Objects.equals(draft.getDueDate(), request.dueDate())
                || persistedManualDocumentPercent(draft).compareTo(
                        resolvedDocumentPercent(
                                request.globalDiscount(),
                                request.documentDiscountPercent())) != 0
                || draft.isWholesaleMode() != request.wholesaleMode()
                || !Objects.equals(normalizedComment(draft.getComentarioInterno()),
                        normalizedComment(request.internalComment()))) {
            return false;
        }
        var persisted = draft.getLineas().stream()
                .filter(line -> line.getLineType() == DocumentLineType.PRODUCT)
                .toList();
        var requested = request.lines() == null ? List.<DocumentRequest.LineRequest>of()
                : request.lines();
        if (persisted.size() != requested.size()) return false;
        for (var index = 0; index < persisted.size(); index++) {
            var line = persisted.get(index);
            var value = requested.get(index);
            if (!line.getId().toString().equals(value.cartLineId())
                    || !Objects.equals(line.getProductoId(), value.productoId())
                    || line.getCantidad().compareTo(value.cantidad()) != 0
                    || !Objects.equals(line.getCodigo(), value.codigo())
                    || !Objects.equals(line.getNombre(), value.nombre())
                    || !Objects.equals(line.getTarifa(), value.tarifa())
                    || line.getPrecioUnitario().compareTo(value.precioUnitario()) != 0
                    || line.getDescuento().compareTo(value.descuento()) != 0
                    || line.isImpuestosIncluidos() != value.impuestosIncluidos()
                    || !Objects.equals(line.getRegimenImpuesto(), value.regimenImpuesto())
                    || line.getPorcentajeImpuesto().compareTo(value.porcentajeImpuesto()) != 0
                    || !line.getSerialNumbers().equals(
                            value.serialNumbers() == null ? List.of() : value.serialNumbers())
                    || line.isTemporaryNameOverride() != value.temporaryNameOverride()
                    || line.isTemporaryPriceOverride() != value.temporaryPriceOverride()) {
                return false;
            }
        }
        return true;
    }

    private CommercialDocument lockPendingSaleDraft(
            UUID id, Long expectedVersion, Authentication authentication) {
        var draft = documents.findLockedDocument(
                        Objects.requireNonNull(id, "id"),
                        organization.currentStore().getId())
                .orElseThrow(() -> new IllegalArgumentException("documento no encontrado"));
        draft.getLineas().size();
        requireEditablePendingSaleDraft(draft, expectedVersion, authentication);
        return draft;
    }

    private void requireEditablePendingSaleDraft(
            CommercialDocument draft,
            Long expectedVersion,
            Authentication authentication) {
        if (draft.getEstado() != DocumentStatus.BORRADOR
                || (draft.getTipo() != CommercialDocumentType.FACTURA_VENTA
                && draft.getTipo() != CommercialDocumentType.ALBARAN_VENTA)) {
            throw new IllegalStateException("sales_document_draft_not_editable");
        }
        if (expectedVersion == null || draft.getVersion() != expectedVersion) {
            throw new IllegalStateException("sales_document_draft_stale");
        }
        requireDocumentWritePermission(
                draft.getTipo(), authentication,
                draft.getTipo() == CommercialDocumentType.FACTURA_VENTA
                        ? CorePermissionBootstrap.INVOICES_WRITE
                        : CorePermissionBootstrap.DELIVERY_NOTES_WRITE);
    }

    private void replacePendingSaleDraft(
            CommercialDocument draft,
            DocumentCommand command,
            LocalDate dueDate,
            Authentication authentication) {
        requirePendingSaleType(command);
        requireDocumentWritePermission(
                command.tipo(), authentication,
                command.tipo() == CommercialDocumentType.FACTURA_VENTA
                        ? CorePermissionBootstrap.INVOICES_WRITE
                        : CorePermissionBootstrap.DELIVERY_NOTES_WRITE);
        var retained = DocumentCustomerContact.retainedFor(draft, command);
        var quoted = quotePendingSale(retained == null ? command : command.withoutCustomerAddressId(), dueDate, authentication);
        if (retained != null) quoted.setCustomerContact(retained);
        documents.replacePendingSaleDraft(draft, quoted);
    }

    private static String normalizedComment(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Transactional
    public CommercialDocument createAndConfirmInvoice(
            DocumentCommand command, Authentication authentication) {
        var draft = createInvoice(command, authentication);
        return confirm(draft.getId(), authentication,
                captureManualControlSnapshot(command, draft, 0, 0));
    }

    @Transactional(readOnly = true)
    public List<CommercialDocument> listInvoices() {
        return listInvoices(true);
    }

    @Transactional(readOnly = true)
    public List<CommercialDocument> listInvoices(boolean includePurchaseDocuments) {
        return listInvoices(true, includePurchaseDocuments);
    }

    @Transactional(readOnly = true)
    public List<CommercialDocument> listInvoices(
            boolean includeSalesDocuments,
            boolean includePurchaseDocuments) {
        return documents.findAllByStoreAndTypesOrderByRecency(
                organization.currentStore().getId(),
                includeSalesDocuments ? SALES_INVOICES : EnumSet.noneOf(CommercialDocumentType.class));
    }

    // Records payments only when they exactly cover the pending total.
    @Transactional
    public CommercialDocument payInvoice(UUID id, List<PaymentCommand> payments, Authentication authentication) {
        var invoice = find(id);
        if (!INVOICES.contains(invoice.getTipo())) {
            throw new IllegalArgumentException("el documento no es una factura");
        }
        return payReceivable(invoice, payments, authentication);
    }

    @Transactional
    public CommercialDocument payDeliveryNote(UUID id, List<PaymentCommand> payments, Authentication authentication) {
        var deliveryNote = find(id);
        if (!DELIVERY_NOTES.contains(deliveryNote.getTipo())) {
            throw new IllegalArgumentException("message.document.only_delivery_note_can_be_paid");
        }
        return payReceivable(deliveryNote, payments, authentication);
    }
    // Records actual delivery-note payments without applying stock again.

    private CommercialDocument payReceivable(
            CommercialDocument document, List<PaymentCommand> payments, Authentication authentication) {
        var terminalId = currentTerminal.terminalId(authentication);
        var paidNow = addPartialPayments(document, payments, terminalId);
        document.updatePaymentStatus();
        var saved = documents.save(document);
        operationalEvents.record(saved, DocumentOperationalEventType.COBRADO,
                organization.currentUser(authentication).getId(), terminalId, Instant.now(clock),
                Map.of("importe", paidNow.toPlainString()));
        cashPayments.recordDocumentPayments(terminalId, saved);
        memberLoyalty.recordPaidSale(saved, loyaltyAccrual(
                saved, loyaltyAccrualPaymentTotal(saved.getPagos())));
        enqueueDocumentEvent(saved, terminalId, SyncOperation.ACTUALIZAR);
        return saved;
    }

    @Transactional
    CommercialDocument collectReceivable(
            CommercialDocument document,
            List<PaymentCommand> payments,
            Authentication authentication) {
        Objects.requireNonNull(document, "document");
        if (!document.isReceivableDocument()
                || (document.getEstado() != DocumentStatus.PENDIENTE
                && document.getEstado() != DocumentStatus.PARCIAL)) {
            throw new IllegalStateException(
                    "message.document.only_receivable_document_can_be_paid");
        }
        return payReceivable(document, payments, authentication);
    }

    // Exceptionally edits a confirmed ticket or delivery note without stock or audit side effects.
    @Transactional
    public CommercialDocument adminEditConfirmed(
            UUID id,
            BigDecimal globalDiscount,
            UUID customerId,
            UUID supplierId,
            List<DocumentLineCommand> lines,
            Authentication authentication) {
        var document = find(id);
        if (fiscalIntegration.hasFiscalRecord(document.getId())) {
            throw new IllegalStateException(
                    "el documento con registro fiscal es inmutable");
        }
        var customerContext = PROMOTION_SALES_DOCUMENTS.contains(document.getTipo())
                ? promotionPricing.customerContext(
                        organization.currentCompany().getId(), customerId)
                : AuthoritativePromotionPricing.CustomerContext.anonymous();
        var authoritativeLines = authoritativeClientLines(
                document.getTiendaId(), document.getFecha(), document.getTipo(),
                customerContext,
                globalDiscount, lines, document.isWholesaleMode());
        var replacement = new CommercialDocument(
                document.getTiendaId(), document.getAlmacenId(), document.getTipo(),
                document.getFecha(), organization.currentUser(authentication).getId(),
                BigDecimal.ZERO, document.isWholesaleMode());
        replacement.setParties(customerId, supplierId, null);
        replacement.setInternalComment(document.getComentarioInterno());
        authoritativeLines.forEach(line -> replacement.addLine(line.toEntity(replacement)));
        if (PROMOTION_SALES_DOCUMENTS.contains(document.getTipo())) {
            applyDirectPromotions(replacement, promotionContext(replacement, customerContext));
            applyDocumentReductions(
                    replacement, globalDiscount, null, null, authentication, customerContext);
        }
        var adjustmentSnapshots = replacement.getAjustes().stream()
                .map(adjustment -> DocumentAdjustmentSnapshot.from(
                        adjustment, replacement.getLineas()))
                .toList();
        document.adminReplace(
                BigDecimal.ZERO, customerId, supplierId,
                replacement.getLineas().stream().map(DocumentLineCommand::from).toList(),
                adjustmentSnapshots);
        var saved = documents.save(document);
        operationalEvents.record(saved, DocumentOperationalEventType.MODIFICADO,
                organization.currentUser(authentication).getId(), currentTerminalOrNull(authentication),
                Instant.now(clock));
        enqueueDocumentEvent(saved, currentTerminalOrNull(authentication), SyncOperation.ACTUALIZAR);
        return saved;
    }

    // Explicitly links an invoice to its origin document.
    @Transactional
    public CommercialDocument relate(
            UUID invoiceId,
            UUID originId,
            DocumentRelationType type,
            Authentication authentication) {
        Objects.requireNonNull(type, "tipoRelacion");
        if (type == DocumentRelationType.RECTIFICA) {
            throw new IllegalArgumentException(
                    "La relacion RECTIFICA solo puede crearla el flujo rectificativo especifico");
        }
        var locked = lockRelationDocuments(invoiceId, originId);
        var invoice = locked.invoice();
        if (!INVOICES.contains(invoice.getTipo())) {
            throw new IllegalStateException("solo una factura puede relacionarse con origen");
        }
        var origin = locked.origin();
        validateRelationTypes(type, invoice, origin);
        validateRelationOrigin(type, origin);
        requireOneToOneInvoiceRelation(type, invoice, origin);
        requireNoActiveCollection(type, invoice, origin);
        validateSalesDeliveryNoteInvoice(type, invoice, origin);
        relations.save(new DocumentRelation(invoice, origin, type));
        var eventType = type == DocumentRelationType.FACTURA_DE
                ? DocumentOperationalEventType.CONVERTIDO
                : DocumentOperationalEventType.RECTIFICADO;
        operationalEvents.record(origin, eventType,
                organization.currentUser(authentication).getId(), currentTerminalOrNull(authentication),
                Instant.now(clock), Map.of("documentoRelacionadoId", invoice.getId().toString()));
        // Draft relations are included when the document is eventually confirmed.
        if (invoice.getEstado() != DocumentStatus.BORRADOR) {
            enqueueDocumentEvent(invoice, currentTerminalOrNull(authentication), SyncOperation.ACTUALIZAR);
        }
        return invoice;
    }

    private RelationDocuments lockRelationDocuments(UUID invoiceId, UUID originId) {
        Objects.requireNonNull(invoiceId, "invoiceId");
        Objects.requireNonNull(originId, "originId");
        if (invoiceId.equals(originId)) {
            throw new IllegalArgumentException("un documento no puede relacionarse consigo mismo");
        }
        var storeId = organization.currentStore().getId();
        var firstId = invoiceId.compareTo(originId) < 0 ? invoiceId : originId;
        var secondId = firstId.equals(invoiceId) ? originId : invoiceId;
        var first = documents.findLockedDocument(firstId, storeId)
                .orElseThrow(() -> new IllegalArgumentException("documento no encontrado"));
        var second = documents.findLockedDocument(secondId, storeId)
                .orElseThrow(() -> new IllegalArgumentException("documento no encontrado"));
        return first.getId().equals(invoiceId)
                ? new RelationDocuments(first, second)
                : new RelationDocuments(second, first);
    }

    private static void validateSalesDeliveryNoteInvoice(
            DocumentRelationType type,
            CommercialDocument invoice,
            CommercialDocument origin) {
        if (type != DocumentRelationType.FACTURA_DE
                || invoice.getTipo() != CommercialDocumentType.FACTURA_VENTA
                || origin.getTipo() != CommercialDocumentType.ALBARAN_VENTA) {
            return;
        }
        if (!origin.getPagos().isEmpty() || origin.getPaidTotal().signum() != 0) {
            throw new IllegalStateException(
                    "no se puede facturar un albaran que ya tiene pagos");
        }
        if ((invoice.getEstado() != DocumentStatus.PENDIENTE
                && invoice.getEstado() != DocumentStatus.PARCIAL
                && invoice.getEstado() != DocumentStatus.PAGADO)
                || origin.getEstado() != DocumentStatus.PENDIENTE) {
            throw new IllegalStateException("factura y albaran deben estar confirmados y cobrables");
        }
        if (!Objects.equals(invoice.getClienteId(), origin.getClienteId())
                || invoice.getClienteId() == null) {
            throw new IllegalStateException("factura y albaran deben pertenecer al mismo cliente");
        }
        if (Money.euros(invoice.getTotal()).compareTo(Money.euros(origin.getTotal())) != 0) {
            throw new IllegalStateException("factura y albaran deben tener el mismo total");
        }
    }

    private void requireNoActiveCollection(
            DocumentRelationType type,
            CommercialDocument invoice,
            CommercialDocument origin) {
        if (type != DocumentRelationType.FACTURA_DE
                || invoice.getTipo() != CommercialDocumentType.FACTURA_VENTA
                || origin.getTipo() != CommercialDocumentType.ALBARAN_VENTA) {
            return;
        }
        var firstId = invoice.getId().compareTo(origin.getId()) < 0
                ? invoice.getId() : origin.getId();
        var secondId = firstId.equals(invoice.getId()) ? origin.getId() : invoice.getId();
        var active = java.util.stream.Stream.concat(
                        receivablePaymentReservations.findAllLockedByDocumentId(firstId).stream(),
                        receivablePaymentReservations.findAllLockedByDocumentId(secondId).stream())
                .anyMatch(CustomerReceivablePaymentReservation::reservesBalance);
        if (active) {
            throw new IllegalStateException(
                    "no se puede facturar mientras existe un cobro en curso");
        }
    }

    private record RelationDocuments(
            CommercialDocument invoice, CommercialDocument origin) {
    }

    private static void validateRelationOrigin(DocumentRelationType type, CommercialDocument origin) {
        if (type == DocumentRelationType.FACTURA_DE && INVOICES.contains(origin.getTipo())) {
            throw new IllegalStateException("origen incompatible para factura agrupada");
        }
    }

    private static void validateRelationTypes(
            DocumentRelationType type,
            CommercialDocument invoice,
            CommercialDocument origin) {
        if (type != DocumentRelationType.FACTURA_DE) {
            return;
        }
        if (invoice.getTipo() != CommercialDocumentType.FACTURA_VENTA) {
            throw new IllegalStateException(
                    "el destino de FACTURA_DE debe ser FACTURA_VENTA");
        }
        if (origin.getTipo() != CommercialDocumentType.ALBARAN_VENTA) {
            throw new IllegalStateException(
                    "el origen de FACTURA_DE debe ser ALBARAN_VENTA");
        }
    }

    private void requireOneToOneInvoiceRelation(
            DocumentRelationType type,
            CommercialDocument invoice,
            CommercialDocument origin) {
        if (type != DocumentRelationType.FACTURA_DE) {
            return;
        }
        if (relations.existsByOrigen_IdAndTipo(origin.getId(), type)) {
            throw new IllegalStateException("el albaran ya esta relacionado con una factura");
        }
        if (relations.existsByDocumento_IdAndTipo(invoice.getId(), type)) {
            throw new IllegalStateException("la factura ya esta relacionada con un albaran");
        }
    }

    DocumentCustomerContact resolveCustomerContact(DocumentCommand command) {
        if (command.customerContactSnapshot() != null) {
            if (command.clienteId() == null || !command.customerContactSnapshot().id().equals(command.customerAddressId()))
                throw new IllegalArgumentException("customer_address_invalid");
            return command.customerContactSnapshot();
        }
        if (command.customerAddressId() == null) return null;
        if (command.clienteId() == null) throw new IllegalArgumentException("customer_address_customer_required");
        var customer = customers.findByIdAndCompanyId(command.clienteId(), organization.currentCompany().getId())
                .orElseThrow(() -> new IllegalArgumentException("customer_address_customer_not_found"));
        return DocumentCustomerContact.resolve(customer, command.customerAddressId());
    }

    private CommercialDocument createDraft(
            DocumentCommand command, Authentication authentication) {
        return createDraft(command, authentication, pricingCustomer(command));
    }

    private CommercialDocument createDraft(
            DocumentCommand command,
            Authentication authentication,
            AuthoritativePromotionPricing.CustomerContext customer) {
        Objects.requireNonNull(command, "command");
        if (command.lineas() == null || command.lineas().isEmpty()) {
            throw new IllegalArgumentException("message.document.lines_required");
        }
        var store = organization.currentStore();
        var user = organization.currentUser(authentication);
        var materializeGlobalDiscount = PROMOTION_SALES_DOCUMENTS.contains(command.tipo())
                && command.descuentoGlobal().signum() > 0;
        var entityGlobalDiscount = materializeGlobalDiscount
                ? BigDecimal.ZERO.setScale(Money.SCALE)
                : command.descuentoGlobal();
        var authoritativeLines = authoritativeClientLines(
                store.getId(), command.fecha(), command.tipo(), customer,
                entityGlobalDiscount, command.lineas(), command.wholesaleMode());
        var document = new CommercialDocument(
                store.getId(), command.almacenId(), command.tipo(), command.fecha(),
                user.getId(), entityGlobalDiscount, command.wholesaleMode());
        document.assignOriginTerminal(currentTerminalOrNull(authentication));
        document.setParties(
                command.clienteId(), command.proveedorId(), command.numeroExterno());
        document.setCustomerContact(resolveCustomerContact(command));
        document.setInternalComment(command.comentarioInterno());
        document.setStockOrigin(
                command.directo()
                        || command.tipo() == CommercialDocumentType.TICKET
                        || DELIVERY_NOTES.contains(command.tipo()));
        for (var line : authoritativeLines) {
            document.addLine(line.toEntity(document));
        }
        return document;
    }

    private List<DocumentLineCommand> authoritativeClientLines(
            UUID storeId,
            LocalDate documentDate,
            CommercialDocumentType documentType,
            AuthoritativePromotionPricing.CustomerContext customer,
            BigDecimal globalDiscount,
            List<DocumentLineCommand> lines,
            boolean wholesaleMode) {
        Objects.requireNonNull(globalDiscount, "descuentoGlobal");
        var values = List.copyOf(lines == null ? List.of() : lines);
        if (values.isEmpty()) {
            throw new IllegalArgumentException("message.document.lines_required");
        }
        values.forEach(DocumentLineCommand::requireClientProductLine);
        var snapshots = promotionCatalog.products(
                storeId, values.stream()
                        .filter(line -> line.originalDocumentLineId() == null)
                        .map(DocumentLineCommand::productoId)
                        .toList());
        var returnProducts = products.findAllByStoreIdAndIdIn(
                        storeId,
                        values.stream()
                                .filter(line -> line.originalDocumentLineId() != null)
                                .map(DocumentLineCommand::productoId)
                                .distinct()
                                .toList()).stream()
                .collect(java.util.stream.Collectors.toMap(Product::getId, product -> product));
        var salesDocument = PROMOTION_SALES_DOCUMENTS.contains(documentType);
        validateInactiveSaleProducts(storeId, documentType, snapshots);
        return values.stream().map(line -> {
            if (line.originalDocumentLineId() != null) {
                var product = returnProducts.get(line.productoId());
                if (product == null) {
                    throw new IllegalArgumentException("Producto no encontrado");
                }
                validateLineQuantity(line, product);
                if (line.cantidad().signum() >= 0) {
                    throw new IllegalArgumentException(
                            "Una linea de devolucion debe tener cantidad negativa");
                }
                return line;
            }
            var snapshot = snapshots.get(line.productoId());
            validateLineQuantity(line, snapshot.product());
            var priced = !salesDocument
                    ? line
                    : wholesaleMode
                    ? promotionPricing.priceLine(
                            snapshot.product(), documentDate, customer, line, true)
                    : promotionPricing.priceLine(
                            snapshot.product(), documentDate, customer, line);
            return snapshot.authoritativeSnapshot(priced).withQuantityPriceSnapshot(
                    salesDocument && globalDiscount.signum() == 0
                            ? AuthoritativePromotionPricing.quantityPriceSnapshot(snapshot.product(), line)
                            : null);
        }).toList();
    }

    private AuthoritativePromotionPricing.CustomerContext pricingCustomer(DocumentCommand command) {
        return PROMOTION_SALES_DOCUMENTS.contains(command.tipo())
                ? promotionPricing.customerContext(
                organization.currentCompany().getId(), command.clienteId())
                : AuthoritativePromotionPricing.CustomerContext.anonymous();
    }

    private void validateLineQuantity(DocumentLineCommand line, Product product) {
        ProductQuantityPolicy.requireValid(product.getProductType(), line.cantidad());
    }

    private void validateInactiveSaleProducts(CommercialDocument document) {
        validateInactiveSaleProducts(document, null);
    }

    private void validateInactiveSaleProducts(
            CommercialDocument document,
            HistoricalTicketReplayMetadata historicalReplay) {
        if (!PROMOTION_SALES_DOCUMENTS.contains(document.getTipo())) {
            return;
        }
        var historicalLineCount = historicalReplay == null
                ? null : historicalReplay.historicalLineCount();
        var productIds = document.getLineas().stream()
                .filter(line -> line.getLineType() == DocumentLineType.PRODUCT)
                .filter(line -> historicalLineCount == null
                        || line.getPosicion() > historicalLineCount)
                .map(DocumentLine::getProductoId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (productIds.isEmpty()) {
            return;
        }
        validateInactiveSaleProducts(
                document.getTiendaId(),
                document.getTipo(),
                promotionCatalog.products(document.getTiendaId(), productIds));
    }

    private void validateInactiveSaleProducts(
            UUID storeId,
            CommercialDocumentType documentType,
            Map<UUID, PromotionCatalogGateway.ProductSnapshot> snapshots) {
        if (!PROMOTION_SALES_DOCUMENTS.contains(documentType)
                || stockSettings.allowsInactiveProductSales(storeId)) {
            return;
        }
        snapshots.values().stream()
                .map(PromotionCatalogGateway.ProductSnapshot::product)
                .filter(product -> !product.isActive())
                .findFirst()
                .ifPresent(product -> {
                    throw new IllegalStateException("message.product.inactive_sale_not_allowed");
                });
    }
    // Enforces product quantity semantics before creating the fiscal line snapshot.

    private CommercialDocument invoiceFromTicket(
            CommercialDocument ticket, UUID customerId, Authentication authentication) {
        var invoice = new CommercialDocument(
                ticket.getTiendaId(), ticket.getAlmacenId(), CommercialDocumentType.FACTURA_VENTA,
                ticket.getFecha(), organization.currentUser(authentication).getId(),
                ticket.getDescuentoGlobal(), ticket.isWholesaleMode());
        invoice.assignOriginTerminal(currentTerminalOrNull(authentication));
        invoice.setParties(Objects.requireNonNull(customerId, "clienteId"), null, null);
        if (customerId.equals(ticket.getClienteId())) invoice.setCustomerContact(ticket.getCustomerContact());
        invoice.setInternalComment(ticket.getComentarioInterno());
        invoice.setNumTicket(ticket.getNumero());
        ticket.getLineas().stream()
                .map(DocumentLineCommand::from)
                .forEach(line -> invoice.addLine(line.toEntity(invoice)));
        ticket.getAjustes().stream()
                .map(adjustment -> DocumentAdjustmentSnapshot.from(adjustment, ticket.getLineas()))
                .forEach(snapshot -> snapshot.restore(invoice));
        invoice.setStockOrigin(false);
        return invoice;
    }

    private void addPayments(
            CommercialDocument document, List<PaymentCommand> commands, String mismatchMessage, UUID terminalId) {
        requirePaymentsPresent(commands);
        requirePositiveUniquePayments(commands);
        requirePaymentTotal(commands, document.getTotal(), mismatchMessage);
        var resolved = commands.stream()
                .map(command -> resolvePayment(document, command, terminalId))
                .toList();
        requirePaymentTotal(resolved, document.getTotal(), mismatchMessage);
        appendPayments(document, resolved);
        if (document.getPagos().stream().noneMatch(DocumentPayment::isPrincipal)) {
            throw new IllegalArgumentException("se requiere un pago principal");
        }
    }

    private BigDecimal addPartialPayments(CommercialDocument document, List<PaymentCommand> commands, UUID terminalId) {
        requirePaymentsPresent(commands);
        requirePositiveUniquePayments(commands);
        var pending = document.getPendingTotal();
        requirePaymentTotalAtMost(commands, pending);
        var resolved = commands.stream()
                .map(command -> resolvePayment(document, command, terminalId))
                .toList();
        requirePaymentTotalAtMost(resolved, pending);
        appendPayments(document, resolved);
        return loyaltyAccrualCommandTotal(resolved);
    }

    private void appendPayments(CommercialDocument document, List<PaymentCommand> commands) {
        var position = document.getPagos().size();
        var hasPrincipal = document.getPagos().stream().anyMatch(DocumentPayment::isPrincipal);
        for (var command : commands) {
            var method = paymentMethods.findById(command.metodoPagoId())
                    .filter(PaymentMethod::isActivo)
                    .filter(value -> value.getEmpresaId().equals(
                            organization.currentCompany().getId()))
                    .orElseThrow(() -> new IllegalArgumentException(
                            "message.payment_method.active_not_found"));
            var principal = command.principal() && !hasPrincipal;
            document.addPayment(new DocumentPayment(
                    document, method, ++position, command.importe(), principal,
                    command.entregado(), command.cambio(), command.voucherCode(),
                    command.reference(), Instant.now(clock), command.cardMode(),
                    command.paymentTerminalProvider(), command.paymentTerminalStatus(),
                    command.cardAuthorizationCode(), command.paymentTerminalId(),
                    command.requestId(), command.comment(), command.transferDate()));
            hasPrincipal = hasPrincipal || principal;
        }
    }

    private static void requirePaymentsPresent(List<PaymentCommand> commands) {
        if (commands == null || commands.isEmpty()) {
            throw new IllegalArgumentException("se requiere al menos un pago");
        }
    }

    private static void requirePositiveUniquePayments(List<PaymentCommand> commands) {
        var requestIds = new java.util.HashSet<UUID>();
        for (var command : commands) {
            Objects.requireNonNull(command, "payment");
            if (Money.euros(command.importe()).signum() <= 0) {
                throw new IllegalArgumentException("payment debe ser positivo");
            }
            if (command.requestId() != null && !requestIds.add(command.requestId())) {
                throw new IllegalArgumentException("duplicate payment requestId");
            }
        }
    }

    private static void requirePaymentTotal(
            List<PaymentCommand> commands, BigDecimal expected, String message) {
        var total = commands.stream().map(PaymentCommand::importe)
                .map(Money::euros).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (Money.euros(total).compareTo(expected) != 0) {
            throw new IllegalArgumentException(message);
        }
    }

    private static BigDecimal paymentTotal(List<PaymentCommand> commands) {
        return commands.stream().map(PaymentCommand::importe)
                .map(Money::euros).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static void requirePaymentTotalAtMost(List<PaymentCommand> commands, BigDecimal maximum) {
        var total = commands.stream().map(PaymentCommand::importe)
                .map(Money::euros).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (Money.euros(total).compareTo(maximum) > 0) {
            throw new IllegalArgumentException("message.document.payment_exceeds_pending_total");
        }
    }

    private PaymentCommand resolvePayment(
            CommercialDocument document, PaymentCommand command, UUID terminalId) {
        var method = paymentMethods.findById(command.metodoPagoId())
                .filter(PaymentMethod::isActivo)
                .filter(value -> value.getEmpresaId().equals(
                        organization.currentCompany().getId()))
                .orElseThrow(() -> new IllegalArgumentException(
                        "metodo de pago activo no encontrado"));
        requireReferenceIfNeeded(method, command);
        requireValidTransferDate(method, command);
        requireCashAmountsOnlyForCashMethods(method, command);
        command = validateCardTerminalPayment(method, command, terminalId);
        if (MEMBER_BALANCE_METHOD.equals(method.getNombre())) {
            rejectVoucherCode(command, "codigo de vale no permitido con SALDO_MIEMBRO");
            var consumed = memberLoyalty.consumeBalanceForPayment(document, command.importe());
            return new PaymentCommand(
                    command.metodoPagoId(), consumed, command.principal(),
                    command.entregado(), command.cambio(), null, command.reference(),
                    null, null, null, null, null, command.requestId(), command.comment(),
                    command.transferDate());
        }
        if (RETURN_CREDIT_METHOD.equals(method.getNombre())) {
            rejectVoucherCode(command, "codigo de vale no permitido con CREDITO_DEVOLUCION");
            var consumed = memberLoyalty.consumeReturnCreditForPayment(
                    document, command.importe());
            return new PaymentCommand(
                    command.metodoPagoId(), consumed, command.principal(),
                    command.entregado(), command.cambio(), null, command.reference(),
                    null, null, null, null, null, command.requestId(), command.comment(),
                    command.transferDate());
        }
        if (!VOUCHER_METHOD.equals(method.getNombre())) {
            if (command.voucherCode() != null && !command.voucherCode().isBlank()) {
                throw new IllegalArgumentException("codigo de vale solo permitido con metodo VALE");
            }
            return command;
        }
        if (command.voucherCode() == null || command.voucherCode().isBlank()) {
            throw new IllegalArgumentException("el pago con VALE necesita codigo");
        }
        var result = vouchers.consume(command.voucherCode(), command.importe(), document);
        return new PaymentCommand(
                command.metodoPagoId(), result.consumedAmount(), command.principal(),
                command.entregado(), command.cambio(), command.voucherCode(), command.reference(),
                command.cardMode(), command.paymentTerminalProvider(), command.paymentTerminalStatus(),
                command.cardAuthorizationCode(), command.paymentTerminalId(), command.requestId(),
                command.comment(), command.transferDate());
    }
    // Consumes vouchers before storing payments so the applied amount is exact.

    private static void rejectVoucherCode(PaymentCommand command, String message) {
        if (command.voucherCode() != null && !command.voucherCode().isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }

    private static BigDecimal loyaltyAccrualPaymentTotal(List<DocumentPayment> payments) {
        return payments.stream()
                .filter(payment -> !MEMBER_BALANCE_METHOD.equals(payment.getMetodoPago().getNombre()))
                .map(DocumentPayment::getImporte)
                .map(Money::euros)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal loyaltyAccrualCommandTotal(List<PaymentCommand> commands) {
        return commands.stream()
                .filter(command -> paymentMethods.findById(command.metodoPagoId())
                        .map(PaymentMethod::getNombre)
                        .filter(MEMBER_BALANCE_METHOD::equals)
                        .isEmpty())
                .map(PaymentCommand::importe)
                .map(Money::euros)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private MemberLoyaltyService.LoyaltyAccrual loyaltyAccrual(
            CommercialDocument document,
            BigDecimal paidAmount) {
        return loyaltyAccrual(document, paidAmount, null);
    }

    MemberLoyaltyService.LoyaltyAccrual loyaltyAccrual(
            CommercialDocument document,
            BigDecimal paidAmount,
            HistoricalTicketReplayMetadata historicalReplay) {
        return loyaltyAccrual(document, paidAmount, historicalReplay, null);
    }

    private MemberLoyaltyService.LoyaltyAccrual loyaltyAccrual(
            CommercialDocument document,
            BigDecimal paidAmount,
            HistoricalTicketReplayMetadata historicalReplay,
            List<DocumentLineCommand> frozenLines) {
        var paid = Money.euros(paidAmount);
        if (document.getTotal().signum() <= 0) {
            return new MemberLoyaltyService.LoyaltyAccrual(
                    BigDecimal.ZERO.setScale(Money.SCALE),
                    BigDecimal.ZERO.setScale(Money.SCALE),
                    BigDecimal.ZERO.setScale(Money.SCALE),
                    Map.of());
        }
        var historicalLineCount = historicalReplay == null
                || historicalReplay.historicalLineCount() == null
                        ? 0 : historicalReplay.historicalLineCount();
        var ids = document.getLineas().stream()
                .filter(line -> line.getLineType() == DocumentLineType.PRODUCT)
                .filter(line -> historicalReplay == null
                        || line.getPosicion() > historicalLineCount)
                .map(DocumentLine::getProductoId)
                .distinct()
                .toList();
        var frozenEligibility = frozenLines == null ? Map.<UUID, Boolean>of() : frozenLines.stream()
                .filter(line -> line.productoId() != null && line.discountEligible() != null)
                .collect(java.util.stream.Collectors.toMap(DocumentLineCommand::productoId,
                        DocumentLineCommand::discountEligible, (first, ignored) -> first));
        var legacyUnknownIds = frozenLines == null ? List.<UUID>of() : ids.stream()
                .filter(id -> !frozenEligibility.containsKey(id))
                .toList();
        Map<UUID, Product> catalog;
        boolean legacyCatalogLookupFailed = false;
        try {
            var catalogIds = frozenLines == null ? ids : legacyUnknownIds;
            catalog = catalogIds.isEmpty()
                    ? Map.of()
                    : products.findAllByStoreIdAndIdIn(document.getTiendaId(), catalogIds).stream()
                            .collect(java.util.stream.Collectors.toMap(Product::getId, product -> product));
        } catch (RuntimeException exception) {
            if (frozenLines == null) {
                throw exception;
            }
            catalog = Map.of();
            legacyCatalogLookupFailed = true;
            LOGGER.warn("No se pudo resolver la elegibilidad legacy de fidelizacion para {}",
                    document.getId(), exception);
        }
        if (frozenLines == null && catalog.size() != ids.size()) {
            throw new IllegalStateException(
                    "No se puede guardar la elegibilidad historica de fidelizacion");
        }
        final var resolvedCatalog = catalog;
        var missingCatalogIds = legacyUnknownIds.stream()
                .filter(id -> !resolvedCatalog.containsKey(id))
                .toList();
        if (frozenLines != null && (!missingCatalogIds.isEmpty() || legacyCatalogLookupFailed)) {
            auditLegacyEligibilityFallback(
                    document, missingCatalogIds, legacyCatalogLookupFailed);
        }
        var globalFactor = BigDecimal.ONE.subtract(document.getDescuentoGlobal().movePointLeft(2));
        var historicalEligibility = historicalReplay == null
                ? Map.<Integer, HistoricalTicketReplayMetadata.HistoricalLoyaltyLine>of()
                : historicalReplay.historicalLoyaltyLines().stream()
                        .collect(java.util.stream.Collectors.toMap(
                                HistoricalTicketReplayMetadata.HistoricalLoyaltyLine::position,
                                Function.identity()));
        var lines = new LinkedHashMap<UUID, MemberLoyaltyService.LoyaltyLineEligibility>();
        var historicalEligibleTotal = BigDecimal.ZERO;
        var currentEligibleTotal = BigDecimal.ZERO;
        var currentEligibleLines = new java.util.ArrayList<DocumentLine>();
        for (var line : document.getLineas()) {
            if (line.getLineType() != DocumentLineType.PRODUCT) {
                continue;
            }
            var historical = historicalReplay != null
                    && line.getPosicion() <= historicalLineCount;
            var frozen = historicalEligibility.get(line.getPosicion());
            var eligible = historical
                    ? frozen != null && frozen.eligible()
                    : frozenLines != null
                            ? frozenEligibility.containsKey(line.getProductoId())
                                    ? Boolean.TRUE.equals(frozenEligibility.get(line.getProductoId()))
                                    : catalog.containsKey(line.getProductoId())
                                            && catalog.get(line.getProductoId()).getDiscountType() != null
                                            && catalog.get(line.getProductoId()).getDiscountType()
                                            != DiscountType.NONE
                            : catalog.get(line.getProductoId()).getDiscountType() != DiscountType.NONE;
            var amount = historical
                    ? frozen == null ? BigDecimal.ZERO.setScale(Money.SCALE)
                            : frozen.eligibleAmount()
                    : eligible
                            ? Money.euros(line.getTotal().multiply(globalFactor))
                            : BigDecimal.ZERO.setScale(Money.SCALE);
            lines.put(line.getId(),
                    new MemberLoyaltyService.LoyaltyLineEligibility(eligible, amount));
            if (historical) {
                historicalEligibleTotal = historicalEligibleTotal.add(amount);
            } else {
                currentEligibleTotal = currentEligibleTotal.add(amount);
                if (eligible && amount.signum() > 0) {
                    currentEligibleLines.add(line);
                }
            }
        }
        var currentEligibleTarget = Money.euros(currentEligibleTotal);
        var currentSegmentTotal = historicalReplay == null
                ? Money.euros(document.getTotal()).max(BigDecimal.ZERO.setScale(Money.SCALE))
                : Money.euros(document.getLineas().stream()
                    .filter(line -> line.getPosicion() > historicalLineCount)
                    .map(DocumentLine::getTotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add))
                        .max(BigDecimal.ZERO.setScale(Money.SCALE));
        currentEligibleTarget = currentEligibleTarget.min(currentSegmentTotal);
        if (currentEligibleTarget.compareTo(currentEligibleTotal) < 0
                && currentEligibleTotal.signum() > 0) {
            var remaining = currentEligibleTarget;
            for (int index = 0; index < currentEligibleLines.size(); index++) {
                var line = currentEligibleLines.get(index);
                var original = lines.get(line.getId()).amount();
                var allocated = index == currentEligibleLines.size() - 1
                        ? remaining
                        : Money.euros(currentEligibleTarget.multiply(original)
                                .divide(currentEligibleTotal,
                                        Money.SCALE + 4, Money.ROUNDING))
                                .min(remaining);
                lines.put(line.getId(),
                        new MemberLoyaltyService.LoyaltyLineEligibility(
                                true, allocated));
                remaining = Money.euros(remaining.subtract(allocated));
            }
            if (remaining.signum() != 0) {
                throw new IllegalStateException(
                        "loyalty_allocation_mismatch");
            }
        }
        var eligibleDocumentAmount = Money.euros(
                        historicalEligibleTotal.add(currentEligibleTarget))
                .min(Money.euros(document.getTotal()));
        var eligiblePaidAmount = eligibleDocumentAmount.compareTo(document.getTotal()) >= 0
                ? paid
                : Money.euros(paid.multiply(eligibleDocumentAmount)
                        .divide(document.getTotal(), Money.SCALE + 4, Money.ROUNDING));
        return new MemberLoyaltyService.LoyaltyAccrual(
                Money.euros(document.getTotal()),
                eligibleDocumentAmount,
                eligiblePaidAmount,
                lines);
    }

    private void auditLegacyEligibilityFallback(
            CommercialDocument document, List<UUID> missingProductIds, boolean lookupFailed) {
        if (audit == null) {
            return;
        }
        var details = new LinkedHashMap<String, Object>();
        details.put("documentId", document.getId().toString());
        details.put("productIds", missingProductIds.stream().map(UUID::toString).toList());
        details.put("catalogLookupFailed", lookupFailed);
        details.put("fallback", "INELIGIBLE");
        try {
            audit.record("LEGACY_LOYALTY_ELIGIBILITY_FALLBACK", AuditResult.FALLO,
                    Map.copyOf(details));
        } catch (RuntimeException exception) {
            LOGGER.warn("No se pudo auditar la elegibilidad legacy de fidelizacion para {}",
                    document.getId(), exception);
        }
    }
    // Snapshots line eligibility and applies loyalty only to its paid proportion.

    private static void requireReferenceIfNeeded(PaymentMethod method, PaymentCommand command) {
        if (!VOUCHER_METHOD.equals(method.getNombre())
                && !RETURN_CREDIT_METHOD.equals(method.getNombre())
                && method.isRequiereReferencia()
                && (command.reference() == null || command.reference().isBlank())) {
            throw new IllegalArgumentException("message.payment.reference_required");
        }
    }

    private static void requireCashAmountsOnlyForCashMethods(PaymentMethod method, PaymentCommand command) {
        if (!method.isCash()
                && (command.entregado() != null || command.cambio() != null)) {
            throw new IllegalArgumentException("message.payment.cash_amounts_only_for_cash_method");
        }
    }

    private PaymentCommand validateCardTerminalPayment(
            PaymentMethod method, PaymentCommand command, UUID currentTerminalId) {
        if (command.cardMode() == null) {
            if (command.paymentTerminalProvider() != null
                    || command.paymentTerminalStatus() != null
                    || command.cardAuthorizationCode() != null
                    || command.paymentTerminalId() != null) {
                throw new IllegalArgumentException("message.payment_terminal.card_mode_required");
            }
            return command;
        }
        if (!"TARJETA".equals(method.getNombre())) {
            throw new IllegalArgumentException("message.payment_terminal.only_card_payment_allows_terminal_metadata");
        }
        if (command.paymentTerminalId() != null && !command.paymentTerminalId().equals(currentTerminalId)) {
            throw new IllegalArgumentException("message.payment_terminal.current_terminal_required");
        }
        var storeRules = storePaymentConfigurations.findByStoreId(organization.currentStore().getId())
                .orElseGet(() -> new StorePaymentConfiguration(organization.currentStore()));
        if (command.cardMode() == PaymentCardMode.MANUAL) {
            if (!storeRules.isCardManualEnabled()) {
                throw new IllegalArgumentException("message.payment_terminal.manual_card_disabled");
            }
            return withCurrentTerminal(command, currentTerminalId);
        }
        if (!storeRules.isIntegratedCardEnabled()) {
            throw new IllegalArgumentException("message.payment_terminal.integrated_card_disabled");
        }
        if (command.paymentTerminalProvider() == null
                || command.paymentTerminalProvider() == PaymentTerminalProvider.NONE) {
            throw new IllegalArgumentException("message.payment_terminal.integrated_provider_required");
        }
        if (!List.of(storeRules.getAllowedPaymentTerminalProviders().split(","))
                .contains(command.paymentTerminalProvider().name())) {
            throw new IllegalArgumentException("message.payment_terminal.provider_not_allowed");
        }
        var configuration = terminalPaymentConfigurations.findByTerminalId(currentTerminalId)
                .orElseThrow(() -> new IllegalArgumentException("message.payment_terminal.configuration_not_found"));
        if (configuration.getCardMode() != PaymentCardMode.INTEGRATED
                || !configuration.isEnabled()
                || configuration.getProvider() != command.paymentTerminalProvider()) {
            throw new IllegalArgumentException("message.payment_terminal.configuration_not_enabled");
        }
        if (command.paymentTerminalStatus() != PaymentTerminalOperationStatus.APPROVED) {
            throw new IllegalArgumentException("message.payment_terminal.integrated_payment_not_approved");
        }
        return withCurrentTerminal(command, currentTerminalId);
    }

    private static PaymentCommand withCurrentTerminal(PaymentCommand command, UUID currentTerminalId) {
        return new PaymentCommand(
                command.metodoPagoId(), command.importe(), command.principal(),
                command.entregado(), command.cambio(), command.voucherCode(), command.reference(),
                command.cardMode(), command.paymentTerminalProvider(), command.paymentTerminalStatus(),
                command.cardAuthorizationCode(), currentTerminalId, command.requestId(),
                command.comment(), command.transferDate());
    }

    private String nextNumber(CommercialDocument document) {
        var type = document.getTipo();
        var period = DocumentNumbering.period(type, document.getFecha());
        var counter = counters.findByTiendaIdAndTipoAndPeriodo(
                        document.getTiendaId(), type.prefix(), period)
                .orElseGet(() -> new DocumentCounter(
                        document.getTiendaId(), type, document.getFecha()));
        var number = counter.siguiente(
                type, document.getFecha(), organization.currentStore().getCodigoTienda());
        counters.save(counter);
        return number;
    }

    private UUID currentTerminalOrNull(Authentication authentication) {
        try {
            return currentTerminal.terminalId(authentication);
        } catch (IllegalStateException exception) {
            return null;
        }
    }

    private void recordCreated(CommercialDocument document) {
        operationalEvents.record(document, DocumentOperationalEventType.CREADO,
                document.getCreadoPor(), document.getTerminalOrigenId(), document.getCreadoEn());
    }

    private void recordConfirmed(CommercialDocument document, UUID terminalId) {
        operationalEvents.record(document, DocumentOperationalEventType.CONFIRMADO,
                document.getConfirmadoPor(), terminalId, document.getConfirmadoEn());
    }

    CommercialDocument find(UUID id) {
        var storeId = organization.currentStore().getId();
        return documents.findById(id)
                .filter(document -> document.getTiendaId().equals(storeId))
                .orElseThrow(() -> new IllegalArgumentException("documento no encontrado"));
    }

    private CommercialDocument loadDetailedTicketByNumber(String ticketNumber) {
        if (ticketNumber == null || ticketNumber.isBlank()) {
            throw new IllegalArgumentException("El codigo de ticket es obligatorio");
        }
        var storeId = organization.currentStore().getId();
        var ticket = documents.findByTiendaIdAndTipoAndNumeroIgnoreCase(
                        storeId,
                        CommercialDocumentType.TICKET,
                        ticketNumber.trim())
                .orElseThrow(TicketNotFoundException::new);
        initializeDetailedCollections(ticket, storeId);
        return ticket;
    }

    private void requireValidTransferDate(PaymentMethod method, PaymentCommand command) {
        if (command.transferDate() == null) {
            return;
        }
        if (!method.isTransfer()) {
            throw new IllegalArgumentException(
                    "message.payment.transfer_date_only_for_transfer");
        }
        var businessDate = currentBusinessDate();
        if (command.transferDate().isAfter(businessDate)) {
            throw new IllegalArgumentException(
                    "message.payment.transfer_date_cannot_be_future");
        }
    }

    private LocalDate currentBusinessDate() {
        return LocalDate.now(clock.withZone(
                ZoneId.of(organization.currentStore().getTimezone())));
    }

    private CommercialDocument loadDetailedSalesInvoiceByNumber(String invoiceNumber) {
        if (invoiceNumber == null || invoiceNumber.isBlank()) {
            throw new IllegalArgumentException("El numero de factura es obligatorio");
        }
        var storeId = organization.currentStore().getId();
        var invoice = documents.findByTiendaIdAndTipoAndNumeroIgnoreCase(
                        storeId,
                        CommercialDocumentType.FACTURA_VENTA,
                        invoiceNumber.trim())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Factura de venta no encontrada"));
        initializeDetailedCollections(invoice, storeId);
        return invoice;
    }

    private void initializeDetailedCollections(
            CommercialDocument document, UUID storeId) {
        documents.loadLineSerialNumbers(document.getId());
        documents.findByIdAndTiendaIdWithPayments(document.getId(), storeId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "documento no encontrado"));
    }

    private boolean requiresStock(CommercialDocument document) {
        return DELIVERY_NOTES.contains(document.getTipo());
    }

    private void validateConfirmation(CommercialDocument document) {
        switch (document.getTipo()) {
            case FACTURA_VENTA, RECTIFICATIVA_VENTA -> {
                if (document.getClienteId() == null) {
                    throw new IllegalStateException(
                            "La factura de venta necesita cliente");
                }
                var customer = customers.findByIdAndCompanyId(
                                document.getClienteId(), organization.currentCompany().getId())
                        .orElseThrow(() -> new IllegalStateException(
                                "Cliente de factura no encontrado"));
                if (!customer.isActive()) {
                    throw new IllegalStateException("message.document.customer_inactivo");
                }
                if (!customer.hasCompleteFiscalData()) {
                    throw new IllegalStateException(
                            "El cliente no tiene datos fiscales completos");
                }
            }
            default -> {
            }
        }
    }

    private static void requireType(
            DocumentCommand command, EnumSet<CommercialDocumentType> allowedTypes) {
        Objects.requireNonNull(command, "command");
        if (!allowedTypes.contains(command.tipo())) {
            throw new IllegalArgumentException("message.document.invalid_document_type");
        }
    }

    private static void requireDocumentWritePermission(
            CommercialDocumentType type,
            Authentication authentication,
            String salesPermission) {
        if (!PermissionChecks.hasRole(authentication, "ADMIN")
                && !PermissionChecks.hasAnyAuthority(
                        authentication,
                        CorePermissionBootstrap.GESTION_VENTAS,
                        CorePermissionBootstrap.VENTA,
                        salesPermission)) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "El documento de venta requiere permiso de ventas");
        }
    }

    private static String confirmPermission(CommercialDocumentType type) {
        return DELIVERY_NOTES.contains(type)
                ? CorePermissionBootstrap.DELIVERY_NOTES_CONFIRM
                : CorePermissionBootstrap.INVOICES_CONFIRM;
    }

    private static EnumSet<CommercialDocumentType> documentTypes(
            boolean includeSalesDocuments,
            EnumSet<CommercialDocumentType> salesTypes,
            EnumSet<CommercialDocumentType> ignoredPurchaseTypes) {
        var result = EnumSet.noneOf(CommercialDocumentType.class);
        if (includeSalesDocuments) {
            result.addAll(salesTypes);
        }
        return result;
    }
}
