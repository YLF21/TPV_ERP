package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.MigrationImportSql.*;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Opens receivables/payables without generating a sale, loyalty, tax, stock or cash movement. */
public final class DesktopDebtImportWriter {
    private final Connection connection;
    private final UUID migration, company, store;

    public DesktopDebtImportWriter(Connection connection, UUID migration, UUID company, UUID store) {
        this.connection = connection; this.migration = migration; this.company = company; this.store = store;
    }

    public void write(DesktopMigrationSession session, JsonNode plan) {
        var debts = LegacyOpeningDebtPlan.inspect(session, plan);
        try {
            if (connection.getAutoCommit()) throw new IllegalStateException("IMPORT_TRANSACTION_REQUIRED");
            Timestamp importedAt;
            try (var statement = connection.prepareStatement("""
                    select importado_en from migracion_origen
                    where id=? and empresa_id=? and tienda_id=? and estado='INICIADA'
                    """)) {
                bind(statement, migration, company, store);
                try (var row = statement.executeQuery()) {
                    if (!row.next()) throw new IllegalStateException("IMPORT_TENANT_STATE_INVALID");
                    importedAt = row.getTimestamp(1);
                }
            }
            for (boolean supplier : new boolean[] {false, true}) {
                String scope = supplier ? "ESTADO_DEUDAS_PROVEEDORES" : "ESTADO_DEUDAS_CLIENTES";
                String entity = supplier ? "DOCUMENTO_DEUDA_PROVEEDOR" : "DOCUMENTO_DEUDA_CLIENTE";
                String type = supplier ? "APERTURA_DEUDA_PROVEEDOR" : "APERTURA_DEUDA_CLIENTE";
                long sourceCount = 0, imported = 0;
                BigDecimal sum = BigDecimal.ZERO;
                for (var debt : debts) {
                    if (debt.supplier() != supplier) continue;
                    sourceCount++;
                    if (debt.outstanding().signum() == 0) continue;
                    UUID party = mappedParty(supplier, debt.partyId());
                    UUID target = id(migration, entity, debt.table() + ":" + debt.sourceId());
                    Map<String, Object> metadata = new LinkedHashMap<>();
                    metadata.put("migracion_id", migration); metadata.put("empresa_id", company);
                    metadata.put("tabla", debt.table()); metadata.put("id", debt.sourceId()); metadata.put("tercero_id", debt.partyId());
                    metadata.put("total_original", debt.originalTotal()); metadata.put("pagado_original", debt.originallyPaid());
                    metadata.put("sha256", hash(debt.source()));
                    update(connection, """
                            insert into documento(id,tienda_id,tipo,estado,numero,fecha,creado_en,
                                cliente_id,proveedor_id,total,base_total,impuesto_total,origen_stock,origen_apertura)
                            values (?,?,?,'PENDIENTE',null,?,?,?,?,?,0,0,false,cast(? as jsonb))
                            """, target, store, type, debt.date(), importedAt, supplier ? null : party,
                            supplier ? party : null, debt.outstanding(), JsonMapper.builder().build().writeValueAsString(metadata));
                    update(connection, """
                            insert into migracion_apertura_operativa(id,migracion_id,empresa_id,tienda_id,ambito,
                                tabla_origen,identificador_origen,contenido_origen_sha256,entidad_destino,
                                identificador_destino,valor_destino,puntos_convertidos,caduca_el,caduca_en)
                            values (?,?,?,?,?,?,?,?,?,?,?,null,null,null)
                            """, id(migration, "OPEN:" + entity, debt.table() + ":" + debt.sourceId()),
                            migration, company, store, scope, debt.table(), debt.sourceId(), hash(debt.source()),
                            entity, target, debt.outstanding());
                    imported++; sum = sum.add(debt.outstanding());
                }
                reconciliation(connection, migration, company, store, scope, sourceCount, imported,
                        sourceCount - imported, sum, sum, sourceCount > imported ? "DEUDA_SALDADA" : null);
            }
        } catch (SQLException e) { throw new IllegalStateException("IMPORT_WRITE_REJECTED", e); }
    }

    private UUID mappedParty(boolean supplier, String sourceId) throws SQLException {
        try (var statement = connection.prepareStatement("""
                select identificador_destino from migracion_correspondencia
                where migracion_id=? and empresa_id=? and tienda_id=? and entidad_destino=?
                  and tabla_origen=? and (identificador_origen=? or
                    (identificador_origen ~ '^[0-9]+$'
                    and coalesce(nullif(ltrim(identificador_origen,'0'),''),'0')=?))
                """)) {
            bind(statement, migration, company, store, supplier ? "PROVEEDOR" : "CLIENTE",
                    supplier ? "proveedor" : "cliente", sourceId, sourceId);
            try (var row = statement.executeQuery()) {
                if (!row.next()) throw new IllegalArgumentException("DEBT_PARTY_UNRESOLVED");
                UUID result = row.getObject(1, UUID.class);
                if (row.next() || result == null) throw new IllegalArgumentException("DEBT_PARTY_UNRESOLVED");
                return result;
            }
        }
    }
}
