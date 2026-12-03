package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopAddressFieldOmissionFixture.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class DesktopAddressFieldOmissionTest {
    @TempDir Path temporary;

    @Test void sameReloadedPlanExposesNullPreviewAuditableWarningsAndDoesNotOmitRows() throws Exception {
        try(var session=new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve("source.BHB")));
            var original=plan(session,false,false);
            JsonNode blocked=JSON.valueToTree(session.simulate(original,null));
            assertFalse(blocked.path("accepted").asBoolean());
            assertTrue(blocked.path("issues").toString().contains("PARTY_ADDRESS_COUNTRY_UNRESOLVED"));
            assertTrue(blocked.path("issues").toString().contains("PARTY_ADDRESS_VALUE_TOO_LONG"));
            var selected=plan(session,true,false);
            JsonNode simulation=JSON.valueToTree(session.simulate(selected,null));
            assertTrue(simulation.path("accepted").asBoolean(),simulation.toString());
            JsonNode warning=java.util.stream.StreamSupport.stream(simulation.path("issues").spliterator(),false)
                    .filter(issue->issue.path("code").asText().equals(DesktopAddressFieldOmission.WARNING)).findFirst().orElseThrow();
            assertEquals("WARNING",warning.path("severity").asText()); assertEquals(9,warning.path("count").asInt());
            assertEquals(9,warning.path("locations").size());
            assertFalse(simulation.has("sourceOnlyParties"));
            assertNotEquals(session.planSha256(original),simulation.path("planSha256").asText());
            JsonNode rows=JSON.valueToTree(session.dispatch("ROWS",JSON.valueToTree(Map.of("table","cliente","plan",selected)))).path("rows");
            assertEquals(4,rows.size());
            assertTrue(rows.get(0).path("result").has("targetCountry")); assertTrue(rows.get(0).path("result").path("targetCountry").isNull());
            assertEquals("ESPA",rows.get(0).path("source").path("Pais").asText());
            assertEquals("ESPA",rows.get(0).path("addressFieldOmissionCandidates").get(0).path("expectedValue").asText());
            assertTrue(rows.get(2).path("result").path("targetPostalCode").isNull());
            assertTrue(java.util.stream.StreamSupport.stream(rows.get(2).path("changes").spliterator(),false)
                    .anyMatch(change->change.path("field").asText().equals("targetPostalCode") && change.path("before").asText().equals(POSTAL) && change.path("after").isNull()));
            assertTrue(rows.get(3).path("addressFieldOmissionCandidates").isEmpty());
            var safety=DesktopPartyImportSafety.inspect(session,selected,null,DesktopPartyOmissions.inspect(session,selected));
            safety.requireSafe(); assertNull(safety.defaultCountry("cliente:1"));
            assertFalse(safety.defaultNotes("cliente:1").contains("ESPA"));
            assertEquals(2,safety.addressCount("cliente:1"));
        }
    }

    @Test void preservesOtherAddressesAndDefaultInMergedParty() throws Exception {
        try(var session=new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve("source.BHB")));
            var selected=plan(session,true,true);
            var safety=DesktopPartyImportSafety.inspect(session,selected,DesktopPartyReviews.inspect(session,selected),DesktopPartyOmissions.inspect(session,selected));
            safety.requireSafe(); assertEquals("ES",safety.defaultCountry("cliente:4"));
            var addresses=JSON.readTree(safety.addressesJson("cliente:4",UUID.randomUUID(),UUID.randomUUID()));
            assertEquals(4,addresses.size());
            assertEquals("35140",addresses.get(0).path("address").path("postalCode").asText());
            assertEquals("Street 400",addresses.get(0).path("address").path("address").asText());
            assertTrue(addresses.get(1).path("address").path("country").isNull());
            assertFalse(addresses.toString().contains("ESPA"));
        }
    }

    @Test void chosenCountryFillsOmittedCustomerFiscalCountryButNotSupplierOrSecondaryAddresses() throws Exception {
        try(var session=new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve("country-choice.BHB")));
            var selected=plan(session,true,false);
            selected.withObject("conversions").put("customerDefaultCountry","ES");
            JsonNode simulation=JSON.valueToTree(session.simulate(selected,null));
            assertEquals(2,simulation.at("/counts/customerDefaultCountryApplied").asInt());
            assertEquals("ES",simulation.at("/conversionImpacts/customerDefaultCountry/country").asText());
            assertEquals(2,simulation.at("/conversionImpacts/customerDefaultCountry/customers").asInt());
            assertTrue(simulation.path("accepted").asBoolean(),simulation.toString());
            var safety=DesktopPartyImportSafety.inspect(session,selected,null,DesktopPartyOmissions.inspect(session,selected));
            safety.requireSafe();
            for(String owner:List.of("cliente:1","cliente:2")) {
                assertNull(safety.defaultCountry(owner)); // Source evidence remains omitted, not rewritten.
                assertEquals("ES",safety.customerCountry(owner));
                var addresses=JSON.readTree(safety.addressesJson(owner,UUID.randomUUID(),UUID.randomUUID()));
                assertEquals("ES",addresses.get(0).path("address").path("country").asText());
                for(int i=1;i<addresses.size();i++) assertTrue(addresses.get(i).path("address").path("country").isNull());
            }
            assertEquals("ES",safety.customerCountry("cliente:3"));
            assertEquals("ES",safety.customerCountry("cliente:4"));
            assertNull(safety.defaultCountry("proveedor:1"));
            assertTrue(JSON.readTree(safety.addressesJson("proveedor:1",UUID.randomUUID(),UUID.randomUUID()))
                    .get(0).path("address").path("country").isNull());
        }
    }

    @Test void chosenCountryDoesNotConcealUnresolvedSourceCountry() throws Exception {
        try(var session=new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve("unresolved-country.BHB")));
            var selected=plan(session,false,false);
            selected.withObject("conversions").put("customerDefaultCountry","ES");
            JsonNode simulation=JSON.valueToTree(session.simulate(selected,null));
            assertFalse(simulation.path("accepted").asBoolean());
            assertTrue(simulation.path("issues").toString().contains("PARTY_ADDRESS_COUNTRY_UNRESOLVED"));
            assertEquals(0,simulation.at("/counts/customerDefaultCountryApplied").asInt());
        }
    }

    @Test void rejectsChangedSourceMissingRowsAndBroadOrWrongFieldRules() throws Exception {
        try(var session=new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve("source.BHB")));
            var selected=plan(session,true,false);
            ((ObjectNode)selected.path("rules").get(2)).put("expectedValue","CHANGED");
            JsonNode simulation=JSON.valueToTree(session.simulate(selected,null));
            assertFalse(simulation.path("accepted").asBoolean());
            assertTrue(simulation.path("issues").toString().contains("ADDRESS_OMISSION_SOURCE_CHANGED"));
            assertThrows(IllegalArgumentException.class,()->DesktopPartyImportSafety.inspect(session,selected,null,DesktopPartyOmissions.inspect(session,selected)).requireSafe());
            var missing=plan(session,true,false);
            ((ArrayNode)missing.path("rules")).add(rule("cliente:999","targetCountry","Pais","ESPA"));
            assertTrue(JSON.valueToTree(session.simulate(missing,null)).path("issues").toString().contains("ADDRESS_OMISSION_ROW_MISSING"));
            for(String mutation:List.of("selection","field","table","extra")) {
                var invalid=plan(session,true,false); var rule=(ObjectNode)invalid.path("rules").get(2);
                switch(mutation) {
                    case "selection" -> rule.remove("selection");
                    case "field" -> rule.put("targetField","targetAddress");
                    case "table" -> rule.put("table","articulo");
                    case "extra" -> rule.put("constantValue","");
                }
                assertThrows(IllegalArgumentException.class,()->session.planSha256(invalid));
            }
        }
    }

    @Test void rejectsValuesThatFitResolvedCountryWrongFallbackAndOverlappingMappings() {
        for(String country:List.of("ES","España","Spain","😀")) {
            var source=party("1",country,"35138");
            var field=DesktopAddressFieldOmission.sourceField(source,"targetCountry");
            var preview=apply(source,rule("cliente:1","targetCountry",field,source.get(field)));
            assertTrue(preview.issues().stream().anyMatch(issue->"ADDRESS_OMISSION_VALUE_FITS".equals(issue.code())),country);
            assertTrue(DesktopAddressFieldOmission.candidates(preview).isEmpty());
        }
        var source=party("1","ESPA","😀".repeat(16));
        assertTrue(apply(source,rule("cliente:1","targetPostalCode","CodigoPostal",source.get("CodigoPostal"))).issues()
                .stream().anyMatch(issue->"ADDRESS_OMISSION_VALUE_FITS".equals(issue.code())));
        source.put("CountryID","ES");
        assertTrue(apply(source,rule("cliente:1","targetCountry","Pais","ESPA")).issues().stream().anyMatch(issue->"ADDRESS_OMISSION_SOURCE_CHANGED".equals(issue.code())));
        source=party("1","ESPA",POSTAL); source.put("targetCountry","PT");
        assertTrue(apply(source,rule("cliente:1","targetCountry","Pais","ESPA")).issues().stream().anyMatch(issue->"ADDRESS_OMISSION_MAPPING_CONFLICT".equals(issue.code())));
    }

    @Test void countryOnlyAddressRetainsEntryWithExplicitNullAndNeverDefaultsOrCopiesToNotes() throws Exception {
        var source=new LinkedHashMap<String,String>(); source.put("EmpresaID","1"); source.put("Pais","ESPA"); source.put("CountryID","");
        Path path=temporary.resolve("country-only.BHB"); MasterDataTestFixtures.createArchive(path,Map.of("cliente",List.of(source)));
        try(var session=new DesktopMigrationSession()) {
            session.open(path);
            ObjectNode selected=JSON.createObjectNode().put("version",1).put("sourceSha256",session.sourceSha256());
            selected.putArray("rules").add(rule("cliente:1","targetCountry","Pais","ESPA"));
            var safety=DesktopPartyImportSafety.inspect(session,selected,null,DesktopPartyOmissions.inspect(session,selected));
            safety.requireSafe(); var addresses=JSON.readTree(safety.addressesJson("cliente:1",UUID.randomUUID(),UUID.randomUUID()));
            assertEquals(1,addresses.size()); assertTrue(addresses.get(0).path("address").path("country").isNull());
            assertTrue(addresses.get(0).path("notes").isNull());
            var previews=new ArrayList<DesktopMigrationTransform.Preview>();session.forEachTable("cliente",selected,previews::add);
            assertTrue(previews.get(0).issues().stream().anyMatch(issue->DesktopAddressFieldOmission.WARNING.equals(issue.code())));
            selected.putObject("sourceOnlyParties").putArray("cliente").add(1);
            assertTrue(DesktopPartyImportSafety.inspect(session,selected,null,DesktopPartyOmissions.inspect(session,selected))
                    .issues().contains("ADDRESS_OMISSION_ROW_EXCLUDED"));
        }
    }

    @Test void partialOmissionCannotClearAnotherBlockerOrHideAnExcludedRow() throws Exception {
        try(var session=new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve("source.BHB")));
            var partial=plan(session,true,false);
            ((ArrayNode)partial.path("rules")).remove(8); // Still invalid branch postal code.
            var simulation=JSON.valueToTree(session.simulate(partial,null));
            assertFalse(simulation.path("accepted").asBoolean());
            assertTrue(simulation.path("issues").toString().contains("PARTY_ADDRESS_VALUE_TOO_LONG"));
            var excluded=plan(session,true,false); excluded.putObject("sourceOnlyParties").putArray("cliente").add(1);
            assertEquals("PLAN_SOURCE_ONLY_PARTY_DOCUMENT_PRESENT",assertThrows(IllegalArgumentException.class,()->session.simulate(excluded,null)).getMessage());
            var changedHash=plan(session,true,false).put("sourceSha256","0".repeat(64));
            assertThrows(IllegalArgumentException.class,()->session.planSha256(changedHash));
        }
    }

    @Test void rejectsOverlappingMappingsAndMultipleRowsAndPreservesUnrelatedLengthChecks() throws Exception {
        try(var session=new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve("source.BHB")));
            for(boolean first:new boolean[]{false,true}) {
                var selected=plan(session,true,false);
                var rules=(ArrayNode)selected.path("rules");
                var mapping=JSON.createObjectNode().put("id","mapped-country").put("type","FIELD_MAPPING").put("table","cliente")
                        .put("targetField","targetCountry").put("constantValue","PT");
                mapping.putObject("selection").putArray("rowIds").add("cliente:1");
                if(first) rules.insert(0,mapping); else rules.add(mapping);
                assertFalse(JSON.valueToTree(session.simulate(selected,null)).path("accepted").asBoolean());
                assertThrows(IllegalArgumentException.class,()->DesktopPartyImportSafety.inspect(session,selected,null,DesktopPartyOmissions.inspect(session,selected)).requireSafe());
            }
            var broad=plan(session,true,false);
            ((ArrayNode)broad.path("rules").get(2).path("selection").path("rowIds")).add("cliente:2");
            assertThrows(IllegalArgumentException.class,()->session.planSha256(broad));
            var unrelated=plan(session,true,false);
            ((ArrayNode)unrelated.path("rules")).addObject().put("id","long-city").put("type","FIELD_MAPPING").put("table","cliente")
                    .put("targetField","targetCity").put("constantValue","x".repeat(129));
            assertFalse(JSON.valueToTree(session.simulate(unrelated,null)).path("accepted").asBoolean());
        }
    }

    private DesktopMigrationTransform.Preview apply(Map<String,String> source,JsonNode rule) {
        return new DesktopMigrationTransform().apply("cliente","cliente:1",source,JSON.valueToTree(Map.of("rules",List.of(rule))));
    }
}
