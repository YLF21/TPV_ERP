package com.tpverp.backend.party;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.math.BigDecimal;
import java.time.LocalDate;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;

public interface CustomerRepository extends JpaRepository<Customer, UUID> {

    List<Customer> findByCompanyIdOrderByFiscalName(UUID companyId);

    List<Customer> findByCompanyIdAndIdIn(UUID companyId, Collection<UUID> ids);

    Optional<Customer> findByCompanyIdAndDocumentTypeAndDocumentNumber(
            UUID companyId, DocumentType documentType, String documentNumber);

    Optional<Customer> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<Customer> findByCompanyIdAndSaasCustomerId(UUID companyId, UUID saasCustomerId);

    @Query(value = """
            select * from cliente where empresa_id = :companyId
              and customer_document_key(numero_documento) = :number
            """, nativeQuery = true)
    Optional<Customer> findByCompanyAndNormalizedDocument(@Param("companyId") UUID companyId,
            @Param("number") String number);

    @Query("""
            select customer
            from Customer customer
            where customer.company.id = :companyId
              and (
                    lower(customer.clientId) like lower(concat('%', :query, '%'))
                 or lower(customer.fiscalName) like lower(concat('%', :query, '%'))
                 or lower(customer.documentNumber) like lower(concat('%', :query, '%'))
              )
            order by customer.activo desc, customer.fiscalName asc, customer.clientId asc
            """)
    List<Customer> searchSaleOptions(
            @Param("companyId") UUID companyId,
            @Param("query") String query,
            Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select customer from Customer customer where customer.id = :id and customer.company.id = :companyId")
    Optional<Customer> findLockedByIdAndCompanyId(
            @Param("id") UUID id, @Param("companyId") UUID companyId);

    @Query(value = """
            select coalesce(sum(document.total - coalesce(payment.paid, 0)), 0)
            from documento document
            left join (
                select documento_id, sum(importe) as paid
                from documento_pago
                group by documento_id
            ) payment on payment.documento_id = document.id
            where document.cliente_id = :customerId
              and (document.tipo in ('ALBARAN_VENTA','FACTURA_VENTA','APERTURA_DEUDA_CLIENTE')
                  or (document.tipo = 'TICKET' and document.cuenta_cobrar = true))
              and document.estado in ('PENDIENTE','PARCIAL')
              and not exists (
                  select 1 from documento_relacion relation
                  join documento invoice on invoice.id = relation.documento_id
                  where relation.origen_id = document.id
                    and relation.tipo = 'FACTURA_DE'
                    and invoice.estado not in ('BORRADOR','ANULADO')
              )
            """, nativeQuery = true)
    BigDecimal outstandingDebt(@Param("customerId") UUID customerId);

    @Query(value = """
            select coalesce(sum(document.total - coalesce(payment.paid, 0)), 0)
            from documento document
            left join (
                select documento_id, sum(importe) as paid
                from documento_pago
                group by documento_id
            ) payment on payment.documento_id = document.id
            where document.cliente_id = :customerId
              and (document.tipo in ('ALBARAN_VENTA','FACTURA_VENTA','APERTURA_DEUDA_CLIENTE')
                  or (document.tipo = 'TICKET' and document.cuenta_cobrar = true))
              and document.estado in ('PENDIENTE','PARCIAL')
              and document.fecha_vencimiento < :businessDate
              and not exists (
                  select 1 from documento_relacion relation
                  join documento invoice on invoice.id = relation.documento_id
                  where relation.origen_id = document.id
                    and relation.tipo = 'FACTURA_DE'
                    and invoice.estado not in ('BORRADOR','ANULADO')
              )
            """, nativeQuery = true)
    BigDecimal overdueDebt(
            @Param("customerId") UUID customerId,
            @Param("businessDate") LocalDate businessDate);

    interface CustomerDebtSummary {
        UUID getCustomerId();
        BigDecimal getOutstandingDebt();
        BigDecimal getOverdueDebt();
    }

    interface StoreOpeningDebtSummary {
        BigDecimal getOutstandingDebt();
        long getOpenDocumentCount();
    }

    @Query(value = """
            select coalesce(sum(document.total - coalesce(payment.paid, 0)), 0) as outstandingDebt,
                   count(*) as openDocumentCount
            from documento document
            left join (select documento_id, sum(importe) paid from documento_pago group by documento_id) payment
                on payment.documento_id = document.id
            where document.cliente_id = :customerId and document.tienda_id = :storeId
              and document.tipo = 'APERTURA_DEUDA_CLIENTE' and document.estado in ('PENDIENTE','PARCIAL')
              and document.origen_apertura is not null and document.total > coalesce(payment.paid, 0)
            """, nativeQuery = true)
    StoreOpeningDebtSummary storeOpeningDebtSummary(@Param("customerId") UUID customerId, @Param("storeId") UUID storeId);

    @Query(value = """
            select document.cliente_id as customerId,
                   coalesce(sum(document.total - coalesce(payment.paid, 0)), 0) as outstandingDebt,
                   coalesce(sum(case
                       when document.fecha_vencimiento < :businessDate
                       then document.total - coalesce(payment.paid, 0)
                       else 0 end), 0) as overdueDebt
            from documento document
            left join (
                select documento_id, sum(importe) as paid
                from documento_pago
                group by documento_id
            ) payment on payment.documento_id = document.id
            where document.cliente_id in (:customerIds)
              and (document.tipo in ('ALBARAN_VENTA','FACTURA_VENTA','APERTURA_DEUDA_CLIENTE')
                  or (document.tipo = 'TICKET' and document.cuenta_cobrar = true))
              and document.estado in ('PENDIENTE','PARCIAL')
              and not exists (
                  select 1 from documento_relacion relation
                  join documento invoice on invoice.id = relation.documento_id
                  where relation.origen_id = document.id
                    and relation.tipo = 'FACTURA_DE'
                    and invoice.estado not in ('BORRADOR','ANULADO')
              )
            group by document.cliente_id
            """, nativeQuery = true)
    List<CustomerDebtSummary> debtSummaries(
            @Param("customerIds") Collection<UUID> customerIds,
            @Param("businessDate") LocalDate businessDate);

    @Query(value = "select exists(select 1 from documento where cliente_id = :customerId)",
            nativeQuery = true)
    boolean hasDocumentHistory(UUID customerId);
}
