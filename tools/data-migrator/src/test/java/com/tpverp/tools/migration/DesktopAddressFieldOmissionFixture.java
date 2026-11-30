package com.tpverp.tools.migration;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** One synthetic source/plan contract reused by the motor and real PostgreSQL tests. */
final class DesktopAddressFieldOmissionFixture {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String POSTAL = "PLAYA DEL CURA 35138";

    static Path archive(Path path) throws Exception {
        var customers = new ArrayList<Map<String,String>>();
        customers.add(party("232", "ESPA", "35138"));
        customers.add(party("307", "ESPANA", "35139"));
        customers.add(party("372", "ES", POSTAL));
        customers.add(party("400", "ES", "35140"));
        var tables = new LinkedHashMap<String,List<Map<String,String>>>();
        for (String table : List.of("punto", "stock", "ivatipo", "almacen", "articuloclase", "articulo", "vale")) tables.put(table, List.of());
        tables.put("cliente", customers);
        tables.put("proveedor", List.of(party("500", "ESPANA", POSTAL)));
        tables.put("clientesucursal", List.of(branch("232", "ESPA", POSTAL), branch("400", "ES", "35141")));
        tables.put("proveedorsucursal", List.of(branch("500", "ESPANA", POSTAL)));
        var schema = new StringBuilder("<Root><DBVersion>3.30</DBVersion>");
        var entries = new LinkedHashMap<String,String>();
        tables.forEach((table, rows) -> {
            var columns = rows.isEmpty() ? List.of("Name") : rows.getFirst().keySet().stream().sorted().toList();
            schema.append("<Table Name=\"").append(table).append("\" CreateSQL=\"CREATE TABLE ").append(table).append(" (")
                    .append(String.join(",", columns.stream().map(column -> column + " varchar(255)").toList())).append(")\"/>");
            var data = new StringBuilder();
            rows.forEach(row -> data.append(String.join(",", columns.stream().map(row::get).toList())).append("\r\n"));
            entries.put(table + ".dat", data.toString());
        });
        entries.put("STRU.XML", schema.append("</Root>").toString());
        try (var output = new org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(path.toFile())) {
            for (var entry : entries.entrySet()) {
                byte[] bytes = entry.getValue().getBytes(StandardCharsets.UTF_8);
                var item = new org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry();
                item.setName(entry.getKey()); item.setSize(bytes.length);
                output.putArchiveEntry(item); output.write(bytes); output.closeArchiveEntry();
            }
        }
        return path;
    }

    static ObjectNode plan(DesktopMigrationSession session, boolean omissions, boolean merge) {
        ObjectNode plan = JSON.createObjectNode().put("version",1).put("sourceSha256",session.sourceSha256());
        var rules = plan.putArray("rules");
        rules.addObject().put("id","cliente-fiscal").put("type","FIELD_MAPPING").put("table","cliente")
                .put("targetField","targetDocumentType").put("sourceField","EmpresaID")
                .putObject("mapping").put("232","OTRO").put("307","OTRO").put("372","OTRO").put("400","CIF");
        rules.addObject().put("id","proveedor-fiscal").put("type","FIELD_MAPPING").put("table","proveedor")
                .put("targetField","targetDocumentType").put("constantValue","OTRO");
        if (omissions) {
            rules.add(rule("cliente:1","targetCountry","Pais","ESPA"));
            rules.add(rule("cliente:2","targetCountry","Pais","ESPANA"));
            rules.add(rule("cliente:3","targetPostalCode","CodigoPostal",POSTAL));
            for (String row : List.of("proveedor:1", "clientesucursal:1", "proveedorsucursal:1")) {
                rules.add(rule(row,"targetCountry","Pais",row.startsWith("clientesucursal") ? "ESPA" : "ESPANA"));
                rules.add(rule(row,"targetPostalCode","CodigoPostal",POSTAL));
            }
        }
        if (merge) plan.putArray("partyReviews").addObject().put("primary","cliente:4").put("mergeIntoExisting",true)
                .put("legalName","Primary 400").put("documentType","CIF").put("documentNumber","B00000000")
                .putArray("members").add("cliente:1").add("cliente:4");
        // Deliberately cross the same serialization boundary as saved/reloaded technician plans.
        return (ObjectNode) JSON.readTree(JSON.writeValueAsBytes(plan));
    }

    static ObjectNode rule(String row, String target, String field, String expected) {
        var rule = JSON.createObjectNode().put("id",row+"-"+target).put("type",DesktopAddressFieldOmission.TYPE)
                .put("table",row.split(":")[0]).put("targetField",target).put("sourceField",field).put("expectedValue",expected);
        rule.putObject("selection").putArray("rowIds").add(row);
        return rule;
    }

    static Map<String,String> party(String id, String country, String postal) {
        var row = new LinkedHashMap<>(MasterDataTestFixtures.customer(id));
        row.put("CIF",id.equals("400") ? "B00000000" : "SOURCE-"+id); row.put("NombreES","Primary "+id); row.put("Domicilio","Street "+id);
        row.put("Pais",country.length()>2 ? country : ""); row.put("CountryID",country.length()==2 ? country : "");
        row.put("CodigoPostal",postal); row.put("Observacion","Existing note "+id);
        row.put("Telefono","922"+id); row.put("Email","party"+id+"@example.test");
        return row;
    }

    private static Map<String,String> branch(String id, String country, String postal) {
        var row=party(id,country,postal); row.put("SucursalID","B"+id); row.put("Domicilio","Branch "+id); return row;
    }
}
