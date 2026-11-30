package com.tpverp.backend.document;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tpverp.backend.document.template.DocumentTemplateFormat;
import com.tpverp.backend.document.template.DocumentTemplateType;
import com.tpverp.backend.document.template.BuiltInDocumentJrxmlCatalog;
import com.tpverp.backend.document.template.InvoiceJasperRenderer;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Store;
import com.tpverp.backend.organization.StoreRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VoucherPrintService {

    private static final int TRACEABILITY_DOCUMENTS_PER_LINE = 3;

    private final CurrentOrganization organization;
    private final VoucherPresentationSnapshotFactory snapshots;
    private final InvoiceJasperRenderer jasper;
    private final ObjectMapper mapper;
    private StoreRepository stores;
    private BuiltInDocumentJrxmlCatalog builtInTemplates;

    public VoucherPrintService(
            CurrentOrganization organization,
            VoucherPresentationSnapshotFactory snapshots,
            InvoiceJasperRenderer jasper,
            ObjectMapper mapper) {
        this.organization = organization;
        this.snapshots = snapshots;
        this.jasper = jasper;
        this.mapper = mapper;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setStores(StoreRepository stores) {
        this.stores = stores;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setBuiltInTemplates(BuiltInDocumentJrxmlCatalog builtInTemplates) {
        this.builtInTemplates = builtInTemplates;
    }

    @Transactional(readOnly = true)
    public PrintedVoucher render(Voucher voucher) {
        var company = organization.currentCompany();
        var store = voucherStore(voucher, company.getId());
        var snapshot = snapshots.read(voucher.printSnapshot());
        String logoDataUri = snapshots.logoDataUri(snapshot, store.getId());
        var templateReference = snapshot.template().builtIn() && builtInTemplates != null
                ? builtInTemplates.reference(
                        DocumentTemplateType.VALE, DocumentTemplateFormat.TICKET_80)
                : snapshot.template();
        var rendered = jasper.renderPayload(
                        templateReference, DocumentTemplateType.VALE,
                        DocumentTemplateFormat.TICKET_80, store, company,
                        data(voucher, snapshot, logoDataUri), logoDataUri)
                .orElseThrow(() -> new IllegalStateException(
                        "voucher_jasper_template_required"));
        var traceability = snapshot.traceability().stream()
                .map(TraceView::from)
                .toList();
        return new PrintedVoucher(
                voucher.code(), voucher.familyIdentifier(),
                voucher.initialAmount(), voucher.createdAt(), voucher.expiresOn(),
                traceability.stream()
                        .filter(entry -> !"IMPORTACION_VALE".equals(entry.operation()))
                        .reduce((previous, current) -> current)
                        .map(TraceView::documentNumber).orElse(null),
                traceability,
                snapshot.observations(),
                new RenderedContent("application/pdf",
                        Base64.getEncoder().encodeToString(rendered.pdf())),
                new RenderedContent("image/png",
                        Base64.getEncoder().encodeToString(rendered.ticketRasterPng())));
    }

    ObjectNode data(
            Voucher voucher,
            VoucherPresentationSnapshot snapshot,
            String logoDataUri) {
        var company = organization.currentCompany();
        var store = voucherStore(voucher, company.getId());
        var root = mapper.createObjectNode();
        var voucherNode = root.putObject("voucher");
        voucherNode.put("code", voucher.code());
        voucherNode.put("identifier", voucher.familyIdentifier());
        voucherNode.put("barcode", voucher.code());
        voucherNode.put("amount", voucher.initialAmount());
        voucherNode.put("amountFormatted", formatAmount(voucher.initialAmount()));
        voucherNode.put("issuedAt", DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
                .withZone(ZoneId.of(store.getTimezone())).format(voucher.createdAt()));
        if (voucher.expiresOn() == null) {
            voucherNode.putNull("expiresOn");
        } else {
            voucherNode.put("expiresOn", DateTimeFormatter.ofPattern("dd/MM/yyyy")
                    .format(voucher.expiresOn()));
        }
        voucherNode.put("status", voucher.status().name());
        root.put("currency", store.getMoneda());
        root.put("storeName", store.getNombreEfectivo());
        boolean showStoreName = snapshot.shouldShowStoreName();
        root.put("showStoreName", showStoreName);
        putNullable(root, "terminalName", snapshot.terminalName());
        putNullable(root, "userName", snapshot.userName());
        putNullable(root, "observations", snapshot.observations());

        var issuer = root.putObject("issuer");
        issuer.put("tradeName", store.getNombreEfectivo());
        issuer.put("legalName", company.getRazonSocial());
        issuer.put("headerPrimaryName", showStoreName
                ? store.getNombreEfectivo() : company.getRazonSocial());
        putNullable(issuer, "headerSecondaryName",
                showStoreName ? company.getRazonSocial() : null);
        issuer.put("taxId", company.getTaxId());
        var fiscalAddress = company.getDomicilioFiscal();
        var address = issuer.putObject("address");
        putNullable(address, "line1", fiscalAddress.get("linea1"));
        putNullable(address, "postalCode", fiscalAddress.get("codigoPostal"));
        putNullable(address, "city", fiscalAddress.get("ciudad"));
        putNullable(address, "province", fiscalAddress.get("provincia"));
        putNullable(address, "countryName", fiscalAddress.get("pais"));
        putNullable(issuer, "phone", fiscalAddress.get("telefono"));
        putNullable(issuer, "email", fiscalAddress.get("email"));
        putNullable(issuer, "logoDataUri", logoDataUri);

        List<String> traceabilityDocumentNumbers = snapshot.traceability().stream()
                .sorted(Comparator.comparing(
                        VoucherPresentationSnapshot.TraceEntry::documentDate,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(VoucherPrintService::traceDocumentLabel)
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .toList();
        root.put("traceabilityDocumentNumbers",
                formatTraceabilityDocumentNumbers(traceabilityDocumentNumbers));

        var trace = root.putArray("traceability");
        snapshot.traceability().forEach(entry -> {
            var node = trace.addObject();
            node.put("documentNumber", traceDocumentLabel(entry));
            putNullable(node, "documentType",
                    documentTypeLabel(entry.documentType()));
            putNullable(node, "documentDate",
                    entry.documentDate() == null ? null
                            : DateTimeFormatter.ofPattern("dd/MM/yyyy")
                                    .format(entry.documentDate()));
            node.put("operation", operationLabel(entry.operation()));
        });
        return root;
    }

    private Store voucherStore(Voucher voucher, java.util.UUID companyId) {
        var current = organization.currentStore();
        if (current.getId().equals(voucher.storeId())) {
            return current;
        }
        if (stores == null) {
            throw new IllegalArgumentException("vale no encontrado");
        }
        return stores.findWithCompanyById(voucher.storeId())
                .filter(store -> store.getEmpresa().getId().equals(companyId))
                .orElseThrow(() -> new IllegalArgumentException("vale no encontrado"));
    }

    private static String formatTraceabilityDocumentNumbers(List<String> documentNumbers) {
        var formatted = new StringBuilder();
        for (int index = 0; index < documentNumbers.size(); index++) {
            if (index > 0) {
                formatted.append(index % TRACEABILITY_DOCUMENTS_PER_LINE == 0
                        ? '\n'
                        : " · ");
            }
            formatted.append(documentNumbers.get(index));
        }
        return formatted.toString();
    }

    private static String formatAmount(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP)
                .toPlainString()
                .replace('.', ',');
    }

    private static void putNullable(ObjectNode node, String name, String value) {
        if (value == null || value.isBlank()) node.putNull(name);
        else node.put(name, value.trim());
    }

    private static String traceDocumentLabel(VoucherPresentationSnapshot.TraceEntry entry) {
        // The imported voucher itself is evidence, not an invented sale/ticket.
        return "IMPORTACION_VALE".equals(entry.operation())
                ? "Vale importado: " + entry.documentNumber() : entry.documentNumber();
    }

    private static String operationLabel(String value) {
        return switch (value) {
            case "EMISION" -> "Emisi\u00f3n";
            case "CONSUMO_PARCIAL" -> "Consumo parcial y renovaci\u00f3n";
            case "IMPORTACION_VALE" -> "Importaci\u00f3n de vale";
            default -> value;
        };
    }

    private static String documentTypeLabel(CommercialDocumentType value) {
        if (value == null) return null;
        return switch (value) {
            case TICKET -> "Ticket";
            case FACTURA_VENTA -> "Factura de venta";
            case RECTIFICATIVA_VENTA -> "Factura rectificativa de venta";
            case ALBARAN_VENTA -> "Albar\u00e1n de venta";
            default -> null;
        };
    }

    public record PrintedVoucher(
            String code,
            String familyIdentifier,
            BigDecimal amount,
            Instant issuedAt,
            LocalDate expiresOn,
            String originTicketNumber,
            List<TraceView> traceability,
            String observations,
            RenderedContent renderedPdf,
            RenderedContent ticketRenderedImage) {
    }

    public record TraceView(
            String documentNumber,
            String documentType,
            String documentDate,
            String operation) {

        static TraceView from(VoucherPresentationSnapshot.TraceEntry value) {
            return new TraceView(
                    value.documentNumber(),
                    value.documentType() == null ? null : value.documentType().name(),
                    value.documentDate() == null ? null : value.documentDate().toString(),
                    value.operation());
        }
    }

    public record RenderedContent(String contentType, String base64) {
    }
}
