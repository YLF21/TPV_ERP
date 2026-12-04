package com.tpverp.backend.document;

import com.tpverp.backend.inventory.WarehouseInputDocumentType;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Applies one stable keyset to both sources, before hydrating the bounded page. */
@Repository
public class WarehouseInputReportQueryRepository {
    static final String VERIFIED_HISTORY = """
            document.estado = 'HISTORICO'
            and document.origen_externo ->> 'categoria' = 'COMPRA'
            and ((document.tipo = 'ALBARAN_COMPRA' and document.origen_externo ->> 'tabla' = 'albaranproveedor')
              or (document.tipo = 'FACTURA_COMPRA' and document.origen_externo ->> 'tabla' = 'facturaproveedor'))
            and exists (select 1 from tienda history_store
                where history_store.id = document.tienda_id
                  and history_store.migracion_datos ->> 'estado' = 'COMPLETADA'
                  and history_store.migracion_datos ->> 'id' = document.origen_externo ->> 'migracion_id'
                  and history_store.empresa_id::text = document.origen_externo ->> 'empresa_id')
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public WarehouseInputReportQueryRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Page findPage(UUID storeId, WarehouseInputDocumentType type, LocalDate from,
            LocalDate to, String encodedCursor, int limit) {
        var historicalType = historicalType(type);
        if (storeId == null || limit < 1 || limit > 500 || (from != null && to != null && from.isAfter(to))) {
            throw new IllegalArgumentException("Consulta de entradas no valida");
        }
        var context = encode(storeId + "|" + type + "|" + from + "|" + to);
        var cursor = decodeCursor(encodedCursor, context);
        var params = new MapSqlParameterSource("storeId", storeId).addValue("type", type.name())
                .addValue("historicalType", historicalType).addValue("from", from).addValue("to", to)
                .addValue("limit", limit + 1);
        var sql = new StringBuilder("""
                select id, fecha, source from (
                    select input.id, input.fecha, 'NATIVE' as source
                    from entrada_almacen input
                    where input.tienda_id = :storeId and input.tipo_documento = :type
                    union all
                    select document.id, document.fecha, 'MIGRATED' as source
                    from documento document
                    where document.tienda_id = :storeId and document.tipo = :historicalType and
                """).append(VERIFIED_HISTORY).append("""
                ) combined
                where (cast(:from as date) is null or fecha >= :from)
                  and (cast(:to as date) is null or fecha <= :to)
                """);
        if (cursor != null) {
            sql.append(" and (fecha, id, source) < (:cursorDate, :cursorId, :cursorSource)\n");
            params.addValue("cursorDate", cursor.date()).addValue("cursorId", cursor.id())
                    .addValue("cursorSource", cursor.source());
        }
        sql.append(" order by fecha desc, id desc, source desc limit :limit");
        var rows = jdbc.query(sql.toString(), params, (result, row) -> new Reference(
                result.getObject("id", UUID.class), result.getObject("fecha", LocalDate.class), result.getString("source")));
        var more = rows.size() > limit;
        var visible = more ? rows.subList(0, limit) : rows;
        var next = more ? "wir1." + context + "." + visible.getLast().date() + "."
                + visible.getLast().id() + "." + visible.getLast().source() : null;
        return new Page(List.copyOf(visible), next, more);
    }

    public LocalDate firstMigratedDate(UUID storeId, WarehouseInputDocumentType type) {
        return jdbc.queryForObject("select min(document.fecha) from documento document "
                + "where document.tienda_id = :storeId and document.tipo = :historicalType and " + VERIFIED_HISTORY,
                new MapSqlParameterSource("storeId", storeId).addValue("historicalType", historicalType(type)), LocalDate.class);
    }

    public List<WarehouseInputReportView> historicalDocuments(UUID storeId, List<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        return jdbc.query("""
                select document.id, document.tipo, document.fecha, document.base_total,
                       document.impuesto_total, document.total,
                       document.origen_externo ->> 'numero' as original_number,
                       document.origen_externo ->> 'tercero_nombre' as original_supplier_name,
                       coalesce((document.origen_externo ->> 'incluir_en_agregados')::boolean, false) as included_in_totals,
                       supplier.supplier_id as supplier_code,
                       (select count(*) from documento_linea line where line.documento_id = document.id) as line_count,
                       (select sum(line.cantidad) from documento_linea line where line.documento_id = document.id) as quantity
                from documento document
                left join proveedor supplier on supplier.id = document.proveedor_id
                  and supplier.empresa_id = (select empresa_id from tienda where id = :storeId)
                where document.tienda_id = :storeId and document.id in (:ids) and
                """ + VERIFIED_HISTORY,
                new MapSqlParameterSource("storeId", storeId).addValue("ids", ids), (result, row) ->
                    new WarehouseInputReportView(null, result.getString("supplier_code"),
                            result.getString("original_supplier_name"), null, "MIGRATED",
                            new HistoricalWarehouseInputReportView(result.getObject("id", UUID.class),
                                    result.getString("tipo").equals("ALBARAN_COMPRA")
                                            ? WarehouseInputDocumentType.ALBARAN_ENTRADA : WarehouseInputDocumentType.FACTURA_ENTRADA,
                                    result.getString("original_number"), result.getObject("fecha", LocalDate.class),
                                    "HISTORICO", result.getLong("line_count"), result.getBigDecimal("quantity"),
                                    result.getBigDecimal("base_total"), result.getBigDecimal("impuesto_total"),
                                    result.getBigDecimal("total"), result.getBoolean("included_in_totals"))));
    }

    private static String historicalType(WarehouseInputDocumentType type) {
        if (type == WarehouseInputDocumentType.ALBARAN_ENTRADA) return "ALBARAN_COMPRA";
        if (type == WarehouseInputDocumentType.FACTURA_ENTRADA) return "FACTURA_COMPRA";
        throw new IllegalArgumentException("El historico solo admite documentos de proveedor");
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Reference decodeCursor(String cursor, String context) {
        if (cursor == null || cursor.isBlank()) return null;
        try {
            var parts = cursor.split("\\.", -1);
            if (cursor.length() > 1024 || parts.length != 5 || !parts[0].equals("wir1")
                    || !parts[1].equals(context) || !(parts[4].equals("NATIVE") || parts[4].equals("MIGRATED"))) {
                throw new IllegalArgumentException();
            }
            return new Reference(UUID.fromString(parts[3]), LocalDate.parse(parts[2]), parts[4]);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("Cursor no valido para los filtros de entradas actuales");
        }
    }

    public record Reference(UUID id, LocalDate date, String source) {}
    public record Page(List<Reference> items, String nextCursor, boolean hasMore) {}
}
