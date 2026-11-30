package com.tpverp.backend.document.template;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.tpverp.backend.document.*;
import com.tpverp.backend.organization.Company;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Store;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

class ImportedVoucherPrintTest {
    @TempDir Path temporaryDirectory;

    /** Consumes a row exported after the actual migration writer has committed its isolated PG test. */
    @Test
    @EnabledIfSystemProperty(named = "tpv.test.importedVoucherFixture", matches = ".+")
    void rendersPersistedMigrationWriterSnapshotAndDecodesItsActualDocumentNumber() throws Exception {
        var fixture = fixture();
        var row = fixture.mapper.readTree(Path.of(System.getProperty("tpv.test.importedVoucherFixture")).toFile());
        var code = row.path("codigo").asText();
        assertThat(code).isNotBlank();
        assertThat(row.path("tickets_origen").isArray()).isTrue();
        assertThat(row.path("tickets_origen").size()).isZero();
        var sourceSnapshot = row.get("impresion_snapshot");
        assertThat(sourceSnapshot).isNotNull();
        var snapshotText = sourceSnapshot.isTextual() ? sourceSnapshot.asText() : sourceSnapshot.toString();
        var voucher = new Voucher(fixture.voucher.family(), fixture.voucher.storeId(), code,
                new BigDecimal(row.path("importe_inicial").asText()), List.of(),
                Instant.parse(row.path("creado_en").asText()),
                row.path("caduca_el").isNull() || row.path("caduca_el").isMissingNode()
                        ? null : LocalDate.parse(row.path("caduca_el").asText()));
        voucher.capturePrintSnapshot(snapshotText);
        var printed = fixture.service.render(voucher);
        assertThat(printed.code()).isEqualTo(code);
        assertThat(printed.originTicketNumber()).isNull();
        assertThat(printed.traceability()).singleElement().satisfies(trace -> {
            assertThat(trace.documentNumber()).isEqualTo(code);
            assertThat(trace.documentType()).isNull();
            assertThat(trace.operation()).isEqualTo("IMPORTACION_VALE");
        });
        try (var pdf = Loader.loadPDF(Base64.getDecoder().decode(printed.renderedPdf().base64()))) {
            assertThat(new PDFTextStripper().getText(pdf)).contains(code, "Vale importado:");
            assertBarcode(new PDFRenderer(pdf).renderImageWithDPI(0, 203), code);
        }
        assertBarcode(ImageIO.read(new ByteArrayInputStream(
                Base64.getDecoder().decode(printed.ticketRenderedImage().base64()))), code);
        assertThat(voucher.printSnapshot()).isEqualTo(snapshotText);
    }

    @Test
    void importedVoucherRendersItsDocumentNumberInRealPdfAndRasterBarcodesWithoutInventingSale() throws Exception {
        var fixture = fixture();
        var reference = fixture.catalog.reference(DocumentTemplateType.VALE, DocumentTemplateFormat.TICKET_80);
        assertThat(reference.version()).isEqualTo(2);
        assertThat(reference.sha256()).isNotBlank();
        var snapshot = new VoucherPresentationSnapshot(3, null, reference, null, null,
                List.of(new VoucherPresentationSnapshot.TraceEntry("000000011", null,
                        LocalDate.of(2020, 1, 2), "IMPORTACION_VALE")), true, null);
        fixture.voucher.capturePrintSnapshot(fixture.mapper.writeValueAsString(snapshot));

        var printed = fixture.service.render(fixture.voucher);
        assertThat(printed.code()).isEqualTo("000000011");
        assertThat(printed.originTicketNumber()).isNull();
        assertThat(printed.traceability()).singleElement().satisfies(trace -> {
            assertThat(trace.documentNumber()).isEqualTo("000000011");
            assertThat(trace.documentType()).isNull();
            assertThat(trace.operation()).isEqualTo("IMPORTACION_VALE");
        });
        try (var pdf = Loader.loadPDF(Base64.getDecoder().decode(printed.renderedPdf().base64()))) {
            assertThat(new PDFTextStripper().getText(pdf)).contains("000000011", "Vale importado:")
                    .doesNotContain("Ticket", "SOURCE-LOCATOR", "ATENDIDO POR:", "TERMINAL:");
            assertBarcode(new PDFRenderer(pdf).renderImageWithDPI(0, 203));
        }
        assertBarcode(ImageIO.read(new ByteArrayInputStream(
                Base64.getDecoder().decode(printed.ticketRenderedImage().base64()))));
        assertThat(fixture.voucher.originTickets()).isEmpty();
        assertThat(fixture.voucher.balance()).isEqualByComparingTo("25.00");
        assertThat(fixture.voucher.status()).isEqualTo(VoucherStatus.ACTIVE);
    }

    @Test
    void voucherWithoutSnapshotStillCannotInventHistoricalPrintEvidence() {
        var fixture = fixture();
        assertThatThrownBy(() -> fixture.service.render(fixture.voucher))
                .isInstanceOf(IllegalStateException.class).hasMessage("voucher_print_snapshot_required");
        assertThat(fixture.voucher.printSnapshot()).isNull();
        assertThat(fixture.voucher.balance()).isEqualByComparingTo("25.00");
    }

    private static void assertBarcode(java.awt.image.BufferedImage image) throws Exception {
        assertBarcode(image, "000000011");
    }

    private static void assertBarcode(java.awt.image.BufferedImage image, String expectedCode) throws Exception {
        var result = new MultiFormatReader().decode(new BinaryBitmap(
                new HybridBinarizer(new BufferedImageLuminanceSource(image))),
                Map.of(DecodeHintType.POSSIBLE_FORMATS, List.of(BarcodeFormat.CODE_128),
                        DecodeHintType.TRY_HARDER, true));
        assertThat(result.getText()).isEqualTo(expectedCode).isNotEqualTo("001-000001");
        assertThat(result.getBarcodeFormat()).isEqualTo(BarcodeFormat.CODE_128);
    }

    private Fixture fixture() {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var address = Map.of("linea1", "Calle 1", "codigoPostal", "35001", "ciudad", "Las Palmas",
                "provincia", "Las Palmas", "pais", "ES");
        var company = new Company("B12345678", "EMPRESA SL", address);
        var store = new Store(company, "001", "Tienda", address, "hash", "Atlantic/Canary", "EUR", "es");
        var organization = mock(CurrentOrganization.class);
        when(organization.currentCompany()).thenReturn(company);
        when(organization.currentStore()).thenReturn(store);
        var compiler = new SafeJrxmlCompiler();
        var catalog = new BuiltInDocumentJrxmlCatalog(compiler);
        var snapshots = new VoucherPresentationSnapshotFactory(organization, null, null, null, null,
                mapper, null, catalog);
        var renderer = new InvoiceJasperRenderer(mock(DocumentTemplateRepository.class),
                new DocumentTemplateArtifactStorage(temporaryDirectory), compiler, mapper, catalog);
        var service = new VoucherPrintService(organization, snapshots, renderer, mapper);
        var time = Instant.parse("2020-01-02T10:00:00Z");
        var voucher = new Voucher(new VoucherFamily(company.getId(), store.getId(), "001", 1, time),
                store.getId(), "000000011", new BigDecimal("25.00"), List.of(), time, null);
        return new Fixture(mapper, catalog, voucher, service);
    }

    private record Fixture(ObjectMapper mapper, BuiltInDocumentJrxmlCatalog catalog,
            Voucher voucher, VoucherPrintService service) {}
}
