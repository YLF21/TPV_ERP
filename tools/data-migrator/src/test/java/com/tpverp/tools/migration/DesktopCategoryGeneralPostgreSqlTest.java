package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DesktopCategoryGeneralPostgreSqlTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void adoptsOnlyUniqueActiveRootGeneralAndKeepsNativeIdentityAndProductAssociation() throws Exception {
        var root = category("10", "General", "0");
        try (var fixture = importCategories("single", List.of(root), List.of(product("P1", "10")))) {
            Connection c = fixture.connection;
            UUID store = fixture.store;
            assertEquals(1, scalar(c, "select count(*) from familia where tienda_id='" + store + "'"));
            assertEquals(1, scalar(c, "select count(*) from familia where id='" + store + "' and nombre='GENERAL' and family_id='GENERAL' and family_code='000' and predeterminada"));
            assertEquals(1, scalar(c, "select count(*) from migracion_correspondencia where entidad_destino='FAMILIA' and identificador_origen='10' and identificador_destino='" + store + "'"));
            assertEquals(0, scalar(c, "select count(*) from subfamilia"));
            assertEquals(1, scalar(c, "select count(*) from producto where familia_id='" + store + "' and nombre='Product'"));
            assertEquals(1, scalar(c, "select count(*) from migracion_correspondencia where entidad_destino='PRODUCTO'"));
        }
    }

    @Test void doesNotAdoptGeneralWithChildBecauseProtectedFamilyForbidsSubfamilies() throws Exception {
        try (var fixture = importCategories("child-of-general", List.of(category("10", "General", "0"),
                category("11", "Seccion", "10")), List.of(product("P1", "11")))) {
            Connection c = fixture.connection;
            UUID store = fixture.store;
            assertEquals(2, scalar(c, "select count(*) from familia where tienda_id='" + store + "'"));
            assertEquals(1, scalar(c, "select count(*) from familia where id='" + store + "' and nombre='GENERAL'"));
            assertEquals(1, scalar(c, "select count(*) from familia where tienda_id='" + store + "' and not predeterminada and nombre like 'General [origen %'"));
            assertEquals(1, scalar(c, "select count(*) from subfamilia s join familia f on f.id=s.familia_id where not f.predeterminada and s.nombre='Seccion'"));
            assertEquals(1, scalar(c, "select count(*) from producto p join subfamilia s on s.id=p.subfamilia_id where p.nombre='Product' and p.familia_id=s.familia_id"));
        }
    }

    @Test void keepsHomonymousSourceRootsSeparateFromNativeGeneral() throws Exception {
        try (var fixture = importCategories("roots", List.of(category("10", "General", "0"), category("20", " general ", "0")),
                List.of(product("P1", "10"), product("P2", "20")))) {
            Connection c = fixture.connection;
            UUID store = fixture.store;
            assertEquals(3, scalar(c, "select count(*) from familia where tienda_id='" + store + "'"));
            assertEquals(1, scalar(c, "select count(*) from familia where id='" + store + "' and nombre='GENERAL' and family_code='000'"));
            assertEquals(2, scalar(c, "select count(*) from familia where tienda_id='" + store + "' and not predeterminada and nombre ilike '%[origen %'"));
            assertEquals(2, scalar(c, "select count(distinct identificador_destino) from migracion_correspondencia where entidad_destino='FAMILIA'"));
            assertEquals(2, scalar(c, "select count(distinct familia_id) from producto where nombre='Product'"));
        }
    }

    @Test void keepsHomonymousSubfamiliesSeparateUnderTheirSourceRoot() throws Exception {
        try (var fixture = importCategories("children", List.of(category("10", "Raiz", "0"),
                category("11", "Seccion", "10"), category("12", " seccion ", "10")),
                List.of(product("P1", "11"), product("P2", "12")))) {
            Connection c = fixture.connection;
            assertEquals(2, scalar(c, "select count(*) from subfamilia"));
            assertEquals(1, scalar(c, "select count(*) from subfamilia where nombre='Seccion'"));
            assertEquals(1, scalar(c, "select count(*) from subfamilia where nombre ilike '%[origen %'"));
            assertEquals(2, scalar(c, "select count(distinct identificador_destino) from migracion_correspondencia where entidad_destino='SUBFAMILIA'"));
            assertEquals(2, scalar(c, "select count(distinct subfamilia_id) from producto where nombre='Product'"));
        }
    }

    private Fixture importCategories(String label, List<Map<String,String>> categories,
            List<Map<String,String>> products) throws Exception {
        var tables = new LinkedHashMap<String,List<Map<String,String>>>();
        tables.put("ivatipo", List.of(MasterDataTestFixtures.vatType("01")));
        tables.put("almacen", List.of(MasterDataTestFixtures.warehouse("01")));
        tables.put("articuloclase", categories);
        tables.put("articulo", products);
        var stock = new ArrayList<Map<String,String>>();
        for (var product : products) stock.add(MasterDataTestFixtures.stock("01", product.get("ArticuloID"), "1.0000"));
        tables.put("stock", stock);
        Path archive = temporary.resolve(label + ".BHB");
        MasterDataTestFixtures.createArchive(archive, tables);
        var database = new DesktopImportPostgreSqlTestSupport();
        var connection = database.connection();
        var session = new DesktopMigrationSession();
        try {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            DesktopImportPostgreSqlTest.initializeStore(connection, company, store);
            session.open(archive);
            JsonNode plan = json.readTree("""
                    {"version":1,"sourceSha256":"%s","rules":[
                      {"id":"taxes","table":"articulo","type":"FIELD_MAPPING",
                       "targetField":"targetTaxesIncluded","constantValue":"true"}]}
                    """.formatted(session.sourceSha256()));
            connection.setAutoCommit(false);
            DesktopImportPostgreSqlTest.start(connection,migration,company,store,session.sourceSha256(),session.planSha256(plan));
            new DesktopMasterImportWriter(connection,migration,company,store).write(session,plan,null);
            return new Fixture(database,connection,session,store);
        } catch (Exception failure) {
            session.close(); connection.close(); database.close(); throw failure;
        }
    }

    private static Map<String,String> category(String id, String name, String parent) {
        var value = new LinkedHashMap<>(MasterDataTestFixtures.category(id,"01"));
        value.put("NombreES",name); value.put("PadreID",parent); return value;
    }
    private static Map<String,String> product(String id, String category) {
        var value = new LinkedHashMap<>(MasterDataTestFixtures.product(id,"B"+id,"0",category));
        value.put("Oferta","0"); value.put("PrecioOferta","0.0000"); return value;
    }
    private static long scalar(Connection connection,String sql) throws Exception {
        try (var statement=connection.createStatement();var row=statement.executeQuery(sql)) {
            assertTrue(row.next());return row.getLong(1);
        }
    }
    private record Fixture(DesktopImportPostgreSqlTestSupport database,Connection connection,
            DesktopMigrationSession session,UUID store) implements AutoCloseable {
        @Override public void close() throws Exception {
            try { connection.rollback(); } finally {
                try { session.close(); } finally {
                    try { connection.close(); } finally { database.close(); }
                }
            }
        }
    }
}
