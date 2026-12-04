package com.tpverp.backend.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

import com.tpverp.backend.audit.AuditService;
import com.tpverp.backend.catalog.Warehouse;
import com.tpverp.backend.catalog.WarehouseRepository;
import com.tpverp.backend.document.CommercialDocument;
import com.tpverp.backend.document.CommercialDocumentType;
import com.tpverp.backend.document.DocumentAttributionResolver;
import com.tpverp.backend.document.DocumentReportView;
import com.tpverp.backend.document.DocumentReportService;
import com.tpverp.backend.document.DocumentService;
import com.tpverp.backend.document.TicketReportService;
import com.tpverp.backend.document.TicketReportView;
import com.tpverp.backend.document.DocumentStatus;
import com.tpverp.backend.document.WarehouseInputReportService;
import com.tpverp.backend.document.WarehouseInputReportView;
import com.tpverp.backend.inventory.WarehouseInputDocumentType;
import com.tpverp.backend.inventory.WarehouseInputView;
import com.tpverp.backend.inventory.WarehouseInputLineView;
import com.tpverp.backend.inventory.WarehouseInputStatus;
import com.tpverp.backend.inventory.WarehouseInput;
import com.tpverp.backend.inventory.WarehouseOutputService;
import com.tpverp.backend.inventory.WarehouseOutput;
import com.tpverp.backend.organization.Company;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Store;
import com.tpverp.backend.shared.api.PagedResult;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.PrintSetup;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class SalesReportExcelExportServiceTest {

    @ParameterizedTest
    @CsvSource({
            "'date,ticket,total', false",
            "'comment,customerName,terminal,total', true"
    })
    void ticketWorkbookChoosesPrintOrientationFromColumnWidth(String keys, boolean landscape) throws Exception {
        var columns = java.util.Arrays.stream(keys.split(","))
                .map(key -> new SalesReportExportRequest.Column(key, key)).toList();
        var request = new SalesReportExportRequest("salesReport.tickets", null, "", columns);
        byte[] result = TicketReportWorkbookLayout.write(request, List.of(), currentOrganization());
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            assertThat(workbook.getSheetAt(0).getPrintSetup().getLandscape()).isEqualTo(landscape);
            assertThat(workbook.getSheetAt(0).getPrintSetup().getPaperSize()).isEqualTo(PrintSetup.A4_PAPERSIZE);
        }
    }

    @Test
    void ticketWorkbookKeepsVisibleValuesAndUsesEffectiveTotalOnlyInSummary() throws Exception {
        var ticketReports = mock(TicketReportService.class);
        var first = mock(TicketReportView.class);
        when(first.fecha()).thenReturn(LocalDate.of(2026, 7, 18));
        when(first.estado()).thenReturn(DocumentStatus.CONFIRMADO);
        when(first.numero()).thenReturn("T-001");
        when(first.base()).thenReturn(new BigDecimal("10.00"));
        when(first.total()).thenReturn(new BigDecimal("12.00"));
        when(first.effectiveTotal()).thenReturn(new BigDecimal("8.88"));
        when(first.comentarioInterno()).thenReturn("Línea de detalle\n".repeat(12));
        var second = mock(TicketReportView.class);
        when(second.fecha()).thenReturn(LocalDate.of(2026, 7, 19));
        when(second.estado()).thenReturn(DocumentStatus.CONFIRMADO);
        when(second.numero()).thenReturn("T-002");
        when(second.base()).thenReturn(new BigDecimal("-1.00"));
        when(second.total()).thenReturn(new BigDecimal("-1.11"));
        when(second.effectiveTotal()).thenReturn(new BigDecimal("-1.11"));
        var cancelled = mock(TicketReportView.class);
        when(cancelled.fecha()).thenReturn(LocalDate.of(2026, 7, 19));
        when(cancelled.estado()).thenReturn(DocumentStatus.ANULADO);
        when(cancelled.numero()).thenReturn("T-003");
        when(cancelled.base()).thenReturn(new BigDecimal("2.00"));
        when(cancelled.total()).thenReturn(new BigDecimal("3.00"));
        when(cancelled.effectiveTotal()).thenReturn(BigDecimal.ZERO);
        when(ticketReports.list(any(), any(), any(), any()))
                .thenReturn(new PagedResult<>(List.of(first, second, cancelled), null, false));
        var service = new SalesReportExcelExportService(mock(DocumentService.class),
                mock(DocumentReportService.class), mock(WarehouseInputReportService.class),
                mock(WarehouseOutputService.class), mock(WarehouseRepository.class),
                currentOrganization(), mock(DocumentAttributionResolver.class),
                mock(AuditService.class), ticketReports);
        var authentication = new UsernamePasswordAuthenticationToken("reader", "unused",
                List.of(new SimpleGrantedAuthority("GESTION_VENTAS")));
        var columns = List.of(new SalesReportExportRequest.Column("total", "Total"),
                new SalesReportExportRequest.Column("ticket", "Ticket"),
                new SalesReportExportRequest.Column("base", "Base"),
                new SalesReportExportRequest.Column("comment", "Comentario"));
        var request = new SalesReportExportRequest("salesReport.tickets",
                new SalesReportExportRequest.Filters("2026-07-18", "2026-07-19", "", "", "", "", "", "", ""),
                "", columns);
        byte[] result = service.export(request, authentication);
        var fixture = Path.of("target", "tickets-sales-design", "Tickets.xlsx");
        Files.createDirectories(fixture.getParent());
        Files.write(fixture, result);

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            var sheet = workbook.getSheet("Tickets");
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("INFORME DE TICKETS");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("Empresa");
            assertThat(sheet.getRow(1).getCell(1).getStringCellValue()).isEqualTo("EMPRESA PRUEBAS SL");
            assertThat(sheet.getRow(3).getCell(1).getStringCellValue()).contains("001", "TIENDA PRUEBAS 001");
            assertThat(sheet.getRow(5).getCell(1).getStringCellValue()).isEqualTo("18/07/2026 - 19/07/2026");
            assertThat(sheet.getRow(6).getCell(1).getStringCellValue()).matches("\\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2}");
            assertThat(sheet.getRow(8).getCell(0).getStringCellValue()).isEqualTo("Total");
            assertThat(sheet.getRow(9).getCell(0).getNumericCellValue()).isEqualTo(12.00);
            assertThat(sheet.getRow(9).getCell(3).getStringCellValue()).contains("Línea de detalle\n");
            assertThat(sheet.getRow(9).getHeightInPoints()).isGreaterThan(90f);
            assertThat(sheet.getRow(10).getCell(0).getNumericCellValue()).isEqualTo(-1.11);
            assertThat(sheet.getRow(11).getCell(0).getNumericCellValue()).isEqualTo(3.00);
            assertThat(sheet.getRow(12).getCell(0).getNumericCellValue()).isEqualTo(7.77);
            assertThat(sheet.getRow(12).getCell(1).getStringCellValue()).isEqualTo("TOTAL");
            assertThat(sheet.getRow(12).getCell(2).getNumericCellValue()).isEqualTo(11.00);
            assertThat(sheet.getRow(12).getCell(0).getCellStyle().getDataFormatString()).contains("€");
            assertThat(workbook.getFontAt(sheet.getRow(12).getCell(0).getCellStyle().getFontIndex())
                    .getFontHeightInPoints()).isEqualTo((short) 14);
            assertThat(sheet.getPaneInformation().getHorizontalSplitPosition()).isEqualTo((short) 9);
            assertThat(sheet.getRepeatingRows()).isEqualTo(new org.apache.poi.ss.util.CellRangeAddress(0, 8, -1, -1));
            assertThat(sheet.getPrintSetup().getPaperSize()).isEqualTo(PrintSetup.A4_PAPERSIZE);
            assertThat(sheet.getFooter().getCenter()).isEqualTo("Página &P de &N");
        }
        var hiddenAmountSearch = new SalesReportExportRequest("salesReport.tickets", request.filters(),
                "8.88", columns);
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(service.export(hiddenAmountSearch, authentication)))) {
            var sheet = workbook.getSheet("Tickets");
            assertThat(sheet.getLastRowNum()).isEqualTo(9);
            assertThat(sheet.getRow(9).getCell(0).getNumericCellValue()).isZero();
        }
    }

    @Test
    void ticketWorkbookHandlesOneSelectedColumnAndNoRows() throws Exception {
        var reports = mock(TicketReportService.class);
        when(reports.list(any(), any(), any(), any())).thenReturn(new PagedResult<>(List.of(), null, false));
        var service = new SalesReportExcelExportService(mock(DocumentService.class),
                mock(DocumentReportService.class), mock(WarehouseInputReportService.class),
                mock(WarehouseOutputService.class), mock(WarehouseRepository.class),
                currentOrganization(), mock(DocumentAttributionResolver.class),
                mock(AuditService.class), reports);
        var authentication = new UsernamePasswordAuthenticationToken("reader", "unused",
                List.of(new SimpleGrantedAuthority("GESTION_VENTAS")));
        var request = new SalesReportExportRequest("salesReport.tickets", null, "",
                List.of(new SalesReportExportRequest.Column("total", "Total")));
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(service.export(request, authentication)))) {
            var sheet = workbook.getSheet("Tickets");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue())
                    .isEqualTo("Empresa: EMPRESA PRUEBAS SL");
            assertThat(sheet.getColumnWidth(0)).isGreaterThanOrEqualTo(36 * 256);
            assertThat(sheet.getRow(8).getCell(0).getStringCellValue()).isEqualTo("Total");
            assertThat(sheet.getRow(9).getCell(0).getNumericCellValue()).isZero();
            assertThat(sheet.getRow(9).getCell(1).getStringCellValue()).isEqualTo("TOTAL");
        }
    }

    @Test
    void exportsEverySupportedReportWithItsCompleteColumnConfiguration() throws Exception {
        var documents = mock(DocumentService.class);
        var reports = mock(DocumentReportService.class);
        var inputs = mock(WarehouseInputReportService.class);
        var outputs = mock(WarehouseOutputService.class);
        var warehouses = mock(WarehouseRepository.class);
        var ticketReports = mock(TicketReportService.class);
        when(ticketReports.list(any(), any(), any(), any())).thenReturn(new PagedResult<>(List.of(), null, false));
        when(documents.listTickets()).thenReturn(List.of());
        when(reports.listInvoices(org.mockito.ArgumentMatchers.eq(500), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(new PagedResult<>(List.of(), null, false));
        when(reports.allInvoices(false, true)).thenReturn(List.of());
        when(reports.allDeliveryNotes(true, false)).thenReturn(List.of());
        when(reports.allDeliveryNotes(false, true)).thenReturn(List.of());
        when(inputs.listPage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new PagedResult<>(List.of(), null, false));
        when(outputs.list()).thenReturn(List.of());
        when(warehouses.findAll()).thenReturn(List.of());
        var service = new SalesReportExcelExportService(
                documents,
                reports,
                inputs,
                outputs,
                warehouses,
                currentOrganization(),
                mock(DocumentAttributionResolver.class),
                mock(AuditService.class), ticketReports);
        var authentication = new UsernamePasswordAuthenticationToken(
                "admin", "token", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        var columnsByReport = Map.ofEntries(
                Map.entry("salesReport.dailySales",
                        List.of("date", "user", "terminal", "tickets", "invoice", "comment", "total")),
                Map.entry("salesReport.tickets",
                        List.of("date", "time", "ticket", "invoiced", "terminal", "user", "productCount",
                                "customer", "customerName", "payment", "comment", "total")),
                Map.entry("salesReport.deliveryNotes",
                        List.of("date", "time", "deliveryNote", "terminal", "user", "customer",
                                "customerName", "comment", "status", "total")),
                Map.entry("salesReport.invoices",
                        List.of("date", "time", "invoice", "documentType", "terminal", "user", "customer",
                                "customerName", "payment", "status", "pending", "comment", "total")),
                Map.entry("salesReport.warehouseOutputs",
                        List.of("date", "time", "output", "terminal", "user", "warehouse", "productCount",
                                "comment", "reason", "total")),
                Map.entry("salesReport.inputDeliveryNotes",
                        List.of("date", "deliveryNote", "supplier", "supplierName", "warehouse",
                                "productCount", "comment", "status", "subtotal", "globalDiscount", "total")),
                Map.entry("salesReport.inputInvoices",
                        List.of("date", "invoice", "supplier", "supplierName", "warehouse",
                                "productCount", "comment", "status", "subtotal", "globalDiscount", "total")),
                Map.entry("salesReport.inputWarehouse",
                        List.of("date", "time", "input", "terminal", "user", "warehouse", "productCount",
                                "comment", "origin", "total")));

        for (var entry : columnsByReport.entrySet()) {
            var columns = entry.getValue().stream()
                    .map(key -> new SalesReportExportRequest.Column(key, key))
                    .toList();
            var request = new SalesReportExportRequest(
                    entry.getKey(),
                    new SalesReportExportRequest.Filters("", "", "", "", "", "", "", "", ""),
                    "",
                    columns);

            byte[] result = service.export(request, authentication);

            try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(result))) {
                int headerRow = storeInformationReport(entry.getKey())
                        || TicketReportWorkbookLayout.supports(entry.getKey()) ? 8 : 0;
                assertThat(workbook.getSheetAt(0).getRow(headerRow).getLastCellNum())
                        .isEqualTo((short) columns.size());
            }
        }
    }

    @Test
    void exportsInvoiceReportWithDocumentTypeAndMoneyColumns() throws Exception {
        var reports = mock(DocumentReportService.class);
        var invoice = mock(DocumentReportView.class);
        when(invoice.tipo()).thenReturn(CommercialDocumentType.RECTIFICATIVA_VENTA);
        when(invoice.estado()).thenReturn(DocumentStatus.PENDIENTE);
        when(invoice.numero()).thenReturn("FRV-001");
        when(invoice.fecha()).thenReturn(LocalDate.of(2026, 7, 27));
        when(invoice.pendiente()).thenReturn(new BigDecimal("-12.10"));
        when(invoice.memberBalance()).thenReturn(new BigDecimal("4.85"));
        when(invoice.total()).thenReturn(new BigDecimal("-12.10"));
        when(invoice.payments()).thenReturn(List.of());
        when(reports.listInvoices(org.mockito.ArgumentMatchers.eq(500), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(new PagedResult<>(List.of(invoice), null, false));
        var service = new SalesReportExcelExportService(
                mock(DocumentService.class),
                reports,
                mock(WarehouseInputReportService.class),
                mock(WarehouseOutputService.class),
                mock(WarehouseRepository.class),
                currentOrganization(),
                mock(DocumentAttributionResolver.class),
                mock(AuditService.class), mock(TicketReportService.class));
        var authentication = new UsernamePasswordAuthenticationToken(
                "manager", "token", List.of(new SimpleGrantedAuthority("GESTION_VENTAS")));
        var request = new SalesReportExportRequest(
                "salesReport.invoices",
                new SalesReportExportRequest.Filters("", "", "", "", "", "", "", "", ""),
                "",
                List.of(
                        new SalesReportExportRequest.Column("invoice", "Factura"),
                        new SalesReportExportRequest.Column("documentType", "Tipo de factura"),
                        new SalesReportExportRequest.Column("pending", "Pendiente"),
                        new SalesReportExportRequest.Column("memberBalance", "Saldo de miembro"),
                        new SalesReportExportRequest.Column("total", "Total")));

        byte[] result = service.export(request, authentication);

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            var row = workbook.getSheetAt(0).getRow(9);
            assertThat(row.getCell(0).getStringCellValue()).isEqualTo("FRV-001");
            assertThat(row.getCell(1).getStringCellValue()).isEqualTo("RECTIFICATIVA_VENTA");
            assertThat(row.getCell(2).getNumericCellValue()).isEqualTo(-12.10);
            assertThat(row.getCell(2).getCellStyle().getDataFormatString()).contains("€");
            assertThat(row.getCell(3).getNumericCellValue()).isEqualTo(4.85);
            assertThat(row.getCell(3).getCellStyle().getDataFormatString()).contains("€");
            assertThat(row.getCell(4).getCellStyle().getDataFormatString()).contains("€");
        }
    }

    @Test
    void commercialDocumentWorkbookUsesOwnTitleAndOriginalRowTotals() throws Exception {
        for (String reportKey : List.of("salesReport.invoices", "salesReport.deliveryNotes")) {
            String numberKey = "salesReport.invoices".equals(reportKey) ? "invoice" : "deliveryNote";
            String title = "salesReport.invoices".equals(reportKey) ? "Facturas" : "Albaranes";
            var columns = List.of(new SalesReportExportRequest.Column(numberKey, title),
                    new SalesReportExportRequest.Column("total", "Importe"));
            var request = new SalesReportExportRequest(reportKey, null, "", columns);
            var first = new java.util.LinkedHashMap<String, Object>();
            first.put(numberKey, "DOC-001");
            first.put("total", new BigDecimal("12.10"));
            var second = new java.util.LinkedHashMap<String, Object>();
            second.put(numberKey, "DOC-002");
            second.put("total", new BigDecimal("-2.15"));

            byte[] bytes = TicketReportWorkbookLayout.write(request, List.of(first, second), currentOrganization());

            try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                var sheet = workbook.getSheetAt(0);
                assertThat(sheet.getSheetName()).isEqualTo(title);
                assertThat(sheet.getRow(0).getCell(0).getStringCellValue())
                        .isEqualTo("INFORME DE " + title.toUpperCase(java.util.Locale.ROOT));
                assertThat(sheet.getRow(9).getCell(1).getNumericCellValue()).isEqualTo(12.10);
                assertThat(sheet.getRow(10).getCell(1).getNumericCellValue()).isEqualTo(-2.15);
                assertThat(sheet.getRow(11).getCell(1).getNumericCellValue()).isEqualTo(9.95);
                assertThat(sheet.getRow(11).getCell(1).getCellStyle().getFontIndex())
                        .isEqualTo(sheet.getRow(11).getCell(0).getCellStyle().getFontIndex());
                var totalFont = workbook.getFontAt(sheet.getRow(11).getCell(1).getCellStyle().getFontIndex());
                assertThat(totalFont.getFontName()).isEqualTo("Calibri");
                assertThat(totalFont.getFontHeightInPoints()).isEqualTo((short) 14);
                assertThat(totalFont.getBold()).isTrue();
                assertThat(sheet.getPrintSetup().getPaperSize()).isEqualTo(PrintSetup.A4_PAPERSIZE);
            }
        }
    }

    @Test
    void exportsAllAuthoritativeRowsMatchingTheRequestedDateRange() throws Exception {
        var documents = mock(DocumentService.class);
        var ticketReports = mock(TicketReportService.class);
        var organization = currentOrganization();
        var attributions = mock(DocumentAttributionResolver.class);
        var authentication = new UsernamePasswordAuthenticationToken(
                "manager", "token", List.of(new SimpleGrantedAuthority("GESTION_VENTAS")));
        var terminalId = UUID.randomUUID();
        var currentTicket = ticket(LocalDate.of(2026, 7, 18));
        var previousTicket = ticket(LocalDate.of(2026, 7, 17));
        var tickets = List.of(currentTicket, previousTicket);
        var currentReport = mock(TicketReportView.class);
        when(currentReport.fecha()).thenReturn(currentTicket.getFecha());
        when(currentReport.estado()).thenReturn(DocumentStatus.CONFIRMADO);
        when(currentReport.total()).thenReturn(currentTicket.getTotal());
        when(currentReport.terminalOrigenNombre()).thenReturn("CAJA 02");
        var previousReport = mock(TicketReportView.class);
        when(previousReport.fecha()).thenReturn(previousTicket.getFecha());
        when(previousReport.estado()).thenReturn(DocumentStatus.CONFIRMADO);
        when(previousReport.total()).thenReturn(previousTicket.getTotal());
        when(previousReport.terminalOrigenNombre()).thenReturn("CAJA 03");
        when(ticketReports.list(any(), any(), any(), any()))
                .thenReturn(new PagedResult<>(List.of(currentReport, previousReport), null, false));
        when(documents.listTickets()).thenReturn(tickets);
        when(attributions.resolve(tickets)).thenReturn(Map.of(
                currentTicket.getId(), new DocumentAttributionResolver.Attribution(
                        UUID.randomUUID(), "Cajero historico", terminalId, "CAJA 02", null),
                previousTicket.getId(), new DocumentAttributionResolver.Attribution(
                        UUID.randomUUID(), "Otro cajero", UUID.randomUUID(), "CAJA 03", null)));
        var service = new SalesReportExcelExportService(
                documents,
                mock(DocumentReportService.class),
                mock(WarehouseInputReportService.class),
                mock(WarehouseOutputService.class),
                mock(WarehouseRepository.class),
                organization,
                attributions,
                mock(AuditService.class), ticketReports);
        var request = new SalesReportExportRequest(
                "salesReport.tickets",
                new SalesReportExportRequest.Filters(
                        "2026-07-18", "2026-07-18", "", "", "", "", "", "", ""),
                "",
                List.of(
                        new SalesReportExportRequest.Column("date", "Fecha"),
                        new SalesReportExportRequest.Column("terminal", "Terminal")));

        byte[] result = service.export(request, authentication);

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(10);
            assertThat(sheet.getRow(9).getCell(0).getStringCellValue()).isEqualTo("18/07/2026");
            assertThat(sheet.getRow(9).getCell(1).getStringCellValue()).isEqualTo("CAJA 02");
        }
    }

    @Test
    void exportsWarehouseNamesAndHistoricalPurchaseAndSaleTotals() throws Exception {
        var inputs = mock(WarehouseInputReportService.class);
        var outputs = mock(WarehouseOutputService.class);
        var warehouses = mock(WarehouseRepository.class);
        var storeId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var productId = UUID.randomUUID();
        var warehouse = Warehouse.general(storeId);
        var input = new WarehouseInput(storeId, warehouse.getId(), LocalDate.of(2026, 7, 20), userId);
        input.addLine(productId, 6);
        input.snapshotPurchasePrices(Map.of(productId, new BigDecimal("4.20")));
        input.confirm("ENT-2026-TEST", userId, java.time.Instant.parse("2026-07-20T10:00:00Z"));
        var output = new WarehouseOutput(storeId, warehouse.getId(), LocalDate.of(2026, 7, 20), userId);
        output.addLine(productId, 3);
        output.snapshotSalePrices(Map.of(productId, new BigDecimal("10.25")));
        output.confirm("SAL-2026-TEST", userId, java.time.Instant.parse("2026-07-20T11:00:00Z"));
        when(inputs.listPage(eq(WarehouseInputDocumentType.ENTRADA_ALMACEN), eq(200),
                isNull(), isNull(), isNull(), any()))
                .thenReturn(new PagedResult<>(List.of(new WarehouseInputReportView(
                        WarehouseInputView.from(input), null, null, "GENERAL")), null, false));
        when(outputs.list()).thenReturn(List.of(output));
        when(warehouses.findAll()).thenReturn(List.of(warehouse));
        var service = new SalesReportExcelExportService(
                mock(DocumentService.class),
                mock(DocumentReportService.class),
                inputs,
                outputs,
                warehouses,
                currentOrganization(),
                mock(DocumentAttributionResolver.class),
                mock(AuditService.class), mock(TicketReportService.class));
        var authentication = new UsernamePasswordAuthenticationToken(
                "warehouse", "token", List.of(new SimpleGrantedAuthority("GESTION_ALMACEN")));

        assertWarehouseExport(service, authentication, "salesReport.inputWarehouse", "GENERAL", 25.20);
        assertWarehouseExport(service, authentication, "salesReport.warehouseOutputs", "GENERAL", 30.75);
    }

    @ParameterizedTest
    @CsvSource({"salesReport.inputInvoices,FACTURA_ENTRADA,invoice",
            "salesReport.inputDeliveryNotes,ALBARAN_ENTRADA,deliveryNote",
            "salesReport.inputWarehouse,ENTRADA_ALMACEN,input"})
    void exportsCurrentTypedEntriesAcrossPagesWithTheAppliedDatesAndFilters(
            String reportKey, WarehouseInputDocumentType type, String numberColumn) throws Exception {
        var inputs = mock(WarehouseInputReportService.class);
        var reports = mock(DocumentReportService.class);
        var documents = mock(DocumentService.class);
        var service = new SalesReportExcelExportService(documents, reports, inputs,
                mock(WarehouseOutputService.class), mock(WarehouseRepository.class), currentOrganization(),
                mock(DocumentAttributionResolver.class), mock(AuditService.class), mock(TicketReportService.class));
        var authentication = new UsernamePasswordAuthenticationToken("reader", "unused",
                List.of(new SimpleGrantedAuthority("GESTION_ALMACEN")));
        var from = LocalDate.of(2026, 8, 1);
        var to = LocalDate.of(2026, 8, 31);
        var matching = inputReport(type, "ENT-002", "PROVEEDOR OBJETIVO");
        var other = inputReport(type, "ENT-001", "OTRO");
        when(inputs.listPage(type, 200, null, from, to, authentication))
                .thenReturn(new PagedResult<>(List.of(other), "next", true));
        when(inputs.listPage(type, 200, "next", from, to, authentication))
                .thenReturn(new PagedResult<>(List.of(matching), null, false));
        var keys = List.of(numberColumn, "supplier", "supplierName", "warehouse", "productCount", "comment",
                "status", "subtotal", "globalDiscount", "total");
        var request = new SalesReportExportRequest(reportKey,
                new SalesReportExportRequest.Filters("2026-08-01", "2026-08-31", "", "", "OBJETIVO", "", "", "", ""),
                "ENT-002", keys.stream().map(key -> new SalesReportExportRequest.Column(key, key)).toList());

        byte[] bytes = service.export(request, authentication);

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(10);
            var row = sheet.getRow(9);
            assertThat(row.getCell(0).getStringCellValue()).isEqualTo("ENT-002");
            assertThat(row.getCell(1).getStringCellValue()).isEqualTo("P-000001");
            assertThat(row.getCell(2).getStringCellValue()).isEqualTo("PROVEEDOR OBJETIVO");
            assertThat(row.getCell(3).getStringCellValue()).isEqualTo("GENERAL");
            assertThat(row.getCell(4).getNumericCellValue()).isEqualTo(3.75);
            assertThat(row.getCell(5).getStringCellValue()).isEqualTo("REF EXTERNA");
            assertThat(row.getCell(6).getStringCellValue()).isEqualTo("CONFIRMADA");
            assertThat(row.getCell(7).getNumericCellValue()).isEqualTo(105.25);
            assertThat(row.getCell(7).getCellStyle().getDataFormatString()).contains("€");
            assertThat(row.getCell(8).getNumericCellValue()).isEqualTo(0.05);
            assertThat(new DataFormatter().formatCellValue(row.getCell(8))).contains("5", "%").doesNotContain("500");
            assertThat(row.getCell(9).getNumericCellValue()).isEqualTo(99.99);
            if (!"salesReport.inputWarehouse".equals(reportKey)) {
                assertThat(sheet.getSheetName()).isEqualTo("salesReport.inputInvoices".equals(reportKey)
                        ? "Facturas de compra" : "Albaranes de compra");
                assertThat(sheet.getRow(0).getCell(0).getStringCellValue())
                        .isEqualTo("INFORME DE " + sheet.getSheetName().toUpperCase(Locale.ROOT));
                assertThat(sheet.getColumnWidth(2)).isEqualTo(36 * 256);
                assertThat(sheet.getRow(10).getCell(0).getStringCellValue()).isEqualTo("TOTAL");
                assertThat(sheet.getRow(10).getCell(7).getNumericCellValue()).isEqualTo(105.25);
                assertThat(sheet.getRow(10).getCell(9).getNumericCellValue()).isEqualTo(99.99);
                assertThat(sheet.getRow(10).getCell(8).getStringCellValue()).isBlank();
                assertThat(workbook.getFontAt(sheet.getRow(10).getCell(9).getCellStyle().getFontIndex())
                        .getFontHeightInPoints()).isEqualTo((short) 14);
            }
        }
        verify(inputs).listPage(type, 200, null, from, to, authentication);
        verify(inputs).listPage(type, 200, "next", from, to, authentication);
        verifyNoInteractions(reports, documents);
    }

    @Test
    void preservesWholeAndFractionalDiscountPercentagesInXlsxAndPdf() throws Exception {
        var inputs = mock(WarehouseInputReportService.class);
        var service = new SalesReportExcelExportService(mock(DocumentService.class), mock(DocumentReportService.class),
                inputs, mock(WarehouseOutputService.class), mock(WarehouseRepository.class), currentOrganization(),
                mock(DocumentAttributionResolver.class), mock(AuditService.class), mock(TicketReportService.class));
        var type = WarehouseInputDocumentType.FACTURA_ENTRADA;
        var discounts = List.of("0.00", "10.00", "10.50", "10.25", "100.00");
        var rows = discounts.stream().map(discount -> {
            var report = inputReport(type, "ENT-" + discount, "PROVEEDOR");
            when(report.document().globalDiscount()).thenReturn(new BigDecimal(discount));
            return report;
        }).toList();
        var authentication = new UsernamePasswordAuthenticationToken("reader", "unused",
                List.of(new SimpleGrantedAuthority("GESTION_ALMACEN")));
        when(inputs.listPage(type, 200, null, null, null, authentication))
                .thenReturn(new PagedResult<>(rows, null, false));
        var request = new SalesReportExportRequest("salesReport.inputInvoices",
                new SalesReportExportRequest.Filters(null, null, null, null, null, null, null, null, null),
                "", List.of(new SalesReportExportRequest.Column("globalDiscount", "Descuento")));
        var expectedRatios = List.of(0d, 0.1d, 0.105d, 0.1025d, 1d);
        var expectedText = List.of("0%", "10%", "10.5%", "10.25%", "100%");

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(service.export(request, authentication)))) {
            var sheet = workbook.getSheetAt(0);
            var styleIndexes = new java.util.HashSet<Short>();
            for (int index = 0; index < discounts.size(); index++) {
                var cell = sheet.getRow(9 + index).getCell(0);
                assertThat(cell.getNumericCellValue()).isEqualTo(expectedRatios.get(index));
                assertThat(new DataFormatter(Locale.US).formatCellValue(cell)).isEqualTo(expectedText.get(index));
                assertThat(new DataFormatter(Locale.forLanguageTag("es-ES")).formatCellValue(cell))
                        .isEqualTo(expectedText.get(index).replace('.', ','));
                styleIndexes.add(cell.getCellStyle().getIndex());
            }
            assertThat(styleIndexes).hasSize(4);
        }
        try (var pdf = org.apache.pdfbox.Loader.loadPDF(
                new SalesReportPdfExportService(service).export(request, authentication))) {
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf))
                    .contains("0%", "10%", "10,5%", "10,25%", "100%")
                    .doesNotContain("0,%", "10,%", "100,%");
        }
    }

    @Test
    void capsEntryExportsBeforeBuildingAWorkbookInsteadOfLoadingTheWholeHistory() {
        var inputs = mock(WarehouseInputReportService.class);
        var audit = mock(AuditService.class);
        var service = new SalesReportExcelExportService(mock(DocumentService.class), mock(DocumentReportService.class),
                inputs, mock(WarehouseOutputService.class), mock(WarehouseRepository.class), currentOrganization(),
                mock(DocumentAttributionResolver.class), audit, mock(TicketReportService.class));
        var type = WarehouseInputDocumentType.FACTURA_ENTRADA;
        var row = inputReport(type, "FE-001", "PROVEEDOR");
        var call = new java.util.concurrent.atomic.AtomicInteger();
        when(inputs.listPage(eq(type), eq(200), any(), any(), any(), any()))
                .thenAnswer(ignored -> new PagedResult<>(java.util.Collections.nCopies(200, row),
                        "page-" + call.incrementAndGet(), true));
        var request = new SalesReportExportRequest("salesReport.inputInvoices", null, "",
                List.of(new SalesReportExportRequest.Column("invoice", "Factura")));
        var authentication = new UsernamePasswordAuthenticationToken("reader", "unused",
                List.of(new SimpleGrantedAuthority("GESTION_CUENTAS")));

        assertThatThrownBy(() -> service.export(request, authentication))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("50000");
        verify(inputs, times(251)).listPage(eq(type), eq(200), any(), any(), any(), eq(authentication));
        verifyNoInteractions(audit);
    }

    @Test
    void doesNotReadPurchaseEntriesForSalesOnlyExporters() {
        var inputs = mock(WarehouseInputReportService.class);
        var service = new SalesReportExcelExportService(mock(DocumentService.class), mock(DocumentReportService.class),
                inputs, mock(WarehouseOutputService.class), mock(WarehouseRepository.class), currentOrganization(),
                mock(DocumentAttributionResolver.class), mock(AuditService.class), mock(TicketReportService.class));
        var request = new SalesReportExportRequest("salesReport.inputDeliveryNotes", null, "",
                List.of(new SalesReportExportRequest.Column("deliveryNote", "Albarán")));
        var authentication = new UsernamePasswordAuthenticationToken("reader", "unused",
                List.of(new SimpleGrantedAuthority("GESTION_VENTAS")));
        assertThatThrownBy(() -> service.export(request, authentication)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(inputs);
    }

    @ParameterizedTest
    @CsvSource({"salesReport.status.draft,BORRADOR,FE-DRAFT,FE-CONFIRMED",
            "salesReport.status.confirmed,CONFIRMADA,FE-CONFIRMED,FE-DRAFT",
            "BORRADOR,BORRADOR,FE-DRAFT,FE-CONFIRMED",
            "CONFIRMADA,CONFIRMADA,FE-CONFIRMED,FE-DRAFT"})
    void xlsxAndPdfApplyTheSameDraftAndConfirmedStatusFilterAsTheScreen(
            String filter, WarehouseInputStatus expectedStatus, String included, String excluded) throws Exception {
        var inputs = mock(WarehouseInputReportService.class);
        var type = WarehouseInputDocumentType.FACTURA_ENTRADA;
        var draft = inputReport(type, "FE-DRAFT", "PROVEEDOR");
        var confirmed = inputReport(type, "FE-CONFIRMED", "PROVEEDOR");
        when(draft.document().status()).thenReturn(WarehouseInputStatus.BORRADOR);
        when(inputs.listPage(eq(type), eq(200), any(), any(), any(), any()))
                .thenReturn(new PagedResult<>(List.of(draft, confirmed), null, false));
        var service = new SalesReportExcelExportService(mock(DocumentService.class), mock(DocumentReportService.class),
                inputs, mock(WarehouseOutputService.class), mock(WarehouseRepository.class), currentOrganization(),
                mock(DocumentAttributionResolver.class), mock(AuditService.class), mock(TicketReportService.class));
        var request = new SalesReportExportRequest("salesReport.inputInvoices",
                new SalesReportExportRequest.Filters("", "", "", "", "", "", "", filter, ""), "",
                List.of(new SalesReportExportRequest.Column("invoice", "Factura"),
                        new SalesReportExportRequest.Column("status", "Estado")));
        var authentication = new UsernamePasswordAuthenticationToken("reader", "unused",
                List.of(new SimpleGrantedAuthority("GESTION_CUENTAS")));
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(service.export(request, authentication)))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(10);
            assertThat(sheet.getRow(9).getCell(0).getStringCellValue()).isEqualTo(included);
            assertThat(sheet.getRow(9).getCell(1).getStringCellValue()).isEqualTo(expectedStatus.name());
        }
        var pdf = new SalesReportPdfExportService(service).export(request, authentication);
        try (var document = org.apache.pdfbox.Loader.loadPDF(pdf)) {
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(document))
                    .contains(included, expectedStatus.name()).doesNotContain(excluded);
        }
    }

    private WarehouseInputReportView inputReport(WarehouseInputDocumentType type, String number, String supplierName) {
        var document = mock(WarehouseInputView.class);
        var first = mock(WarehouseInputLineView.class);
        var second = mock(WarehouseInputLineView.class);
        when(first.quantity()).thenReturn(new BigDecimal("1.25"));
        when(second.quantity()).thenReturn(new BigDecimal("2.50"));
        when(document.lines()).thenReturn(List.of(first, second));
        when(document.documentType()).thenReturn(type);
        when(document.number()).thenReturn(number);
        when(document.date()).thenReturn(LocalDate.of(2026, 8, 15));
        when(document.status()).thenReturn(WarehouseInputStatus.CONFIRMADA);
        when(document.concept()).thenReturn("");
        when(document.externalNumber()).thenReturn("REF EXTERNA");
        when(document.subtotal()).thenReturn(new BigDecimal("105.25"));
        when(document.globalDiscount()).thenReturn(new BigDecimal("5.00"));
        // Deliberately distinct from a recomputation: exports must consume the persisted view's total.
        when(document.total()).thenReturn(new BigDecimal("99.99"));
        return new WarehouseInputReportView(document, "P-000001", supplierName, "GENERAL");
    }

    private void assertWarehouseExport(
            SalesReportExcelExportService service,
            UsernamePasswordAuthenticationToken authentication,
            String reportKey,
            String expectedWarehouse,
            double expectedTotal) throws Exception {
        var request = new SalesReportExportRequest(
                reportKey,
                new SalesReportExportRequest.Filters("", "", "", "", "", "", "", "", ""),
                "",
                List.of(
                        new SalesReportExportRequest.Column("warehouse", "Almacén"),
                        new SalesReportExportRequest.Column("total", "Total")));

        byte[] result = service.export(request, authentication);

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("INFORME DE "
                    + ("salesReport.inputWarehouse".equals(reportKey) ? "ENTRADAS" : "SALIDAS") + " DE ALMACÉN");
            assertThat(sheet.getRow(1).getCell(1).getStringCellValue()).isEqualTo("EMPRESA PRUEBAS SL");
            assertThat(sheet.getRow(3).getCell(1).getStringCellValue()).isEqualTo("001 - TIENDA PRUEBAS 001");
            var row = sheet.getRow(9);
            assertThat(row.getCell(0).getStringCellValue()).isEqualTo(expectedWarehouse);
            assertThat(row.getCell(1).getNumericCellValue()).isEqualTo(expectedTotal);
            assertThat(row.getCell(1).getCellStyle().getDataFormatString()).contains("€");
            assertThat(sheet.getRow(10).getCell(1).getNumericCellValue()).isEqualTo(expectedTotal);
        }
    }

    private CurrentOrganization currentOrganization() {
        var company = mock(Company.class);
        when(company.getRazonSocial()).thenReturn("EMPRESA PRUEBAS SL");
        when(company.getTaxId()).thenReturn("B12345678");
        var store = mock(Store.class);
        when(store.getCodigoTienda()).thenReturn("001");
        when(store.getNombreEfectivo()).thenReturn("TIENDA PRUEBAS 001");
        when(store.getMoneda()).thenReturn("EUR");
        when(store.getTimezone()).thenReturn("Europe/Madrid");
        var organization = mock(CurrentOrganization.class);
        when(organization.currentCompany()).thenReturn(company);
        when(organization.currentStore()).thenReturn(store);
        return organization;
    }

    private boolean storeInformationReport(String reportKey) {
        return Set.of(
                "salesReport.warehouseOutputs",
                "salesReport.inputInvoices",
                "salesReport.inputDeliveryNotes",
                "salesReport.inputWarehouse").contains(reportKey);
    }

    private CommercialDocument ticket(LocalDate date) {
        return new CommercialDocument(
                UUID.randomUUID(), UUID.randomUUID(), CommercialDocumentType.TICKET,
                date, UUID.randomUUID(), BigDecimal.ZERO);
    }
}
