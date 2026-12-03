package com.tpverp.backend.document;

import com.tpverp.backend.catalog.WarehouseRepository;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.party.Customer;
import com.tpverp.backend.party.CustomerRepository;
import com.tpverp.backend.party.Supplier;
import com.tpverp.backend.party.SupplierRepository;
import com.tpverp.backend.shared.api.PagedResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DocumentReportService {

    private static final int DEFAULT_LIMIT = 500;
    private static final int MAX_LIMIT = 500;
    private static final EnumSet<CommercialDocumentType> SALES_DELIVERY_NOTES = EnumSet.of(
            CommercialDocumentType.ALBARAN_VENTA);
    private static final EnumSet<CommercialDocumentType> SALES_INVOICES = EnumSet.of(
            CommercialDocumentType.FACTURA_VENTA, CommercialDocumentType.RECTIFICATIVA_VENTA);

    private final CommercialDocumentRepository documents;
    private final CurrentOrganization organization;
    private final CustomerRepository customers;
    private final SupplierRepository suppliers;
    private final WarehouseRepository warehouses;
    private final DocumentAttributionResolver attributions;
    private final RefundTenderRepository refundTenders;
    private final DocumentMemberBalanceResolver memberBalances;
    private final CustomerDocumentReportQueryRepository customerReports;

    public DocumentReportService(
            CommercialDocumentRepository documents,
            CurrentOrganization organization,
            CustomerRepository customers,
            SupplierRepository suppliers,
            WarehouseRepository warehouses,
            DocumentAttributionResolver attributions,
            RefundTenderRepository refundTenders,
            DocumentMemberBalanceResolver memberBalances,
            CustomerDocumentReportQueryRepository customerReports) {
        this.documents = documents;
        this.organization = organization;
        this.customers = customers;
        this.suppliers = suppliers;
        this.warehouses = warehouses;
        this.attributions = attributions;
        this.refundTenders = refundTenders;
        this.memberBalances = memberBalances;
        this.customerReports = customerReports;
    }

    @Transactional(readOnly = true)
    public PagedResult<DocumentReportView> listInvoices(Integer limit, String cursor, boolean includePurchaseDocuments) {
        return listInvoices(limit, cursor, true, includePurchaseDocuments);
    }

    @Transactional(readOnly = true)
    public PagedResult<DocumentReportView> listInvoices(
            Integer limit,
            String cursor,
            boolean includeSalesDocuments,
            boolean includePurchaseDocuments) {
        return listInvoices(limit, cursor, includeSalesDocuments, includePurchaseDocuments, null);
    }

    @Transactional(readOnly = true)
    public PagedResult<DocumentReportView> listInvoices(
            Integer limit,
            String cursor,
            boolean includeSalesDocuments,
            boolean includePurchaseDocuments,
            UUID customerId) {
        return listInvoices(limit, cursor, includeSalesDocuments, includePurchaseDocuments, customerId, null);
    }

    @Transactional(readOnly = true)
    public PagedResult<DocumentReportView> listInvoices(
            Integer limit, String cursor, boolean includeSalesDocuments, boolean includePurchaseDocuments,
            UUID customerId, CustomerDocumentReportFilter filter) {
        return list(documentTypes(
                includeSalesDocuments, SALES_INVOICES), limit, cursor, customerId, filter);
    }

    @Transactional(readOnly = true)
    public PagedResult<DocumentReportView> listDeliveryNotes(Integer limit, String cursor, boolean includePurchaseDocuments) {
        return listDeliveryNotes(limit, cursor, true, includePurchaseDocuments);
    }

    @Transactional(readOnly = true)
    public PagedResult<DocumentReportView> listDeliveryNotes(
            Integer limit,
            String cursor,
            boolean includeSalesDocuments,
            boolean includePurchaseDocuments) {
        return listDeliveryNotes(limit, cursor, includeSalesDocuments, includePurchaseDocuments, null);
    }

    @Transactional(readOnly = true)
    public PagedResult<DocumentReportView> listDeliveryNotes(
            Integer limit,
            String cursor,
            boolean includeSalesDocuments,
            boolean includePurchaseDocuments,
            UUID customerId) {
        return listDeliveryNotes(limit, cursor, includeSalesDocuments, includePurchaseDocuments, customerId, null);
    }

    @Transactional(readOnly = true)
    public PagedResult<DocumentReportView> listDeliveryNotes(
            Integer limit, String cursor, boolean includeSalesDocuments, boolean includePurchaseDocuments,
            UUID customerId, CustomerDocumentReportFilter filter) {
        return list(documentTypes(
                includeSalesDocuments, SALES_DELIVERY_NOTES), limit, cursor, customerId, filter);
    }

    @Transactional(readOnly = true)
    public List<DocumentReportView> allInvoices(
            boolean includeSalesDocuments,
            boolean includePurchaseDocuments) {
        return all(documentTypes(
                includeSalesDocuments, SALES_INVOICES));
    }

    @Transactional(readOnly = true)
    public List<DocumentReportView> allDeliveryNotes(
            boolean includeSalesDocuments,
            boolean includePurchaseDocuments) {
        return all(documentTypes(
                includeSalesDocuments, SALES_DELIVERY_NOTES));
    }

    @Transactional(readOnly = true)
    public List<CustomerDocumentReportQueryRepository.CustomerOption> customerOptions(
            boolean invoices, LocalDate dateFrom, LocalDate dateTo, boolean includeSalesDocuments) {
        if (!includeSalesDocuments) return List.of();
        return customerReports.customerOptions(organization.currentStore().getId(),
                invoices ? SALES_INVOICES : SALES_DELIVERY_NOTES, dateFrom, dateTo);
    }

    private List<DocumentReportView> all(Collection<CommercialDocumentType> types) {
        var result = new ArrayList<DocumentReportView>();
        String cursor = null;
        do {
            var page = list(types, MAX_LIMIT, cursor, null, null);
            result.addAll(page.items());
            cursor = page.hasMore() ? page.nextCursor() : null;
        } while (cursor != null);
        return result;
    }

    private PagedResult<DocumentReportView> list(
            Collection<CommercialDocumentType> types,
            Integer requestedLimit,
            String cursor,
            UUID customerId,
            CustomerDocumentReportFilter filter) {
        var store = organization.currentStore();
        var includeHistory = types.equals(SALES_INVOICES) && customerReports.migratedSalesAvailable(store.getId());
        var filtered = customerId != null && filter != null && filter.isRequested();
        if (!includeHistory && customerId == null && filter != null && filter.requiresCustomer()) {
            throw new IllegalArgumentException("El cliente es obligatorio para filtrar documentos");
        }
        var limit = normalizedLimit(requestedLimit);
        var parsedCursor = filtered || includeHistory ? null : parseCursor(cursor);
        var pageRequest = PageRequest.of(0, limit + 1);
        CustomerDocumentReportQueryRepository.Page orderedPage = null;
        List<CommercialDocument> values;
        if (includeHistory) {
            if (customerId != null) customers.findByIdAndCompanyId(customerId, organization.currentCompany().getId())
                    .orElseThrow(() -> new IllegalArgumentException("Cliente no encontrado"));
            orderedPage = customerReports.findSalesPage(store.getId(), customerId, types, filter, cursor, limit);
            values = orderedPage.ids().isEmpty() ? List.of()
                    : documents.findReportDocumentsWithPaymentsByIds(store.getId(), types, orderedPage.ids());
            if (!values.isEmpty()) documents.findReportDocumentsWithLinesByIds(store.getId(), types, orderedPage.ids());
        } else if (customerId == null) {
            values = filter != null && (filter.dateFrom() != null || filter.dateTo() != null)
                    ? documents.findReportDocumentsInRange(
                            store.getId(), types, filter.dateFrom(), filter.dateTo(),
                            parsedCursor.date(), parsedCursor.occurredAt(), parsedCursor.id(), pageRequest)
                    : parsedCursor.date() == null
                    ? documents.findReportDocuments(store.getId(), types, pageRequest)
                    : documents.findReportDocumentsAfter(
                            store.getId(), types, parsedCursor.date(),
                            parsedCursor.occurredAt(), parsedCursor.id(), pageRequest);
        } else {
            customers.findByIdAndCompanyId(customerId, organization.currentCompany().getId())
                    .orElseThrow(() -> new IllegalArgumentException("Cliente no encontrado"));
            if (types.isEmpty()) return new PagedResult<>(List.of(), null, false);
            if (filtered) {
                orderedPage = customerReports.findPage(store.getId(), customerId, types, filter, cursor, limit);
                values = documents.loadCustomerReportDocumentsByIds(
                        store.getId(), customerId, types, orderedPage.ids());
            } else {
                values = documents.findCustomerReportDocuments(
                        store.getId(), customerId, types, parsedCursor.date(),
                        parsedCursor.occurredAt(), parsedCursor.id(), pageRequest);
            }
        }
        var hasMore = orderedPage == null ? values.size() > limit : orderedPage.hasMore();
        var pageValues = orderedPage == null && hasMore ? new ArrayList<>(values.subList(0, limit)) : values;
        var customerIndex = customers.findAllById(values.stream()
                        .map(CommercialDocument::getClienteId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet()))
                .stream()
                .filter(customer -> customer.getFiscalName() != null)
                .collect(Collectors.toMap(
                        Customer::getId,
                        customer -> new DocumentReportView.PartySummary(
                                customer.getClientId(), customer.getFiscalName())));
        var supplierIndex = suppliers.findAllById(values.stream()
                        .map(CommercialDocument::getProveedorId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet()))
                .stream()
                .collect(Collectors.toMap(
                        Supplier::getId,
                        supplier -> new DocumentReportView.PartySummary(
                                supplier.getSupplierId(), supplier.getLegalName())));
        var warehouseIndex = warehouses.findAllById(values.stream()
                        .map(CommercialDocument::getAlmacenId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet()))
                .stream()
                .filter(warehouse -> store.getId().equals(warehouse.getStoreId()))
                .collect(Collectors.toMap(
                        com.tpverp.backend.catalog.Warehouse::getId,
                        com.tpverp.backend.catalog.Warehouse::getName));
        var attributionIndex = attributions.resolve(pageValues);
        var refundTotalIndex = refundTotals(store.getId(), pageValues);
        var memberBalanceIndex = memberBalances.resolve(pageValues);

        List<DocumentReportView> items = pageValues.stream()
                .map(document -> DocumentReportView.from(
                        document,
                        customerIndex.get(document.getClienteId()),
                        supplierIndex.get(document.getProveedorId()),
                        warehouseIndex.get(document.getAlmacenId()),
                        attributionIndex.get(document.getId()),
                        refundTotalIndex.getOrDefault(document.getId(), BigDecimal.ZERO),
                        memberBalanceIndex.amountFor(document)))
                .toList();
        if (includeHistory) {
            var byId = items.stream().collect(Collectors.toMap(DocumentReportView::id, item -> item));
            customerReports.historicalDocuments(store.getId(), orderedPage.ids())
                    .forEach(document -> byId.put(document.id(), document.documentView()));
            items = orderedPage.ids().stream().map(byId::get).filter(Objects::nonNull).toList();
        }
        return new PagedResult<>(items, orderedPage != null ? orderedPage.nextCursor()
                : hasMore ? cursorFor(pageValues.get(pageValues.size() - 1)) : null, hasMore);
    }

    private Map<UUID, BigDecimal> refundTotals(
            UUID storeId, Collection<CommercialDocument> values) {
        var rectificationIds = values.stream()
                .filter(document -> document.getTipo() == CommercialDocumentType.RECTIFICATIVA_VENTA)
                .map(CommercialDocument::getId)
                .toList();
        if (rectificationIds.isEmpty()) {
            return Map.of();
        }
        return refundTenders.sumByRefundDocumentIds(storeId, rectificationIds).stream()
                .collect(Collectors.toMap(
                        RefundTenderRepository.RefundDocumentTotal::getRefundDocumentId,
                        RefundTenderRepository.RefundDocumentTotal::getTotalAmount));
    }

    private static EnumSet<CommercialDocumentType> documentTypes(
            boolean includeSalesDocuments,
            EnumSet<CommercialDocumentType> salesTypes) {
        var result = EnumSet.noneOf(CommercialDocumentType.class);
        if (includeSalesDocuments) {
            result.addAll(salesTypes);
        }
        return result;
    }

    private static int normalizedLimit(Integer requestedLimit) {
        if (requestedLimit == null || requestedLimit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(requestedLimit, MAX_LIMIT);
    }

    private static Cursor parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return new Cursor(null, null, null);
        }
        var parts = cursor.split("\\|", 3);
        if (parts.length != 3) {
            throw new IllegalArgumentException("cursor invalido");
        }
        return new Cursor(
                LocalDate.parse(parts[0]),
                Instant.parse(parts[1]),
                UUID.fromString(parts[2]).toString());
    }

    private static String cursorFor(CommercialDocument document) {
        return document.getFecha()
                + "|" + document.getOperationalOccurredAt()
                + "|" + document.getId();
    }

    private record Cursor(LocalDate date, Instant occurredAt, String id) {
    }
}
