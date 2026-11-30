package com.tpverp.backend.migration.history;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MigrationHistoryRepository {

    private static final String DOCUMENT_SOURCE = """
            (select d.*, d.origen_externo ->> 'categoria' as categoria,
                d.origen_externo ->> 'numero' as numero_origen,
                d.origen_externo ->> 'tercero_nombre' as tercero_nombre,
                (d.origen_externo ->> 'anulado')::boolean as anulado,
                (d.origen_externo ->> 'incluir_en_agregados')::boolean as incluir_en_agregados
             from documento d where d.estado = 'HISTORICO')
            """;
    private static final String BASE_FROM = """
            from %s document
            join tienda store on store.id = document.tienda_id
            where document.tienda_id = :storeId
              and store.migracion_datos ->> 'estado' = 'COMPLETADA'
              and store.migracion_datos ->> 'id' = document.origen_externo ->> 'migracion_id'
              and store.empresa_id::text = document.origen_externo ->> 'empresa_id'
            """.formatted(DOCUMENT_SOURCE);

    private final NamedParameterJdbcTemplate jdbc;

    public MigrationHistoryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    MigrationHistoryPage findDocuments(
            UUID storeId, MigrationHistoryFilter filter, int page, int size) {
        var query = filteredQuery(storeId, filter);
        Long count = jdbc.queryForObject(
                "select count(*) " + query.sql(), query.parameters(), Long.class);
        long total = count == null ? 0 : count;
        int totalPages = total == 0 ? 0 : Math.toIntExact((total + size - 1) / size);
        if (total == 0 || (long) page * size >= total) {
            return new MigrationHistoryPage(List.of(), page, size, total, totalPages);
        }
        var parameters = query.parameters()
                .addValue("limit", size)
                .addValue("offset", (long) page * size);
        var sql = summarySelect() + query.sql() + """
                order by document.fecha desc nulls last,
                         document.numero_origen desc nulls last,
                         document.id desc
                limit :limit offset :offset
                """;
        return new MigrationHistoryPage(
                jdbc.query(sql, parameters, MigrationHistoryRepository::summary),
                page, size, total, totalPages);
    }

    MigrationHistoryDocumentSummary findDocument(UUID storeId, UUID documentId) {
        var parameters = new MapSqlParameterSource()
                .addValue("storeId", storeId)
                .addValue("documentId", documentId);
        var matches = jdbc.query(
                summarySelect() + BASE_FROM + " and document.id = :documentId",
                parameters,
                MigrationHistoryRepository::summary);
        return matches.stream().findFirst()
                .orElseThrow(() -> new NoSuchElementException(
                        "migration.history.error.document_not_found"));
    }

    List<MigrationHistoryLine> findLines(UUID storeId, UUID documentId) {
        return jdbc.query("""
                        select line.posicion,
                               line.codigo,
                               line.nombre,
                               line.cantidad,
                               line.total, line.precio_unitario, line.descuento,
                               line.porcentaje_impuesto, line.codigo_barras, line.base, line.impuesto,
                               nullif(line.origen_externo -> 'fuente' ->> 'REQ','')::numeric as recargo_porcentaje,
                               nullif(line.origen_externo -> 'fuente' ->> 'ImporteREQ','')::numeric as recargo
                        from documento_linea line
                        join documento document
                          on document.id = line.documento_id
                        join tienda store on store.id = document.tienda_id
                        where document.tienda_id = :storeId
                          and document.estado = 'HISTORICO'
                          and store.migracion_datos ->> 'estado' = 'COMPLETADA'
                          and store.migracion_datos ->> 'id' = document.origen_externo ->> 'migracion_id'
                          and store.empresa_id::text = document.origen_externo ->> 'empresa_id'
                          and document.id = :documentId
                        order by line.posicion, line.id
                        """,
                new MapSqlParameterSource("storeId", storeId)
                        .addValue("documentId", documentId),
                (result, rowNumber) -> new MigrationHistoryLine(
                        result.getInt("posicion"),
                        result.getString("codigo"),
                        result.getString("nombre"),
                        result.getBigDecimal("cantidad"),
                        result.getBigDecimal("total"),
                        result.getBigDecimal("precio_unitario"),
                        result.getBigDecimal("descuento"),
                        result.getBigDecimal("porcentaje_impuesto"),
                        result.getBigDecimal("recargo_porcentaje"),
                        result.getBigDecimal("base"), result.getBigDecimal("impuesto"),
                        result.getBigDecimal("recargo"), result.getString("codigo_barras")));
    }

    MigrationHistoryTotals totals(UUID storeId, MigrationHistoryFilter filter) {
        var query = filteredQuery(storeId, filter);
        return jdbc.queryForObject("""
                select count(*) as documents,
                    count(*) filter(where document.incluir_en_agregados) as counted,
                    coalesce(sum(document.total) filter(where document.incluir_en_agregados),0) as total
                """ + query.sql(), query.parameters(), (result, number) -> new MigrationHistoryTotals(
                        result.getLong("documents"), result.getLong("counted"), result.getBigDecimal("total")));
    }

    tools.jackson.databind.JsonNode sourceSnapshot(UUID storeId, UUID documentId) {
        String snapshot = jdbc.queryForObject("select document.origen_externo::text " + BASE_FROM
                        + " and document.id = :documentId", new MapSqlParameterSource("storeId",storeId)
                        .addValue("documentId",documentId), String.class);
        return tools.jackson.databind.json.JsonMapper.builder().build().readTree(snapshot);
    }

    long countDocuments(UUID storeId, MigrationHistoryFilter filter) {
        var query = filteredQuery(storeId, filter);
        Long count = jdbc.queryForObject(
                "select count(*) " + query.sql(), query.parameters(), Long.class);
        return count == null ? 0 : count;
    }

    long countLines(UUID storeId, MigrationHistoryFilter filter) {
        var query = filteredQuery(storeId, filter);
        Long count = jdbc.queryForObject("""
                        select count(*)
                        from documento_linea line
                        where line.documento_id in (select document.id
                        """ + query.sql() + ")",
                query.parameters(), Long.class);
        return count == null ? 0 : count;
    }

    void forEachDocument(
            UUID storeId,
            MigrationHistoryFilter filter,
            Consumer<MigrationHistoryDocumentSummary> consumer) {
        var query = filteredQuery(storeId, filter);
        jdbc.query(summarySelect() + query.sql() + """
                        order by document.fecha, document.numero_origen, document.id
                        """,
                query.parameters(),
                (org.springframework.jdbc.core.RowCallbackHandler)
                        result -> consumer.accept(summary(result, 0)));
    }

    void forEachTax(UUID storeId, MigrationHistoryFilter filter, Consumer<MigrationHistoryTaxExportRow> consumer) {
        var query = filteredQuery(storeId, filter);
        // Each source tax row gets its own spreadsheet row, so no JSON cell size truncation is needed.
        jdbc.query("select document.numero_origen, document.fecha, document.origen_externo::text "
                + query.sql() + " order by document.fecha,document.id",query.parameters(),
                (org.springframework.jdbc.core.RowCallbackHandler) result -> {
                    var snapshot = tools.jackson.databind.json.JsonMapper.builder().build()
                            .readTree(result.getString("origen_externo"));
                    for (var tax : snapshot.path("impuestos")) {
                        consumer.accept(new MigrationHistoryTaxExportRow(result.getString("numero_origen"),
                                result.getObject("fecha",java.time.LocalDate.class),tax));
                    }
                });
    }

    void forEachLine(
            UUID storeId,
            MigrationHistoryFilter filter,
            Consumer<MigrationHistoryExportLine> consumer) {
        var query = filteredQuery(storeId, filter);
        var sql = """
                select document.categoria,
                       document.numero_origen,
                       document.fecha,
                       document.tercero_nombre,
                       document.total as documento_total,
                       line.posicion,
                       line.codigo,
                       line.nombre,
                       line.cantidad,
                       line.total as linea_total,
                       line.origen_externo -> 'fuente' as linea_fuente
                from documento_linea line
                join %s document on document.id = line.documento_id
                where document.id in (select document.id
                """.formatted(DOCUMENT_SOURCE) + query.sql() + ")" + """
                order by document.fecha, document.numero_origen, document.id, line.posicion
                """;
        jdbc.query(sql, query.parameters(),
                (org.springframework.jdbc.core.RowCallbackHandler) result -> consumer.accept(
                        new MigrationHistoryExportLine(
                                MigrationHistoryCategory.valueOf(result.getString("categoria")),
                                result.getString("numero_origen"),
                                result.getObject("fecha", java.time.LocalDate.class),
                                result.getString("tercero_nombre"),
                                result.getBigDecimal("documento_total"),
                                result.getInt("posicion"),
                                result.getString("codigo"),
                                result.getString("nombre"),
                                result.getBigDecimal("cantidad"),
                                result.getBigDecimal("linea_total"),result.getString("linea_fuente"))));
    }

    private static String summarySelect() {
        return """
                select document.id,
                       document.categoria,
                       document.numero_origen,
                       document.fecha,
                       document.tercero_nombre,
                       document.total,
                       document.anulado
                """;
    }

    private static MigrationHistoryDocumentSummary summary(ResultSet result, int rowNumber)
            throws SQLException {
        return new MigrationHistoryDocumentSummary(
                result.getObject("id", UUID.class),
                MigrationHistoryCategory.valueOf(result.getString("categoria")),
                result.getString("numero_origen"),
                result.getObject("fecha", java.time.LocalDate.class),
                result.getString("tercero_nombre"),
                result.getBigDecimal("total"),
                result.getBoolean("anulado"));
    }

    private FilteredQuery filteredQuery(UUID storeId, MigrationHistoryFilter filter) {
        var sql = new StringBuilder(BASE_FROM);
        var parameters = new MapSqlParameterSource("storeId", storeId);
        var predicates = new ArrayList<String>();
        if (filter.category() != null) {
            predicates.add("document.categoria = :category");
            parameters.addValue("category", filter.category().name());
        }
        if (filter.dateFrom() != null) {
            predicates.add("document.fecha >= :dateFrom");
            parameters.addValue("dateFrom", filter.dateFrom());
        }
        if (filter.dateTo() != null) {
            predicates.add("document.fecha <= :dateTo");
            parameters.addValue("dateTo", filter.dateTo());
        }
        if (filter.query() != null) {
            predicates.add("(lower(coalesce(document.numero_origen, '')) like :query escape '\\' "
                    + "or lower(coalesce(document.tercero_nombre, '')) like :query escape '\\')");
            parameters.addValue("query", contains(filter.query()));
        }
        if (filter.productQuery() != null) {
            predicates.add("exists (select 1 from documento_linea product_line "
                    + "where product_line.documento_id = document.id and ("
                    + "lower(coalesce(product_line.codigo, '')) like :productQuery escape '\\' or "
                    + "lower(coalesce(product_line.codigo_barras, '')) like :productQuery escape '\\' or "
                    + "lower(product_line.nombre) like :productQuery escape '\\'))");
            parameters.addValue("productQuery", contains(filter.productQuery()));
        }
        if (!predicates.isEmpty()) {
            sql.append(" and ").append(String.join(" and ", predicates)).append('\n');
        }
        return new FilteredQuery(sql.toString(), parameters);
    }

    private static String contains(String value) {
        return "%" + value.toLowerCase(java.util.Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_") + "%";
    }

    private record FilteredQuery(String sql, MapSqlParameterSource parameters) {
    }
}
