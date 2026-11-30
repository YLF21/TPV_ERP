package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MigrationScopePolicyTest {
    @Test void firstInstallExclusionsAreExactAndExplainable() {
        Map<String, Set<String>> byReason = Map.ofEntries(
                Map.entry("SEPARATE_TICKET_PAYMENT", Set.of("ticketcobro")),
                Map.entry("PARKED_TICKET", Set.of("ticketcolgando", "ticketcolgandoarticulo")),
                Map.entry("WAREHOUSE_MOVEMENT", Set.of("almacenmovimiento", "almacenmovimientoarticulo", "stockentrada", "stockentradaarticulo", "stockajuste", "stockajustearticulo")),
                Map.entry("CREDIT_NOTE", Set.of("abono", "abonoarticulo", "abonodiariolista", "abonoivatotal", "abonoproveedor", "abonoproveedorarticulo", "abonoproveedorivatotal")),
                Map.entry("DELETED_CATALOG", Set.of("articuloeliminado")),
                Map.entry("PERSONNEL", Set.of("empleado", "empleadoclase", "agente", "agenteclase")),
                Map.entry("PARTY_CLASSIFICATION", Set.of("clienteclase", "proveedorclase")),
                Map.entry("PAYMENT_METHOD", Set.of("pagoforma", "preformadepago")),
                Map.entry("DAILY_SUMMARY", Set.of("ticketdiariototal", "gananciadiariototal")),
                Map.entry("NO_CONFIRMED_DESTINATION", Set.of("articuloextra", "clienteextra", "proveedorextra", "articulotiempoultimousar", "articuloorden", "articuloclaseorden")),
                Map.entry("AUXILIARY_STOCK", Set.of("stockextra")),
                Map.entry("LEGACY_CASH", Set.of("cajon", "cajonimpexp"))
        );
        byReason.forEach((reason, names) -> names.forEach(name -> {
            assertTrue(MigrationScopePolicy.excluded(name), name);
            assertEquals(reason, MigrationScopePolicy.exclusionReason(name), name);
        }));
        for (String included : Set.of("articuloclase", "stock", "ticket", "ticketsincobrado", "facturaivatotal", "extraivatotal", "ticketivatotal", "albaranivatotal", "unknown_new_table", "articuloextra_future")) {
            assertFalse(MigrationScopePolicy.excluded(included), included);
            assertNull(MigrationScopePolicy.exclusionReason(included), included);
        }
        assertTrue(MigrationScopePolicy.known("ticketcobro"));
        assertTrue(MigrationScopePolicy.known("impresoraservidor"));
        assertTrue(MigrationScopePolicy.known("ordenadorejecutando"));
        assertEquals("TECHNICAL", MigrationScopePolicy.exclusionReason("impresoraservidor"));
        assertEquals("TECHNICAL", MigrationScopePolicy.exclusionReason("ordenadorejecutando"));
        assertFalse(MigrationScopePolicy.known("unknown_new_table"));
    }
}
