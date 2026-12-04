package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tpverp.backend.migration.history.MigrationHistoryService;
import com.tpverp.backend.migration.history.MigrationHistoryDocumentDetail;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Store;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class MigratedDocumentReportTest {
    private static final UUID STORE = UUID.randomUUID();
    private static final UUID ID = UUID.randomUUID();

    @Test
    void mixedPageFiltersAndOrdersInSqlBeforePaginationAndRequiresVerifiedOriginalSales() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var repository = new CustomerDocumentReportQueryRepository(jdbc);
        var filter = new CustomerDocumentReportFilter("ORIG_%", DocumentStatus.HISTORICO,
                LocalDate.of(2010, 1, 1), LocalDate.of(2011, 1, 1), "number", "asc");
        repository.findSalesPage(STORE, null, EnumSet.of(CommercialDocumentType.TICKET), filter, null, 2);
        var sql = ArgumentCaptor.forClass(String.class);
        var parameters = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).query(sql.capture(), parameters.capture(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any());
        assertThat(sql.getValue()).contains("document.tienda_id = :storeId", "'categoria' = 'VENTA'",
                "'tabla' = 'ticket'", "'tabla' = 'factura'", "'estado' = 'COMPLETADA'",
                "history_store.empresa_id::text", "'migracion_id'", "document.fecha >= :dateFrom",
                "document.fecha <= :dateTo", "document.estado = :status", "->> 'numero'",
                "document.id asc limit :limit");
        assertThat(parameters.getValue().getValue("search")).isEqualTo("%orig!_!%%");
        assertThat(parameters.getValue().getValue("limit")).isEqualTo(3);
        assertThat(parameters.getValue().getValue("customerId")).isNull();
    }

    @Test
    void operationalCustomerIdPageStillExcludesHistoricalEntities() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var repository = new CustomerDocumentReportQueryRepository(jdbc);
        repository.findPage(STORE, UUID.randomUUID(), EnumSet.of(CommercialDocumentType.TICKET),
                new CustomerDocumentReportFilter(null, null, null, null, null, null), null, 2);
        var sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(SqlParameterSource.class), org.mockito.ArgumentMatchers.<RowMapper<Object>>any());
        assertThat(sql.getValue()).contains("and document.estado <> 'HISTORICO'")
                .doesNotContain("history_store");
    }

    @Test
    void mixedCursorRetainsTheLastVisibleIdAndRejectsChangedFilters() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var repository = new CustomerDocumentReportQueryRepository(jdbc);
        var first = mock(ResultSet.class);
        var second = mock(ResultSet.class);
        for (var row : List.of(first, second)) {
            when(row.getObject("sort_value")).thenReturn("2010-01-02");
            when(row.getString("sort_value")).thenReturn("2010-01-02");
            when(row.getTimestamp("occurred_at")).thenReturn(Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")));
        }
        when(first.getObject("id", UUID.class)).thenReturn(ID);
        when(second.getObject("id", UUID.class)).thenReturn(UUID.randomUUID());
        when(jdbc.query(anyString(), any(SqlParameterSource.class), org.mockito.ArgumentMatchers.<RowMapper<Object>>any()))
                .thenAnswer(invocation -> {
                    RowMapper<?> mapper = invocation.getArgument(2);
                    return List.of(mapper.mapRow(first, 0), mapper.mapRow(second, 1));
                });
        var types = EnumSet.of(CommercialDocumentType.TICKET);
        var page = repository.findSalesPage(STORE, null, types, null, null, 1);
        assertThat(page.ids()).containsExactly(ID);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.nextCursor()).endsWith(ID.toString());
        repository.findSalesPage(STORE, null, types, null, page.nextCursor(), 1);
        assertThatThrownBy(() -> repository.findSalesPage(STORE, UUID.randomUUID(), types, null, page.nextCursor(), 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nonCanonicalTicketRetainsOriginalTotalButIsExcludedFromEffectiveSales() {
        var history = new HistoricalReportDocument(ID, CommercialDocumentType.TICKET, "OLD", LocalDate.of(2010, 1, 2),
                BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, null, null, "", "Old", null, 1, false);
        assertThat(history.ticketView().total()).isEqualByComparingTo("10");
        assertThat(history.ticketView().effectiveTotal()).isZero();
    }

    @Test
    void nativeProjectionPreservesOriginalAmountsAndDoesNotInventOperationalPayments() {
        var history = row(CommercialDocumentType.TICKET);
        var ticket = history.ticketView();
        assertThat(ticket.estado()).isEqualTo(DocumentStatus.HISTORICO);
        assertThat(ticket.lifecycleStatus()).isEqualTo(TicketReportLifecycleStatus.HISTORICO);
        assertThat(ticket.numero()).isEqualTo("ORIGINAL-7");
        assertThat(ticket.customerName()).isEqualTo("Original customer");
        assertThat(ticket.total()).isEqualByComparingTo("12.34");
        assertThat(ticket.ocurridoEn()).isNull();
        assertThat(ticket.paymentMethods()).isEmpty();
        assertThat(ticket.refundMethods()).isEmpty();
        var invoice = row(CommercialDocumentType.FACTURA_VENTA).documentView();
        assertThat(invoice.estado()).isEqualTo(DocumentStatus.HISTORICO);
        assertThat(invoice.pendiente()).isNull();
        assertThat(invoice.payments()).isEmpty();
    }

    @Test
    void detailUsesCurrentStoreAndRequiresPermissionForTheSpecificDocumentType() {
        var reports = mock(CustomerDocumentReportQueryRepository.class);
        var history = mock(MigrationHistoryService.class);
        var organization = mock(CurrentOrganization.class);
        var store = mock(Store.class);
        when(store.getId()).thenReturn(STORE);
        when(organization.currentStore()).thenReturn(store);
        when(reports.historicalDocuments(STORE, List.of(ID))).thenReturn(List.of(row(CommercialDocumentType.FACTURA_VENTA)));
        var controller = new MigratedDocumentReportController(reports, history, organization);
        assertThatThrownBy(() -> controller.document(ID, auth("TICKETS_READ")))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(history);
        when(history.document(ID)).thenReturn(new MigrationHistoryDocumentDetail(null, List.of(),
                tools.jackson.databind.node.JsonNodeFactory.instance.objectNode(),
                tools.jackson.databind.node.JsonNodeFactory.instance.objectNode()));
        var detail = controller.document(ID, auth("INVOICES_READ"));
        assertThat(detail.source()).isNull();
        assertThat(detail.taxes()).isNull();
        verify(history).document(ID);
    }

    @Test
    void detailDoesNotFallBackToUnverifiedHistoryOrOperationalIds() {
        var reports = mock(CustomerDocumentReportQueryRepository.class);
        var history = mock(MigrationHistoryService.class);
        var organization = mock(CurrentOrganization.class);
        var store = mock(Store.class);
        when(store.getId()).thenReturn(STORE);
        when(organization.currentStore()).thenReturn(store);
        var controller = new MigratedDocumentReportController(reports, history, organization);
        assertThatThrownBy(() -> controller.document(ID, auth("VENTA")))
                .isInstanceOf(NoSuchElementException.class);
        verifyNoInteractions(history);
    }

    private static HistoricalReportDocument row(CommercialDocumentType type) {
        return new HistoricalReportDocument(ID, type, "ORIGINAL-7", LocalDate.of(2010, 1, 2),
                new BigDecimal("10.00"), new BigDecimal("2.34"), new BigDecimal("12.34"),
                BigDecimal.ZERO, null, "", "Original customer", null, 2, true);
    }

    private static UsernamePasswordAuthenticationToken auth(String permission) {
        return new UsernamePasswordAuthenticationToken("user", "unused", List.of(new SimpleGrantedAuthority(permission)));
    }
}
