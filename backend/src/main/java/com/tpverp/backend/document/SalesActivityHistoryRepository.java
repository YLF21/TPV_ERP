package com.tpverp.backend.document;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Read model only. Historical rows must never be loaded as operational entities. */
@Repository
public class SalesActivityHistoryRepository {
    private static final String SOURCE = """
            from documento d join tienda s on s.id = d.tienda_id
            where d.tienda_id = :storeId
              and d.estado = 'HISTORICO'
              and d.origen_externo ->> 'categoria' = 'VENTA'
              and ((d.tipo = 'TICKET' and d.origen_externo ->> 'tabla' = 'ticket')
                   or (d.tipo = 'FACTURA_VENTA' and d.origen_externo ->> 'tabla' = 'factura'))
              and s.migracion_datos ->> 'estado' = 'COMPLETADA'
              and s.migracion_datos ->> 'id' = d.origen_externo ->> 'migracion_id'
              and s.empresa_id::text = d.origen_externo ->> 'empresa_id'
            """;
    private static final String RANGE = " and d.fecha between :from and :to ";
    private static final String INCLUDED = "(d.origen_externo ->> 'incluir_en_agregados') = 'true'";
    private static final String TOTALS = """
            count(*) filter (where d.tipo = 'TICKET') as tickets,
            count(*) filter (where d.tipo = 'FACTURA_VENTA') as invoices,
            coalesce(sum(d.total) filter (where %s), 0) as total
            """.formatted(INCLUDED);
    private final NamedParameterJdbcTemplate jdbc;

    public SalesActivityHistoryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<SalesActivityDocumentRowView> documents(UUID storeId, LocalDate from, LocalDate to,
            LocalDate cursorDate, Instant cursorOccurredAt, String cursorId, int limit) {
        var params = parameters(storeId, from, to).addValue("limit", limit);
        String cursor = "";
        if (cursorDate != null) {
            // Unknown historical times sort at the end of their issue day. This sentinel
            // is only a keyset key; it is deliberately not exposed as an actual event time.
            cursor = """
                    and (d.fecha < :cursorDate or (d.fecha = :cursorDate and
                        (cast(:cursorTime as timestamptz) > timestamptz '1970-01-01 00:00:00+00'
                         or (cast(:cursorTime as timestamptz) = timestamptz '1970-01-01 00:00:00+00'
                             and d.id::text < :cursorId))))
                    """;
            params.addValue("cursorDate", cursorDate)
                    .addValue("cursorTime", Timestamp.from(cursorOccurredAt)).addValue("cursorId", cursorId);
        }
        return jdbc.query("""
                select d.id, d.fecha, d.tipo, d.total, d.origen_externo ->> 'numero' as number,
                    d.origen_externo ->> 'anulado' = 'true' as cancelled,
                    %s as included
                """.formatted(INCLUDED) + SOURCE + RANGE + cursor
                + " order by d.fecha desc, d.id::text desc limit :limit", params,
                (rs, row) -> new SalesActivityDocumentRowView(rs.getObject("id", UUID.class),
                        rs.getObject("fecha", LocalDate.class), null,
                        "TICKET".equals(rs.getString("tipo")) ? number(rs) : "",
                        "FACTURA_VENTA".equals(rs.getString("tipo")) ? number(rs) : "",
                        null, "", List.of(), rs.getBoolean("cancelled")
                            ? SalesActivityDocumentRowView.SalesActivityKind.CANCELLED
                            : rs.getBigDecimal("total").signum() < 0
                                ? SalesActivityDocumentRowView.SalesActivityKind.RETURN
                                : SalesActivityDocumentRowView.SalesActivityKind.SALE,
                        DocumentStatus.HISTORICO, rs.getBigDecimal("total"),
                        rs.getBoolean("included")));
    }

    public List<SalesActivityDailyRowView> daily(UUID storeId, LocalDate from, LocalDate to,
            LocalDate cursorDate, int limit) {
        var params = parameters(storeId, from, to).addValue("limit", limit);
        var cursor = cursorDate == null ? "" : " and d.fecha < :cursorDate ";
        if (cursorDate != null) params.addValue("cursorDate", cursorDate);
        return jdbc.query("select d.fecha, " + TOTALS + SOURCE + RANGE + cursor
                        + " group by d.fecha order by d.fecha desc limit :limit", params,
                (rs, row) -> dailyRow(rs.getObject("fecha", LocalDate.class), rs));
    }

    public SalesActivityDailyRowView totals(UUID storeId, LocalDate from, LocalDate to) {
        return jdbc.queryForObject("select " + TOTALS + SOURCE + RANGE,
                parameters(storeId, from, to), (rs, row) -> dailyRow(from, rs));
    }

    public SalesDailySummaryView.MigratedSales dailyContribution(UUID storeId, LocalDate date) {
        return jdbc.queryForObject("""
                select coalesce(sum(d.total) filter (where %1$s), 0) as total,
                    count(*) filter (where %1$s and d.total >= 0) as sales,
                    count(*) filter (where %1$s and d.total < 0) as returns,
                    count(*) filter (where d.origen_externo ->> 'anulado' = 'true') as cancelled
                """.formatted(INCLUDED) + SOURCE + RANGE, parameters(storeId, date, date),
                (rs, row) -> new SalesDailySummaryView.MigratedSales(Money.euros(rs.getBigDecimal("total")),
                        rs.getLong("sales"), rs.getLong("returns"), rs.getLong("cancelled")));
    }

    public LocalDate earliest(UUID storeId) {
        return jdbc.queryForObject("select min(d.fecha) " + SOURCE,
                new MapSqlParameterSource("storeId", storeId), LocalDate.class);
    }

    private static SalesActivityDailyRowView dailyRow(LocalDate date, ResultSet rs) throws SQLException {
        return new SalesActivityDailyRowView(date, rs.getLong("tickets"), rs.getLong("invoices"),
                Money.euros(rs.getBigDecimal("total")));
    }

    private static String number(ResultSet rs) throws SQLException {
        var value = rs.getString("number");
        return value == null ? "" : value;
    }

    private static MapSqlParameterSource parameters(UUID storeId, LocalDate from, LocalDate to) {
        return new MapSqlParameterSource("storeId", storeId).addValue("from", from).addValue("to", to);
    }
}
