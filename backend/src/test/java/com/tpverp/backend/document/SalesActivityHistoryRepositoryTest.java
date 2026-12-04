package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class SalesActivityHistoryRepositoryTest {
    @Test
    void everyReadRequiresCurrentStoreCompanyAndCompletedReceiptAndOnlyTicketInvoiceSources() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var repository = new SalesActivityHistoryRepository(jdbc);
        var store = UUID.randomUUID();
        var date = LocalDate.of(2020, 6, 12);
        repository.documents(store, date, date, null, null, null, 2);
        repository.daily(store, date, date, null, 2);
        repository.totals(store, date, date);
        repository.dailyContribution(store, date);
        repository.earliest(store);
        var invocations = mockingDetails(jdbc).getInvocations();
        assertThat(invocations).hasSize(5);
        for (var call : invocations) {
            assertThat((String) call.getArgument(0)).contains(
                    "d.tienda_id = :storeId", "d.estado = 'HISTORICO'",
                    "d.origen_externo ->> 'categoria' = 'VENTA'",
                    "d.origen_externo ->> 'tabla' = 'ticket'",
                    "d.origen_externo ->> 'tabla' = 'factura'",
                    "s.migracion_datos ->> 'estado' = 'COMPLETADA'",
                    "s.migracion_datos ->> 'id' = d.origen_externo ->> 'migracion_id'",
                    "s.empresa_id::text = d.origen_externo ->> 'empresa_id'");
            assertThat(((SqlParameterSource) call.getArgument(1)).getValue("storeId")).isEqualTo(store);
        }
    }

    @Test
    void historicalCursorUsesUnknownTimeSentinelWithoutPretendingImportTimeWasSaleTime() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var repository = new SalesActivityHistoryRepository(jdbc);
        var date = LocalDate.of(2020, 6, 12);
        var id = UUID.randomUUID().toString();
        repository.documents(UUID.randomUUID(), date, date, date, Instant.EPOCH, id, 2);
        var call = mockingDetails(jdbc).getInvocations().iterator().next();
        assertThat((String) call.getArgument(0)).contains("d.fecha < :cursorDate", "d.id::text < :cursorId")
                .doesNotContain("creado_en", "documento_pago", "movimiento_caja");
        var parameters = (SqlParameterSource) call.getArgument(1);
        assertThat(parameters.getValue("cursorId")).isEqualTo(id);
        assertThat(parameters.getValue("limit")).isEqualTo(2);
    }
}
