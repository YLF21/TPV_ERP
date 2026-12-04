package com.tpverp.backend.document;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@org.hibernate.annotations.SQLRestriction("estado <> 'HISTORICO' and tipo not in ('APERTURA_DEUDA_CLIENTE', 'APERTURA_DEUDA_PROVEEDOR')")
@Table(name = "documento", uniqueConstraints = @UniqueConstraint(
        columnNames = {"tienda_id", "tipo", "numero"}))
public class CommercialDocument {

    @Id
    private UUID id;
    @Column(name = "tienda_id", nullable = false)
    private UUID tiendaId;
    @Column(name = "almacen_id", nullable = false)
    private UUID almacenId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private CommercialDocumentType tipo;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private DocumentStatus estado = DocumentStatus.BORRADOR;
    @Column(length = 32)
    private String numero;
    @Column(nullable = false)
    private LocalDate fecha;
    @Column(name = "creado_en", nullable = false)
    private Instant creadoEn;
    @Column(name = "confirmado_en")
    private Instant confirmadoEn;
    @Column(name = "anulado_en")
    private Instant anuladoEn;
    @Column(name = "creado_por", nullable = false)
    private UUID creadoPor;
    @Column(name = "confirmado_por")
    private UUID confirmadoPor;
    @Column(name = "anulado_por")
    private UUID anuladoPor;
    @Column(name = "terminal_origen_id")
    private UUID terminalOrigenId;
    @Column(name = "cliente_id")
    private UUID clienteId;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "cliente_contacto_snapshot", columnDefinition = "jsonb")
    private DocumentCustomerContact customerContact;

    public DocumentCustomerContact getCustomerContact() { return customerContact; }

    public UUID getCustomerAddressId() { return customerContact == null ? null : customerContact.id(); }

    public void setCustomerContact(DocumentCustomerContact contact) {
        if (estado != DocumentStatus.BORRADOR) throw new IllegalStateException("document_contact_already_frozen");
        if (contact != null && clienteId == null) throw new IllegalArgumentException("customer_address_customer_required");
        customerContact = contact;
    }

    @Column(name = "proveedor_id")
    private UUID proveedorId;
    @Column(name = "numero_externo", length = 128)
    private String numeroExterno;
    @Column(name = "comentario_interno", length = 500)
    private String comentarioInterno;
    @Column(name = "num_ticket", length = 32)
    private String numTicket;
    @Column(name = "motivo_anulacion")
    private String motivoAnulacion;
    @Column(name = "payment_terminal_refund_operation_id", unique = true)
    private UUID paymentTerminalRefundOperationId;
    @Column(name = "return_request_id", unique = true)
    private UUID returnRequestId;
    @Column(name = "descuento_global", nullable = false, precision = 5, scale = 2)
    private BigDecimal descuentoGlobal;
    @Column(name = "base_total", nullable = false, precision = 19, scale = 2)
    private BigDecimal baseTotal = Money.euros(BigDecimal.ZERO);
    @Column(name = "impuesto_total", nullable = false, precision = 19, scale = 2)
    private BigDecimal impuestoTotal = Money.euros(BigDecimal.ZERO);
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal total = Money.euros(BigDecimal.ZERO);
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3, columnDefinition = "char(3)")
    private String moneda = "EUR";
    @Column(name = "fecha_vencimiento")
    private LocalDate fechaVencimiento;
    @Column(name = "origen_stock", nullable = false)
    private boolean origenStock;
    @Column(name = "cuenta_cobrar", nullable = false)
    private boolean cuentaCobrar;
    @Column(name = "wholesale_mode", nullable = false)
    private boolean wholesaleMode;

    @Column(name = "liquidado_por_origen", nullable = false)
    private boolean settledByOrigin;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "impresion_factura_snapshot", columnDefinition = "jsonb")
    private String invoicePrintSnapshot;
    @Enumerated(EnumType.STRING)
    @Column(name = "perfil_fiscal_impresion_ticket", length = 32)
    private InvoiceFiscalProfile ticketPrintFiscalProfile;
    @OneToMany(mappedBy = "documento", cascade = CascadeType.ALL, orphanRemoval = true,
            fetch = FetchType.LAZY)
    @OrderBy("posicion")
    private List<DocumentLine> lineas = new ArrayList<>();
    @OneToMany(mappedBy = "documento", cascade = CascadeType.ALL, orphanRemoval = true,
            fetch = FetchType.LAZY)
    @OrderBy("posicion")
    private List<DocumentPayment> pagos = new ArrayList<>();
    @OneToMany(mappedBy = "documento", cascade = CascadeType.ALL, orphanRemoval = true,
            fetch = FetchType.LAZY)
    @OrderBy("orden")
    private List<DocumentAdjustment> ajustes = new ArrayList<>();
    @Version
    private long version;

    protected CommercialDocument() {
    }

    public CommercialDocument(
            UUID tiendaId,
            UUID almacenId,
            CommercialDocumentType tipo,
            LocalDate fecha,
            UUID creadoPor,
            BigDecimal descuentoGlobal) {
        this(tiendaId, almacenId, tipo, fecha, creadoPor, descuentoGlobal, false);
    }

    public CommercialDocument(
            UUID tiendaId,
            UUID almacenId,
            CommercialDocumentType tipo,
            LocalDate fecha,
            UUID creadoPor,
            BigDecimal descuentoGlobal,
            boolean wholesaleMode) {
        this.id = UUID.randomUUID();
        this.tiendaId = Objects.requireNonNull(tiendaId, "tiendaId");
        this.almacenId = Objects.requireNonNull(almacenId, "almacenId");
        this.tipo = Objects.requireNonNull(tipo, "tipo");
        this.fecha = Objects.requireNonNull(fecha, "fecha");
        this.creadoPor = Objects.requireNonNull(creadoPor, "creadoPor");
        this.creadoEn = Instant.now();
        this.descuentoGlobal = Money.validPercentage(descuentoGlobal);
        this.wholesaleMode = wholesaleMode;
    }

    public UUID getId() {
        return id;
    }

    public List<DocumentAdjustment> getAjustes() {
        return List.copyOf(ajustes);
    }

    public void addAdjustment(DocumentAdjustment adjustment) {
        if (adjustment == null) throw new IllegalArgumentException("adjustment requerido");
        ajustes.add(adjustment);
    }

    public long getVersion() {
        return version;
    }

    public UUID getPaymentTerminalRefundOperationId() { return paymentTerminalRefundOperationId; }
    public void identifyPaymentTerminalRefund(UUID operationId) {
        if (paymentTerminalRefundOperationId != null && !paymentTerminalRefundOperationId.equals(operationId))
            throw new IllegalStateException("Documento ya asociado a otra devolucion");
        paymentTerminalRefundOperationId = Objects.requireNonNull(operationId);
    }

    public UUID getReturnRequestId() { return returnRequestId; }

    public void identifyReturnRequest(UUID requestId) {
        if (returnRequestId != null && !returnRequestId.equals(requestId)) {
            throw new IllegalStateException("Documento ya asociado a otra solicitud de devolucion");
        }
        returnRequestId = Objects.requireNonNull(requestId, "requestId");
    }

    public UUID getTiendaId() {
        return tiendaId;
    }

    public UUID getAlmacenId() {
        return almacenId;
    }

    public CommercialDocumentType getTipo() {
        return tipo;
    }

    public DocumentStatus getEstado() {
        return estado;
    }

    // Returns the fiscal number assigned when the document is confirmed.
    public String getNumero() {
        return numero;
    }

    // Returns the issue date stored by the document.
    public LocalDate getFecha() {
        return fecha;
    }

    public Instant getConfirmadoEn() {
        return confirmadoEn;
    }

    public Instant getCreadoEn() {
        return creadoEn;
    }

    public Instant getAnuladoEn() {
        return anuladoEn;
    }

    public UUID getCreadoPor() {
        return creadoPor;
    }

    public UUID getConfirmadoPor() {
        return confirmadoPor;
    }

    public UUID getAnuladoPor() {
        return anuladoPor;
    }

    public UUID getTerminalOrigenId() {
        return terminalOrigenId;
    }

    public UUID getOperationalUserId() {
        return confirmadoPor == null ? creadoPor : confirmadoPor;
    }

    public Instant getOperationalOccurredAt() {
        return confirmadoEn == null ? creadoEn : confirmadoEn;
    }

    public void assignOriginTerminal(UUID terminalId) {
        if (terminalId == null) {
            return;
        }
        if (terminalOrigenId != null && !terminalOrigenId.equals(terminalId)) {
            throw new IllegalStateException("el terminal de origen del documento es inmutable");
        }
        terminalOrigenId = terminalId;
    }

    // Returns the calculated document total.
    public BigDecimal getTotal() {
        return total;
    }

    public BigDecimal getBaseTotal() {
        return baseTotal;
    }

    public BigDecimal getDescuentoGlobal() {
        return descuentoGlobal;
    }

    /** Converts a legacy draft percentage into explicit fiscal adjustment lines. */
    BigDecimal detachGlobalDiscountForMaterialization() {
        if (estado != DocumentStatus.BORRADOR) {
            throw new IllegalStateException(
                    "document_global_discount_only_materializes_in_draft");
        }
        var requested = descuentoGlobal;
        descuentoGlobal = BigDecimal.ZERO.setScale(Money.SCALE);
        recalculate();
        return requested;
    }

    // Returns the calculated total tax amount.
    public BigDecimal getImpuestoTotal() {
        return impuestoTotal;
    }

    public String getMoneda() {
        return moneda;
    }

    public UUID getClienteId() {
        return clienteId;
    }

    public UUID getProveedorId() {
        return proveedorId;
    }

    public boolean isOrigenStock() {
        return origenStock;
    }

    public boolean isWholesaleMode() {
        return wholesaleMode;
    }

    public String getMotivoAnulacion() {
        return motivoAnulacion;
    }

    public String getNumTicket() {
        return numTicket;
    }

    public String getNumeroExterno() {
        return numeroExterno;
    }

    public String getComentarioInterno() {
        return comentarioInterno;
    }

    public void setInternalComment(String comment) {
        if (estado != DocumentStatus.BORRADOR) {
            throw new IllegalStateException("solo se puede comentar un documento borrador");
        }
        var normalized = comment == null || comment.isBlank() ? null : comment.trim();
        if (normalized != null && normalized.length() > 500) {
            throw new IllegalArgumentException("el comentario interno no puede superar 500 caracteres");
        }
        comentarioInterno = normalized;
    }

    public LocalDate getFechaVencimiento() {
        return fechaVencimiento;
    }

    public UUID getStockUserId() {
        if (anuladoPor != null) {
            return anuladoPor;
        }
        return confirmadoPor == null ? creadoPor : confirmadoPor;
    }

    public List<DocumentLine> getLineas() {
        return List.copyOf(lineas);
    }

    public List<DocumentPayment> getPagos() {
        return List.copyOf(pagos);
    }

    public BigDecimal getPaidTotal() {
        if (settledByOrigin) {
            return Money.euros(total);
        }
        return Money.euros(pagos.stream()
                .map(DocumentPayment::getImporte)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }
    // Returns the effective settlement, including a paid source document.

    public BigDecimal getPendingTotal() {
        return Money.euros(total.subtract(getPaidTotal()));
    }
    // Calculates the unpaid amount without using cash-session expected totals.

    // Adds a line that belongs to this document.
    public void addLine(DocumentLine line) {
        if (line == null || line.getDocumento() != this) {
            throw new IllegalArgumentException("message.document.line_not_owned");
        }
        lineas.add(line);
        recalculate();
    }

    // Adds a payment and protects principal-payment uniqueness before persistence.
    public void addPayment(DocumentPayment payment) {
        if (payment == null || payment.getDocumento() != this) {
            throw new IllegalArgumentException("el pago no pertenece al documento");
        }
        if (settledByOrigin) {
            throw new IllegalStateException(
                    "el documento ya esta liquidado por su documento de origen");
        }
        if (payment.isPrincipal() && pagos.stream().anyMatch(DocumentPayment::isPrincipal)) {
            throw new IllegalStateException("el documento ya tiene un pago principal");
        }
        pagos.add(payment);
    }

    void replacePendingSaleDraft(CommercialDocument replacement) {
        requirePendingSaleDraftReplacement(replacement);
        replacePendingSaleDraftContent(replacement);
    }

    // Discount lines reference both their source line and adjustment. Remove them first
    // so persistence can delete the remaining draft content without violating those FKs.
    boolean removePendingSaleDraftDependentLines(CommercialDocument replacement) {
        requirePendingSaleDraftReplacement(replacement);
        return lineas.removeIf(line -> line.getSourceLineId() != null
                || line.getDocumentAdjustmentId() != null);
    }

    void clearPendingSaleDraftContent(CommercialDocument replacement) {
        requirePendingSaleDraftReplacement(replacement);
        lineas.clear();
        ajustes.clear();
    }

    private void requirePendingSaleDraftReplacement(CommercialDocument replacement) {
        Objects.requireNonNull(replacement, "replacement");
        if (replacement == this || estado != DocumentStatus.BORRADOR
                || (tipo != CommercialDocumentType.FACTURA_VENTA
                && tipo != CommercialDocumentType.ALBARAN_VENTA)
                || replacement.estado != DocumentStatus.BORRADOR
                || (replacement.tipo != CommercialDocumentType.FACTURA_VENTA
                && replacement.tipo != CommercialDocumentType.ALBARAN_VENTA)
                || !pagos.isEmpty()
                || !tiendaId.equals(replacement.tiendaId)) {
            throw new IllegalStateException("sales_document_draft_not_editable");
        }
    }

    private void replacePendingSaleDraftContent(CommercialDocument replacement) {
        almacenId = replacement.almacenId;
        tipo = replacement.tipo;
        fecha = replacement.fecha;
        customerContact = replacement.customerContact != null ? replacement.customerContact
                : Objects.equals(clienteId, replacement.clienteId) ? customerContact : null;
        clienteId = replacement.clienteId;
        proveedorId = null;
        numeroExterno = null;
        comentarioInterno = replacement.comentarioInterno;
        descuentoGlobal = replacement.descuentoGlobal;
        fechaVencimiento = replacement.fechaVencimiento;
        origenStock = replacement.origenStock;
        cuentaCobrar = replacement.cuentaCobrar;
        wholesaleMode = replacement.wholesaleMode;
        var adjustmentSnapshots = replacement.ajustes.stream()
                .map(adjustment -> DocumentAdjustmentSnapshot.from(
                        adjustment, replacement.lineas))
                .toList();
        ajustes.clear();
        lineas.clear();
        replacement.lineas.forEach(source -> {
            var copy = DocumentLineCommand.from(source).toEntity(this);
            if (source.getLineType() == DocumentLineType.PROMOTION || source.getLineType() == DocumentLineType.QUANTITY_PRICE) {
                copy.assignPromotionAffectedPositions(
                        source.getPromotionAffectedPositions());
            }
            addLine(copy);
        });
        adjustmentSnapshots.forEach(snapshot -> snapshot.restore(this));
    }

    // Confirma una vez el documento conservando fecha e identidad fiscal.
    public void confirm(String number, UUID userId, Instant confirmedAt, boolean stockApplied) {
        if (estado != DocumentStatus.BORRADOR || lineas.isEmpty()) {
            throw new IllegalStateException("message.document.only_draft_with_lines_can_be_confirmed");
        }
        numero = required(number, "numero");
        confirmadoPor = Objects.requireNonNull(userId, "usuario");
        confirmadoEn = Objects.requireNonNull(confirmedAt, "confirmadoEn");
        origenStock = stockApplied;
        estado = isReceivableDocument() ? DocumentStatus.PENDIENTE : DocumentStatus.CONFIRMADO;
    }

    public void markTicketReceivable() {
        if (tipo != CommercialDocumentType.TICKET || estado != DocumentStatus.BORRADOR) {
            throw new IllegalStateException("only_draft_ticket_can_be_receivable");
        }
        if (clienteId == null) {
            throw new IllegalStateException("customer_receivable_customer_required");
        }
        cuentaCobrar = true;
    }

    public void settleFromPaidTicket(CommercialDocument ticket) {
        if (tipo != CommercialDocumentType.FACTURA_VENTA
                || estado != DocumentStatus.PENDIENTE
                || ticket == null
                || ticket.tipo != CommercialDocumentType.TICKET
                || ticket.estado != DocumentStatus.CONFIRMADO
                || !Objects.equals(tiendaId, ticket.tiendaId)
                || !Objects.equals(moneda, ticket.moneda)
                || !Objects.equals(numTicket, ticket.numero)
                || total.compareTo(ticket.total) != 0
                || ticket.getPaidTotal().compareTo(ticket.total) != 0
                || !pagos.isEmpty()) {
            throw new IllegalStateException(
                    "la factura solo puede heredar la liquidacion de su ticket pagado");
        }
        settledByOrigin = true;
        estado = DocumentStatus.PAGADO;
    }

    // Cancels a confirmed ticket without removing its number or content.
    public void cancel(UUID userId, Instant cancelledAt, String reason) {
        if (tipo != CommercialDocumentType.TICKET
                || (estado != DocumentStatus.CONFIRMADO
                && !(estado == DocumentStatus.PENDIENTE && getPaidTotal().signum() == 0))) {
            throw new IllegalStateException("solo se puede anular un ticket confirmado");
        }
        motivoAnulacion = required(reason, "motivo");
        anuladoPor = Objects.requireNonNull(userId, "usuario");
        anuladoEn = Objects.requireNonNull(cancelledAt, "anuladoEn");
        estado = DocumentStatus.ANULADO;
    }

    public void updatePaymentStatus() {
        if (!isReceivableDocument()
                || (estado != DocumentStatus.PENDIENTE
                && estado != DocumentStatus.PARCIAL
                && estado != DocumentStatus.PAGADO)) {
            throw new IllegalStateException("message.document.only_receivable_document_can_be_paid");
        }
        var paid = getPaidTotal();
        if (paid.compareTo(total) > 0) {
            throw new IllegalStateException("message.document.payment_exceeds_total");
        }
        estado = paid.signum() == 0
                ? DocumentStatus.PENDIENTE
                : paid.compareTo(total) == 0 ? DocumentStatus.PAGADO : DocumentStatus.PARCIAL;
    }
    // Recalculates PENDIENTE, PARCIAL, or PAGADO from recorded payments.

    // Replaces editable content without changing number, date, or historical stock flag.
    public void adminReplace(
            BigDecimal globalDiscount,
            UUID customerId,
            UUID supplierId,
            List<DocumentLineCommand> newLines) {
        adminReplace(globalDiscount, customerId, supplierId, newLines, List.of());
    }

    void adminReplace(
            BigDecimal globalDiscount,
            UUID customerId,
            UUID supplierId,
            List<DocumentLineCommand> newLines,
            List<DocumentAdjustmentSnapshot> adjustmentSnapshots) {
        if (!isEditableConfirmedDocument()
                || (tipo != CommercialDocumentType.TICKET
                && tipo != CommercialDocumentType.ALBARAN_VENTA)) {
            throw new IllegalStateException("message.document.confirmed_admin_edit_not_allowed");
        }
        descuentoGlobal = Money.validPercentage(globalDiscount);
        if (!Objects.equals(clienteId, customerId)) customerContact = null;
        clienteId = customerId;
        proveedorId = supplierId;
        ajustes.clear();
        lineas.clear();
        for (var line : newLines) {
            addLine(line.toEntity(this));
        }
        adjustmentSnapshots.forEach(snapshot -> snapshot.restore(this));
        if (tipo == CommercialDocumentType.TICKET && !pagos.isEmpty()) {
            var nonPrincipal = pagos.stream()
                    .filter(payment -> !payment.isPrincipal())
                    .map(DocumentPayment::getImporte)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            var principal = pagos.stream().filter(DocumentPayment::isPrincipal).findFirst()
                    .orElseThrow(() -> new IllegalStateException("ticket sin pago principal"));
            principal.adjustAmount(Money.euros(total.subtract(nonPrincipal)));
        }
    }

    void replaceRectificationDraft(
            BigDecimal globalDiscount,
            boolean stockOrigin,
            List<DocumentLine> newLines) {
        if (tipo != CommercialDocumentType.RECTIFICATIVA_VENTA
                || estado != DocumentStatus.BORRADOR) {
            throw new IllegalStateException(
                    "Solo puede modificarse una factura rectificativa en borrador");
        }
        descuentoGlobal = Money.validPercentage(globalDiscount);
        origenStock = stockOrigin;
        lineas.clear();
        for (var line : newLines) {
            addLine(line);
        }
    }

    void setParties(UUID customerId, UUID supplierId, String externalNumber) {
        if (!Objects.equals(clienteId, customerId)) customerContact = null;
        clienteId = customerId;
        proveedorId = supplierId;
        numeroExterno = externalNumber == null || externalNumber.isBlank()
                ? null : externalNumber.trim();
    }

    void setNumTicket(String ticketNumber) {
        if (estado != DocumentStatus.BORRADOR) {
            throw new IllegalStateException("num_ticket solo se asigna antes de confirmar");
        }
        numTicket = required(ticketNumber, "num_ticket");
    }

    public void setDueDate(LocalDate dueDate) {
        fechaVencimiento = dueDate;
    }

    public LocalDate getDueDate() {
        return fechaVencimiento;
    }

    void setStockOrigin(boolean stockOrigin) {
        origenStock = stockOrigin;
    }

    public boolean isReceivableDocument() {
        return tipo == CommercialDocumentType.ALBARAN_VENTA
                || tipo == CommercialDocumentType.FACTURA_VENTA
                || (tipo == CommercialDocumentType.TICKET && cuentaCobrar);
    }

    public boolean isCuentaCobrar() {
        return cuentaCobrar;
    }

    public boolean isSettledByOrigin() {
        return settledByOrigin;
    }

    public String getInvoicePrintSnapshot() {
        return invoicePrintSnapshot;
    }

    public InvoiceFiscalProfile getTicketPrintFiscalProfile() {
        return ticketPrintFiscalProfile;
    }

    public void captureTicketPrintFiscalProfile(InvoiceFiscalProfile profile) {
        if (tipo != CommercialDocumentType.TICKET) return;
        if (ticketPrintFiscalProfile != null) {
            throw new IllegalStateException("ticket_print_fiscal_profile_is_immutable");
        }
        ticketPrintFiscalProfile = Objects.requireNonNull(profile, "ticketPrintFiscalProfile");
    }

    public void captureInvoicePrintSnapshot(String snapshot) {
        if (tipo != CommercialDocumentType.FACTURA_VENTA
                && tipo != CommercialDocumentType.RECTIFICATIVA_VENTA
                && tipo != CommercialDocumentType.ALBARAN_VENTA) {
            return;
        }
        if (invoicePrintSnapshot != null) {
            throw new IllegalStateException("invoice_print_snapshot_is_immutable");
        }
        if (snapshot == null || snapshot.isBlank()) {
            throw new IllegalArgumentException("invoice_print_snapshot_required");
        }
        invoicePrintSnapshot = snapshot;
    }

    private boolean isEditableConfirmedDocument() {
        return estado == DocumentStatus.CONFIRMADO
                || estado == DocumentStatus.PENDIENTE
                || estado == DocumentStatus.PARCIAL
                || estado == DocumentStatus.PAGADO;
    }

    private void recalculate() {
        var lineBase = lineas.stream().map(DocumentLine::getBase)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        var lineTax = lineas.stream().map(DocumentLine::getImpuesto)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        var lineTotal = lineas.stream().map(DocumentLine::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        var globalFactor = BigDecimal.ONE.subtract(descuentoGlobal.movePointLeft(2));
        baseTotal = Money.euros(lineBase.multiply(globalFactor));
        impuestoTotal = Money.euros(lineTax.multiply(globalFactor));
        total = Money.euros(lineTotal.multiply(globalFactor));
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " es obligatorio");
        }
        return value.trim();
    }
}
