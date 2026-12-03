package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopPartyImportSafetyTest {
    @TempDir Path temporary;
    private final JsonMapper json=JsonMapper.builder().build();

    @Test void countryIssuesAreExplicitAndDoNotBlockUnrelatedCaseAndSpanishNameIsResolved() throws Exception {
        var first=party("1");first.put("Pais","España");
        var second=party("2");second.put("Pais","Unrecognized country text");
        try(var session=open(List.of(first,second))) {
            var plan=plan(session,false);
            var safety=DesktopPartyImportSafety.inspect(session,plan,null,DesktopPartyOmissions.inspect(session,plan));
            assertEquals("ES",safety.defaultCountry("cliente:1"));
            assertEquals(List.of(),safety.issuesForRows(List.of("cliente:1")));
            assertEquals(List.of("PARTY_ADDRESS_COUNTRY_UNRESOLVED"),safety.issuesForRows(List.of("cliente:2")));
            assertTrue(safety.rowIssues().containsKey("cliente:2"));
        }
    }

    @Test void deduplicatesOnlyCompleteEqualAddressTuplesAndRetainsDifferentContacts() throws Exception {
        for(boolean different:new boolean[]{false,true}) {
            var first=party("1");var second=party("2");
            first.put("Domicilio","Same street");second.put("Domicilio","Same street");
            if(different)second.put("Telefono","999");
            try(var session=open(List.of(first,second))) {
                var plan=plan(session,true);
                var safety=DesktopPartyImportSafety.inspect(session,plan,DesktopPartyReviews.inspect(session,plan),DesktopPartyOmissions.inspect(session,plan));
                safety.requireSafe();assertEquals(different?2:1,safety.addressCount("cliente:2"));
                var book=json.readTree(safety.addressesJson("cliente:2",UUID.randomUUID(),UUID.randomUUID()));
                assertEquals("Same street",book.get(0).path("address").path("address").asText());
                if(different)assertEquals("999",book.get(0).path("phone").asText());
            }
        }
    }

    @Test void membershipCardsCannotBeLostOrSharedAcrossDifferentDestinationIdentities() throws Exception {
        for(boolean grouped:new boolean[]{false,true}) {
            var first=party("1");var second=party("2");
            first.put("TarjetaSocioID","CARD-A");second.put("TarjetaSocioID",grouped?"CARD-B":"CARD-A");
            try(var session=open(List.of(first,second))) {
                var plan=plan(session,grouped);
                var safety=DesktopPartyImportSafety.inspect(session,plan,grouped?DesktopPartyReviews.inspect(session,plan):null,DesktopPartyOmissions.inspect(session,plan));
                String code=grouped?"PARTY_REVIEW_MEMBERSHIP_CONFLICT":"PARTY_MEMBERSHIP_CARD_COLLISION";
                assertTrue(safety.issues().contains(code));
                assertTrue(safety.issuesForRows(List.of("cliente:1")).contains(code));
                assertTrue(safety.issuesForRows(List.of("cliente:2")).contains(code));
            }
        }
    }

    @Test void optionalCountryChangesOnlyEmptyCustomerPrimaryAndKeepsMergedSecondaryAndSupplier() throws Exception {
        var mergedSecondary=party("1");mergedSecondary.put("Pais","Francia");
        var mergedPrimary=party("2");
        var existing=party("3");existing.put("CountryID","PT");
        var omitted=party("4");omitted.put("CIF","");
        var supplier=new LinkedHashMap<>(MasterDataTestFixtures.supplier("5"));
        try(var session=open(Map.of("cliente",List.of(mergedSecondary,mergedPrimary,existing,omitted),
                "proveedor",List.of(supplier)))) {
            ObjectNode plan=(ObjectNode)plan(session,true);
            plan.withObject("conversions").put("customerDefaultCountry","ES");
            plan.set("sourceOnlyParties",json.readTree("{\"cliente\":[4]}"));
            var reviews=DesktopPartyReviews.inspect(session,plan);
            var safety=DesktopPartyImportSafety.inspect(session,plan,reviews,DesktopPartyOmissions.inspect(session,plan));
            safety.requireSafe();
            assertEquals(1,safety.customerDefaultCountryAssignments());
            assertEquals("ES",safety.customerCountry("cliente:2"));
            assertEquals("PT",safety.customerCountry("cliente:3"));
            assertNull(safety.defaultCountry("proveedor:1"));
            assertNull(safety.primary("cliente","4"));
            var book=json.readTree(safety.addressesJson("cliente:2",UUID.randomUUID(),UUID.randomUUID()));
            assertEquals("ES",book.get(0).path("address").path("country").asText());
            assertEquals("FR",book.get(1).path("address").path("country").asText());
            assertEquals(2,book.size());
            assertEquals("PT",json.readTree(safety.addressesJson("cliente:3",UUID.randomUUID(),UUID.randomUUID()))
                    .get(0).path("address").path("country").asText());
            assertTrue(safety.addressesJson("proveedor:1",UUID.randomUUID(),UUID.randomUUID()).contains("\"country\":null"));
        }
    }

    @Test void missingChoiceIsNoOpAndCountryMustBeValidIsoAlpha2() throws Exception {
        try(var session=open(List.of(party("1")))) {
            ObjectNode plan=(ObjectNode)plan(session,false);
            String noChoiceHash=session.planSha256(plan);
            var original=DesktopPartyImportSafety.inspect(session,plan,null,DesktopPartyOmissions.inspect(session,plan));
            assertNull(original.customerCountry("cliente:1"));
            assertEquals(0,original.customerDefaultCountryAssignments());
            for(String value:List.of("", "ES")) {
                plan.withObject("conversions").put("customerDefaultCountry",value);
                session.planSha256(plan);
            }
            assertNotEquals(noChoiceHash,session.planSha256(plan));
            for(String value:List.of("es","XX","ESP"," ES ")) {
                plan.withObject("conversions").put("customerDefaultCountry",value);
                var invalid=assertThrows(IllegalArgumentException.class,()->session.planSha256(plan));
                assertEquals("PLAN_CUSTOMER_DEFAULT_COUNTRY_INVALID",invalid.getMessage());
            }
            plan.withObject("conversions").putNull("customerDefaultCountry");
            session.planSha256(plan);
        }
    }

    private DesktopMigrationSession open(List<Map<String,String>> customers) throws Exception {
        return open(Map.of("cliente",customers));
    }
    private DesktopMigrationSession open(Map<String,List<Map<String,String>>> tables) throws Exception {
        Path archive=temporary.resolve(UUID.randomUUID()+".BHB");
        MasterDataTestFixtures.createArchive(archive,tables);
        var session=new DesktopMigrationSession();session.open(archive);return session;
    }
    private JsonNode plan(DesktopMigrationSession session,boolean grouped) throws Exception {
        return json.readTree("""
                {"version":1,"sourceSha256":"%s","rules":[],"partyReviews":%s}
                """.formatted(session.sourceSha256(),grouped?"""
                [{"members":["cliente:1","cliente:2"],"primary":"cliente:2","legalName":"Reviewed customer","documentType":"OTRO","documentNumber":"REVIEWED"}]
                """:"[]"));
    }
    private static Map<String,String> party(String id) {
        var row=new LinkedHashMap<>(MasterDataTestFixtures.customer(id));row.put("CIF","SAME");return row;
    }
}
