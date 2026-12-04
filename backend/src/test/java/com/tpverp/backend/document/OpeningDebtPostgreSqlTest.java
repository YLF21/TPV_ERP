package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.party.CustomerRepository;
import com.tpverp.backend.persistence.FlywayPostgreSqlConfiguration;
import com.tpverp.backend.terminal.CurrentTerminal;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.support.TransactionTemplate;

/** Opt-in integration: all business rows are fictional and confined to a disposable random schema. */
class OpeningDebtPostgreSqlTest {
    @Test void realOpeningAndSettlementPreserveBalancesDirectionIdempotencyAndCreditExposure() throws Exception {
        String url = System.getenv("TPV_ERP_TEST_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "Requires an explicitly configured test database");
        String user = System.getenv("TPV_ERP_TEST_DB_USER"), password = System.getenv("TPV_ERP_TEST_DB_PASSWORD");
        String schema = "opening_debt_test_" + UUID.randomUUID().toString().replace("-", "");
        try {
            FlywayPostgreSqlConfiguration.disableTransactionalLock(Flyway.configure())
                    .dataSource(url, user, password).schemas(schema).defaultSchema(schema).createSchemas(true)
                    .target("308").load().migrate();
            try (var connection = DriverManager.getConnection(url, user, password)) {
                try (var statement = connection.createStatement()) { statement.execute("set search_path to " + schema + ",public"); }
                var dataSource = new SingleConnectionDataSource(connection, true);
                var jdbc = new JdbcTemplate(dataSource);
                var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
                var fixture = new Fixture(jdbc);
                transaction.executeWithoutResult(status -> fixture.open());
                assertThat(count(jdbc, "documento_pago")).isZero();
                assertThat(count(jdbc, "movimiento_caja")).isZero();
                assertThat(count(jdbc, "member_balance_movement")).isZero();
                assertThat(count(jdbc, "registro_fiscal")).isZero();
                assertThat(count(jdbc, "documento_linea")).isZero();
                assertThat(fixture.exposure()).isEqualByComparingTo("100");

                for (boolean supplierDebt : new boolean[] {false, true}) {
                    UUID partyId = supplierDebt ? fixture.supplier : fixture.customer;
                    UUID documentId = supplierDebt ? fixture.payable : fixture.receivable;
                    assertThat(fixture.service.list(supplierDebt, partyId, 0, 1, fixture.auth))
                            .extracting(OpeningDebtRepository.Debt::id).containsExactly(documentId);
                    assertThat(fixture.service.list(supplierDebt, partyId, 1, 1, fixture.auth)).isEmpty();
                    assertThat(fixture.service.list(supplierDebt, UUID.randomUUID(), 0, 1, fixture.auth)).isEmpty();
                    var wrongPartyRequest = fixture.request(fixture.cash, "10", null);
                    assertThatThrownBy(() -> transaction.execute(status -> fixture.service.pay(supplierDebt,
                            documentId, UUID.randomUUID(), wrongPartyRequest, fixture.auth)))
                            .hasMessage("DEBT_NOT_FOUND");
                }
                assertThat(count(jdbc, "documento_pago")).isZero();

                var partial = fixture.request(fixture.cash, "30", null);
                var first = transaction.execute(status -> fixture.service.pay(false, fixture.receivable, fixture.customer, partial, fixture.auth));
                assertThat(first.debt().status()).isEqualTo("PARCIAL");
                assertThat(first.debt().outstanding()).isEqualByComparingTo("70");
                var replay = transaction.execute(status -> fixture.service.pay(false, fixture.receivable, partial, fixture.auth));
                assertThat(replay.paymentId()).isEqualTo(first.paymentId());
                var scopedReplay = transaction.execute(status -> fixture.service.pay(false, fixture.receivable,
                        fixture.customer, partial, fixture.auth));
                assertThat(scopedReplay.paymentId()).isEqualTo(first.paymentId());
                assertThatThrownBy(() -> transaction.execute(status -> fixture.service.pay(false, fixture.receivable,
                        UUID.randomUUID(), partial, fixture.auth))).hasMessage("DEBT_NOT_FOUND");
                assertThat(count(jdbc, "documento_pago")).isOne();
                assertThat(fixture.exposure()).isEqualByComparingTo("70");
                assertThatThrownBy(() -> transaction.execute(status -> fixture.service.pay(false, fixture.receivable,
                        fixture.request(fixture.cash, "71", null), fixture.auth)))
                        .hasMessage("DEBT_PAYMENT_EXCEEDS_OUTSTANDING");
                assertThat(count(jdbc, "documento_pago")).isOne();
                var settled = transaction.execute(status -> fixture.service.pay(false, fixture.receivable,
                        fixture.request(fixture.cash, "70", null), fixture.auth));
                assertThat(settled.debt().status()).isEqualTo("PAGADO");
                assertThat(fixture.exposure()).isEqualByComparingTo("0");

                // The dedicated cash suite verifies the real withdrawal policies. Here verify that
                // any rejection from that boundary rolls back the JDBC payment and debt update.
                when(fixture.cashService.withdrawalForOpeningDebt(any(), any(), any(), any(), any()))
                        .thenThrow(new IllegalArgumentException("message.cash.withdrawal_exceeds_available_cash"));
                assertThatThrownBy(() -> transaction.execute(status -> fixture.service.pay(true, fixture.payable,
                        fixture.request(fixture.cash, "20", null), fixture.auth)))
                        .hasMessage("message.cash.withdrawal_exceeds_available_cash");
                assertThat(count(jdbc, "documento_pago")).isEqualTo(2);
                assertThat(jdbc.queryForObject("select estado from documento where id=?", String.class, fixture.payable))
                        .isEqualTo("PENDIENTE");
                var supplierPartial = transaction.execute(status -> fixture.service.pay(true, fixture.payable,
                        fixture.request(fixture.transfer, "20", "BANK-PARTIAL"), fixture.auth));
                assertThat(supplierPartial.debt().outstanding()).isEqualByComparingTo("60");
                jdbc.update("update sesion_caja set estado='CERRADA',cerrada_en=now(),usuario_cierre_id=? where id=?",
                        fixture.operator, fixture.cashSession);
                var futureTransfer = new OpeningDebtService.PaymentRequest(UUID.randomUUID(), fixture.transfer.getId(),
                        new BigDecimal("60"), "BANK-FUTURE", LocalDate.of(2026, 9, 27));
                assertThatThrownBy(() -> transaction.execute(status -> fixture.service.pay(true, fixture.payable,
                        futureTransfer, fixture.auth))).hasMessage("message.payment.transfer_date_cannot_be_future");
                assertThat(count(jdbc, "documento_pago")).isEqualTo(3);
                var supplierSettled = transaction.execute(status -> fixture.service.pay(true, fixture.payable,
                        fixture.request(fixture.transfer, "60", "BANK-TEST-1"), fixture.auth));
                assertThat(supplierSettled.debt().status()).isEqualTo("PAGADO");
                assertThat(supplierSettled.debt().outstanding()).isEqualByComparingTo("0");
                assertThat(count(jdbc, "documento_pago")).isEqualTo(4);
                assertThat(count(jdbc, "movimiento_caja")).isEqualTo(2);
                assertThat(jdbc.queryForObject("select sum(importe) from movimiento_caja where tipo='COBRO_EFECTIVO'", BigDecimal.class))
                        .isEqualByComparingTo("100");
                assertThat(jdbc.queryForObject("select count(*) from movimiento_caja where tipo='RETIRADA'", Long.class))
                        .isZero();
                assertThat(count(jdbc, "documento_evento_operativo")).isEqualTo(4);
                var collections = new OpeningDebtRepository(jdbc);
                Instant paidAt = Instant.parse("2026-09-26T12:00:00Z");
                // Two customer cash payments total 100; the two supplier transfers must not enter receipts.
                assertThat(collections.customerCollections(fixture.store, fixture.company, null,
                        paidAt, paidAt.plusSeconds(1))).singleElement().satisfies(row -> {
                            assertThat(row.methodName()).isEqualTo("EFECTIVO");
                            assertThat(row.amount()).isEqualByComparingTo("100");
                        });
                assertThat(collections.customerCollections(fixture.store, fixture.company, null,
                        paidAt.minusSeconds(1), paidAt)).isEmpty();
                assertThat(collections.customerCollections(fixture.store, UUID.randomUUID(), null,
                        paidAt, paidAt.plusSeconds(1))).isEmpty();
                assertThat(collections.customerCollections(UUID.randomUUID(), fixture.company, null,
                        paidAt, paidAt.plusSeconds(1))).isEmpty();
                assertThat(collections.customerCollections(fixture.store, fixture.company, UUID.randomUUID(),
                        paidAt, paidAt.plusSeconds(1))).isEmpty();
                assertThat(count(jdbc, "member_balance_movement")).isZero();
                assertThat(count(jdbc, "registro_fiscal")).isZero();
                assertThat(jdbc.queryForObject("select count(*) from documento where total in (100,80) and almacen_id is null and creado_por is null", Long.class))
                        .isEqualTo(2);
            }
        } finally {
            if (!schema.matches("opening_debt_test_[a-f0-9]{32}")) throw new IllegalStateException("TEST_SCHEMA_INVALID");
            try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
                statement.execute("drop schema if exists " + schema + " cascade");
            }
        }
    }

    private static long count(JdbcTemplate jdbc, String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    private static final class Fixture {
        final UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID(),
                customer = UUID.randomUUID(), supplier = UUID.randomUUID(), operator = UUID.randomUUID(),
                terminal = UUID.randomUUID(), role = UUID.randomUUID(), cashSession = UUID.randomUUID(),
                receivable = UUID.randomUUID(), payable = UUID.randomUUID();
        final PaymentMethod cash = new PaymentMethod(company, "EFECTIVO", true);
        final PaymentMethod transfer = new PaymentMethod(company, "TRANSFERENCIA", true, true, false);
        final UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("admin", "test-token",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        final JdbcTemplate jdbc;
        final OpeningDebtService service;
        final com.tpverp.backend.cash.CashSessionService cashService = mock(com.tpverp.backend.cash.CashSessionService.class);
        Fixture(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
            var organization = mock(CurrentOrganization.class, RETURNS_DEEP_STUBS);
            var terminals = mock(CurrentTerminal.class);
            var methods = mock(PaymentMethodRepository.class);
            when(organization.currentStore().getId()).thenReturn(store);
            when(organization.currentStore().getTimezone()).thenReturn("Atlantic/Canary");
            when(organization.currentCompany().getId()).thenReturn(company);
            when(organization.currentUser(auth).getId()).thenReturn(operator);
            when(terminals.terminalId(auth)).thenReturn(terminal);
            when(methods.findByIdAndEmpresaId(cash.getId(), company)).thenReturn(Optional.of(cash));
            when(methods.findByIdAndEmpresaId(transfer.getId(), company)).thenReturn(Optional.of(transfer));
            service = new OpeningDebtService(new OpeningDebtRepository(jdbc), methods, organization, terminals,
                    Clock.fixed(Instant.parse("2026-09-26T12:00:00Z"), ZoneOffset.UTC), cashService);
        }
        void open() {
            String address = "{\"linea1\":\"x\",\"ciudad\":\"x\",\"codigoPostal\":\"1\",\"provincia\":\"x\",\"pais\":\"ES\"}";
            jdbc.update("insert into empresa(id,tax_id,razon_social,domicilio_fiscal) values (?,'TEST-DEBT','Test',cast(? as jsonb))", company, address);
            jdbc.update("""
                    insert into tienda(id,empresa_id,nombre,direccion,address_normalized_hash,timezone,moneda,locale,codigo_tienda)
                    values (?,?,'Test',cast(? as jsonb),'debt-test','Atlantic/Canary','EUR','es-ES','001')
                    """, store, company, address);
            // V1 requires protected=true for the reserved ADMIN name on both role and user.
            jdbc.update("insert into rol(id,tienda_id,nombre,protegido) values (?,?,'ADMIN',true)", role, store);
            jdbc.update("insert into usuario(id,tienda_id,nombre,user_name,password_hash,rol_id,protegido) values (?,?,'ADMIN','Admin','test',?,true)", operator, store, role);
            jdbc.update("insert into terminal(id,tienda_id,nombre,tipo,credential_hash,activa,aprobada) values (?,?,'TPV TEST','TERMINAL_VENTA','test',true,true)", terminal, store);
            jdbc.update("insert into cliente(id,empresa_id,client_id,client_code_store_id,nombre_fiscal,tipo_documento,numero_documento) values (?,?,'C-001-000001',?,'Test customer','OTRO','TEST-C')", customer, company, store);
            jdbc.update("insert into proveedor(id,empresa_id,supplier_id,razon_social,tipo_documento,numero_documento) values (?,?,'S-000001','Test supplier','OTRO','TEST-S')", supplier, company);
            for (PaymentMethod method : List.of(cash, transfer))
                jdbc.update("insert into metodo_pago(id,empresa_id,nombre,requiere_referencia,abre_caja_registradora) values (?,?,?,?,?)",
                        method.getId(), company, method.getNombre(), method.isRequiereReferencia(), method.isCash());
            jdbc.update("insert into sesion_caja(id,tienda_id,terminal_id,usuario_apertura_id,abierta_en,fondo_inicial,estado) values (?,?,?,?,now(),100,'ABIERTA')",
                    cashSession, store, terminal, operator);
            jdbc.execute("create temporary table migracion_origen(id uuid,empresa_id uuid,tienda_id uuid,estado text) on commit drop");
            jdbc.update("insert into migracion_origen values (?,?,?,'INICIADA')", migration, company, store);
            opening(receivable, false, "100"); opening(payable, true, "80");
            jdbc.update("""
                    update tienda set migracion_datos=jsonb_build_object('id',cast(? as text),'empresaId',cast(? as text),
                        'tiendaId',cast(? as text),'estado','COMPLETADA','version',1) where id=?
                    """, migration, company, store, store);
        }
        private void opening(UUID document, boolean isSupplier, String amount) {
            String metadata = "{\"migracion_id\":\"" + migration + "\",\"empresa_id\":\"" + company
                    + "\",\"tabla\":\"" + (isSupplier ? "otrosinpagado" : "ticketsincobrado")
                    + "\",\"id\":\"1\",\"sha256\":\"" + "A".repeat(64) + "\"}";
            jdbc.update("""
                    insert into documento(id,tienda_id,tipo,estado,fecha,creado_en,cliente_id,proveedor_id,total,
                        base_total,impuesto_total,origen_apertura)
                    values (?,?,?,'PENDIENTE',current_date,now(),?,?,?,0,0,cast(? as jsonb))
                    """, document, store, isSupplier ? "APERTURA_DEUDA_PROVEEDOR" : "APERTURA_DEUDA_CLIENTE",
                    isSupplier ? null : customer, isSupplier ? supplier : null, new BigDecimal(amount), metadata);
        }
        OpeningDebtService.PaymentRequest request(PaymentMethod method, String amount, String reference) {
            return new OpeningDebtService.PaymentRequest(UUID.randomUUID(), method.getId(), new BigDecimal(amount), reference,
                    method.isTransfer() ? LocalDate.of(2026, 9, 26) : null);
        }
        BigDecimal exposure() throws ReflectiveOperationException {
            String sql = CustomerRepository.class.getMethod("outstandingDebt", UUID.class)
                    .getAnnotation(org.springframework.data.jpa.repository.Query.class).value().replace(":customerId", "?");
            return jdbc.queryForObject(sql, BigDecimal.class, customer);
        }
    }
}
