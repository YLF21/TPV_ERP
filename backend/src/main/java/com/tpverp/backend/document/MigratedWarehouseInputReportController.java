package com.tpverp.backend.document;

import com.tpverp.backend.migration.history.MigrationHistoryDocumentDetail;
import com.tpverp.backend.migration.history.MigrationHistoryService;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.security.application.PermissionChecks;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/document-reports/warehouse-inputs/migrated")
public class MigratedWarehouseInputReportController {
    private final WarehouseInputReportQueryRepository reports;
    private final MigrationHistoryService history;
    private final CurrentOrganization organization;

    public MigratedWarehouseInputReportController(WarehouseInputReportQueryRepository reports,
            MigrationHistoryService history, CurrentOrganization organization) {
        this.reports = reports;
        this.history = history;
        this.organization = organization;
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('GESTION_PRODUCTO','GESTION_ALMACEN','GESTION_CUENTAS')")
    @Transactional(readOnly = true)
    public MigrationHistoryDocumentDetail document(@PathVariable UUID id, Authentication authentication) {
        if (!PermissionChecks.hasPurchaseDocumentRead(authentication)) {
            throw new AccessDeniedException("Sin permiso para consultar este documento de proveedor");
        }
        reports.historicalDocuments(organization.currentStore().getId(), List.of(id)).stream().findFirst()
                .orElseThrow(() -> new NoSuchElementException("Documento historico de proveedor no encontrado"));
        return history.reportDocument(id);
    }
}
