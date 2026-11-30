package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tpverp.backend.audit.AuditResult;
import com.tpverp.backend.audit.AuditService;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Store;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.transaction.annotation.Transactional;

class MigrationHistoryExcelExportServiceTest {

    private final MigrationHistoryRepository repository = mock(MigrationHistoryRepository.class);
    private final CurrentOrganization organization = mock(CurrentOrganization.class);
    private final AuditService audit = mock(AuditService.class);
    private final MessageSource messages = mock(MessageSource.class);
    private final Store store = mock(Store.class);
    private final UUID storeId = UUID.randomUUID();
    private final MigrationHistoryExcelExportService service =
            new MigrationHistoryExcelExportService(repository, organization, audit, messages);

    @BeforeEach
    void setUp() {
        when(organization.currentStore()).thenReturn(store);
        when(store.getId()).thenReturn(storeId);
        when(messages.getMessage(anyString(), isNull(), any(Locale.class)))
                .thenAnswer(invocation -> switch ((String) invocation.getArgument(0)) {
                    case "migration.history.export.documents" -> "Documents";
                    case "migration.history.export.lines" -> "Lines";
                    case "migration.history.export.taxes" -> "Taxes";
                    default -> invocation.getArgument(0);
                });
    }

    @Test
    void preparesWithinTheCurrentStoreAndRejectsOversizedExports() {
        var filter = filter();
        when(repository.countDocuments(storeId, filter)).thenReturn(1_000_001L);
        when(repository.countLines(storeId, filter)).thenReturn(0L);

        assertThatThrownBy(() -> service.prepare(filter, Locale.ENGLISH))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("migration.history.error.export_too_large");

        when(repository.countDocuments(storeId, filter)).thenReturn(25L);
        when(repository.countLines(storeId, filter)).thenReturn(1_000_001L);

        assertThatThrownBy(() -> service.prepare(filter, Locale.ENGLISH))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("migration.history.error.export_too_large");
    }

    @Test
    void writesAValidWorkbookAndAuditsTheSuccessfulExportForThePreparedStore()
            throws Exception {
        var filter = filter();
        var prepared = new MigrationHistoryExcelExportService.PreparedExport(
                filter, Locale.ENGLISH, store, 0, 0);
        var output = new ByteArrayOutputStream();

        service.write(prepared, output);

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(output.toByteArray()))) {
            assertThat(workbook.getNumberOfSheets()).isEqualTo(3);
            assertThat(workbook.getSheetName(0)).isEqualTo("Documents");
            assertThat(workbook.getSheetName(1)).isEqualTo("Lines");
            assertThat(workbook.getSheetAt(0).getRow(0).getCell(0).getStringCellValue())
                    .isEqualTo("migration.history.export.column.category");
        }
        verify(audit).recordForStore(
                store,
                "MIGRATION_HISTORY_EXPORTED",
                AuditResult.EXITO,
                Map.of("documents", 0L, "lines", 0L, "format", "XLSX"));
    }

    @Test
    void writeTransactionIsNotReadOnlyBecauseItPersistsTheAuditEntry() throws Exception {
        var annotation = MigrationHistoryExcelExportService.class
                .getMethod(
                        "write",
                        MigrationHistoryExcelExportService.PreparedExport.class,
                        java.io.OutputStream.class)
                .getAnnotation(Transactional.class);

        assertThat(annotation).isNotNull();
        assertThat(annotation.readOnly()).isFalse();
        verify(audit, never()).recordForStore(any(), anyString(), any(), any());
    }

    @Test
    void exactOriginalDecimalsAreExportedAsTextNotRoundedExcelDoubles() throws Exception {
        var filter = filter();
        org.mockito.Mockito.doAnswer(call -> {
            java.util.function.Consumer<MigrationHistoryExportLine> consumer = call.getArgument(2);
            consumer.accept(new MigrationHistoryExportLine(MigrationHistoryCategory.VENTA,"T1",null,null,
                    new java.math.BigDecimal("1234567890123456789.123456"),0,"P","Original",
                    new java.math.BigDecimal("0.123456789"),null,"{\"IVA\":\"7.123456\"}"));
            return null;
        }).when(repository).forEachLine(org.mockito.ArgumentMatchers.eq(storeId),org.mockito.ArgumentMatchers.eq(filter),any());
        var output = new ByteArrayOutputStream();
        service.write(new MigrationHistoryExcelExportService.PreparedExport(filter,Locale.ENGLISH,store,1,1),output);
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(output.toByteArray()))) {
            var row = workbook.getSheet("Lines").getRow(1);
            assertThat(row.getCell(4).getStringCellValue()).isEqualTo("1234567890123456789.123456");
            assertThat(row.getCell(8).getStringCellValue()).isEqualTo("0.123456789");
            assertThat(row.getCell(9).getCellType()).isEqualTo(org.apache.poi.ss.usermodel.CellType.BLANK);
            assertThat(row.getCell(10).getStringCellValue()).contains("7.123456");
        }
    }

    private static MigrationHistoryFilter filter() {
        return new MigrationHistoryFilter(null, null, null, null, null);
    }
}
