package com.tpverp.backend.document;

import com.tpverp.backend.catalog.Warehouse;
import com.tpverp.backend.catalog.WarehouseRepository;
import com.tpverp.backend.inventory.WarehouseInputDocumentType;
import com.tpverp.backend.inventory.WarehouseInputService;
import com.tpverp.backend.inventory.OperationalWarehousePrintService;
import com.tpverp.backend.document.template.RenderedDocumentView;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.party.Supplier;
import com.tpverp.backend.party.SupplierRepository;
import com.tpverp.backend.security.application.PermissionChecks;
import com.tpverp.backend.shared.api.PagedResult;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WarehouseInputReportService {

    private final WarehouseInputService inputs;
    private final SupplierRepository suppliers;
    private final WarehouseRepository warehouses;
    private final CurrentOrganization organization;
    private final OperationalWarehousePrintService printing;
    private final WarehouseInputReportQueryRepository reports;

    public WarehouseInputReportService(WarehouseInputService inputs, SupplierRepository suppliers,
            WarehouseRepository warehouses, CurrentOrganization organization, OperationalWarehousePrintService printing,
            WarehouseInputReportQueryRepository reports) {
        this.inputs = inputs;
        this.suppliers = suppliers;
        this.warehouses = warehouses;
        this.organization = organization;
        this.printing = printing;
        this.reports = reports;
    }

    @Transactional(readOnly = true)
    public PagedResult<WarehouseInputReportView> listPage(WarehouseInputDocumentType type,
            Integer limit, String cursor, LocalDate dateFrom, LocalDate dateTo,
            Authentication authentication) {
        requireAccess(type, authentication);

        if (type == WarehouseInputDocumentType.ENTRADA_ALMACEN) {
            var page = inputs.listPage(limit, cursor, type, dateFrom, dateTo);
            return new PagedResult<>(enrich(page.items()), page.nextCursor(), page.hasMore());
        }
        var storeId = organization.currentStore().getId();
        int pageSize = limit == null || limit <= 0 ? 500 : Math.min(500, limit);
        var page = reports.findPage(storeId, type, dateFrom, dateTo, cursor, pageSize);
        var nativeIds = page.items().stream().filter(row -> row.source().equals("NATIVE"))
                .map(WarehouseInputReportQueryRepository.Reference::id).toList();
        var historicalIds = page.items().stream().filter(row -> row.source().equals("MIGRATED"))
                .map(WarehouseInputReportQueryRepository.Reference::id).toList();
        var nativeIndex = enrich(inputs.reportViews(nativeIds)).stream()
                .collect(Collectors.toMap(row -> row.document().id(), Function.identity()));
        var historicalIndex = reports.historicalDocuments(storeId, historicalIds).stream()
                .collect(Collectors.toMap(row -> row.historicalDocument().id(), Function.identity()));
        var items = page.items().stream().map(row -> row.source().equals("NATIVE")
                ? nativeIndex.get(row.id()) : historicalIndex.get(row.id())).filter(Objects::nonNull).toList();
        return new PagedResult<>(items, page.nextCursor(), page.hasMore());
    }

    private List<WarehouseInputReportView> enrich(List<com.tpverp.backend.inventory.WarehouseInputView> documents) {
        var supplierIds = documents.stream().map(value -> value.supplierId())
                .filter(Objects::nonNull).distinct().toList();
        var warehouseIds = documents.stream().map(value -> value.warehouseId())
                .filter(Objects::nonNull).distinct().toList();
        Map<UUID, Supplier> supplierIndex = supplierIds.isEmpty() ? Map.of()
                : suppliers.findByCompanyIdAndIdIn(organization.currentCompany().getId(), supplierIds)
                        .stream().collect(Collectors.toMap(Supplier::getId, Function.identity()));
        Map<UUID, Warehouse> warehouseIndex = warehouseIds.isEmpty() ? Map.of()
                : warehouses.findByStoreIdAndIdIn(organization.currentStore().getId(), warehouseIds)
                        .stream().collect(Collectors.toMap(Warehouse::getId, Function.identity()));
        return documents.stream().map(value -> {
            var supplier = value.supplierId() == null ? null : supplierIndex.get(value.supplierId());
            var warehouse = value.warehouseId() == null ? null : warehouseIndex.get(value.warehouseId());
            return new WarehouseInputReportView(value,
                    supplier == null ? null : supplier.getSupplierId(),
                    supplier == null ? null : supplier.getLegalName(),
                    warehouse == null ? null : warehouse.getName());
        }).toList();
    }

    @Transactional(readOnly = true)
    public RenderedDocumentView printDocument(UUID id, Authentication authentication) {
        if (!PermissionChecks.hasPurchaseDocumentRead(authentication)) {
            throw new AccessDeniedException("Sin permiso para consultar este informe de entradas");
        }
        // Resolve the actual stored type inside the current store, never a client-supplied type.
        var document = inputs.view(id);
        requireAccess(document.documentType(), authentication);
        return printing.input(id);
    }

    private static void requireAccess(WarehouseInputDocumentType type, Authentication authentication) {
        if (type == null) throw new IllegalArgumentException("El tipo de entrada es obligatorio");
        boolean allowed = type == WarehouseInputDocumentType.ENTRADA_ALMACEN
                ? PermissionChecks.hasWarehouseManagement(authentication)
                : PermissionChecks.hasPurchaseDocumentRead(authentication);
        if (!allowed) throw new AccessDeniedException("Sin permiso para consultar este informe de entradas");
    }
}
