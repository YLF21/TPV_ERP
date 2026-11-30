package com.tpverp.backend.migration.history;

import com.tpverp.backend.audit.AuditResult;
import com.tpverp.backend.audit.AuditService;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Store;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MigrationHistoryExcelExportService {

    private static final long MAX_DOCUMENTS = 1_000_000;
    private static final long MAX_LINES = 1_000_000;

    private final MigrationHistoryRepository repository;
    private final CurrentOrganization organization;
    private final AuditService audit;
    private final MessageSource messages;

    public MigrationHistoryExcelExportService(
            MigrationHistoryRepository repository,
            CurrentOrganization organization,
            AuditService audit,
            MessageSource messages) {
        this.repository = repository;
        this.organization = organization;
        this.audit = audit;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public PreparedExport prepare(MigrationHistoryFilter filter, Locale locale) {
        Store store = organization.currentStore();
        var storeId = store.getId();
        long documentCount = repository.countDocuments(storeId, filter);
        long lineCount = repository.countLines(storeId, filter);
        validateLimit(documentCount, lineCount);
        return new PreparedExport(filter, locale, store, documentCount, lineCount);
    }

    @Transactional
    public void write(PreparedExport prepared, OutputStream output) {
        Objects.requireNonNull(prepared, "prepared");
        Objects.requireNonNull(output, "output");
        validateLimit(prepared.documentCount(), prepared.lineCount());
        var storeId = prepared.store().getId();

        var filter = prepared.filter();
        var locale = prepared.locale();

        try (var workbook = new SXSSFWorkbook(200)) {
            workbook.setCompressTempFiles(true);
            var header = headerStyle(workbook);
            var money = moneyStyle(workbook);
            var quantity = quantityStyle(workbook);
            writeDocuments(workbook, header, money, filter, locale, storeId);
            writeLines(workbook, header, money, quantity, filter, locale, storeId);
            writeTaxes(workbook, header, filter, locale, storeId);
            workbook.write(output);
        } catch (IOException exception) {
            throw new IllegalStateException("migration.history.error.export_failed", exception);
        }
        audit.recordForStore(prepared.store(), "MIGRATION_HISTORY_EXPORTED", AuditResult.EXITO,
                Map.of(
                        "documents", prepared.documentCount(),
                        "lines", prepared.lineCount(),
                        "format", "XLSX"));
    }

    private void writeDocuments(
            SXSSFWorkbook workbook,
            CellStyle header,
            CellStyle money,
            MigrationHistoryFilter filter,
            Locale locale,
            java.util.UUID storeId) {
        var sheet = workbook.createSheet(text("migration.history.export.documents", locale));
        String[] columns = {
                "category", "number", "date", "party", "total", "cancelled"
        };
        writeHeader(sheet.createRow(0), columns, header, locale);
        var rowIndex = new AtomicInteger(1);
        repository.forEachDocument(storeId, filter, document -> {
            int currentRow = rowIndex.getAndIncrement();
            if (currentRow > MAX_DOCUMENTS) {
                throw exportTooLarge();
            }
            Row row = sheet.createRow(currentRow);
            text(row, 0, text("migration.history.category." + document.category().name(), locale));
            text(row, 1, document.number());
            date(row, 2, document.date());
            text(row, 3, document.partyName());
            number(row, 4, document.total(), money);
            text(row, 5, document.cancelled()
                    ? text("migration.history.yes", locale)
                    : text("migration.history.no", locale));
        });
        finish(sheet, columns.length, rowIndex.get());
    }

    private void writeLines(
            SXSSFWorkbook workbook,
            CellStyle header,
            CellStyle money,
            CellStyle quantity,
            MigrationHistoryFilter filter,
            Locale locale,
            java.util.UUID storeId) {
        var sheet = workbook.createSheet(text("migration.history.export.lines", locale));
        String[] columns = {
                "category", "number", "date", "party", "documentTotal", "position",
                "productCode", "productName", "quantity", "lineTotal", "sourceJson"
        };
        writeHeader(sheet.createRow(0), columns, header, locale);
        var rowIndex = new AtomicInteger(1);
        repository.forEachLine(storeId, filter, line -> {
            int currentRow = rowIndex.getAndIncrement();
            if (currentRow > MAX_LINES) {
                throw exportTooLarge();
            }
            Row row = sheet.createRow(currentRow);
            text(row, 0, text("migration.history.category." + line.category().name(), locale));
            text(row, 1, line.documentNumber());
            date(row, 2, line.date());
            text(row, 3, line.partyName());
            number(row, 4, line.documentTotal(), money);
            row.createCell(5).setCellValue(line.position());
            text(row, 6, line.productCode());
            text(row, 7, line.productName());
            number(row, 8, line.quantity(), quantity);
            number(row, 9, line.lineTotal(), money);
            text(row, 10, line.sourceJson());
        });
        finish(sheet, columns.length, rowIndex.get());
    }

    private void writeTaxes(SXSSFWorkbook workbook,CellStyle header,MigrationHistoryFilter filter,
            Locale locale,java.util.UUID storeId) {
        var sheet = workbook.createSheet(text("migration.history.export.taxes",locale));
        String[] columns = {"number","date","sourceJson"};
        writeHeader(sheet.createRow(0),columns,header,locale);
        var index = new AtomicInteger(1);
        repository.forEachTax(storeId,filter,tax -> {
            int current = index.getAndIncrement();
            if (current > MAX_LINES) throw exportTooLarge();
            var row = sheet.createRow(current);
            text(row,0,tax.documentNumber()); date(row,1,tax.date());
            text(row,2,tax.values().toString());
        });
        finish(sheet,columns.length,index.get());
    }

    private void writeHeader(Row row, String[] columns, CellStyle style, Locale locale) {
        for (int index = 0; index < columns.length; index++) {
            var cell = row.createCell(index);
            cell.setCellValue(text("migration.history.export.column." + columns[index], locale));
            cell.setCellStyle(style);
        }
    }

    private static void finish(
            org.apache.poi.xssf.streaming.SXSSFSheet sheet, int columnCount, int rowCount) {
        sheet.createFreezePane(0, 1);
        if (rowCount > 0) {
            sheet.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(
                    0, Math.max(0, rowCount - 1), 0, columnCount - 1));
        }
        for (int index = 0; index < columnCount; index++) {
            sheet.setColumnWidth(index, Math.min(45, index == 7 ? 40 : 22) * 256);
        }
    }

    private static CellStyle headerStyle(SXSSFWorkbook workbook) {
        var style = workbook.createCellStyle();
        var font = workbook.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.WHITE.getIndex());
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
        style.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
        return style;
    }

    private static CellStyle moneyStyle(SXSSFWorkbook workbook) {
        var style = workbook.createCellStyle();
        style.setDataFormat(workbook.createDataFormat().getFormat("#,##0.00"));
        return style;
    }

    private static CellStyle quantityStyle(SXSSFWorkbook workbook) {
        var style = workbook.createCellStyle();
        style.setDataFormat(workbook.createDataFormat().getFormat("#,##0.####"));
        return style;
    }

    private static void text(Row row, int column, String value) {
        row.createCell(column).setCellValue(value == null ? "" : value);
    }

    private static void date(Row row, int column, LocalDate value) {
        row.createCell(column).setCellValue(value == null ? "" : value.toString());
    }

    private static void number(Row row, int column, BigDecimal value, CellStyle style) {
        var cell = row.createCell(column);
        if (value != null) {
            // Excel numeric cells keep only 15 significant digits. Source decimals are evidence.
            cell.setCellValue(value.toPlainString());
        }
    }

    private String text(String key, Locale locale) {
        return messages.getMessage(key, null, locale);
    }

    private static void validateLimit(long documentCount, long lineCount) {
        if (documentCount > MAX_DOCUMENTS || lineCount > MAX_LINES) {
            throw exportTooLarge();
        }
    }

    private static IllegalArgumentException exportTooLarge() {
        return new IllegalArgumentException("migration.history.error.export_too_large");
    }

    public record PreparedExport(
            MigrationHistoryFilter filter,
            Locale locale,
            Store store,
            long documentCount,
            long lineCount) {

        public PreparedExport {
            Objects.requireNonNull(filter, "filter");
            Objects.requireNonNull(locale, "locale");
            Objects.requireNonNull(store, "store");
            if (documentCount < 0 || lineCount < 0) {
                throw new IllegalArgumentException("Los recuentos no pueden ser negativos");
            }
        }
    }
}
