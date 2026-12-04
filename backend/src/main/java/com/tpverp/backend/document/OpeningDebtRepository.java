package com.tpverp.backend.document;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Dedicated JDBC access: opening balances are deliberately excluded from the sales JPA entity. */
@Repository
public class OpeningDebtRepository {
    private final JdbcTemplate jdbc;
    public OpeningDebtRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Debt(UUID id, UUID partyId, String partyName, String sourceReference, boolean supplier, LocalDate date, String status,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal opening,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal paid,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal outstanding, long version) {}
    public record Payment(UUID id, UUID documentId, UUID methodId, BigDecimal amount,
            String reference, LocalDate transferDate) {}
    public record CollectedByMethod(String methodName, BigDecimal amount) {}

    /** Opening balances are never sales, even when their source date is today's business date.
     * Uses payment time and existing store/warehouse scope; no terminal filter exists in the daily report.
     */
    public List<CollectedByMethod> customerCollections(UUID storeId, UUID companyId,
            UUID warehouseId, Instant from, Instant to) {
        return jdbc.query("""
                select m.nombre, sum(p.importe) amount
                from documento_pago p
                join documento d on d.id = p.documento_id
                join tienda t on t.id = d.tienda_id
                join metodo_pago m on m.id = p.metodo_pago_id and m.empresa_id = t.empresa_id
                where d.tienda_id = ? and t.empresa_id = ?
                  and d.tipo = 'APERTURA_DEUDA_CLIENTE'
                  and d.estado in ('PENDIENTE','PARCIAL','PAGADO')
                  and d.origen_apertura is not null and d.origen_externo is null
                  and t.migracion_datos ->> 'estado' = 'COMPLETADA'
                  and t.migracion_datos ->> 'id' = d.origen_apertura ->> 'migracion_id'
                  and t.empresa_id::text = d.origen_apertura ->> 'empresa_id'
                  and p.creado_en >= ? and p.creado_en < ?
                  and (cast(? as uuid) is null or d.almacen_id = ?)
                group by m.nombre
                order by m.nombre
                """, (row, ignored) -> new CollectedByMethod(row.getString("nombre"), row.getBigDecimal("amount")),
                storeId, companyId, Timestamp.from(from), Timestamp.from(to), warehouseId, warehouseId);
    }

    public void lockRequest(UUID requestId) { lock("opening-debt-request:" + requestId); }
    public void lockCashClose(UUID terminalId) { lock("cash-close-terminal:" + terminalId); }
    private void lock(String key) {
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?,0))", rs -> {}, key);
    }

    public Optional<Debt> lockDebt(UUID id, UUID storeId, UUID companyId, boolean supplier) {
        var locked = jdbc.query("""
                select d.id from documento d join tienda t on t.id=d.tienda_id
                where d.id=? and d.tienda_id=? and t.empresa_id=? and d.tipo=?
                  and d.origen_apertura is not null and d.origen_externo is null for update of d
                """, (rs, n) -> rs.getObject(1, UUID.class), id, storeId, companyId, type(supplier));
        return locked.isEmpty() ? Optional.empty() : detail(id, storeId, companyId, supplier);
    }

    public Optional<Debt> detail(UUID id, UUID storeId, UUID companyId, boolean supplier) {
        return jdbc.query(select() + " and d.id=?", this::debt, storeId, companyId, type(supplier), id)
                .stream().findFirst();
    }
    public List<Debt> list(UUID storeId, UUID companyId, boolean supplier, int offset, int limit) {
        return list(storeId, companyId, supplier, null, offset, limit);
    }
    public List<Debt> list(UUID storeId, UUID companyId, boolean supplier, UUID partyId, int offset, int limit) {
        String filter = supplier ? "d.proveedor_id" : "d.cliente_id";
        return jdbc.query(select() + " and (cast(? as uuid) is null or " + filter + " = ?) order by d.fecha,d.id limit ? offset ?",
                this::debt, storeId, companyId, type(supplier), partyId, partyId, limit, offset);
    }
    public Optional<Payment> payment(UUID requestId) {
        return jdbc.query("""
                select id,documento_id,metodo_pago_id,importe,referencia,fecha_transferencia
                from documento_pago where request_id=?
                """, (rs, n) -> new Payment(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getBigDecimal(4), rs.getString(5),
                rs.getObject(6, LocalDate.class)), requestId).stream().findFirst();
    }
    public Optional<UUID> lockOpenCashSession(UUID terminalId, UUID storeId) {
        return jdbc.query("""
                select id from sesion_caja where terminal_id=? and tienda_id=? and estado='ABIERTA' for update
                """, (rs, n) -> rs.getObject(1, UUID.class), terminalId, storeId).stream().findFirst();
    }

    public UUID insertPayment(Debt debt, UUID methodId, OpeningDebtService.PaymentRequest request,
            UUID userId, UUID terminalId, UUID storeId, UUID cashSession, Instant now) {
        if (debt.supplier() && cashSession != null) {
            throw new IllegalArgumentException("Supplier cash must use the cash withdrawal policy");
        }
        UUID paymentId = UUID.randomUUID();
        jdbc.update("""
                insert into documento_pago(id,documento_id,metodo_pago_id,posicion,importe,principal,
                    referencia,fecha_transferencia,request_id,terminal_cobro_id,creado_en)
                select ?,?,?,coalesce(max(posicion),0)+1,?,false,?,?,?,?,?
                from documento_pago where documento_id=?
                """, paymentId, debt.id(), methodId, request.amount(), request.reference(), request.transferDate(),
                request.requestId(), terminalId, Timestamp.from(now), debt.id());
        BigDecimal pending = debt.outstanding().subtract(request.amount());
        jdbc.update("update documento set estado=?,version=version+1 where id=?",
                pending.signum() == 0 ? "PAGADO" : "PARCIAL", debt.id());
        if (cashSession != null) {
            jdbc.update("""
                    insert into movimiento_caja(id,tienda_id,terminal_id,sesion_caja_id,tipo,importe,
                        creado_en,usuario_id,comentario,documento_id,documento_pago_id)
                    values (?,?,?,?,?,?,?,?,?,?,?)
                    """, UUID.randomUUID(), storeId, terminalId, cashSession,
                    "COBRO_EFECTIVO", request.amount(), Timestamp.from(now), userId,
                    "Cobro deuda de apertura", debt.id(), paymentId);
        }
        jdbc.update("""
                insert into documento_evento_operativo(id,documento_id,tienda_id,tipo,usuario_id,terminal_id,
                    ocurrido_en,datos) values (?,?,?,?,?,?,?,jsonb_build_object(
                    'operacion',?,'documentoPagoId',cast(? as text),'importe',cast(? as numeric)))
                """, UUID.randomUUID(), debt.id(), storeId, debt.supplier() ? "MODIFICADO" : "COBRADO",
                userId, terminalId, Timestamp.from(now), debt.supplier() ? "PAGO_DEUDA_APERTURA" : "COBRO_DEUDA_APERTURA",
                paymentId, request.amount());
        return paymentId;
    }

    private static String type(boolean supplier) {
        return supplier ? "APERTURA_DEUDA_PROVEEDOR" : "APERTURA_DEUDA_CLIENTE";
    }
    private static String select() {
        return """
                select d.id,coalesce(d.cliente_id,d.proveedor_id) party_id,
                    coalesce(c.nombre_fiscal,s.razon_social) party_name,
                    d.origen_apertura->>'id' source_reference,d.tipo,d.fecha,d.estado,d.total,
                    coalesce((select sum(p.importe) from documento_pago p where p.documento_id=d.id),0) paid,d.version
                from documento d join tienda t on t.id=d.tienda_id
                left join cliente c on c.id=d.cliente_id and c.empresa_id=t.empresa_id
                left join proveedor s on s.id=d.proveedor_id and s.empresa_id=t.empresa_id
                where d.tienda_id=? and t.empresa_id=? and d.tipo=?
                  and d.origen_apertura is not null and d.origen_externo is null
                """;
    }
    private Debt debt(ResultSet rs, int ignored) throws SQLException {
        BigDecimal total = rs.getBigDecimal("total"), paid = rs.getBigDecimal("paid");
        return new Debt(rs.getObject("id", UUID.class), rs.getObject("party_id", UUID.class),
                rs.getString("party_name"), rs.getString("source_reference"),
                type(true).equals(rs.getString("tipo")), rs.getObject("fecha", LocalDate.class),
                rs.getString("estado"), total, paid, total.subtract(paid), rs.getLong("version"));
    }
}
