package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.tpverp.tools.migration.resolution.MigrationResolutionSealService;
import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import com.tpverp.tools.migration.resolution.SealedMigrationResolution;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class MigrationResolutionValidatorTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void validatesEveryDecisionAndProducesAVerifiableHmacSeal() throws Exception {
        Fixture fixture = fixture();
        MigrationResolutionTemplate resolved = resolve(fixture.template());

        MigrationResolutionTemplate validated = fixture.validator().validate(
                fixture.archive(), "A".repeat(64), resolved);
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        var seals = new MigrationResolutionSealService(JsonMapper.builder().build(), key);
        var sealed = seals.seal(validated);

        assertThat(sealed.sourceSha256()).isEqualTo("A".repeat(64));
        assertThat(seals.verify(sealed)).isTrue();
        assertThat(validated.parties())
                .allMatch(party -> party.resolvedDocumentNumber().startsWith("DOC-"));
        assertThat(validated.productIdentifiers().getFirst().selectedOwnerSourceId())
                .isNull();
        assertThat(validated.vouchers()).isEmpty();
    }

    @Test
    void rejectsLegacyBarcodeOwnerDecisionsInsteadOfDroppingIdentifiers() throws Exception {
        Fixture fixture = fixture();
        MigrationResolutionTemplate resolved = resolve(fixture.template());
        var product = resolved.productIdentifiers().getFirst();
        var legacy = new MigrationResolutionTemplate(resolved.format(), resolved.sourceSha256(), resolved.generatedAt(), true,
                resolved.parties(), List.of(new MigrationResolutionTemplate.ProductIdentifierConflict(
                        product.token(), product.identifier(), product.candidates(), "000001")), resolved.vouchers());
        assertThatThrownBy(() -> fixture.validator().validate(fixture.archive(), "A".repeat(64), legacy))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("RESOLUTION_PRODUCT_OWNER_UNSUPPORTED");

        // Exercise the public CLI route with the real validator, not just a mocked failure.
        var analyze = mock(com.tpverp.tools.migration.application.AnalyzeBackupUseCase.class);
        var analysis = mock(MigrationAnalysisReport.class);
        when(analysis.sha256()).thenReturn("A".repeat(64));
        when(analyze.execute(fixture.archive())).thenReturn(analysis);
        var reader = mock(com.tpverp.tools.migration.resolution.MigrationResolutionFileReader.class);
        Path templatePath = temporaryDirectory.resolve("legacy-owner.json");
        when(reader.readTemplate(fixture.archive(), templatePath)).thenReturn(legacy);
        var seals = mock(MigrationResolutionSealService.class);
        var seal = new com.tpverp.tools.migration.application.SealMigrationResolutionUseCase(analyze, reader, fixture.validator(), seals);
        var executor = new com.tpverp.tools.migration.cli.MigrationCommandExecutor(analyze, null, null,
                new com.tpverp.tools.migration.report.SafeReportWriter(JsonMapper.builder().build()), null, seal);
        var output = new java.io.ByteArrayOutputStream();
        var error = new java.io.ByteArrayOutputStream();
        Path sealedPath = temporaryDirectory.resolve("sealed.json");
        int exit = executor.execute(new String[] {"sellar-resolucion", fixture.archive().toString(),
                "--resolucion", templatePath.toString(), "--output", sealedPath.toString()},
                new java.io.PrintStream(output), new java.io.PrintStream(error));
        assertThat(exit).isEqualTo(8);
        assertThat(output.size()).isZero();
        assertThat(java.nio.file.Files.exists(sealedPath)).isFalse();
        verifyNoInteractions(seals);
    }

    @Test
    void rejectsTamperingAndDuplicateTechnicianValues() throws Exception {
        Fixture fixture = fixture();
        MigrationResolutionTemplate resolved = resolve(fixture.template());
        var parties = new java.util.ArrayList<>(resolved.parties());
        var first = parties.getFirst();
        var second = parties.get(1);
        parties.set(1, new MigrationResolutionTemplate.PartyConflict(
                second.token(), second.kind(), second.sourceId(), second.displayName(),
                second.currentDocumentNumber(), second.resolvedDocumentType(),
                first.resolvedDocumentNumber()));
        var duplicated = new MigrationResolutionTemplate(
                resolved.format(), resolved.sourceSha256(), resolved.generatedAt(), true,
                parties, resolved.productIdentifiers(), resolved.vouchers());

        assertThatThrownBy(() -> fixture.validator().validate(
                fixture.archive(), "A".repeat(64), duplicated))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RESOLUTION_DOCUMENT_NOT_UNIQUE");

        var product = resolved.productIdentifiers().getFirst();
        var tamperedProduct = new MigrationResolutionTemplate.ProductIdentifierConflict(
                product.token(), "TAMPERED", product.candidates(), product.selectedOwnerSourceId());
        var tampered = new MigrationResolutionTemplate(
                resolved.format(), resolved.sourceSha256(), resolved.generatedAt(), true,
                resolved.parties(), List.of(tamperedProduct), resolved.vouchers());
        assertThatThrownBy(() -> fixture.validator().validate(
                fixture.archive(), "A".repeat(64), tampered))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RESOLUTION_PRODUCT_TAMPERED");
    }

    @Test void cliValidatorRejectsVoucherOwnersAndReplacementLocalizers() throws Exception {
        Fixture fixture = fixture(); var resolved = resolve(fixture.template());
        for (boolean owner : new boolean[] {true, false}) {
            var candidate = new MigrationResolutionTemplate.VoucherCandidate("1", "5.00", "2020-02-29", "Ticket", "1", owner ? null : "NEW");
            var legacy = new MigrationResolutionTemplate(resolved.format(), resolved.sourceSha256(), resolved.generatedAt(), true,
                    resolved.parties(), resolved.productIdentifiers(), List.of(new MigrationResolutionTemplate.VoucherConflict(
                    "legacy", "shared", List.of(candidate), owner ? "1" : null)));
            assertThatThrownBy(() -> fixture.validator().validate(fixture.archive(), "A".repeat(64), legacy))
                    .hasMessage("RESOLUTION_VOUCHER_POLICY_INCOMPATIBLE");
        }
    }

    @Test
    void rejectsMissingShortAndTamperedSealKeys() throws Exception {
        Fixture fixture = fixture();
        MigrationResolutionTemplate resolved = fixture.validator().validate(
                fixture.archive(), "A".repeat(64), resolve(fixture.template()));
        var mapper = JsonMapper.builder().build();

        assertThatThrownBy(() -> new MigrationResolutionSealService(mapper, "")
                .seal(resolved))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("RESOLUTION_SEAL_FAILED")
                .hasRootCauseMessage("RESOLUTION_SEAL_KEY_REQUIRED");
        assertThatThrownBy(() -> new MigrationResolutionSealService(
                mapper, Base64.getEncoder().encodeToString(new byte[31])).seal(resolved))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("RESOLUTION_SEAL_FAILED")
                .hasRootCauseMessage("RESOLUTION_SEAL_KEY_TOO_SHORT");

        var seals = new MigrationResolutionSealService(
                mapper, Base64.getEncoder().encodeToString(new byte[32]));
        var valid = seals.seal(resolved);
        var tampered = new SealedMigrationResolution(
                valid.format(), valid.sourceSha256(), valid.sealedAt(), valid.sensitive(),
                valid.resolution(), "F".repeat(64));
        assertThat(seals.verify(tampered)).isFalse();
    }

    @Test
    void allowsCustomerDniButRejectsSupplierDni() throws Exception {
        Fixture fixture = fixture();
        MigrationResolutionTemplate resolved = resolve(fixture.template());
        var customersDni = resolved.parties().stream().map(party -> new MigrationResolutionTemplate.PartyConflict(
                party.token(), party.kind(), party.sourceId(), party.displayName(), party.currentDocumentNumber(),
                party.kind() == MigrationResolutionTemplate.PartyKind.CUSTOMER ? "dni" : party.resolvedDocumentType(),
                party.resolvedDocumentNumber())).toList();
        var customerTemplate = new MigrationResolutionTemplate(resolved.format(), resolved.sourceSha256(), resolved.generatedAt(), true,
                customersDni, resolved.productIdentifiers(), resolved.vouchers());
        assertThat(fixture.validator().validate(fixture.archive(), "A".repeat(64), customerTemplate).parties())
                .filteredOn(party -> party.kind() == MigrationResolutionTemplate.PartyKind.CUSTOMER)
                .allMatch(party -> party.resolvedDocumentType().equals("DNI"));
        var allDni = customersDni.stream().map(party -> new MigrationResolutionTemplate.PartyConflict(party.token(), party.kind(),
                party.sourceId(), party.displayName(), party.currentDocumentNumber(), "DNI", party.resolvedDocumentNumber())).toList();
        var invalid = new MigrationResolutionTemplate(resolved.format(), resolved.sourceSha256(), resolved.generatedAt(), true,
                allDni, resolved.productIdentifiers(), resolved.vouchers());
        assertThatThrownBy(() -> fixture.validator().validate(fixture.archive(), "A".repeat(64), invalid))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("RESOLUTION_DOCUMENT_TYPE_INVALID");
    }

    private Fixture fixture() throws Exception {
        Path archive = temporaryDirectory.resolve("source.BHB");
        Map<String, String> customerOne = MasterDataTestFixtures.customer("0001");
        Map<String, String> customerTwo = MasterDataTestFixtures.customer("0002");
        customerOne.put("CIF", "SHARED-DOCUMENT");
        customerTwo.put("CIF", "shared-document");
        var tables = new LinkedHashMap<String, List<Map<String, String>>>();
        tables.put("cliente", List.of(customerOne, customerTwo));
        tables.put("proveedor", List.of(MasterDataTestFixtures.supplier("0007")));
        tables.put("articulo", List.of(
                MasterDataTestFixtures.product("000001", "SHARED-CODE", "0007", "10"),
                MasterDataTestFixtures.product("000002", "shared-code", "0007", "10")));
        tables.put("vale", List.of(
                voucher("1", "SHARED-VOUCHER", "5.0000", "10"),
                voucher("2", "shared-voucher", "7.0000", "11")));
        MasterDataTestFixtures.createArchive(archive, tables);
        var generator = MigrationResolutionTemplateGenerator.legacyInventory();
        return new Fixture(
                archive,
                generator.generate(archive, "A".repeat(64)),
                new MigrationResolutionValidator(generator));
    }

    private static MigrationResolutionTemplate resolve(MigrationResolutionTemplate template) {
        var parties = new java.util.ArrayList<MigrationResolutionTemplate.PartyConflict>();
        int sequence = 1;
        for (var party : template.parties()) {
            parties.add(new MigrationResolutionTemplate.PartyConflict(
                    party.token(), party.kind(), party.sourceId(), party.displayName(),
                    party.currentDocumentNumber(), "OTRO", "DOC-" + sequence++));
        }
        var product = template.productIdentifiers().getFirst();
        var products = List.of(new MigrationResolutionTemplate.ProductIdentifierConflict(
                product.token(), product.identifier(), product.candidates(), null));
        return new MigrationResolutionTemplate(
                template.format(), template.sourceSha256(), template.generatedAt(), true,
                parties, products, List.of());
    }

    private static Map<String, String> voucher(
            String id, String localizer, String amount, String originId) {
        var values = new LinkedHashMap<String, String>();
        values.put("DocumentoNo", id);
        values.put("Importe", amount);
        values.put("Usado", "0");
        values.put("Caducado", "0");
        values.put("Localizador", localizer);
        values.put("Fecha", "2026-08-20");
        values.put("DocumentoOrigenTipo", "Ticket");
        values.put("DocumentoOrigenNo", originId);
        return values;
    }

    private record Fixture(
            Path archive,
            MigrationResolutionTemplate template,
            MigrationResolutionValidator validator) {
    }
}
