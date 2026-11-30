package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.MigrationImportSql.bind;
import static com.tpverp.tools.migration.MigrationImportSql.update;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** Transaction-local work area. Only a compact, reconciled receipt survives in tienda. */
public final class MigrationRunLedger implements DesktopMigrationGateway.ImportLedger {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    static final Set<String> SCOPES = Set.of("IMPUESTOS", "ALMACENES", "FAMILIAS", "SUBFAMILIAS", "CLIENTES",
            "PROVEEDORES", "CONTACTOS_PROVEEDOR", "PRODUCTOS", "IDENTIFICADORES_PRODUCTO", "PRECIOS_PRODUCTO",
            "PRODUCTOS_PROVEEDORES", "ESTADO_EXISTENCIAS", "ESTADO_VALES", "ESTADO_FIDELIZACION",
            "ESTADO_DEUDAS_CLIENTES", "ESTADO_DEUDAS_PROVEEDORES", "HISTORICO_VENTAS", "HISTORICO_COMPRAS",
            "HISTORICO_LINEAS", "HISTORICO_RELACIONES");

    @Override public void start(Connection connection, UUID migration, UUID company, UUID store,
            String sourceHash, String planHash, String simulationHash, String resolutionHash) throws SQLException {
        if (connection.getAutoCommit()) throw new IllegalArgumentException("IMPORT_TRANSACTION_REQUIRED");
        // Serialize identifier writes once for the atomic bulk load, before taking store row locks.
        // The trigger still checks every value; this avoids retaining one advisory lock per value.
        // A fresh installation must be idle: competing writes fail preparation immediately.
        update(connection, "lock table producto_identificador in share row exclusive mode nowait");
        try (var query = connection.prepareStatement("select migracion_datos from tienda where id=? and empresa_id=? for update")) {
            bind(query, store, company);
            try (var row = query.executeQuery()) {
                if (!row.next() || row.getObject(1) != null) throw new IllegalArgumentException("INITIAL_INSTALLATION_REQUIRED");
            }
        }
        // These names live only in this connection, never in the application's schema.
        // ON COMMIT DROP also means a rollback/retry cannot reuse stale correspondences.
        update(connection, """
                create temporary table migracion_origen (
                  id uuid primary key, empresa_id uuid not null, tienda_id uuid not null,
                  archivo_sha256 text not null, transformacion_sha256 text not null,
                  simulacion_sha256 text not null, resolucion_sha256 text,
                  estado text not null default 'INICIADA', importado_en timestamptz not null default now(),
                  voucher_code_policy jsonb not null default '{"version":2,"canonicalCode":"DocumentoNo"}'::jsonb
                ) on commit drop
                """);
        update(connection, """
                create temporary table migracion_correspondencia (
                  id uuid primary key, migracion_id uuid not null references migracion_origen(id),
                  empresa_id uuid not null, tienda_id uuid not null, entidad_destino text not null,
                  tabla_origen text not null, identificador_origen text not null,
                  identificador_destino uuid not null, contenido_origen_sha256 text not null,
                  unique (migracion_id, entidad_destino, tabla_origen, identificador_origen)
                ) on commit drop
                """);
        update(connection, """
                create temporary table migracion_apertura_operativa (
                  id uuid primary key, migracion_id uuid not null references migracion_origen(id),
                  empresa_id uuid not null, tienda_id uuid not null, ambito text not null,
                  tabla_origen text not null, identificador_origen text not null, contenido_origen_sha256 text not null,
                  entidad_destino text not null, identificador_destino uuid not null,
                  valor_destino numeric not null, puntos_convertidos bigint, caduca_el date, caduca_en timestamptz,
                  unique (migracion_id, ambito, tabla_origen, identificador_origen)
                ) on commit drop
                """);
        update(connection, """
                create temporary table migracion_reconciliacion (
                  id uuid primary key, migracion_id uuid not null references migracion_origen(id),
                  empresa_id uuid not null, tienda_id uuid not null, ambito text not null,
                  registros_origen bigint not null, registros_importados bigint not null,
                  registros_omitidos bigint not null, registros_error bigint not null,
                  total_origen numeric, total_importado numeric, conforme boolean not null, resultado_codigo text,
                  unique (migracion_id, ambito),
                  check (registros_origen >= 0 and registros_importados >= 0 and registros_omitidos >= 0),
                  check (registros_origen = registros_importados + registros_omitidos and registros_error = 0),
                  check (conforme and total_origen is not distinct from total_importado),
                  check (registros_omitidos = 0 or resultado_codigo is not null)
                ) on commit drop
                """);
        update(connection, "insert into migracion_origen(id,empresa_id,tienda_id,archivo_sha256,transformacion_sha256,simulacion_sha256,resolucion_sha256) values (?,?,?,?,?,?,?)",
                migration, company, store, sourceHash, planHash, simulationHash, resolutionHash);
        try (var query = connection.prepareStatement("select set_config('tpv.migration_id',?,true),set_config('tpv.migration_store_id',?,true)")) {
            bind(query, migration.toString(), store.toString()); query.execute();
        }
    }

    @Override public Map<String, Object> finish(Connection connection, UUID migration, UUID company, UUID store) throws SQLException {
        return finish(connection,migration,company,store,List.of());
    }

    @Override public Map<String, Object> finish(Connection connection, UUID migration, UUID company, UUID store,
            List<Map<String,Object>> sourceOnly) throws SQLException {
        return finish(connection,migration,company,store,sourceOnly,Map.of());
    }

    @Override public Map<String, Object> finish(Connection connection, UUID migration, UUID company, UUID store,
            List<Map<String,Object>> sourceOnly, Map<String,Object> sourceOnlyParties) throws SQLException {
        var sourceOnlyAudit = DesktopSourceOnlyTables.audit(JSON.valueToTree(sourceOnly));
        var partyAudit = DesktopPartyOmissionReceipt.read(JSON.valueToTree(sourceOnlyParties));
        // A fresh database can still have statistics for its empty/bootstrap state.
        // Autovacuum cannot see this uncommitted bulk load or our temporary tables.
        // Analyze in this same transaction before the unchanged reconciliation joins;
        // otherwise 10,000 products can produce quadratic nested-loop query plans.
        update(connection, """
                analyze migracion_correspondencia, migracion_apertura_operativa,
                    impuesto_tienda, almacen, familia, subfamilia, cliente, proveedor,
                    comercial, proveedor_comercial, producto, producto_identificador,
                    producto_precio, producto_proveedor, existencia, vale, vale_familia,
                    miembro, member_balance_lot, member_movement, documento,
                    documento_linea, documento_relacion, documento_pago
                """);
        var receipt = new LinkedHashMap<String, Object>();
        try (var query = connection.prepareStatement("""
                select archivo_sha256,transformacion_sha256,simulacion_sha256,resolucion_sha256,importado_en,voucher_code_policy
                from migracion_origen where id=? and empresa_id=? and tienda_id=? and estado='INICIADA'
                """)) {
            bind(query, migration, company, store);
            try (var row = query.executeQuery()) {
                if (!row.next()) throw rejected("IMPORT_TENANT_STATE_INVALID");
                receipt.put("version", 1); receipt.put("id", migration.toString());
                receipt.put("empresaId", company.toString()); receipt.put("tiendaId", store.toString());
                receipt.put("sourceSha256", row.getString(1)); receipt.put("planSha256", row.getString(2));
                receipt.put("simulationSha256", row.getString(3)); receipt.put("resolutionSha256", row.getString(4));
                receipt.put("importadoEn", row.getTimestamp(5).toInstant().toString());
                var policy = JSON.readTree(row.getString(6));
                DesktopVoucherProjection.verifyPolicy(policy);
                receipt.put("voucherCodePolicy", JSON.convertValue(policy, Map.class));
            }
        }
        var reconciliation = reconciliations(connection, migration, company, store);
        if (!reconciliation.keySet().equals(SCOPES)) throw rejected("IMPORT_SCOPES_INCOMPLETE");
        verifyPartyOmissions(reconciliation, MigrationSourceExpectations.partyOmissionCounts(partyAudit));
        verifyMappings(connection, migration, company, store, reconciliation);
        verifyOpenings(connection, migration, company, store, reconciliation);
        verifyHistory(connection, migration, company, store, reconciliation);
        receipt.put("estado", "COMPLETADA"); receipt.put("finalizadoEn", Instant.now().toString());
        receipt.put("reconciliaciones", receiptRows(reconciliation));
        if (!sourceOnlyAudit.isEmpty()) receipt.put("sourceOnlyTables",sourceOnlyAudit);
        if (!partyAudit.isEmpty()) receipt.put("sourceOnlyParties",partyAudit);
        int changed = update(connection, "update tienda set migracion_datos=?::jsonb where id=? and empresa_id=? and migracion_datos is null",
                JSON.writeValueAsString(receipt), store, company);
        if (changed != 1) throw rejected("INITIAL_INSTALLATION_REQUIRED");
        return receipt;
    }

    // JavaScript must receive exact decimal text, not IEEE-754 approximations.
    // The SQL/materialization checks above still compare BigDecimal values.
    static List<Map<String,Object>> receiptRows(Map<String,Map<String,Object>> reconciliation) {
        var rows = new ArrayList<Map<String,Object>>();
        for (var original : reconciliation.values()) {
            var row = new LinkedHashMap<>(original);
            for (String field : List.of("totalOrigen", "totalImportado")) {
                if (row.get(field) instanceof BigDecimal value) row.put(field, value.toPlainString());
            }
            rows.add(row);
        }
        return rows;
    }

    static void verifyExpectedSource(Connection connection, UUID migration, UUID company, UUID store,
            MigrationSourceExpectations expected) throws SQLException {
        try (var query = connection.prepareStatement("""
                select archivo_sha256,transformacion_sha256,voucher_code_policy from migracion_origen
                where id=? and empresa_id=? and tienda_id=? and estado='INICIADA'
                """)) {
            bind(query,migration,company,store);
            try (var row=query.executeQuery()) {
                if (!row.next() || !expected.sourceSha256().equalsIgnoreCase(row.getString(1))
                        || !expected.planSha256().equalsIgnoreCase(row.getString(2)))
                    throw rejected("IMPORT_SOURCE_EXPECTATIONS_HASH_MISMATCH");
                if (!JSON.valueToTree(DesktopVoucherProjection.policy()).equals(JSON.readTree(row.getString(3))))
                    throw rejected("IMPORT_VOUCHER_POLICY_MISMATCH");
            }
        }
        var reported = new LinkedHashMap<String,Long>();
        try (var query = connection.prepareStatement("""
                select ambito,registros_origen from migracion_reconciliacion
                where migracion_id=? and empresa_id=? and tienda_id=?
                """)) {
            bind(query,migration,company,store);
            try (var row=query.executeQuery()) {
                while(row.next()) if(reported.putIfAbsent(row.getString(1),row.getLong(2)) != null)
                    throw rejected("IMPORT_SOURCE_SCOPE_COVERAGE_MISMATCH");
            }
        }
        expected.verifyCounts(reported);
        verifyPartyOmissions(reconciliations(connection,migration,company,store), expected.authorizedPartyOmissions());
        long taxes=scalar(connection,"""
                select coalesce(sum(case when jsonb_typeof(d.origen_externo->'impuestos')='array'
                    then jsonb_array_length(d.origen_externo->'impuestos') else 0 end),0)
                from documento d join tienda t on t.id=d.tienda_id where d.estado='HISTORICO'
                    and d.origen_externo->>'migracion_id'=? and d.tienda_id=? and t.empresa_id=?
                """,migration.toString(),store,company);
        if(taxes != expected.historicalTaxRows()) throw rejected("IMPORT_SOURCE_TAX_COUNT_MISMATCH");
    }

    static void voucherPolicy(Connection connection, UUID migration, UUID company, UUID store, Map<String,Object> policy) {
        DesktopVoucherProjection.verifyPolicy(JSON.valueToTree(policy));
        if (update(connection, "update migracion_origen set voucher_code_policy=?::jsonb where id=? and empresa_id=? and tienda_id=? and estado='INICIADA'",
                JSON.writeValueAsString(policy), migration, company, store) != 1) throw rejected("IMPORT_TENANT_STATE_INVALID");
    }

    private static Map<String, Map<String, Object>> reconciliations(Connection connection, UUID migration, UUID company, UUID store) throws SQLException {
        var result = new LinkedHashMap<String, Map<String, Object>>();
        try (var query = connection.prepareStatement("""
                select ambito,registros_origen,registros_importados,registros_omitidos,total_origen,total_importado,resultado_codigo
                from migracion_reconciliacion where migracion_id=? and empresa_id=? and tienda_id=? order by ambito
                """)) {
            bind(query, migration, company, store);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    var item = new LinkedHashMap<String, Object>();
                    String scope = rows.getString(1);
                    item.put("ambito", scope); item.put("registrosOrigen", rows.getLong(2));
                    item.put("registrosImportados", rows.getLong(3)); item.put("registrosOmitidos", rows.getLong(4));
                    item.put("totalOrigen", rows.getBigDecimal(5)); item.put("totalImportado", rows.getBigDecimal(6));
                    item.put("resultadoCodigo", rows.getString(7)); result.put(scope, item);
                }
            }
        }
        return result;
    }

    private static void verifyPartyOmissions(Map<String,Map<String,Object>> reports, Map<String,Long> authorized) {
        authorized.forEach((scope, expected) -> {
            Map<String,Object> row = reports.get(scope);
            if (row == null || ((Number) row.get("registrosOmitidos")).longValue() != expected
                    || (expected > 0 && !MigrationSourceExpectations.PARTY_OMISSION_CODE.equals(row.get("resultadoCodigo"))))
                throw rejected("IMPORT_PARTY_OMISSION_MISMATCH_"+scope);
        });
    }

    private record Mapping(String scope, String entity, String destination) {}
    private static final List<Mapping> MAPPINGS = List.of(
            new Mapping("IMPUESTOS", "IMPUESTO", "select 1 from impuesto_tienda d where d.id=m.identificador_destino and d.tienda_id=m.tienda_id"),
            new Mapping("ALMACENES", "ALMACEN", "select 1 from almacen d where d.id=m.identificador_destino and d.tienda_id=m.tienda_id"),
            new Mapping("FAMILIAS", "FAMILIA", "select 1 from familia d where d.id=m.identificador_destino and d.tienda_id=m.tienda_id"),
            new Mapping("SUBFAMILIAS", "SUBFAMILIA", "select 1 from subfamilia d join familia f on f.id=d.familia_id where d.id=m.identificador_destino and f.tienda_id=m.tienda_id"),
            new Mapping("CLIENTES", "CLIENTE", "select 1 from cliente d where d.id=m.identificador_destino and d.empresa_id=m.empresa_id"),
            new Mapping("PROVEEDORES", "PROVEEDOR", "select 1 from proveedor d where d.id=m.identificador_destino and d.empresa_id=m.empresa_id"),
            new Mapping("CONTACTOS_PROVEEDOR", "CONTACTO_PROVEEDOR", "select 1 from comercial d join proveedor_comercial pc on pc.comercial_id=d.id join proveedor p on p.id=pc.proveedor_id where d.id=m.identificador_destino and d.empresa_id=m.empresa_id and p.empresa_id=m.empresa_id"),
            new Mapping("PRODUCTOS", "PRODUCTO", "select 1 from producto d where d.id=m.identificador_destino and d.tienda_id=m.tienda_id"),
            new Mapping("IDENTIFICADORES_PRODUCTO", "IDENTIFICADOR_PRODUCTO", "select 1 from producto_identificador d join producto p on p.id=d.producto_id where d.id=m.identificador_destino and d.tienda_id=m.tienda_id and p.tienda_id=m.tienda_id"),
            new Mapping("PRECIOS_PRODUCTO", "PRECIO_PRODUCTO", "select 1 from producto_precio d join producto p on p.id=d.producto_id where d.id=m.identificador_destino and p.tienda_id=m.tienda_id"),
            new Mapping("PRODUCTOS_PROVEEDORES", "PRODUCTO_PROVEEDOR", "select 1 from producto_proveedor d join producto p on p.id=d.producto_id join proveedor s on s.id=d.proveedor_id where d.id=m.identificador_destino and p.tienda_id=m.tienda_id and s.empresa_id=m.empresa_id"));

    private static void verifyMappings(Connection connection, UUID migration, UUID company, UUID store,
            Map<String, Map<String, Object>> reports) throws SQLException {
        long expected = 0;
        for (var mapping : MAPPINGS) {
            long actual = scalar(connection, "select count(*) from migracion_correspondencia m where migracion_id=? and empresa_id=? and tienda_id=? and entidad_destino=? and exists (" + mapping.destination() + ")",
                    migration, company, store, mapping.entity());
            requireCount(reports, mapping.scope(), actual); expected += actual;
        }
        if (expected != scalar(connection, "select count(*) from migracion_correspondencia")) throw rejected("IMPORT_MAPPING_DESTINATION_MISMATCH");
    }

    private record Opening(String scope, String entity, String destination, boolean monetary) {}
    private static final List<Opening> OPENINGS = List.of(
            new Opening("ESTADO_EXISTENCIAS", "EXISTENCIA", """
                select 1 from existencia d join producto p on p.id=d.producto_id join almacen a on a.id=d.almacen_id
                where d.id=m.identificador_destino and p.tienda_id=m.tienda_id and a.tienda_id=m.tienda_id and d.cantidad=m.valor_destino
                """, false),
            new Opening("ESTADO_VALES", "VALE", """
                select 1 from vale d join vale_familia f on f.id=d.familia_id where d.id=m.identificador_destino
                and d.tienda_id=m.tienda_id and f.empresa_id=m.empresa_id and d.saldo=m.valor_destino
                and d.codigo=m.identificador_origen and f.tienda_origen_id=m.tienda_id
                and d.impresion_snapshot->>'schemaVersion'='3'
                and ((d.tickets_origen='[]'::jsonb
                    and d.impresion_snapshot->'traceability'->0->>'documentNumber'=d.codigo
                    and d.impresion_snapshot->'traceability'->0->>'operation'='IMPORTACION_VALE')
                  or (d.impresion_snapshot->'traceability'->0->>'operation'='ORIGEN'
                    and exists (select 1 from documento h where h.tienda_id=d.tienda_id and h.estado='HISTORICO'
                        and h.origen_externo->>'migracion_id'=m.migracion_id::text
                        and h.origen_externo->>'numero'=d.impresion_snapshot->'traceability'->0->>'documentNumber'
                        and jsonb_build_array(h.origen_externo->>'numero')=d.tickets_origen)))
                and d.caduca_el is not distinct from m.caduca_el
                """, true),
            new Opening("ESTADO_FIDELIZACION", "SALDO_FIDELIZACION", """
                select 1 from member_balance_lot d join miembro p on p.id=d.miembro_id join member_movement v on v.id=d.source_movement_id
                where d.id=m.identificador_destino and p.empresa_id=m.empresa_id and p.member_code_store_id=m.tienda_id
                and d.balance_type='LOYALTY' and d.amount_original=m.valor_destino and d.amount_remaining=m.valor_destino
                and d.expires_at is not distinct from m.caduca_en and d.expired_at is null and p.member_points=0
                and v.miembro_id=p.id and v.empresa_id=m.empresa_id and v.tienda_id=m.tienda_id
                and v.balance_amount=m.valor_destino and v.type='AJUSTE_MANUAL_SALDO' and v.documento_id is null
                and p.member_balance=(select coalesce(sum(s.amount_remaining),0) from member_balance_lot s where s.miembro_id=p.id and s.balance_type='LOYALTY')
                and not exists (select 1 from member_wallet_bootstrap_snapshot b where b.empresa_id=m.empresa_id)
                """, true),
            new Opening("ESTADO_DEUDAS_CLIENTES", "DOCUMENTO_DEUDA_CLIENTE", debtDestination("APERTURA_DEUDA_CLIENTE"), true),
            new Opening("ESTADO_DEUDAS_PROVEEDORES", "DOCUMENTO_DEUDA_PROVEEDOR", debtDestination("APERTURA_DEUDA_PROVEEDOR"), true));

    private static String debtDestination(String type) {
        return "select 1 from documento d join tienda t on t.id=d.tienda_id where d.id=m.identificador_destino and d.tipo='" + type
                + "' and d.tienda_id=m.tienda_id and t.empresa_id=m.empresa_id and d.total=m.valor_destino"
                + " and d.origen_apertura->>'migracion_id'=m.migracion_id::text and not exists (select 1 from documento_pago p where p.documento_id=d.id)";
    }

    private static void verifyOpenings(Connection connection, UUID migration, UUID company, UUID store,
            Map<String, Map<String, Object>> reports) throws SQLException {
        long expected = 0;
        for (var opening : OPENINGS) {
            String sql = "select count(*),coalesce(sum(valor_destino),0) from migracion_apertura_operativa m where migracion_id=? and empresa_id=? and tienda_id=? and ambito=? and entidad_destino=? and exists (" + opening.destination() + ")";
            try (var query = connection.prepareStatement(sql)) {
                bind(query, migration, company, store, opening.scope(), opening.entity());
                try (var row = query.executeQuery()) {
                    row.next(); long actual = row.getLong(1); expected += actual;
                    requireCount(reports, opening.scope(), actual);
                    if (opening.monetary()) requireTotal(reports, opening.scope(), row.getBigDecimal(2));
                }
            }
        }
        if (expected != scalar(connection, "select count(*) from migracion_apertura_operativa")) throw rejected("IMPORT_OPENING_DESTINATION_MISMATCH");
    }

    private static void verifyHistory(Connection connection, UUID migration, UUID company, UUID store,
            Map<String, Map<String, Object>> reports) throws SQLException {
        for (String category : List.of("VENTA", "COMPRA")) {
            String scope = category.equals("VENTA") ? "HISTORICO_VENTAS" : "HISTORICO_COMPRAS";
            try (var query = connection.prepareStatement("""
                    select count(*),coalesce(sum(case when (d.origen_externo->>'incluir_en_agregados')::boolean then d.total else 0 end),0)
                    from documento d join tienda t on t.id=d.tienda_id where d.estado='HISTORICO'
                    and d.origen_externo->>'migracion_id'=? and d.tienda_id=? and t.empresa_id=?
                    and d.origen_externo->>'categoria'=?
                    """)) {
                bind(query, migration.toString(), store, company, category);
                try (var row = query.executeQuery()) {
                    row.next(); requireCount(reports, scope, row.getLong(1)); requireTotal(reports, scope, row.getBigDecimal(2));
                }
            }
        }
        try (var query = connection.prepareStatement("""
                select count(*),coalesce(sum(l.total),0) from documento_linea l join documento d on d.id=l.documento_id
                join tienda t on t.id=d.tienda_id where d.estado='HISTORICO' and d.origen_externo->>'migracion_id'=?
                and d.tienda_id=? and t.empresa_id=?
                """)) {
            bind(query, migration.toString(), store, company);
            try (var row = query.executeQuery()) {
                row.next(); requireCount(reports, "HISTORICO_LINEAS", row.getLong(1)); requireTotal(reports, "HISTORICO_LINEAS", row.getBigDecimal(2));
            }
        }
        requireCount(reports, "HISTORICO_RELACIONES", scalar(connection, """
                select count(*) from documento_relacion r join documento d on d.id=r.documento_id
                join tienda t on t.id=d.tienda_id where d.estado='HISTORICO' and d.origen_externo->>'migracion_id'=?
                and d.tienda_id=? and t.empresa_id=?
                """, migration.toString(), store, company));
    }

    private static void requireCount(Map<String, Map<String, Object>> reports, String scope, long actual) {
        if (((Number) reports.get(scope).get("registrosImportados")).longValue() != actual) throw rejected("IMPORT_COUNT_MISMATCH_" + scope);
    }
    private static void requireTotal(Map<String, Map<String, Object>> reports, String scope, BigDecimal actual) {
        Object expected = reports.get(scope).get("totalImportado");
        if (!(expected instanceof BigDecimal amount) || amount.compareTo(actual) != 0) throw rejected("IMPORT_TOTAL_MISMATCH_" + scope);
    }
    private static long scalar(Connection connection, String sql, Object... args) throws SQLException {
        try (var query = connection.prepareStatement(sql)) {
            bind(query, args); try (var rows = query.executeQuery()) { rows.next(); return rows.getLong(1); }
        }
    }
    private static IllegalStateException rejected(String code) { return new IllegalStateException(code); }
}
