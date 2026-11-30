package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class MigrationHistoryRepositoryTest {

    @Test
    void totalsCountAllRowsButSumOnlyEligibleOriginalEconomicDocuments() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var repository = new MigrationHistoryRepository(jdbc);
        UUID storeId = UUID.randomUUID();
        repository.totals(storeId,new MigrationHistoryFilter(MigrationHistoryCategory.VENTA,null,null,null,null));
        var sql = ArgumentCaptor.forClass(String.class);
        var parameters = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).queryForObject(sql.capture(),parameters.capture(),
                org.mockito.ArgumentMatchers.<RowMapper<MigrationHistoryTotals>>any());
        assertThat(sql.getValue()).contains("count(*) as documents","filter(where document.incluir_en_agregados)",
                "document.categoria = :category","store.migracion_datos ->> 'id'");
        assertThat(parameters.getValue().getValue("storeId")).isEqualTo(storeId);
    }

    @Test
    void documentFiltersAreTenantScopedAndEscapeLiteralSearchWildcards() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class)))
                .thenReturn(0L);
        var repository = new MigrationHistoryRepository(jdbc);
        UUID storeId = UUID.randomUUID();
        var filter = new MigrationHistoryFilter(
                MigrationHistoryCategory.VENTA,
                LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 8, 31),
                "100%_\\",
                "Prod_50%");

        repository.findDocuments(storeId, filter, 0, 50);

        var sql = ArgumentCaptor.forClass(String.class);
        var parameters = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).queryForObject(sql.capture(), parameters.capture(), eq(Long.class));
        assertThat(sql.getValue())
                .contains("document.tienda_id = :storeId")
                .contains("store.migracion_datos ->> 'estado' = 'COMPLETADA'")
                .contains("store.migracion_datos ->> 'id' = document.origen_externo ->> 'migracion_id'")
                .contains("document.categoria = :category")
                .contains("document.fecha >= :dateFrom")
                .contains("document.fecha <= :dateTo")
                .contains("like :query escape '\\'")
                .contains("like :productQuery escape '\\'");
        assertThat(parameters.getValue().getValue("storeId")).isEqualTo(storeId);
        assertThat(parameters.getValue().getValue("category")).isEqualTo("VENTA");
        assertThat(parameters.getValue().getValue("query")).isEqualTo("%100\\%\\_\\\\%");
        assertThat(parameters.getValue().getValue("productQuery")).isEqualTo("%prod\\_50\\%%");
    }

    @Test
    void lineLookupRequiresTheCurrentStoreAndACompletedMigration() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(
                        anyString(),
                        any(SqlParameterSource.class),
                        org.mockito.ArgumentMatchers.<RowMapper<MigrationHistoryLine>>any()))
                .thenReturn(List.of());
        var repository = new MigrationHistoryRepository(jdbc);
        UUID storeId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();

        repository.findLines(storeId, documentId);

        var sql = ArgumentCaptor.forClass(String.class);
        var parameters = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).query(
                sql.capture(),
                parameters.capture(),
                org.mockito.ArgumentMatchers.<RowMapper<MigrationHistoryLine>>any());
        assertThat(sql.getValue())
                .contains("document.tienda_id = :storeId")
                .contains("store.migracion_datos ->> 'estado' = 'COMPLETADA'")
                .contains("document.id = :documentId");
        assertThat(parameters.getValue().getValue("storeId")).isEqualTo(storeId);
        assertThat(parameters.getValue().getValue("documentId")).isEqualTo(documentId);
    }

    @Test
    void missingDocumentUsesTheNotFoundApiPath() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(
                        anyString(),
                        any(SqlParameterSource.class),
                        org.mockito.ArgumentMatchers.<RowMapper<MigrationHistoryDocumentSummary>>any()))
                .thenReturn(List.of());
        var repository = new MigrationHistoryRepository(jdbc);

        assertThatThrownBy(() -> repository.findDocument(UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessage("migration.history.error.document_not_found");
    }
}
