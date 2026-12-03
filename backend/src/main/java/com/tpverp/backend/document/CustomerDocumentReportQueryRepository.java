package com.tpverp.backend.document;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Filters and orders the complete customer history before selecting a bounded ID page. */
@Repository
public class CustomerDocumentReportQueryRepository {

    private static final String OCCURRED_AT = "coalesce(document.confirmado_en, document.creado_en)";
    static final String VERIFIED_HISTORY = """
            (document.estado = 'HISTORICO'
             and document.origen_externo ->> 'categoria' = 'VENTA'
             and ((document.tipo = 'TICKET' and document.origen_externo ->> 'tabla' = 'ticket')
               or (document.tipo in ('FACTURA_VENTA','RECTIFICATIVA_VENTA')
                   and document.origen_externo ->> 'tabla' = 'factura'))
             and exists (select 1 from tienda history_store
                 where history_store.id = document.tienda_id
                   and history_store.migracion_datos ->> 'estado' = 'COMPLETADA'
                   and history_store.migracion_datos ->> 'id' = document.origen_externo ->> 'migracion_id'
                   and history_store.empresa_id::text = document.origen_externo ->> 'empresa_id'))
            """;
    private static final String REPORT_NUMBER = "case when document.estado = 'HISTORICO' "
            + "then document.origen_externo ->> 'numero' else document.numero end";
    private final NamedParameterJdbcTemplate jdbc;

    public CustomerDocumentReportQueryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean migratedSalesAvailable(UUID storeId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from tienda where id = :storeId
                  and migracion_datos ->> 'estado' = 'COMPLETADA')
                """, new MapSqlParameterSource("storeId", storeId), Boolean.class));
    }

    public LocalDate firstMigratedSalesDate(UUID storeId, Collection<CommercialDocumentType> types) {
        return jdbc.queryForObject("select min(document.fecha) from documento document "
                + "where document.tienda_id = :storeId and document.tipo in (:types) and " + VERIFIED_HISTORY,
                new MapSqlParameterSource("storeId", storeId)
                        .addValue("types", types.stream().map(Enum::name).toList()), LocalDate.class);
    }

    public List<HistoricalReportDocument> historicalDocuments(UUID storeId, List<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        return jdbc.query("""
                select document.id, document.tipo, document.fecha, document.base_total,
                       document.impuesto_total, document.total, document.cliente_id,
                       document.origen_externo ->> 'numero' as original_number,
                       document.origen_externo ->> 'tercero_nombre' as original_customer_name,
                       (document.origen_externo ->> 'incluir_en_agregados')::boolean as included_in_totals,
                       coalesce(customer.client_id, '') as customer_code,
                       (select count(*) from documento_linea line where line.documento_id = document.id) as line_count
                from documento document
                left join cliente customer on customer.id = document.cliente_id
                  and customer.empresa_id = (select empresa_id from tienda where id = :storeId)
                where document.tienda_id = :storeId and document.id in (:ids) and
                """ + VERIFIED_HISTORY,
                new MapSqlParameterSource("storeId", storeId).addValue("ids", ids),
                HistoricalReportDocument::from);
    }

    public List<CustomerOption> customerOptions(UUID storeId, Collection<CommercialDocumentType> types,
            LocalDate from, LocalDate to) {
        if (types.isEmpty()) return List.of();
        var parameters = new MapSqlParameterSource("storeId", storeId)
                .addValue("types", types.stream().map(Enum::name).toList())
                .addValue("from", from).addValue("to", to);
        return jdbc.query("""
                select distinct coalesce(nullif(customer.client_id, ''),
                           nullif(document.origen_externo ->> 'tercero_nombre', ''), customer.nombre_fiscal, '') as value,
                       case when document.estado = 'HISTORICO'
                            then coalesce(document.origen_externo ->> 'tercero_nombre', '')
                            else customer.nombre_fiscal end as name
                from documento document
                left join cliente customer on customer.id = document.cliente_id
                where document.tienda_id = :storeId and document.tipo in (:types)
                  and (customer.id is not null or nullif(document.origen_externo ->> 'tercero_nombre', '') is not null)
                  and (document.estado <> 'HISTORICO' or %s)
                  and (cast(:from as date) is null or document.fecha >= :from)
                  and (cast(:to as date) is null or document.fecha <= :to)
                order by value, name
                """.formatted(VERIFIED_HISTORY), parameters, (result, row) -> {
                    var code = result.getString("value");
                    var name = result.getString("name");
                    return new CustomerOption(code, code.equals(name) ? name : code + " \u00b7 " + name);
                });
    }

    public record CustomerOption(String value, String label) {}

    public Page findPage(UUID storeId, UUID customerId, Collection<CommercialDocumentType> types,
            CustomerDocumentReportFilter filter, String encodedCursor, int limit) {
        return findPage(storeId, customerId, types, filter, encodedCursor, limit, false);
    }

    public Page findSalesPage(UUID storeId, UUID customerId, Collection<CommercialDocumentType> types,
            CustomerDocumentReportFilter filter, String encodedCursor, int limit) {
        return findPage(storeId, customerId, types, filter == null
                ? new CustomerDocumentReportFilter(null, null, null, null, null, null) : filter,
                encodedCursor, limit, true);
    }

    private Page findPage(UUID storeId, UUID customerId, Collection<CommercialDocumentType> types,
            CustomerDocumentReportFilter filter, String encodedCursor, int limit, boolean includeHistory) {
        if (storeId == null || (!includeHistory && customerId == null) || limit < 1 || limit > 500) {
            throw new IllegalArgumentException("Consulta de documentos de cliente no valida");
        }
        var sort = sort(filter.effectiveSortBy());
        var direction = filter.effectiveDirection();
        var comparator = direction.equals("asc") ? ">" : "<";
        var context = context(storeId, customerId, types, filter) + (includeHistory ? "h" : "");
        var cursor = decodeCursor(encodedCursor, context);
        if (types.isEmpty()) return new Page(List.of(), null, false);
        var parameters = new MapSqlParameterSource()
                .addValue("storeId", storeId)
                .addValue("customerId", customerId)
                .addValue("types", types.stream().map(Enum::name).toList())
                .addValue("limit", limit + 1);
        // Expressions/directions are selected from a closed allowlist; request values are bound.
        var sql = new StringBuilder("""
                select document.id, %s as sort_value, %s as occurred_at
                from documento document
                left join terminal terminal
                  on terminal.id = document.terminal_origen_id and terminal.tienda_id = document.tienda_id
                left join usuario actor
                  on actor.id = coalesce(document.confirmado_por, document.creado_por)
                 and (actor.tienda_id is null or actor.tienda_id = document.tienda_id)
                where document.tienda_id = :storeId
                  and %s
                  and (cast(:customerId as uuid) is null or document.cliente_id = :customerId)
                  and document.tipo in (:types)
                """.formatted(sort.expression(), OCCURRED_AT, includeHistory
                        ? "(document.estado <> 'HISTORICO' or " + VERIFIED_HISTORY + ")"
                        : "document.estado <> 'HISTORICO'"));
        if (filter.search() != null) {
            sql.append(" and lower(").append(REPORT_NUMBER).append(") like :search escape '!'\n");
            var term = filter.search().toLowerCase(Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_");
            parameters.addValue("search", "%" + term + "%");
        }
        if (filter.status() != null) {
            sql.append(" and document.estado = :status\n");
            parameters.addValue("status", filter.status().name());
        }
        if (filter.dateFrom() != null) {
            sql.append(" and document.fecha >= :dateFrom\n");
            parameters.addValue("dateFrom", filter.dateFrom());
        }
        if (filter.dateTo() != null) {
            sql.append(" and document.fecha <= :dateTo\n");
            parameters.addValue("dateTo", filter.dateTo());
        }
        if (cursor != null) {
            parameters.addValue("cursorId", cursor.id());
            if (cursor.nullValue()) {
                if (sort.date()) throw invalidCursor();
                sql.append(" and ").append(sort.expression()).append(" is null and document.id ")
                        .append(comparator).append(" :cursorId\n");
            } else {
                parameters.addValue("cursorValue", sort.value(cursor.value()));
                sql.append(" and (").append(sort.expression()).append(" is null or ")
                        .append(sort.expression()).append(" ").append(comparator)
                        .append(" :cursorValue or (").append(sort.expression()).append(" = :cursorValue and ");
                if (sort.date()) {
                    parameters.addValue("cursorOccurredAt", Timestamp.from(parseInstant(cursor.occurredAt())));
                    sql.append("(").append(OCCURRED_AT).append(" ").append(comparator)
                            .append(" :cursorOccurredAt or (").append(OCCURRED_AT)
                            .append(" = :cursorOccurredAt and document.id ").append(comparator)
                            .append(" :cursorId))");
                } else {
                    sql.append("document.id ").append(comparator).append(" :cursorId");
                }
                sql.append("))\n");
            }
        }
        sql.append(" order by (").append(sort.expression()).append(" is null) asc, ")
                .append(sort.expression()).append(" ").append(direction);
        if (sort.date()) sql.append(", ").append(OCCURRED_AT).append(" ").append(direction);
        sql.append(", document.id ").append(direction).append(" limit :limit");
        var rows = jdbc.query(sql.toString(), parameters, (result, rowNumber) -> {
            var value = result.getObject("sort_value");
            return new Cursor(value == null,
                    value == null ? "" : sort.decimal()
                            ? result.getBigDecimal("sort_value").toPlainString()
                            : result.getString("sort_value"),
                    result.getTimestamp("occurred_at").toInstant().toString(),
                    result.getObject("id", UUID.class));
        });
        var hasMore = rows.size() > limit;
        var visible = hasMore ? rows.subList(0, limit) : rows;
        return new Page(visible.stream().map(Cursor::id).toList(),
                hasMore ? encodeCursor(visible.getLast(), context) : null, hasMore);
    }

    private static Sort sort(String column) {
        var expression = switch (column) {
            case "number" -> "lower(" + REPORT_NUMBER + ")";
            case "date" -> "document.fecha";
            case "type" -> "document.tipo";
            case "status" -> "document.estado";
            case "base" -> "document.base_total";
            case "tax" -> "document.impuesto_total";
            case "total" -> "document.total";
            case "terminal" -> "lower(nullif(terminal.nombre, ''))";
            case "user" -> "lower(nullif(actor.user_name, ''))";
            default -> throw new IllegalArgumentException("Columna de ordenacion de documentos no valida");
        };
        return new Sort(expression, column.equals("date"),
                column.equals("base") || column.equals("tax") || column.equals("total"));
    }

    private static String context(UUID storeId, UUID customerId,
            Collection<CommercialDocumentType> types, CustomerDocumentReportFilter filter) {
        return encode(storeId + "|" + customerId + "|"
                + types.stream().map(Enum::name).sorted().collect(Collectors.joining(",")) + "|"
                + encode(filter.search() == null ? "" : filter.search().toLowerCase(Locale.ROOT)) + "|"
                + filter.status() + "|" + filter.dateFrom() + "|" + filter.dateTo() + "|"
                + filter.effectiveSortBy() + "|" + filter.effectiveDirection());
    }

    private static String encodeCursor(Cursor cursor, String context) {
        return "cdr1." + context + "." + (cursor.nullValue() ? "n" : "v") + "."
                + encode(cursor.value()) + "." + encode(cursor.occurredAt()) + "." + cursor.id();
    }

    private static Cursor decodeCursor(String cursor, String context) {
        if (cursor == null || cursor.isBlank()) return null;
        try {
            if (cursor.length() > 4096) throw invalidCursor();
            var parts = cursor.split("\\.", -1);
            if (parts.length != 6 || !parts[0].equals("cdr1") || !parts[1].equals(context)
                    || !(parts[2].equals("n") || parts[2].equals("v"))) {
                throw invalidCursor();
            }
            return new Cursor(parts[2].equals("n"), decode(parts[3]), decode(parts[4]),
                    UUID.fromString(parts[5]));
        } catch (IllegalArgumentException error) {
            throw invalidCursor();
        }
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String value) {
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static Instant parseInstant(String value) {
        try {
            return Instant.parse(value);
        } catch (RuntimeException error) {
            throw invalidCursor();
        }
    }

    private static IllegalArgumentException invalidCursor() {
        return new IllegalArgumentException("Cursor de documentos no valido para los filtros y ordenacion actuales");
    }

    private record Sort(String expression, boolean date, boolean decimal) {
        Object value(String text) {
            try {
                return date ? LocalDate.parse(text) : decimal ? new BigDecimal(text) : text;
            } catch (RuntimeException error) {
                throw invalidCursor();
            }
        }
    }

    private record Cursor(boolean nullValue, String value, String occurredAt, UUID id) {
    }

    public record Page(List<UUID> ids, String nextCursor, boolean hasMore) {
    }
}
