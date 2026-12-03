package com.tpverp.backend.migration.history;

import com.tpverp.backend.organization.CurrentOrganization;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MigrationHistoryService {

    private static final int MAX_PAGE_SIZE = 100;

    private final MigrationHistoryRepository repository;
    private final CurrentOrganization organization;

    public MigrationHistoryService(
            MigrationHistoryRepository repository,
            CurrentOrganization organization) {
        this.repository = repository;
        this.organization = organization;
    }

    @Transactional(readOnly = true)
    public MigrationHistoryPage documents(
            MigrationHistoryFilter filter, int page, int size) {
        if (page < 0) {
            throw new IllegalArgumentException("migration.history.error.invalid_page");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("migration.history.error.invalid_page_size");
        }
        return repository.findDocuments(
                organization.currentStore().getId(), filter, page, size);
    }

    @Transactional(readOnly = true)
    public MigrationHistoryDocumentDetail document(UUID documentId) {
        UUID storeId = organization.currentStore().getId();
        var document = repository.findDocument(storeId, documentId);
        var snapshot = repository.sourceSnapshot(storeId, documentId);
        return new MigrationHistoryDocumentDetail(
                document, repository.findLines(storeId, document.id()),
                snapshot == null ? null : snapshot.path("impuestos"),
                snapshot == null ? null : snapshot.path("fuente"));
    }

    @Transactional(readOnly = true)
    public MigrationHistoryDocumentDetail reportDocument(UUID documentId) {
        UUID storeId = organization.currentStore().getId();
        var document = repository.findDocument(storeId, documentId);
        return new MigrationHistoryDocumentDetail(document, repository.findLines(storeId, documentId));
    }

    @Transactional(readOnly = true)
    public MigrationHistoryTotals totals(MigrationHistoryFilter filter) {
        return repository.totals(organization.currentStore().getId(), filter);
    }
}
