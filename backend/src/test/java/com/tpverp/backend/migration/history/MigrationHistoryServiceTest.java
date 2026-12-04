package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Store;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MigrationHistoryServiceTest {

    private final MigrationHistoryRepository repository = mock(MigrationHistoryRepository.class);
    private final CurrentOrganization organization = mock(CurrentOrganization.class);
    private final Store store = mock(Store.class);
    private final UUID storeId = UUID.randomUUID();
    private final MigrationHistoryService service =
            new MigrationHistoryService(repository, organization);

    @BeforeEach
    void setUpStore() {
        when(organization.currentStore()).thenReturn(store);
        when(store.getId()).thenReturn(storeId);
    }

    @Test
    void rejectsInvalidPaginationInsteadOfSilentlyChangingIt() {
        var filter = filter();

        assertThatThrownBy(() -> service.documents(filter, -1, 50))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("migration.history.error.invalid_page");
        assertThatThrownBy(() -> service.documents(filter, 0, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("migration.history.error.invalid_page_size");
        assertThatThrownBy(() -> service.documents(filter, 0, 101))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("migration.history.error.invalid_page_size");

        verifyNoInteractions(repository);
    }

    @Test
    void loadsDocumentAndLinesWithinTheCurrentStore() {
        UUID documentId = UUID.randomUUID();
        var summary = new MigrationHistoryDocumentSummary(
                documentId,
                MigrationHistoryCategory.VENTA,
                "T-1",
                LocalDate.of(2026, 8, 11),
                "Cliente",
                new BigDecimal("12.10"),
                false);
        when(repository.findDocument(storeId, documentId)).thenReturn(summary);
        when(repository.findLines(storeId, documentId)).thenReturn(List.of());

        service.document(documentId);

        verify(repository).findDocument(storeId, documentId);
        verify(repository).findLines(storeId, documentId);
    }

    private static MigrationHistoryFilter filter() {
        return new MigrationHistoryFilter(null, null, null, null, null);
    }

    @Test
    void reportDetailNeverLoadsRawSourceOrTaxes() {
        UUID id = UUID.randomUUID();
        var summary = new MigrationHistoryDocumentSummary(id, MigrationHistoryCategory.COMPRA,
                "ALB-1", LocalDate.of(2010, 1, 1), "Proveedor", BigDecimal.TEN, false);
        when(repository.findDocument(storeId, id)).thenReturn(summary);
        when(repository.findLines(storeId, id)).thenReturn(List.of());
        var detail = service.reportDocument(id);
        assertThat(detail.document()).isSameAs(summary);
        assertThat(detail.source()).isNull();
        assertThat(detail.taxes()).isNull();
        verify(repository).findDocument(storeId, id);
        verify(repository).findLines(storeId, id);
        verifyNoMoreInteractions(repository);
    }
}
