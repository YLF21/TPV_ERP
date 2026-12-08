package com.tpverp.backend.document;

import com.tpverp.backend.security.application.CorePermissionBootstrap;
import com.tpverp.backend.security.application.PermissionChecks;
import jakarta.validation.Valid;
import java.util.UUID;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/pos/sales-document-checkouts")
public class SalesDocumentCheckoutController {

    private static final Logger LOGGER = LoggerFactory.getLogger(
            SalesDocumentCheckoutController.class);

    private static final String ACCESS =
            "hasRole('ADMIN') or hasAnyAuthority('VENTA','GESTION_VENTAS',"
                    + "'INVOICES_WRITE','DELIVERY_NOTES_WRITE')";
    private static final String INVOICE_ACCESS =
            "hasRole('ADMIN') or hasAnyAuthority('VENTA','GESTION_VENTAS','INVOICES_WRITE')";

    private final CustomerPendingSaleService service;
    private final CustomerReceivablePrintService printing;
    private final DocumentViewAssembler views;
    private com.tpverp.backend.supervision.ApplicationFailureRecorder failures;

    @org.springframework.beans.factory.annotation.Autowired
    void setFailureRecorder(com.tpverp.backend.supervision.ApplicationFailureRecorder failures) {
        this.failures = failures;
    }

    public SalesDocumentCheckoutController(
            CustomerPendingSaleService service,
            CustomerReceivablePrintService printing,
            DocumentViewAssembler views) {
        this.service = service;
        this.printing = printing;
        this.views = views;
    }

    @GetMapping("/customers/{customerId}/invoice-tax-id")
    @PreAuthorize(INVOICE_ACCESS)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void requireInvoiceCustomerTaxId(@PathVariable UUID customerId) {
        service.requireInvoiceCustomerTaxId(customerId);
    }

    @PostMapping("/quote")
    @PreAuthorize(ACCESS)
    public CustomerPendingSaleService.Quote quote(
            @Valid @RequestBody CustomerPendingSaleController.CreateRequest request,
            Authentication authentication) {
        requireCompletionMode(request);
        requireDocumentAccess(request, authentication);
        return service.quote(request, authentication);
    }

    @PostMapping("/card-charges")
    @PreAuthorize(ACCESS)
    public com.tpverp.backend.terminal.PaymentTerminalResult chargeCard(
            @Valid @RequestBody CustomerPendingSaleController.CardChargeRequest request,
            Authentication authentication) {
        requireCompletionMode(request.sale());
        if (request.sale().completionMode()
                != CustomerPendingSaleController.SalesDocumentCompletionMode.CONFIRM_AND_PAY) {
            throw new IllegalArgumentException(
                    "sales_document_card_requires_confirm_and_pay");
        }
        requireDocumentAccess(request.sale(), authentication);
        return service.chargeCard(request, authentication);
    }

    @PostMapping
    @PreAuthorize(ACCESS)
    public Result create(
            @Valid @RequestBody CustomerPendingSaleController.CreateRequest request,
            Authentication authentication) {
        requireCompletionMode(request);
        requireDocumentAccess(request, authentication);
        var document = service.createDocument(request, authentication);
        var printable = request.completionMode()
                == CustomerPendingSaleController.SalesDocumentCompletionMode.DRAFT
                ? new PreparedPrint(null, null)
                : preparePrintDocument(printing, document.getId(), failure -> reportPrintFailure(failures, authentication, failure));
        return new Result(views.documentView(document), printable.document(), printable.errorCode());
    }

    static void reportPrintFailure(com.tpverp.backend.supervision.ApplicationFailureRecorder failures,
            Authentication authentication, RuntimeException failure) {
        if (failures == null) return;
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        var servletRequest = attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet
                ? servlet.getRequest() : null;
        failures.record(authentication, com.tpverp.backend.supervision.ApplicationFailureRecorder.Module.PRINTING,
                failure, servletRequest);
    }

    static PreparedPrint preparePrintDocument(
            CustomerReceivablePrintService printing,
            UUID documentId) {
        return preparePrintDocument(printing, documentId, failure -> {});
    }

    static PreparedPrint preparePrintDocument(
            CustomerReceivablePrintService printing,
            UUID documentId,
            java.util.function.Consumer<RuntimeException> reportFailure) {
        try {
            return new PreparedPrint(printing.document(documentId), null);
        } catch (RuntimeException failure) {
            try { reportFailure.accept(failure); }
            catch (RuntimeException ignored) { /* Reporting cannot alter an already confirmed sale. */ }
            // The document mutation has already committed. A printer/template failure must not
            // turn a confirmed sale into an apparently failed sale or encourage a duplicate retry.
            LOGGER.error("Could not prepare print data for confirmed document {}", documentId,
                    failure);
            return new PreparedPrint(null, "document_print_preparation_failed");
        }
    }

    private static void requireCompletionMode(
            CustomerPendingSaleController.CreateRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.completionMode() == null) {
            throw new IllegalArgumentException(
                    "sales_document_completion_mode_required");
        }
    }

    static void requireDocumentAccess(
            CustomerPendingSaleController.CreateRequest request,
            Authentication authentication) {
        var specificPermission = request.type() == CommercialDocumentType.FACTURA_VENTA
                ? CorePermissionBootstrap.INVOICES_WRITE
                : request.type() == CommercialDocumentType.ALBARAN_VENTA
                        ? CorePermissionBootstrap.DELIVERY_NOTES_WRITE
                        : null;
        if (specificPermission == null
                || (!PermissionChecks.hasRole(authentication, "ADMIN")
                        && !PermissionChecks.hasAnyAuthority(
                                authentication,
                                CorePermissionBootstrap.VENTA,
                                CorePermissionBootstrap.GESTION_VENTAS,
                                specificPermission))) {
            throw new AccessDeniedException(
                    "sales_document_checkout_permission_required");
        }
    }

    public record Result(
            DocumentView document,
            CustomerReceivablePrintService.CommercialDocumentPrint printDocument,
            String printPreparationError) {
        public Result(DocumentView document,
                CustomerReceivablePrintService.CommercialDocumentPrint printDocument) {
            this(document, printDocument, null);
        }
    }

    record PreparedPrint(
            CustomerReceivablePrintService.CommercialDocumentPrint document,
            String errorCode) {}
}
