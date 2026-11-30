package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DesktopVoucherPrintSnapshotTest {
    @Test void missingNullZeroOrUnknownOriginsNeverCreateDocumentLinks() {
        var session = mock(DesktopMigrationSession.class); var connection = mock(Connection.class);
        doAnswer(call -> {
            java.util.function.Consumer<DesktopMigrationTransform.Preview> consumer = call.getArgument(2);
            for (String type : new String[] {null, "", "Ticket", "Unrecognized"}) {
                for (String number : new String[] {null, "", "0", "000"}) {
                    var source = new java.util.HashMap<String,String>(); source.put("DocumentoOrigenTipo", type); source.put("DocumentoOrigenNo", number);
                    consumer.accept(new DesktopMigrationTransform.Preview("vale:1", source, java.util.Map.of(), java.util.List.of(), java.util.List.of()));
                }
            }
            return null;
        }).when(session).forEachTable(eq("vale"), isNull(), any());
        DesktopVoucherPrintSnapshot.linkHistoricalOrigins(connection, UUID.randomUUID(), UUID.randomUUID(), session, null);
        verifyNoInteractions(connection);
    }

    @Test void usesActualPackagedTemplateAndNeverCopiesCurrentCommercialConditions() throws Exception {
        var connection = mock(Connection.class); var query = mock(PreparedStatement.class); var rows = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(query); when(query.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(true, false); when(rows.getString(1)).thenReturn("New terms are not historical terms");
        when(rows.getBoolean(2)).thenReturn(false);
        var snapshot = JsonMapper.builder().build().readTree(new DesktopVoucherPrintSnapshot(connection, UUID.randomUUID()).create("00001", LocalDate.of(2020,2,29)));
        assertThat(snapshot.path("observations").isNull()).isTrue(); assertThat(snapshot.path("showStoreName").asBoolean()).isFalse();
        assertThat(snapshot.at("/template/version").asInt()).isEqualTo(2);
        try (var bytes = getClass().getResourceAsStream(DesktopVoucherPrintSnapshot.TEMPLATE_RESOURCE)) {
            assertThat(bytes).isNotNull();
            assertThat(snapshot.at("/template/sha256").asText()).isEqualTo(MigrationImportSql.sha256(bytes.readAllBytes()).toLowerCase(java.util.Locale.ROOT));
        }
        assertThat(snapshot.at("/traceability/0/operation").asText()).isEqualTo("IMPORTACION_VALE");
    }

    @Test void configuredImportedTemplateUsesVerifiedReferenceOrBlocksWithoutSilentFallback() throws Exception {
        var connection = mock(Connection.class); var settings = mock(PreparedStatement.class); var template = mock(PreparedStatement.class);
        var settingsRows = mock(ResultSet.class); var rows = mock(ResultSet.class);
        when(connection.prepareStatement(contains("select c.observaciones_vale"))).thenReturn(settings);
        when(connection.prepareStatement(contains("select p.id,p.codigo"))).thenReturn(template);
        when(settings.executeQuery()).thenReturn(settingsRows); when(template.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(true);
        assertThatThrownBy(() -> new DesktopVoucherPrintSnapshot(connection, UUID.randomUUID())).hasMessage("VOUCHER_PRINT_CONFIGURED_TEMPLATE_MISSING");
        UUID id = UUID.randomUUID(); when(rows.getObject(1)).thenReturn(id); when(rows.getString(2)).thenReturn("CUSTOM_VALE");
        when(rows.getInt(3)).thenReturn(4); when(rows.getInt(4)).thenReturn(1); when(rows.getString(5)).thenReturn("a".repeat(64));
        var snapshot = JsonMapper.builder().build().readTree(new DesktopVoucherPrintSnapshot(connection, UUID.randomUUID()).create("00002", LocalDate.of(2020,2,29)));
        assertThat(snapshot.at("/template/id").asText()).isEqualTo(id.toString());
        assertThat(snapshot.at("/template/code").asText()).isEqualTo("CUSTOM_VALE");
        assertThat(snapshot.at("/template/builtIn").asBoolean()).isFalse();
        assertThat(snapshot.at("/template/sha256").asText()).isEqualTo("a".repeat(64));
    }
}
