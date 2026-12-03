package com.tpverp.backend.document;

import com.tpverp.backend.inventory.WarehouseInputRepository;
import com.tpverp.backend.inventory.WarehouseInputDocumentType;
import com.tpverp.backend.inventory.WarehouseOutputRepository;
import com.tpverp.backend.inventory.WarehouseTransferDocumentRepository;
import com.tpverp.backend.inventory.StockAdjustmentHistoryRepository;
import com.tpverp.backend.inventory.StockCountRepository;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.security.application.PermissionChecks;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DocumentReportDateOptionsService {

    private final CommercialDocumentRepository documents;
    private final WarehouseInputRepository inputs;
    private final WarehouseOutputRepository outputs;
    private final WarehouseTransferDocumentRepository transfers;
    private final StockAdjustmentHistoryRepository adjustments;
    private final StockCountRepository counts;
    private final VoucherRepository vouchers;
    private final CurrentOrganization organization;
    private final Clock clock;
    private final CustomerDocumentReportQueryRepository customerReports;
    private final WarehouseInputReportQueryRepository purchaseReports;

    public DocumentReportDateOptionsService(CommercialDocumentRepository documents,
            WarehouseInputRepository inputs, WarehouseOutputRepository outputs,
            WarehouseTransferDocumentRepository transfers, StockAdjustmentHistoryRepository adjustments,
            StockCountRepository counts, VoucherRepository vouchers,
            CurrentOrganization organization, Clock clock, CustomerDocumentReportQueryRepository customerReports,
            WarehouseInputReportQueryRepository purchaseReports) {
        this.documents = documents;
        this.inputs = inputs;
        this.outputs = outputs;
        this.transfers = transfers;
        this.adjustments = adjustments;
        this.counts = counts;
        this.vouchers = vouchers;
        this.organization = organization;
        this.clock = clock;
        this.customerReports = customerReports;
        this.purchaseReports = purchaseReports;
    }

    @Transactional(readOnly = true)
    public DateOptions options(String report, Authentication authentication) {
        var allowed = switch (report) {
            case "topSales" -> PermissionChecks.hasRole(authentication, "ADMIN")
                    || PermissionChecks.hasAnyAuthority(authentication, "STOCK_READ", "GESTION_PRODUCTO", "GESTION_VENTAS", "VENTA");
            case "tickets" -> PermissionChecks.hasSalesDocumentRead(authentication, "TICKETS_READ");
            case "vouchers" -> PermissionChecks.hasRole(authentication, "ADMIN")
                    || PermissionChecks.hasAnyAuthority(authentication, "GESTION_VENTAS");
            case "invoices" -> PermissionChecks.hasSalesDocumentRead(authentication, "INVOICES_READ");
            case "deliveryNotes" -> PermissionChecks.hasSalesDocumentRead(authentication, "DELIVERY_NOTES_READ");
            case "inputInvoices", "inputDeliveryNotes" -> PermissionChecks.hasPurchaseDocumentRead(authentication);
            case "warehouseOutputs", "inputWarehouse" -> PermissionChecks.hasWarehouseManagement(authentication);
            case "warehouseTransfers" -> PermissionChecks.hasRole(authentication, "ADMIN")
                    || PermissionChecks.hasAnyAuthority(authentication, "GESTION_ALMACEN", "STOCK_TRANSFER");
            case "stockAdjustments", "stockCounts" -> PermissionChecks.hasRole(authentication, "ADMIN")
                    || PermissionChecks.hasAnyAuthority(authentication, "GESTION_ALMACEN", "STOCK_ADJUST");
            default -> throw new IllegalArgumentException("Informe de documentos no valido");
        };
        if (!allowed) throw new AccessDeniedException("Sin permiso para consultar este informe");
        var store = organization.currentStore();
        var zone = ZoneId.of(store.getTimezone());
        var current = LocalDate.now(clock.withZone(zone));
        LocalDate earliest = switch (report) {
            case "topSales" -> documents.findFirstReportDate(store.getId(), EnumSet.of(
                    CommercialDocumentType.TICKET, CommercialDocumentType.ALBARAN_VENTA,
                    CommercialDocumentType.FACTURA_VENTA, CommercialDocumentType.RECTIFICATIVA_VENTA));
            case "tickets" -> documents.findFirstReportDate(store.getId(), EnumSet.of(CommercialDocumentType.TICKET));
            case "vouchers" -> storeDate(vouchers.findFirstReportCreatedAt(store.getId()), zone);
            case "invoices" -> documents.findFirstReportDate(store.getId(), EnumSet.of(
                    CommercialDocumentType.FACTURA_VENTA, CommercialDocumentType.RECTIFICATIVA_VENTA));
            case "deliveryNotes" -> documents.findFirstReportDate(store.getId(), EnumSet.of(CommercialDocumentType.ALBARAN_VENTA));
            case "inputInvoices" -> inputs.findFirstReportDate(store.getId(), WarehouseInputDocumentType.FACTURA_ENTRADA);
            case "inputDeliveryNotes" -> inputs.findFirstReportDate(store.getId(), WarehouseInputDocumentType.ALBARAN_ENTRADA);
            case "warehouseOutputs" -> outputs.findFirstReportDate(store.getId());
            case "inputWarehouse" -> inputs.findFirstReportDate(store.getId(), WarehouseInputDocumentType.ENTRADA_ALMACEN);
            case "warehouseTransfers" -> storeDate(transfers.findFirstReportCreatedAt(store.getId()), zone);
            case "stockAdjustments" -> storeDate(adjustments.findFirstReportCreatedAt(store.getId()), zone);
            case "stockCounts" -> counts.findFirstReportDate(store.getId());
            default -> throw new IllegalArgumentException("Informe de documentos no valido");
        };
        if (report.equals("tickets") || report.equals("invoices")) {
            var historyDate = customerReports.firstMigratedSalesDate(store.getId(), report.equals("tickets")
                    ? EnumSet.of(CommercialDocumentType.TICKET)
                    : EnumSet.of(CommercialDocumentType.FACTURA_VENTA, CommercialDocumentType.RECTIFICATIVA_VENTA));
            if (historyDate != null && (earliest == null || historyDate.isBefore(earliest))) earliest = historyDate;
        }
        if (report.equals("inputDeliveryNotes") || report.equals("inputInvoices")) {
            var historyDate = purchaseReports.firstMigratedDate(store.getId(), report.equals("inputDeliveryNotes")
                    ? WarehouseInputDocumentType.ALBARAN_ENTRADA : WarehouseInputDocumentType.FACTURA_ENTRADA);
            if (historyDate != null && (earliest == null || historyDate.isBefore(earliest))) earliest = historyDate;
        }
        return new DateOptions(earliest == null || earliest.isAfter(current) ? current : earliest, current);
    }

    private static LocalDate storeDate(Instant value, ZoneId zone) {
        return value == null ? null : value.atZone(zone).toLocalDate();
    }

    public record DateOptions(LocalDate earliestDate, LocalDate currentDate) { }
}
