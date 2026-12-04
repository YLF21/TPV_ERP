package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.tpverp.backend.catalog.WarehouseRepository;
import com.tpverp.backend.inventory.*;
import com.tpverp.backend.migration.history.MigrationHistoryDocumentDetail;
import com.tpverp.backend.migration.history.MigrationHistoryService;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Store;
import com.tpverp.backend.party.SupplierRepository;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class MigratedWarehouseInputReportTest {
    private static final UUID STORE = UUID.randomUUID();
    private static final UUID ID = UUID.randomUUID();
    private static final LocalDate DATE = LocalDate.of(2010, 3, 5);
    private static final WarehouseInputDocumentType TYPE = WarehouseInputDocumentType.ALBARAN_ENTRADA;

    @Test
    void unionIsScopedAndVerifiedBeforeDateFilteringAndPagination() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var reports = new WarehouseInputReportQueryRepository(jdbc);
        reports.findPage(STORE, TYPE, DATE, DATE, null, 2);
        var sql = ArgumentCaptor.forClass(String.class);
        var params = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).query(sql.capture(), params.capture(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any());
        assertThat(sql.getValue()).contains("union all", "input.tienda_id = :storeId", "input.tipo_documento = :type",
                "document.tienda_id = :storeId", "document.tipo = :historicalType",
                "'categoria' = 'COMPRA'", "'tabla' = 'albaranproveedor'", "'tabla' = 'facturaproveedor'",
                "'estado' = 'COMPLETADA'", "'migracion_id'", "history_store.empresa_id::text",
                "fecha >= :from", "fecha <= :to", "order by fecha desc, id desc, source desc limit :limit");
        assertThat(params.getValue().getValue("historicalType")).isEqualTo("ALBARAN_COMPRA");
        assertThat(params.getValue().getValue("limit")).isEqualTo(3);
        assertThatThrownBy(() -> reports.findPage(STORE, WarehouseInputDocumentType.ENTRADA_ALMACEN,
                null, null, null, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reports.findPage(STORE, TYPE, DATE.plusDays(1), DATE, null, 10))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cursorBindsDateIdAndSourceAndRejectsCrossStoreTypeAndDateReuse() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var reports = new WarehouseInputReportQueryRepository(jdbc);
        var nativeRow = reference("NATIVE");
        var migratedRow = reference("MIGRATED");
        when(jdbc.query(anyString(), any(SqlParameterSource.class), org.mockito.ArgumentMatchers.<RowMapper<Object>>any()))
                .thenAnswer(call -> {
                    RowMapper<?> mapper = call.getArgument(2);
                    return List.of(mapper.mapRow(nativeRow, 0), mapper.mapRow(migratedRow, 1));
                });
        var first = reports.findPage(STORE, TYPE, DATE, DATE, null, 1);
        assertThat(first.items()).hasSize(1);
        assertThat(first.items().getFirst().source()).isEqualTo("NATIVE");
        assertThat(first.hasMore()).isTrue();
        reports.findPage(STORE, TYPE, DATE, DATE, first.nextCursor(), 1);
        var sql = ArgumentCaptor.forClass(String.class);
        var params = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc, times(2)).query(sql.capture(), params.capture(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any());
        assertThat(sql.getValue()).contains("(fecha, id, source) < (:cursorDate, :cursorId, :cursorSource)");
        assertThat(params.getValue().getValue("cursorId")).isEqualTo(ID);
        assertThat(params.getValue().getValue("cursorSource")).isEqualTo("NATIVE");
        assertThat(params.getValue().getValue("cursorDate")).isEqualTo(DATE);
        assertThatThrownBy(() -> reports.findPage(UUID.randomUUID(), TYPE, DATE, DATE, first.nextCursor(), 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reports.findPage(STORE, WarehouseInputDocumentType.FACTURA_ENTRADA, DATE, DATE, first.nextCursor(), 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reports.findPage(STORE, TYPE, null, DATE, first.nextCursor(), 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void originalSupplierAndAmountsAreRetainedWithoutAnOperationalDocument() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var reports = new WarehouseInputReportQueryRepository(jdbc);
        var result = reference("MIGRATED");
        when(result.getString("tipo")).thenReturn("ALBARAN_COMPRA");
        when(result.getString("original_number")).thenReturn("ORIGINAL/7");
        when(result.getString("original_supplier_name")).thenReturn("Proveedor antiguo sin enlace");
        when(result.getBigDecimal("total")).thenReturn(new BigDecimal("13.42"));
        when(result.getBigDecimal("quantity")).thenReturn(new BigDecimal("2.5"));
        when(jdbc.query(anyString(), any(SqlParameterSource.class), org.mockito.ArgumentMatchers.<RowMapper<Object>>any()))
                .thenAnswer(call -> List.of(((RowMapper<?>) call.getArgument(2)).mapRow(result, 0)));
        var row = reports.historicalDocuments(STORE, List.of(ID)).getFirst();
        assertThat(row.document()).isNull();
        assertThat(row.reportOrigin()).isEqualTo("MIGRATED");
        assertThat(row.supplierCode()).isNull();
        assertThat(row.supplierName()).isEqualTo("Proveedor antiguo sin enlace");
        assertThat(row.warehouseName()).isNull();
        assertThat(row.historicalDocument().total()).isEqualByComparingTo("13.42");
        assertThat(row.historicalDocument().quantity()).isEqualByComparingTo("2.5");
        assertThat(row.historicalDocument().number()).isEqualTo("ORIGINAL/7");
        var sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(SqlParameterSource.class), org.mockito.ArgumentMatchers.<RowMapper<Object>>any());
        assertThat(sql.getValue()).contains("supplier.id = document.proveedor_id", "supplier.empresa_id",
                "sum(line.cantidad)", WarehouseInputReportQueryRepository.VERIFIED_HISTORY);
    }

    @Test
    void hydratesAndRestoresMixedOrderWithoutSendingHistoricalIdsToOperationalService() {
        var inputs = mock(WarehouseInputService.class);
        var reports = mock(WarehouseInputReportQueryRepository.class);
        var printing = mock(OperationalWarehousePrintService.class);
        var organization = organization();
        var service = new WarehouseInputReportService(inputs, mock(SupplierRepository.class),
                mock(WarehouseRepository.class), organization, printing, reports);
        var nativeId = UUID.randomUUID();
        var input = mock(WarehouseInputView.class);
        when(input.id()).thenReturn(nativeId);
        when(reports.findPage(STORE, TYPE, null, null, null, 2)).thenReturn(
                new WarehouseInputReportQueryRepository.Page(List.of(
                        new WarehouseInputReportQueryRepository.Reference(ID, DATE, "MIGRATED"),
                        new WarehouseInputReportQueryRepository.Reference(nativeId, DATE, "NATIVE")), "next", true));
        when(inputs.reportViews(List.of(nativeId))).thenReturn(List.of(input));
        when(reports.historicalDocuments(STORE, List.of(ID))).thenReturn(List.of(historical()));
        var page = service.listPage(TYPE, 2, null, null, null, auth("GESTION_CUENTAS"));
        assertThat(page.items()).extracting(WarehouseInputReportView::reportOrigin).containsExactly("MIGRATED", "NATIVE");
        assertThat(page.nextCursor()).isEqualTo("next");
        assertThat(page.hasMore()).isTrue();
        verify(inputs).reportViews(List.of(nativeId));
        verifyNoMoreInteractions(inputs);
        verifyNoInteractions(printing);
    }

    @ParameterizedTest
    @ValueSource(strings = {"VENTA", "INVOICES_READ", "TICKETS_READ", "DELIVERY_NOTES_READ"})
    void rejectsSalesOnlyReadersBeforeAnyHistoricalLookup(String permission) {
        var reports = mock(WarehouseInputReportQueryRepository.class);
        var history = mock(MigrationHistoryService.class);
        var organization = mock(CurrentOrganization.class);
        var controller = new MigratedWarehouseInputReportController(reports, history, organization);
        assertThatThrownBy(() -> controller.document(ID, auth(permission))).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(reports, history, organization);
    }

    @Test
    void detailRequiresValidatedPurchaseWithinCurrentStoreAndUsesSafeHistoryMethod() {
        var reports = mock(WarehouseInputReportQueryRepository.class);
        var history = mock(MigrationHistoryService.class);
        var controller = new MigratedWarehouseInputReportController(reports, history, organization());
        assertThatThrownBy(() -> controller.document(ID, auth("GESTION_CUENTAS")))
                .isInstanceOf(NoSuchElementException.class);
        verifyNoInteractions(history);
        when(reports.historicalDocuments(STORE, List.of(ID))).thenReturn(List.of(historical()));
        var detail = new MigrationHistoryDocumentDetail(null, List.of());
        when(history.reportDocument(ID)).thenReturn(detail);
        assertThat(controller.document(ID, auth("GESTION_CUENTAS"))).isSameAs(detail);
        assertThat(detail.source()).isNull();
        assertThat(detail.taxes()).isNull();
        verify(history).reportDocument(ID);
        verifyNoMoreInteractions(history);
    }

    private static ResultSet reference(String source) throws Exception {
        var result = mock(ResultSet.class);
        when(result.getObject("id", UUID.class)).thenReturn(ID);
        when(result.getObject("fecha", LocalDate.class)).thenReturn(DATE);
        when(result.getString("source")).thenReturn(source);
        return result;
    }

    private static WarehouseInputReportView historical() {
        return new WarehouseInputReportView(null, null, "Proveedor original", null, "MIGRATED",
                new HistoricalWarehouseInputReportView(ID, TYPE, "OLD/1", DATE, "HISTORICO", 1,
                        BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, false));
    }

    private static CurrentOrganization organization() {
        var organization = mock(CurrentOrganization.class);
        var store = mock(Store.class);
        when(store.getId()).thenReturn(STORE);
        when(organization.currentStore()).thenReturn(store);
        return organization;
    }

    private static UsernamePasswordAuthenticationToken auth(String permission) {
        return new UsernamePasswordAuthenticationToken("reader", "unused", List.of(new SimpleGrantedAuthority(permission)));
    }
}
