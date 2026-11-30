package com.tpverp.backend.migration.history;

import java.time.LocalDate;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/v1/migration-history")
@PreAuthorize("hasRole('ADMIN') or (hasAuthority('APP_GESTION_ACCESS') and "
        + "hasAnyAuthority('GESTION_VENTAS','GESTION_PRODUCTO','GESTION_ALMACEN',"
        + "'GESTION_CUENTAS'))")
public class MigrationHistoryController {

    private static final MediaType XLSX = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final MigrationHistoryService service;
    private final MigrationHistoryExcelExportService excel;

    public MigrationHistoryController(
            MigrationHistoryService service,
            MigrationHistoryExcelExportService excel) {
        this.service = service;
        this.excel = excel;
    }

    @GetMapping("/documents")
    public MigrationHistoryPage documents(
            @RequestParam MigrationHistoryCategory category,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate dateTo,
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String product,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            Authentication authentication) {
        MigrationHistoryAccessPolicy.requireCategory(authentication, category);
        return service.documents(
                filter(category, dateFrom, dateTo, query, product), page, size);
    }

    @GetMapping("/documents/{documentId}")
    public MigrationHistoryDocumentDetail document(
            @PathVariable UUID documentId, Authentication authentication) {
        var detail = service.document(documentId);
        if (!MigrationHistoryAccessPolicy.canReadCategory(
                authentication, detail.document().category())) {
            throw new NoSuchElementException("migration.history.error.document_not_found");
        }
        return detail;
    }

    @GetMapping("/totals")
    public MigrationHistoryTotals totals(
            @RequestParam MigrationHistoryCategory category,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String product,
            Authentication authentication) {
        MigrationHistoryAccessPolicy.requireCategory(authentication, category);
        return service.totals(filter(category,dateFrom,dateTo,query,product));
    }

    @GetMapping(value = "/documents/export", produces =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    public ResponseEntity<StreamingResponseBody> export(
            @RequestParam MigrationHistoryCategory category,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate dateTo,
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String product,
            @RequestParam(defaultValue = "es") String locale,
            Authentication authentication) {
        MigrationHistoryAccessPolicy.requireCategory(authentication, category);
        var filter = filter(category, dateFrom, dateTo, query, product);
        Locale exportLocale = switch (locale.toLowerCase(Locale.ROOT)) {
            case "en" -> Locale.ENGLISH;
            case "zh" -> Locale.SIMPLIFIED_CHINESE;
            default -> Locale.forLanguageTag("es-ES");
        };
        var prepared = excel.prepare(filter, exportLocale);
        StreamingResponseBody body = output -> excel.write(prepared, output);
        return ResponseEntity.ok()
                .contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("migracion-datos.xlsx")
                        .build().toString())
                .body(body);
    }

    private static MigrationHistoryFilter filter(
            MigrationHistoryCategory category,
            LocalDate dateFrom,
            LocalDate dateTo,
            String query,
            String product) {
        return new MigrationHistoryFilter(
                category, dateFrom, dateTo, query, product);
    }
}
