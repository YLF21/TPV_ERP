package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MigrationResolutionTemplateGeneratorTest {

    @TempDir
    Path temporaryDirectory;

    @Test void oldExplicitMarkerResolutionsRemainOptionalAndSourceBound() throws Exception {
        Path source = temporaryDirectory.resolve("legacy-markers.BHB");
        var first = MasterDataTestFixtures.customer("0001"); first.put("CIF", "-");
        var second = MasterDataTestFixtures.customer("0002"); second.put("CIF", "-");
        var supplier = MasterDataTestFixtures.supplier("0007"); supplier.put("CIF", "SUPPLIER-ID");
        MasterDataTestFixtures.createArchive(source, Map.of("cliente", List.of(first, second), "proveedor", List.of(supplier),
                "articulo", List.of(MasterDataTestFixtures.product("000001", "UNIQUE", "0007", "10"))));
        var generator = new MigrationResolutionTemplateGenerator();
        var current = generator.generate(source, "A".repeat(64));
        assertEquals(0, current.parties().size());
        var validator = new MigrationResolutionValidator(generator);
        assertEquals(0, validator.validate(source, "A".repeat(64), current).parties().size());
        var old = MigrationResolutionTemplateGenerator.legacyInventory().generate(source, "A".repeat(64));
        var resolved = old.parties().stream().map(party -> new MigrationResolutionTemplate.PartyConflict(
                party.token(), party.kind(), party.sourceId(), party.displayName(), party.currentDocumentNumber(),
                "NIF", "EXPLICIT-" + party.sourceId())).toList();
        var supplied = new MigrationResolutionTemplate(old.format(), old.sourceSha256(), old.generatedAt(), true,
                resolved, old.productIdentifiers(), old.vouchers());
        assertEquals(2, validator.validate(source, "A".repeat(64), supplied).parties().size());
    }

    @Test
    void generatesEditableConflictsBoundToTheExactSourceHash() throws Exception {
        Path archive = temporaryDirectory.resolve("sensitive-source.BHB");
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

        MigrationResolutionTemplate template = new MigrationResolutionTemplateGenerator()
                .generate(archive, "A".repeat(64));

        assertEquals(MigrationResolutionTemplate.FORMAT, template.format());
        assertEquals("A".repeat(64), template.sourceSha256());
        assertEquals(2, template.parties().size());
        assertEquals(1, template.productIdentifiers().size());
        assertEquals(2, template.productIdentifiers().getFirst().candidates().size());
        assertEquals(0, template.vouchers().size());
        assertNull(template.parties().getFirst().resolvedDocumentType());
        assertNull(template.productIdentifiers().getFirst().selectedOwnerSourceId());
    }

    @Test
    void desktopAndCliNeverRequireLocalizerResolutions() throws Exception {
        Path archive = temporaryDirectory.resolve("all-vouchers.BHB");
        Map<String, String> customer = MasterDataTestFixtures.customer("1"); customer.put("CIF", "CUSTOMER-ID");
        Map<String, String> supplier = MasterDataTestFixtures.supplier("7"); supplier.put("CIF", "SUPPLIER-ID");
        var active = voucher("1", "MIXED", "5.0000", "10");
        var mixedUsed = voucher("2", "mixed", "5.0000", "11"); mixedUsed.put("Usado", "1");
        var firstUsed = voucher("3", "USED", "7.0000", "12"); firstUsed.put("Usado", "1");
        var secondUsed = voucher("4", "used", "7.0000", "13"); secondUsed.put("Usado", "1");
        var tables = new LinkedHashMap<String, List<Map<String, String>>>();
        tables.put("cliente", List.of(customer)); tables.put("proveedor", List.of(supplier));
        tables.put("articulo", List.of(MasterDataTestFixtures.product("0001", "UNIQUE", "7", "10")));
        tables.put("vale", List.of(active, mixedUsed, firstUsed, secondUsed));
        MasterDataTestFixtures.createArchive(archive, tables);
        var previous = new MigrationResolutionTemplateGenerator().generate(archive, "A".repeat(64));
        assertEquals(0, previous.vouchers().size());
        var generator = new MigrationResolutionTemplateGenerator(true);
        var all = generator.generate(archive, "A".repeat(64));
        assertEquals(0, all.vouchers().size());
        assertEquals(0, new MigrationResolutionValidator(generator).validate(archive, "A".repeat(64), previous).vouchers().size());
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
}
