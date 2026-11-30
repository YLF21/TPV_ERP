package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class MigrationSourceExpectationsTest {
    private static final String SOURCE="A".repeat(64), PLAN="B".repeat(64);
    private final JsonNode plan=JsonMapper.builder().build().createObjectNode();

    @Test void freezesExactTwentyScopeCountsFromInventoryAndOnlySmallDerivedScans() {
        var products=List.of(
                Map.of("targetCode","A","targetBarcode","B","PrecioSocio","2","PrecioMayor","0","PrecioOferta","0","EmpresaID","01"),
                Map.of("targetCode","X","targetBarcode"," x ","targetMemberPrice","0","PrecioSocio","99",
                        "PrecioMayor","3","PrecioOferta","4","EmpresaID","0"));
        var data=Map.of(
                "articulo",products,
                "articuloclase",List.of(Map.of("PadreID","0"),Map.of("PadreID","1")),
                "proveedor",List.of(Map.of("PersonaContacto","Joe"),Map.of("PersonaContacto","Ignored","targetContactName","")),
                "ticket",List.of(Map.of("DocumentoNo","T1","DocumentoDestinoTipo","Factura","DocumentoDestinoNo","F1")),
                "factura",List.of(Map.of("DocumentoNo","F1","DocumentoOrigenTipo","ticket","DocumentoOrigenNo","T1")),
                "extra",List.of(Map.of("DocumentoNo","F2","DocumentoOrigenTipo","albaran","DocumentoOrigenNo","A1")));
        var inventory=new LinkedHashMap<String,Long>();
        data.forEach((table,rows)->inventory.put(table,(long)rows.size()));
        inventory.put("ivatipo",3L); inventory.put("cliente",4L); inventory.put("almacen",1L);
        inventory.put("stock",100L); inventory.put("vale",5L); inventory.put("punto",6L);
        inventory.put("ticketarticulo",1_000_000L); inventory.put("facturaivatotal",17L);
        inventory.put("otrosincobrado",7L); inventory.put("ticketsincobrado",8L); inventory.put("otrosinpagado",9L);
        var source=source(inventory,data);

        var expected=MigrationSourceExpectations.freeze(source,plan);

        assertThat(expected.sourceCounts()).hasSize(20)
                .containsEntry("PRODUCTOS",2L).containsEntry("FAMILIAS",1L).containsEntry("SUBFAMILIAS",1L)
                .containsEntry("CONTACTOS_PROVEEDOR",1L).containsEntry("IDENTIFICADORES_PRODUCTO",3L)
                .containsEntry("PRECIOS_PRODUCTO",5L).containsEntry("PRODUCTOS_PROVEEDORES",1L)
                .containsEntry("HISTORICO_RELACIONES",2L).containsEntry("HISTORICO_LINEAS",1_000_000L)
                .containsEntry("ESTADO_DEUDAS_CLIENTES",15L).containsEntry("ESTADO_DEUDAS_PROVEEDORES",9L)
                .containsEntry("ESTADO_EXISTENCIAS",100L);
        assertThat(expected.historicalTaxRows()).isEqualTo(17);
        verify(source,never()).forEachTable(eq("ticketarticulo"),any(),any());
        verify(source,never()).forEachTable(eq("stock"),any(),any());
        verify(source,never()).historicalReport();
        assertThatThrownBy(()->expected.sourceCounts().put("PRODUCTOS",0L)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test void callbackMissingIndexedRowsCannotFreezeAFalseZeroExpectation() {
        var source=source(Map.of("articulo",1L),Map.of());
        assertThatThrownBy(()->MigrationSourceExpectations.freeze(source,plan))
                .hasMessage("IMPORT_SOURCE_INVENTORY_MISMATCH_ARTICULO");
    }

    @Test void missingScopeAndWriterZeroAgainstNonemptySourceAreRejected() {
        var source=source(Map.of("cliente",1L),Map.of());
        var expected=MigrationSourceExpectations.freeze(source,plan);
        assertThatThrownBy(()->expected.verifyCounts(Map.of())).hasMessage("IMPORT_SOURCE_SCOPE_COVERAGE_MISMATCH");
        var forged=new LinkedHashMap<String,Long>(); MigrationRunLedger.SCOPES.forEach(scope->forged.put(scope,0L));
        assertThatThrownBy(()->expected.verifyCounts(forged)).hasMessage("IMPORT_SOURCE_COUNT_MISMATCH_CLIENTES");
        expected.verifyCounts(expected.sourceCounts());
        assertThat(expected.authorizedPartyOmissions()).containsOnly(
                entry("CLIENTES",0L),entry("PROVEEDORES",0L),entry("CONTACTOS_PROVEEDOR",0L),entry("PRODUCTOS_PROVEEDORES",0L));
        assertThatThrownBy(()->expected.authorizedPartyOmissions().put("CLIENTES",1L)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test void frozenPartyOmissionsCannotExceedSourceOrOmitScopeCoverage() {
        var counts=new LinkedHashMap<String,Long>(); MigrationRunLedger.SCOPES.forEach(scope->counts.put(scope,0L));
        var omissions=new LinkedHashMap<>(MigrationSourceExpectations.partyOmissionCounts(Map.of()));
        omissions.put("CLIENTES",1L);
        assertThatThrownBy(()->new MigrationSourceExpectations(SOURCE,PLAN,counts,0,omissions))
                .hasMessage("IMPORT_PARTY_OMISSION_EXPECTATIONS_INVALID");
        omissions.put("CLIENTES",0L); omissions.remove("CONTACTOS_PROVEEDOR");
        assertThatThrownBy(()->new MigrationSourceExpectations(SOURCE,PLAN,counts,0,omissions))
                .hasMessage("IMPORT_PARTY_OMISSION_EXPECTATIONS_INVALID");
    }

    private DesktopMigrationSession source(Map<String,Long> inventory,Map<String,List<Map<String,String>>> data) {
        var source=mock(DesktopMigrationSession.class);
        when(source.sourceSha256()).thenReturn(SOURCE); when(source.planSha256(any())).thenReturn(PLAN);
        var tables=inventory.entrySet().stream().map(entry->new MigrationTableAnalysis(entry.getKey(),0,1,
                entry.getValue(),0,0,false,Map.of())).toList();
        when(source.sourceAnalysis()).thenReturn(new MigrationAnalysisReport("test",0,0,SOURCE,"now",Map.of(),
                tables.size(),tables.size(),tables.size(),inventory.values().stream().mapToLong(Long::longValue).sum(),
                0,0,List.of(),tables));
        doAnswer(call->{
            String table=call.getArgument(0); Consumer<DesktopMigrationTransform.Preview> consumer=call.getArgument(2);
            long position=0;
            for(var row:data.getOrDefault(table,List.of())) consumer.accept(new DesktopMigrationTransform.Preview(
                    table+":"+(++position),row,row,List.of(),List.of()));
            return null;
        }).when(source).forEachTable(anyString(),any(),any());
        return source;
    }
}
