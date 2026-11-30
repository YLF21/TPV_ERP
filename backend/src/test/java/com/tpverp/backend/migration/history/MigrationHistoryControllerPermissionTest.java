package com.tpverp.backend.migration.history;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(MigrationHistoryController.class)
@Import(MigrationHistoryControllerPermissionTest.MethodSecurityConfiguration.class)
class MigrationHistoryControllerPermissionTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private MigrationHistoryService service;

    @MockitoBean
    private MigrationHistoryExcelExportService excel;

    @Test
    void adminCanReadWithoutAdditionalAuthorities() throws Exception {
        when(service.documents(any(), anyInt(), anyInt()))
                .thenReturn(emptyPage());

        mvc.perform(get("/api/v1/migration-history/documents")
                        .param("category", "VENTA")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());
    }

    @Test
    void totalsUseTheSameCategoryPermissionsAsDocumentRows() throws Exception {
        when(service.totals(any())).thenReturn(new MigrationHistoryTotals(2,1,new BigDecimal("12.345678")));
        mvc.perform(get("/api/v1/migration-history/totals").param("category","VENTA")
                .with(user("sales").authorities(() -> "APP_GESTION_ACCESS",() -> "GESTION_VENTAS")))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.total").value("12.345678"));
        mvc.perform(get("/api/v1/migration-history/totals").param("category","COMPRA")
                .with(user("sales").authorities(() -> "APP_GESTION_ACCESS",() -> "GESTION_VENTAS")))
                .andExpect(status().isForbidden());
    }

    @Test
    void eachManagementPermissionCanOnlyReadItsDocumentCategories() throws Exception {
        when(service.documents(any(), anyInt(), anyInt()))
                .thenReturn(emptyPage());

        mvc.perform(get("/api/v1/migration-history/documents")
                        .param("category", "VENTA")
                        .with(user("sales").authorities(
                                () -> "APP_GESTION_ACCESS",
                                () -> "GESTION_VENTAS")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/migration-history/documents")
                        .param("category", "COMPRA")
                        .with(user("sales").authorities(
                                () -> "APP_GESTION_ACCESS",
                                () -> "GESTION_VENTAS")))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/migration-history/documents")
                        .param("category", "COMPRA")
                        .with(user("warehouse").authorities(
                                () -> "APP_GESTION_ACCESS",
                                () -> "GESTION_ALMACEN")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/migration-history/documents")
                        .param("category", "VENTA")
                        .with(user("warehouse").authorities(
                                () -> "APP_GESTION_ACCESS",
                                () -> "GESTION_ALMACEN")))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/migration-history/documents")
                        .param("category", "VENTA")
                        .with(user("accounts").authorities(
                                () -> "APP_GESTION_ACCESS",
                                () -> "GESTION_CUENTAS")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/migration-history/documents")
                        .param("category", "COMPRA")
                        .with(user("accounts").authorities(
                                () -> "APP_GESTION_ACCESS",
                                () -> "GESTION_CUENTAS")))
                .andExpect(status().isOk());
    }

    @Test
    void detailUsesThePersistedCategoryAndHidesForbiddenDocuments() throws Exception {
        UUID documentId = UUID.randomUUID();
        when(service.document(documentId)).thenReturn(detail(
                documentId, MigrationHistoryCategory.COMPRA));

        mvc.perform(get("/api/v1/migration-history/documents/{id}", documentId)
                        .with(user("sales").authorities(
                                () -> "APP_GESTION_ACCESS",
                                () -> "GESTION_VENTAS")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/migration-history/documents/{id}", documentId)
                        .with(user("warehouse").authorities(
                                () -> "APP_GESTION_ACCESS",
                                () -> "GESTION_ALMACEN")))
                .andExpect(status().isOk());
    }

    @Test
    void moduleAuthorityWithoutManagementAccessIsRejected() throws Exception {
        mvc.perform(get("/api/v1/migration-history/documents")
                        .param("category", "VENTA")
                        .with(user("sales").authorities(() -> "GESTION_VENTAS")))
                .andExpect(status().isForbidden());
    }

    @Test
    void managementAccessWithoutAnAllowedModuleIsRejected() throws Exception {
        mvc.perform(get("/api/v1/migration-history/documents")
                        .param("category", "VENTA")
                        .with(user("management").authorities(() -> "APP_GESTION_ACCESS")))
                .andExpect(status().isForbidden());
    }

    @Test
    void exportLimitIsValidatedBeforeStartingTheStreamingResponse() throws Exception {
        when(excel.prepare(any(), any()))
                .thenThrow(new IllegalArgumentException(
                        "migration.history.error.export_too_large"));

        mvc.perform(get("/api/v1/migration-history/documents/export")
                        .param("category", "VENTA")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isBadRequest());

        verify(excel, never()).write(any(), any());
    }

    private static MigrationHistoryPage emptyPage() {
        return new MigrationHistoryPage(List.of(), 0, 50, 0, 0);
    }

    private static MigrationHistoryDocumentDetail detail(
            UUID documentId, MigrationHistoryCategory category) {
        return new MigrationHistoryDocumentDetail(
                new MigrationHistoryDocumentSummary(
                        documentId,
                        category,
                        "M-1",
                        LocalDate.of(2026, 8, 20),
                        "Tercero",
                        BigDecimal.ONE,
                        false),
                List.of());
    }

    @EnableMethodSecurity
    static class MethodSecurityConfiguration {
    }
}
