package com.tpverp.backend.document;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpverp.backend.document.template.DocumentTemplateFormat;
import com.tpverp.backend.document.template.BuiltInDocumentJrxmlCatalog;
import com.tpverp.backend.document.template.DocumentTemplateOrigin;
import com.tpverp.backend.document.template.DocumentTemplatePresentationService;
import com.tpverp.backend.document.template.DocumentTemplateResolver;
import com.tpverp.backend.document.template.DocumentTemplateType;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.StoreDocumentPrintConfigurationService;
import com.tpverp.backend.terminal.TerminalRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class VoucherPresentationSnapshotFactory {

    private final CurrentOrganization organization;
    private final DocumentTemplateResolver templates;
    private final StoreDocumentPrintConfigurationService printConfiguration;
    private final CommercialDocumentRepository documents;
    private final TerminalRepository terminals;
    private final ObjectMapper mapper;
    private final DocumentTemplatePresentationService templatePresentations;
    private final BuiltInDocumentJrxmlCatalog builtInTemplates;
    private DocumentAttributionResolver attributionResolver;

    public VoucherPresentationSnapshotFactory(
            CurrentOrganization organization,
            DocumentTemplateResolver templates,
            StoreDocumentPrintConfigurationService printConfiguration,
            CommercialDocumentRepository documents,
            TerminalRepository terminals,
            ObjectMapper mapper,
            DocumentTemplatePresentationService templatePresentations,
            BuiltInDocumentJrxmlCatalog builtInTemplates) {
        this.organization = organization;
        this.templates = templates;
        this.printConfiguration = printConfiguration;
        this.documents = documents;
        this.terminals = terminals;
        this.mapper = mapper;
        this.templatePresentations = templatePresentations;
        this.builtInTemplates = builtInTemplates;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setAttributionResolver(DocumentAttributionResolver attributionResolver) {
        this.attributionResolver = attributionResolver;
    }

    public String create(
            Voucher voucher, CommercialDocument sourceDocument, Voucher predecessor) {
        var store = organization.currentStore();
        if (!store.getId().equals(sourceDocument.getTiendaId())) {
            throw new IllegalArgumentException("documento no encontrado");
        }
        var presentation = printConfiguration.presentation(DocumentTemplateType.VALE);
        var templateReference = templatePresentations.origin(
                DocumentTemplateType.VALE, DocumentTemplateFormat.TICKET_80)
                == DocumentTemplateOrigin.INTEGRATED
                        ? builtInTemplates.reference(
                                DocumentTemplateType.VALE,
                                DocumentTemplateFormat.TICKET_80)
                        : importedTemplateReference(store);
        var traceability = predecessor == null || predecessor.printSnapshot() == null
                ? legacyTrace(predecessor == null
                        ? voucher.originTickets() : predecessor.originTickets())
                : read(predecessor.printSnapshot()).traceability();
        var merged = new LinkedHashMap<String, VoucherPresentationSnapshot.TraceEntry>();
        traceability.forEach(entry -> merged.put(traceIdentity(entry), entry));
        var current = trace(sourceDocument);
        merged.put(traceIdentity(current), current);
        String terminalName = sourceDocument.getTerminalOrigenId() == null ? null
                : terminals.findByIdAndTiendaId(
                                sourceDocument.getTerminalOrigenId(), store.getId())
                        .map(com.tpverp.backend.terminal.Terminal::getNombre)
                        .orElse(null);
        String userName = attributionResolver == null ? null
                : attributionResolver.resolve(List.of(sourceDocument))
                        .get(sourceDocument.getId()).userName();
        var snapshot = new VoucherPresentationSnapshot(
                3,
                presentation.observations(),
                templateReference,
                presentation.logo() == null ? null
                        : new InvoicePresentationSnapshot.LogoReference(
                                presentation.logo().id(), presentation.logo().contentType(),
                                presentation.logo().sha256()),
                terminalName,
                List.copyOf(merged.values()),
                presentation.showStoreName(), userName);
        try {
            return mapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("voucher_print_snapshot_serialization_failed", error);
        }
    }

    private InvoicePresentationSnapshot.TemplateReference importedTemplateReference(
            com.tpverp.backend.organization.Store store) {
        var template = templates.resolve(
                store, DocumentTemplateType.VALE, DocumentTemplateFormat.TICKET_80);
        return new InvoicePresentationSnapshot.TemplateReference(
                template.id(), template.code(), template.version(),
                template.schemaVersion(), template.sha256(), template.builtIn());
    }

    public VoucherPresentationSnapshot read(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("voucher_print_snapshot_required");
        }
        try {
            return mapper.readValue(value, VoucherPresentationSnapshot.class);
        } catch (JsonProcessingException | IllegalArgumentException error) {
            throw new IllegalStateException("voucher_print_snapshot_invalid", error);
        }
    }

    public String logoDataUri(VoucherPresentationSnapshot snapshot, java.util.UUID storeId) {
        if (snapshot.logo() == null) return null;
        return printConfiguration.logoDataUri(storeId,
                new StoreDocumentPrintConfigurationService.LogoReference(
                        snapshot.logo().id(), snapshot.logo().contentType(),
                        snapshot.logo().sha256()));
    }

    private List<VoucherPresentationSnapshot.TraceEntry> legacyTrace(List<String> numbers) {
        var result = new ArrayList<VoucherPresentationSnapshot.TraceEntry>();
        for (var number : numbers) {
            var document = documents.findAllByTiendaIdAndNumeroIgnoreCase(
                    organization.currentStore().getId(), number).stream().findFirst();
            result.add(document.map(this::trace).orElseGet(() ->
                    new VoucherPresentationSnapshot.TraceEntry(
                            number, null, null, "ORIGEN")));
        }
        return result;
    }

    private static String traceIdentity(VoucherPresentationSnapshot.TraceEntry entry) {
        // An imported voucher number is not a commercial-document identity, even if the text matches.
        return ("IMPORTACION_VALE".equals(entry.operation()) ? "voucher:" : "document:")
                + entry.documentNumber();
    }

    private VoucherPresentationSnapshot.TraceEntry trace(CommercialDocument document) {
        return new VoucherPresentationSnapshot.TraceEntry(
                document.getNumero(), document.getTipo(), document.getFecha(),
                document.getTotal().signum() < 0 ? "EMISION" : "CONSUMO_PARCIAL");
    }
}
