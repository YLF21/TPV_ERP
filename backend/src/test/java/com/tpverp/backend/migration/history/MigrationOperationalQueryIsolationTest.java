package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.tpverp.backend.catalog.WarehouseRepository;
import com.tpverp.backend.document.CommercialDocumentType;
import com.tpverp.backend.document.CustomerDocumentReportFilter;
import com.tpverp.backend.document.CustomerDocumentReportQueryRepository;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.ui.GestionDashboardReceivablesController;
import com.tpverp.backend.ui.GestionSalesOverviewRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class MigrationOperationalQueryIsolationTest {
    @Test void customerPickerAndDocumentPageExcludeHistoricalRows() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var repository = new CustomerDocumentReportQueryRepository(jdbc);
        UUID store = UUID.randomUUID();
        repository.customerOptions(store, List.of(CommercialDocumentType.TICKET), null, null);
        repository.findPage(store, UUID.randomUUID(), List.of(CommercialDocumentType.TICKET),
                new CustomerDocumentReportFilter(null, null, null, null, null, null), null, 50);
        assertThat(mockingDetails(jdbc).getInvocations()).hasSize(2).allSatisfy(call ->
                assertThat(call.<String>getArgument(0)).contains("document.estado <> 'HISTORICO'",
                        "document.tienda_id = :storeId"));
    }

    @Test void paymentSummaryIncludesCustomerOpeningCollectionsButNotSupplierPaymentsOrHistoricalSales() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        new GestionSalesOverviewRepository(jdbc).payments(UUID.randomUUID(), UUID.randomUUID(), null,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 2), "Atlantic/Canary");
        String sql = mockingDetails(jdbc).getInvocations().iterator().next().getArgument(0);
        assertThat(sql).contains("'APERTURA_DEUDA_CLIENTE'", "'HISTORICO'", "s.empresa_id = :companyId")
                .doesNotContain("APERTURA_DEUDA_PROVEEDOR");
    }

    @Test void receivablesSummaryIncludesOpeningDebtWithoutFabricatingWarehouseAttribution() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var organization = mock(CurrentOrganization.class, RETURNS_DEEP_STUBS);
        when(organization.currentStore().getId()).thenReturn(UUID.randomUUID());
        when(organization.currentStore().getTimezone()).thenReturn("Atlantic/Canary");
        when(organization.currentStore().getEmpresa().getId()).thenReturn(UUID.randomUUID());
        new GestionDashboardReceivablesController(jdbc, organization, mock(WarehouseRepository.class), Clock.systemUTC())
                .summary(null);
        String sql = mockingDetails(jdbc).getInvocations().iterator().next().getArgument(0);
        assertThat(sql).contains("'APERTURA_DEUDA_CLIENTE'", "'PENDIENTE', 'PARCIAL'",
                "s.empresa_id = :companyId").doesNotContain("APERTURA_DEUDA_PROVEEDOR");
    }
}
