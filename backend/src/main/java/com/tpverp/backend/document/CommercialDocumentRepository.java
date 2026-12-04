package com.tpverp.backend.document;

import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CommercialDocumentRepository extends JpaRepository<CommercialDocument, UUID> {
    /** Requires a managed, locked draft and the caller's existing transaction. */
    default void replacePendingSaleDraft(
            CommercialDocument draft, CommercialDocument replacement) {
        // Hibernate may insert new children before deleting collection orphans.
        // Flush removals before reusing the unique (documento_id, posicion/orden) keys.
        if (draft.removePendingSaleDraftDependentLines(replacement)) {
            flush();
        }
        draft.clearPendingSaleDraftContent(replacement);
        flush();
        draft.replacePendingSaleDraft(replacement);
    }

    @Query(value = """
            select 1
              from (select pg_advisory_xact_lock(
                    hashtextextended(cast(:lockKey as text), 0))) locked
            """, nativeQuery = true)
    Integer lockSerialNumber(@Param("lockKey") String lockKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select document
            from CommercialDocument document
            left join fetch document.pagos
            where document.id = :id and document.tiendaId = :storeId
            """)
    Optional<CommercialDocument> findLockedDocument(
            @Param("id") UUID id, @Param("storeId") UUID storeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select document
            from CommercialDocument document
            left join fetch document.pagos
            where document.id = :id
              and document.tiendaId = :storeId
              and not exists (
                  select relation.documento.id
                  from DocumentRelation relation
                  where relation.origen.id = document.id
                    and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                    and relation.documento.estado not in (
                        com.tpverp.backend.document.DocumentStatus.BORRADOR,
                        com.tpverp.backend.document.DocumentStatus.ANULADO)
              )
            """)
    Optional<CommercialDocument> findLockedReceivable(
            @Param("id") UUID id, @Param("storeId") UUID storeId);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.ALBARAN_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.TICKET)
              and (document.tipo <> com.tpverp.backend.document.CommercialDocumentType.TICKET
                  or document.cuentaCobrar = true)
              and document.estado in (
                  com.tpverp.backend.document.DocumentStatus.PENDIENTE,
                  com.tpverp.backend.document.DocumentStatus.PARCIAL)
              and document.clienteId is not null
              and not exists (
                  select relation.documento.id
                  from DocumentRelation relation
                  where relation.origen.id = document.id
                    and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                    and relation.documento.estado not in (
                        com.tpverp.backend.document.DocumentStatus.BORRADOR,
                        com.tpverp.backend.document.DocumentStatus.ANULADO)
              )
            order by document.fechaVencimiento asc, document.fecha desc, document.numero desc
            """)
    List<CommercialDocument> findCustomerReceivables(@Param("storeId") UUID storeId);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.ALBARAN_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.TICKET)
              and (document.tipo <> com.tpverp.backend.document.CommercialDocumentType.TICKET
                  or document.cuentaCobrar = true)
              and document.estado in (
                  com.tpverp.backend.document.DocumentStatus.PENDIENTE,
                  com.tpverp.backend.document.DocumentStatus.PARCIAL,
                  com.tpverp.backend.document.DocumentStatus.PAGADO)
              and document.clienteId is not null
              and not exists (
                  select relation.documento.id
                  from DocumentRelation relation
                  where relation.origen.id = document.id
                    and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                    and relation.documento.estado not in (
                        com.tpverp.backend.document.DocumentStatus.BORRADOR,
                        com.tpverp.backend.document.DocumentStatus.ANULADO)
              )
            order by document.fecha desc, document.numero desc
            """)
    List<CommercialDocument> findCustomerReceivablesIncludingPaid(
            @Param("storeId") UUID storeId);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.clienteId = :customerId
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.ALBARAN_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.TICKET)
              and (document.tipo <> com.tpverp.backend.document.CommercialDocumentType.TICKET
                  or document.cuentaCobrar = true)
              and document.estado in (
                  com.tpverp.backend.document.DocumentStatus.PENDIENTE,
                  com.tpverp.backend.document.DocumentStatus.PARCIAL,
                  com.tpverp.backend.document.DocumentStatus.PAGADO)
              and not exists (
                  select relation.documento.id
                  from DocumentRelation relation
                  where relation.origen.id = document.id
                    and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                    and relation.documento.estado not in (
                        com.tpverp.backend.document.DocumentStatus.BORRADOR,
                        com.tpverp.backend.document.DocumentStatus.ANULADO)
              )
            order by document.fecha desc, document.numero desc
            """)
    List<CommercialDocument> findCustomerAccountDocuments(
            @Param("storeId") UUID storeId,
            @Param("customerId") UUID customerId);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
            from CommercialDocument document
            where document.id = :id
              and document.tiendaId = :storeId
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.ALBARAN_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.TICKET)
              and (document.tipo <> com.tpverp.backend.document.CommercialDocumentType.TICKET
                  or document.cuentaCobrar = true)
              and document.estado in (
                  com.tpverp.backend.document.DocumentStatus.PENDIENTE,
                  com.tpverp.backend.document.DocumentStatus.PARCIAL)
              and document.clienteId is not null
              and not exists (
                  select relation.documento.id
                  from DocumentRelation relation
                  where relation.origen.id = document.id
                    and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                    and relation.documento.estado not in (
                        com.tpverp.backend.document.DocumentStatus.BORRADOR,
                        com.tpverp.backend.document.DocumentStatus.ANULADO)
              )
            """)
    Optional<CommercialDocument> findCustomerReceivable(
            @Param("id") UUID id, @Param("storeId") UUID storeId);

    @EntityGraph(attributePaths = {"lineas"})
    @Query("""
            select document from CommercialDocument document
            where document.id = :id and document.tiendaId = :storeId
              and document.clienteId is not null
              and document.tipo in (
                com.tpverp.backend.document.CommercialDocumentType.ALBARAN_VENTA,
                com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA,
                com.tpverp.backend.document.CommercialDocumentType.TICKET)
              and (document.tipo <> com.tpverp.backend.document.CommercialDocumentType.TICKET
                  or document.cuentaCobrar = true)
              and document.estado not in (
                com.tpverp.backend.document.DocumentStatus.BORRADOR,
                com.tpverp.backend.document.DocumentStatus.ANULADO)
            """)
    Optional<CommercialDocument> findCustomerDocumentForPrint(
            @Param("id") UUID id, @Param("storeId") UUID storeId);

    java.util.Optional<CommercialDocument> findByPaymentTerminalRefundOperationId(UUID operationId);

    java.util.Optional<CommercialDocument> findByReturnRequestId(UUID requestId);

    @Query("""
            select document
            from CommercialDocument document
            where document.returnRequestId = :returnRequestId
              and document.tiendaId = :storeId
            """)
    List<CommercialDocument> findByReturnRequestIdAndTiendaId(
            @Param("returnRequestId") UUID returnRequestId,
            @Param("storeId") UUID storeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select document
            from CommercialDocument document
            where document.returnRequestId = :returnRequestId
              and document.tiendaId = :storeId
            """)
    List<CommercialDocument> findLockedByReturnRequestIdAndTiendaId(
            @Param("returnRequestId") UUID returnRequestId,
            @Param("storeId") UUID storeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @EntityGraph(attributePaths = "lineas")
    @Query("select document from CommercialDocument document where document.id = :id and document.tiendaId = :storeId")
    Optional<CommercialDocument> findLockedRefundSource(@Param("id") UUID id, @Param("storeId") UUID storeId);

    @Query(value = """
            select coalesce(sum(abs(line.cantidad)), 0)
              from documento_linea line
              join documento document on document.id = line.documento_id
              left join factura_rectificacion_venta rectification
                on rectification.documento_id = document.id
             where line.original_document_line_id = :lineId
               and document.estado not in ('BORRADOR', 'ANULADO', 'HISTORICO')
               and (document.tipo = 'TICKET' or rectification.afecta_stock = true)
            """, nativeQuery = true)
    BigDecimal confirmedRefundedQuantity(@Param("lineId") UUID lineId);

    @Query(value = """
            select coalesce(sum(abs(rectified.total)), 0)
              from documento_relacion relation
              join documento rectified on rectified.id = relation.documento_id
             where relation.origen_id = :documentId
               and relation.tipo = 'RECTIFICA'
               and rectified.estado not in ('BORRADOR', 'ANULADO', 'HISTORICO')
               and rectified.total <= 0
            """, nativeQuery = true)
    BigDecimal confirmedReturnAmount(@Param("documentId") UUID documentId);

    @Query(value = """
            select line.impuestos_incluidos as "taxIncluded",
                   line.regimen_impuesto as "taxRegime",
                   line.porcentaje_impuesto as "taxPercent",
                   coalesce(sum(-line.total *
                       (1 - rectified.descuento_global / 100)), 0) as amount
              from documento_relacion relation
              join documento rectified on rectified.id = relation.documento_id
              join documento_linea line on line.documento_id = rectified.id
             where relation.origen_id = :documentId
               and relation.tipo = 'RECTIFICA'
               and rectified.estado not in ('BORRADOR', 'ANULADO', 'HISTORICO')
               and rectified.total <= 0
             group by line.impuestos_incluidos,
                      line.regimen_impuesto,
                      line.porcentaje_impuesto
            """, nativeQuery = true)
    List<ConfirmedReturnTaxTotal> confirmedReturnTaxTotals(
            @Param("documentId") UUID documentId);

    interface ConfirmedReturnTaxTotal {
        boolean getTaxIncluded();

        String getTaxRegime();

        BigDecimal getTaxPercent();

        BigDecimal getAmount();
    }

    @EntityGraph(attributePaths = "lineas")
    Optional<CommercialDocument> findByIdAndTiendaId(UUID id, UUID tiendaId);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.tipo in :types
            order by document.fecha desc,
                     coalesce(document.confirmadoEn, document.creadoEn) desc,
                     cast(document.id as string) desc
            """)
    List<CommercialDocument> findAllByStoreAndTypesOrderByRecency(
            @Param("storeId") UUID storeId,
            @Param("types") Collection<CommercialDocumentType> types);

    @Query("""
            select document.id
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.estado = com.tpverp.backend.document.DocumentStatus.BORRADOR
              and document.tipo in :types
            order by document.creadoEn desc, cast(document.id as string) desc
            """)
    List<UUID> findSalesDraftIds(
            @Param("storeId") UUID storeId,
            @Param("types") Collection<CommercialDocumentType> types,
            Pageable pageable);

    @EntityGraph(attributePaths = "lineas")
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.id in :ids
            """)
    List<CommercialDocument> findSalesDraftsWithLines(
            @Param("storeId") UUID storeId,
            @Param("ids") Collection<UUID> ids);

    @EntityGraph(attributePaths = "lineas")
    Optional<CommercialDocument> findByTiendaIdAndTipoAndNumeroIgnoreCase(
            UUID tiendaId, CommercialDocumentType tipo, String numero);

    List<CommercialDocument> findAllByTiendaIdAndNumeroIgnoreCase(
            UUID tiendaId, String numero);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
              from CommercialDocument document
             where document.id = :id
               and document.tiendaId = :storeId
            """)
    Optional<CommercialDocument> findByIdAndTiendaIdWithPayments(
            @Param("id") UUID id,
            @Param("storeId") UUID storeId);

    @Query("""
            select distinct line
              from DocumentLine line
              left join fetch line.serialNumbers
             where line.documento.id = :documentId
            """)
    List<DocumentLine> loadLineSerialNumbers(
            @Param("documentId") UUID documentId);

    @Query("""
            select document.id
              from CommercialDocument document
             where document.tiendaId = :storeId
               and document.terminalOrigenId = :terminalId
               and document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
               and document.confirmadoEn is not null
               and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
             order by document.confirmadoEn desc, document.id desc
            """)
    List<UUID> findLatestIssuedTicketIds(
            @Param("storeId") UUID storeId,
            @Param("terminalId") UUID terminalId,
            Pageable pageable);

    @Query("""
            select document.id
              from CommercialDocument document
             where document.tiendaId = :storeId
               and document.terminalOrigenId = :terminalId
               and document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
               and document.estado = com.tpverp.backend.document.DocumentStatus.CONFIRMADO
               and not exists (
                   select relation.documento.id
                     from DocumentRelation relation
                    where relation.origen.id = document.id
                      and relation.tipo in (
                          com.tpverp.backend.document.DocumentRelationType.FACTURA_DE,
                          com.tpverp.backend.document.DocumentRelationType.RECTIFICA)
                      and relation.documento.estado not in (
                          com.tpverp.backend.document.DocumentStatus.BORRADOR,
                          com.tpverp.backend.document.DocumentStatus.ANULADO)
               )
             order by coalesce(document.confirmadoEn, document.creadoEn) desc,
                      document.id desc
            """)
    List<UUID> findLatestCancellableTicketIds(
            @Param("storeId") UUID storeId,
            @Param("terminalId") UUID terminalId,
            Pageable pageable);

    @Query("""
            select document.id
              from CommercialDocument document
             where document.tiendaId = :storeId
               and document.terminalOrigenId = :terminalId
               and document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
               and document.estado = com.tpverp.backend.document.DocumentStatus.CONFIRMADO
               and not exists (
                   select relation.documento.id
                     from DocumentRelation relation
                    where relation.origen.id = document.id
                      and relation.tipo in (
                          com.tpverp.backend.document.DocumentRelationType.FACTURA_DE,
                          com.tpverp.backend.document.DocumentRelationType.RECTIFICA)
                      and relation.documento.estado not in (
                          com.tpverp.backend.document.DocumentStatus.BORRADOR,
                          com.tpverp.backend.document.DocumentStatus.ANULADO)
               )
             order by coalesce(document.confirmadoEn, document.creadoEn) desc,
                      document.id desc
            """)
    List<UUID> findLatestConvertibleTicketIds(
            @Param("storeId") UUID storeId,
            @Param("terminalId") UUID terminalId,
            Pageable pageable);

    @Query("""
            select document.id
              from CommercialDocument document
             where document.tiendaId = :storeId
               and document.terminalOrigenId = :terminalId
               and document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
               and document.estado in (
                   com.tpverp.backend.document.DocumentStatus.CONFIRMADO,
                   com.tpverp.backend.document.DocumentStatus.ANULADO)
               and document.total > 0
               and exists (
                   select productLine.id
                     from DocumentLine productLine
                    where productLine.documento = document
                      and productLine.lineType = com.tpverp.backend.document.DocumentLineType.PRODUCT)
               and not exists (
                   select invalidLine.id
                     from DocumentLine invalidLine
                    where invalidLine.documento = document
                      and (invalidLine.lineType = com.tpverp.backend.document.DocumentLineType.RETURN_ADJUSTMENT
                           or invalidLine.originalDocumentLineId is not null
                           or (invalidLine.lineType = com.tpverp.backend.document.DocumentLineType.PRODUCT
                               and invalidLine.cantidad <= 0)))
               and not exists (
                   select relation.id
                     from DocumentRelation relation
                    where relation.documento = document
                      and relation.tipo = com.tpverp.backend.document.DocumentRelationType.COMPENSA)
             order by coalesce(document.confirmadoEn, document.creadoEn) desc,
                      document.id desc
            """)
    List<UUID> findLatestPositiveConfirmedTicketIds(
            @Param("storeId") UUID storeId,
            @Param("terminalId") UUID terminalId,
            Pageable pageable);

    @Query("""
            select (count(relation) > 0)
              from DocumentRelation relation
             where relation.documento.id = :documentId
               and relation.tipo = com.tpverp.backend.document.DocumentRelationType.COMPENSA
            """)
    boolean isExchangeSale(@Param("documentId") UUID documentId);

    @Query("""
            select serial
              from DocumentLine line
              join line.serialNumbers serial
             where line.originalDocumentLineId = :lineId
               and line.documento.estado not in (
                   com.tpverp.backend.document.DocumentStatus.BORRADOR,
                   com.tpverp.backend.document.DocumentStatus.ANULADO)
            """)
    List<String> confirmedRefundedSerialNumbers(@Param("lineId") UUID lineId);

    @Query("""
            select upper(trim(serial))
              from DocumentLine line
              join line.serialNumbers serial
             where line.documento.tiendaId = :storeId
               and line.productoId = :productId
               and line.documento.tipo in (
                   com.tpverp.backend.document.CommercialDocumentType.TICKET,
                   com.tpverp.backend.document.CommercialDocumentType.ALBARAN_VENTA,
                   com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA)
               and line.documento.estado not in (
                   com.tpverp.backend.document.DocumentStatus.BORRADOR,
                   com.tpverp.backend.document.DocumentStatus.ANULADO)
               and line.documento.origenStock = true
               and line.lineType = com.tpverp.backend.document.DocumentLineType.PRODUCT
               and line.cantidad > 0
               and upper(trim(serial)) in :serialNumbers
            """)
    List<String> usedSerialNumbers(
            @Param("storeId") UUID storeId,
            @Param("productId") UUID productId,
            @Param("serialNumbers") Collection<String> serialNumbers);

    @Query("""
            select document.id as ticketId, line.id as lineId, document.numero as number,
                   document.fecha as date, document.estado as status, document.total as total,
                   line.codigo as productCode, line.nombre as productName, serial as serialNumber
              from DocumentLine line
              join line.documento document
              join line.serialNumbers serial
             where document.tiendaId = :storeId
               and document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
               and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
               and (:serialNumber = '' or locate(:serialNumber, upper(trim(serial))) > 0)
            """)
    org.springframework.data.domain.Slice<SerialNumberTicketMatch> findTicketsBySerialNumber(
            @Param("storeId") UUID storeId, @Param("serialNumber") String serialNumber, Pageable pageable);

    interface SerialNumberTicketMatch {
        UUID getTicketId();
        UUID getLineId();
        String getNumber();
        LocalDate getDate();
        DocumentStatus getStatus();
        BigDecimal getTotal();
        String getProductCode();
        String getProductName();
        String getSerialNumber();
    }

    @Query("select min(document.fecha) from CommercialDocument document where document.tiendaId = :storeId and document.tipo in :types")
    LocalDate findFirstReportDate(UUID storeId, Collection<CommercialDocumentType> types);

    // Page IDs before collection fetches: a date filter must not read the whole matching book.
    default List<CommercialDocument> findReportDocumentsInRange(
            UUID storeId, Collection<CommercialDocumentType> types,
            LocalDate dateFrom, LocalDate dateTo, LocalDate cursorDate,
            Instant cursorOccurredAt, String cursorId, Pageable pageable) {
        if (types.isEmpty()) return List.of();
        var ids = findReportDocumentIdsInRange(storeId, types, dateFrom, dateTo,
                cursorDate, cursorOccurredAt, cursorId, pageable);
        if (ids.isEmpty()) return List.of();
        var byId = findReportDocumentsWithPaymentsByIds(storeId, types, ids).stream()
                .collect(Collectors.toMap(CommercialDocument::getId, document -> document));
        findReportDocumentsWithLinesByIds(storeId, types, ids);
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    @Query("""
            select document.id from CommercialDocument document
            where document.tiendaId = :storeId and document.tipo in :types
              and (cast(:dateFrom as date) is null or document.fecha >= :dateFrom)
              and (cast(:dateTo as date) is null or document.fecha <= :dateTo)
              and (cast(:cursorDate as date) is null or document.fecha < :cursorDate
                or (document.fecha = :cursorDate and (
                  coalesce(document.confirmadoEn, document.creadoEn) < :cursorOccurredAt
                  or (coalesce(document.confirmadoEn, document.creadoEn) = :cursorOccurredAt
                    and cast(document.id as string) < :cursorId))))
            order by document.fecha desc, coalesce(document.confirmadoEn, document.creadoEn) desc,
                     cast(document.id as string) desc
            """)
    List<UUID> findReportDocumentIdsInRange(
            UUID storeId, Collection<CommercialDocumentType> types,
            LocalDate dateFrom, LocalDate dateTo, LocalDate cursorDate,
            Instant cursorOccurredAt, String cursorId, Pageable pageable);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("select document from CommercialDocument document where document.tiendaId = :storeId and document.tipo in :types and document.id in :ids")
    List<CommercialDocument> findReportDocumentsWithPaymentsByIds(
            UUID storeId, Collection<CommercialDocumentType> types, Collection<UUID> ids);

    @EntityGraph(attributePaths = "lineas")
    @Query("select document from CommercialDocument document where document.tiendaId = :storeId and document.tipo in :types and document.id in :ids")
    List<CommercialDocument> findReportDocumentsWithLinesByIds(
            UUID storeId, Collection<CommercialDocumentType> types, Collection<UUID> ids);

    // Page scalar IDs before fetching collections so the database applies the limit.
    default List<CommercialDocument> findCustomerReportDocuments(
            UUID storeId,
            UUID customerId,
            Collection<CommercialDocumentType> types,
            LocalDate cursorDate,
            Instant cursorOccurredAt,
            String cursorId,
            Pageable pageable) {
        Objects.requireNonNull(customerId, "customerId");
        if (types.isEmpty()) return List.of();
        var ids = cursorDate == null
                ? findCustomerReportDocumentIds(storeId, customerId, types, pageable)
                : findCustomerReportDocumentIdsAfter(
                        storeId, customerId, types, cursorDate, cursorOccurredAt, cursorId, pageable);
        return loadCustomerReportDocumentsByIds(storeId, customerId, types, ids);
    }

    default List<CommercialDocument> loadCustomerReportDocumentsByIds(UUID storeId,
            UUID customerId, Collection<CommercialDocumentType> types, List<UUID> ids) {
        Objects.requireNonNull(customerId, "customerId");
        if (types.isEmpty()) return List.of();
        if (ids.isEmpty()) return List.of();
        var byId = findCustomerReportDocumentsWithPayments(
                        storeId, customerId, types, ids).stream()
                .collect(Collectors.toMap(CommercialDocument::getId, document -> document));
        // Fetch each collection separately to avoid multiplying lines by payments.
        findCustomerReportDocumentsWithLines(storeId, customerId, types, ids);
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    @Query("""
            select document.id
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.clienteId = :customerId
              and document.tipo in :types
            order by document.fecha desc,
                     coalesce(document.confirmadoEn, document.creadoEn) desc,
                     cast(document.id as string) desc
            """)
    List<UUID> findCustomerReportDocumentIds(
            @Param("storeId") UUID storeId,
            @Param("customerId") UUID customerId,
            @Param("types") Collection<CommercialDocumentType> types,
            Pageable pageable);

    @Query("""
            select document.id
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.clienteId = :customerId
              and document.tipo in :types
              and (
                  document.fecha < :cursorDate
                  or (
                      document.fecha = :cursorDate
                      and (
                          coalesce(document.confirmadoEn, document.creadoEn) < :cursorOccurredAt
                          or (
                              coalesce(document.confirmadoEn, document.creadoEn) = :cursorOccurredAt
                              and cast(document.id as string) < :cursorId
                          )
                      )
                  )
              )
            order by document.fecha desc,
                     coalesce(document.confirmadoEn, document.creadoEn) desc,
                     cast(document.id as string) desc
            """)
    List<UUID> findCustomerReportDocumentIdsAfter(
            @Param("storeId") UUID storeId,
            @Param("customerId") UUID customerId,
            @Param("types") Collection<CommercialDocumentType> types,
            @Param("cursorDate") LocalDate cursorDate,
            @Param("cursorOccurredAt") Instant cursorOccurredAt,
            @Param("cursorId") String cursorId,
            Pageable pageable);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document from CommercialDocument document
            where document.tiendaId = :storeId
              and document.clienteId = :customerId
              and document.tipo in :types
              and document.id in :ids
            """)
    List<CommercialDocument> findCustomerReportDocumentsWithPayments(
            @Param("storeId") UUID storeId,
            @Param("customerId") UUID customerId,
            @Param("types") Collection<CommercialDocumentType> types,
            @Param("ids") Collection<UUID> ids);

    @EntityGraph(attributePaths = "lineas")
    @Query("""
            select document from CommercialDocument document
            where document.tiendaId = :storeId
              and document.clienteId = :customerId
              and document.tipo in :types
              and document.id in :ids
            """)
    List<CommercialDocument> findCustomerReportDocumentsWithLines(
            @Param("storeId") UUID storeId,
            @Param("customerId") UUID customerId,
            @Param("types") Collection<CommercialDocumentType> types,
            @Param("ids") Collection<UUID> ids);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.tipo in :types
            order by document.fecha desc,
                     coalesce(document.confirmadoEn, document.creadoEn) desc,
                     cast(document.id as string) desc
            """)
    List<CommercialDocument> findReportDocuments(
            @Param("storeId") UUID storeId,
            @Param("types") Collection<CommercialDocumentType> types,
            Pageable pageable);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.tipo in :types
              and (
                  document.fecha < :cursorDate
                  or (
                      document.fecha = :cursorDate
                      and (
                          coalesce(document.confirmadoEn, document.creadoEn) < :cursorOccurredAt
                          or (
                              coalesce(document.confirmadoEn, document.creadoEn) = :cursorOccurredAt
                              and cast(document.id as string) < :cursorId
                          )
                      )
                  )
              )
            order by document.fecha desc,
                     coalesce(document.confirmadoEn, document.creadoEn) desc,
                     cast(document.id as string) desc
            """)
    List<CommercialDocument> findReportDocumentsAfter(
            @Param("storeId") UUID storeId,
            @Param("types") Collection<CommercialDocumentType> types,
            @Param("cursorDate") LocalDate cursorDate,
            @Param("cursorOccurredAt") Instant cursorOccurredAt,
            @Param("cursorId") String cursorId,
            Pageable pageable);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    List<CommercialDocument> findAllByTiendaIdAndFecha(UUID tiendaId, LocalDate fecha);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.fecha between :from and :to
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.TICKET,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA)
              and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
              and (
                  document.tipo <> com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                  or document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                  or not exists (
                      select relation.documento.id
                      from DocumentRelation relation
                      where relation.documento.id = document.id
                        and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                        and relation.origen.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                  )
              )
            order by document.fecha desc,
                     coalesce(document.confirmadoEn, document.anuladoEn, document.creadoEn) desc,
                     cast(document.id as string) desc
            """)
    List<CommercialDocument> findSalesActivityDocuments(
            @Param("storeId") UUID storeId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to,
            Pageable pageable);

    @EntityGraph(attributePaths = {"pagos", "pagos.metodoPago"})
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.fecha between :from and :to
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.TICKET,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA)
              and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
              and (
                  document.tipo <> com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                  or document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                  or not exists (
                      select relation.documento.id
                      from DocumentRelation relation
                      where relation.documento.id = document.id
                        and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                        and relation.origen.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                  )
              )
              and (
                  document.fecha < :cursorDate
                  or (
                      document.fecha = :cursorDate
                      and (
                          coalesce(document.confirmadoEn, document.anuladoEn, document.creadoEn) < :cursorOccurredAt
                          or (
                              coalesce(document.confirmadoEn, document.anuladoEn, document.creadoEn) = :cursorOccurredAt
                              and cast(document.id as string) < :cursorId
                          )
                      )
                  )
              )
            order by document.fecha desc,
                     coalesce(document.confirmadoEn, document.anuladoEn, document.creadoEn) desc,
                     cast(document.id as string) desc
            """)
    List<CommercialDocument> findSalesActivityDocumentsAfter(
            @Param("storeId") UUID storeId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to,
            @Param("cursorDate") LocalDate cursorDate,
            @Param("cursorOccurredAt") Instant cursorOccurredAt,
            @Param("cursorId") String cursorId,
            Pageable pageable);

    /**
     * Aggregates the same logical rows exposed by {@link #findSalesActivityDocuments}.
     * Keeping the grouping in the database prevents a wide date range from being
     * materialized merely to render its daily totals.
     */
    @Query("""
            select document.fecha as date,
                   sum(case when document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                            then 1 else 0 end) as ticketCount,
                   sum(case when document.tipo = com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                                  or document.tipo = com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA
                            then 1 else 0 end)
                     + sum(case when document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                                  and exists (select relation.documento.id
                                              from DocumentRelation relation
                                              where relation.origen.id = document.id
                                                and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                                                and relation.documento.tipo = com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                                                and relation.documento.estado not in (
                                                    com.tpverp.backend.document.DocumentStatus.BORRADOR,
                                                    com.tpverp.backend.document.DocumentStatus.ANULADO))
                            then 1 else 0 end) as invoiceCount,
                   coalesce(sum(
                       case
                           when document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                               then 0
                           else document.total
                       end), 0) as total
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.fecha between :from and :to
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.TICKET,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA)
              and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
              and (
                  document.tipo <> com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                  or document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                  or not exists (
                      select relation.documento.id
                      from DocumentRelation relation
                      where relation.documento.id = document.id
                        and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                        and relation.origen.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                  )
              )
            group by document.fecha
            order by document.fecha desc
            """)
    List<SalesActivityDailyProjection> findSalesActivityDaily(
            @Param("storeId") UUID storeId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to,
            Pageable pageable);

    @Query("""
            select document.fecha as date,
                   sum(case when document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                            then 1 else 0 end) as ticketCount,
                   sum(case when document.tipo = com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                                  or document.tipo = com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA
                            then 1 else 0 end)
                     + sum(case when document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                                  and exists (select relation.documento.id
                                              from DocumentRelation relation
                                              where relation.origen.id = document.id
                                                and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                                                and relation.documento.tipo = com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                                                and relation.documento.estado not in (
                                                    com.tpverp.backend.document.DocumentStatus.BORRADOR,
                                                    com.tpverp.backend.document.DocumentStatus.ANULADO))
                            then 1 else 0 end) as invoiceCount,
                   coalesce(sum(
                       case
                           when document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                               then 0
                           else document.total
                       end), 0) as total
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.fecha between :from and :to
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.TICKET,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA)
              and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
              and (
                  document.tipo <> com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                  or document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                  or not exists (
                      select relation.documento.id
                      from DocumentRelation relation
                      where relation.documento.id = document.id
                        and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                        and relation.origen.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                  )
              )
              and document.fecha < :cursorDate
            group by document.fecha
            order by document.fecha desc
            """)
    List<SalesActivityDailyProjection> findSalesActivityDailyAfter(
            @Param("storeId") UUID storeId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to,
            @Param("cursorDate") LocalDate cursorDate,
            Pageable pageable);

    @Query("""
            select sum(case when document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                            then 1 else 0 end) as ticketCount,
                   sum(case when document.tipo = com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                                  or document.tipo = com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA
                            then 1 else 0 end)
                     + sum(case when document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                                  and exists (select relation.documento.id
                                              from DocumentRelation relation
                                              where relation.origen.id = document.id
                                                and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                                                and relation.documento.tipo = com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                                                and relation.documento.estado not in (
                                                    com.tpverp.backend.document.DocumentStatus.BORRADOR,
                                                    com.tpverp.backend.document.DocumentStatus.ANULADO))
                            then 1 else 0 end) as invoiceCount,
                   coalesce(sum(
                       case
                           when document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                               then 0
                           else document.total
                       end), 0) as total
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.fecha between :from and :to
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.TICKET,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA)
              and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
              and (
                  document.tipo <> com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                  or document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                  or not exists (
                      select relation.documento.id
                      from DocumentRelation relation
                      where relation.documento.id = document.id
                        and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                        and relation.origen.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                  )
              )
            """)
    SalesActivityDailyTotalsProjection sumSalesActivityDaily(
            @Param("storeId") UUID storeId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    @Query("""
            select min(document.fecha)
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.TICKET,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA)
              and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
            """)
    LocalDate findFirstSalesActivityDate(@Param("storeId") UUID storeId);

    @Query("""
            select count(document)
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.fecha between :from and :to
              and document.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
              and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
            """)
    long countSalesActivityTickets(
            @Param("storeId") UUID storeId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    @Query("""
            select count(document)
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.fecha between :from and :to
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA)
              and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
              and (
                  document.tipo <> com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                  or document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                  or not exists (
                      select relation.documento.id
                      from DocumentRelation relation
                      where relation.documento.id = document.id
                        and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                        and relation.origen.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                  )
              )
            """)
    long countSalesActivityInvoiceDocuments(
            @Param("storeId") UUID storeId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    @Query("""
            select coalesce(sum(
                case
                    when document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                        then 0
                    else document.total
                end), 0)
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.fecha between :from and :to
              and document.tipo in (
                  com.tpverp.backend.document.CommercialDocumentType.TICKET,
                  com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA,
                  com.tpverp.backend.document.CommercialDocumentType.RECTIFICATIVA_VENTA)
              and document.estado <> com.tpverp.backend.document.DocumentStatus.BORRADOR
              and (
                  document.tipo <> com.tpverp.backend.document.CommercialDocumentType.FACTURA_VENTA
                  or document.estado = com.tpverp.backend.document.DocumentStatus.ANULADO
                  or not exists (
                      select relation.documento.id
                      from DocumentRelation relation
                      where relation.documento.id = document.id
                        and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                        and relation.origen.tipo = com.tpverp.backend.document.CommercialDocumentType.TICKET
                  )
              )
            """)
    BigDecimal sumSalesActivityTotal(
            @Param("storeId") UUID storeId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    @EntityGraph(attributePaths = {"lineas"})
    @Query("""
            select document
            from CommercialDocument document
            where document.tiendaId = :storeId
              and document.fecha between :from and :to
              and document.tipo in :types
              and (:warehouseId is null or document.almacenId = :warehouseId)
              and document.estado not in (
                  com.tpverp.backend.document.DocumentStatus.BORRADOR,
                  com.tpverp.backend.document.DocumentStatus.ANULADO)
              and not exists (
                  select relation.documento.id
                  from DocumentRelation relation
                  where relation.origen.id = document.id
                    and relation.tipo = com.tpverp.backend.document.DocumentRelationType.FACTURA_DE
                    and relation.documento.estado not in (
                        com.tpverp.backend.document.DocumentStatus.BORRADOR,
                        com.tpverp.backend.document.DocumentStatus.ANULADO)
              )
            order by document.fecha desc
            """)
    List<CommercialDocument> findTopSalesDocuments(
            @Param("storeId") UUID storeId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to,
            @Param("types") Collection<CommercialDocumentType> types,
            @Param("warehouseId") UUID warehouseId);

    @Query("""
            select document.id as documentId,
                   document.numero as documentNumber
            from CommercialDocument document
            where document.id in :documentIds
              and document.tiendaId in (
                  select store.id
                  from Store store
                  where store.empresa.id = :companyId)
            """)
    List<DocumentNumberProjection> findDocumentNumbersByIdsAndCompanyId(
            @Param("documentIds") Collection<UUID> documentIds,
            @Param("companyId") UUID companyId);

    interface DocumentNumberProjection {

        UUID getDocumentId();

        String getDocumentNumber();
    }

    @Query(value = """
            select document.id as "documentId",
                   document.tipo as "documentType",
                   document.numero as "documentNumber",
                   document.estado as "status",
                   coalesce(document.confirmado_en, document.creado_en) as "occurredAt",
                   document.cliente_id as "customerId",
                   customer.nombre_fiscal as "customerName",
                   line.cantidad as "quantity",
                   line.precio_unitario as "unitPrice",
                   line.descuento as "discountPercent",
                   line.total as "lineTotal",
                   coalesce(document.anulado_por, document.confirmado_por, document.creado_por) as "userId",
                   actor.user_name as "userName",
                   document.tienda_id as "storeId",
                   coalesce(store.nombre, company.razon_social) as "storeName",
                   document.almacen_id as "warehouseId",
                   warehouse.nombre as "warehouseName"
            from documento document
            join documento_linea line on line.documento_id = document.id
            join tienda store on store.id = document.tienda_id
            join empresa company on company.id = store.empresa_id
            join almacen warehouse on warehouse.id = document.almacen_id
            left join cliente customer on customer.id = document.cliente_id
            left join usuario actor
                on actor.id = coalesce(document.anulado_por, document.confirmado_por, document.creado_por)
            where document.tienda_id = :storeId
              and line.producto_id = :productId
              and document.tipo in ('TICKET', 'FACTURA_VENTA', 'ALBARAN_VENTA', 'RECTIFICATIVA_VENTA')
              and document.estado not in ('BORRADOR','HISTORICO')
              and (cast(:fromDate as date) is null or document.fecha >= cast(:fromDate as date))
              and (cast(:toDate as date) is null or document.fecha <= cast(:toDate as date))
            order by document.fecha desc,
                     coalesce(document.confirmado_en, document.creado_en) desc,
                     line.posicion
            """, nativeQuery = true)
    List<SalesHistoryProjection> findProductSalesHistory(
            @Param("storeId") UUID storeId,
            @Param("productId") UUID productId,
            @Param("fromDate") LocalDate fromDate,
            @Param("toDate") LocalDate toDate);

    interface SalesHistoryProjection {

        UUID getDocumentId();

        String getDocumentType();

        String getDocumentNumber();

        String getStatus();

        Instant getOccurredAt();

        UUID getCustomerId();

        String getCustomerName();

        BigDecimal getQuantity();

        BigDecimal getUnitPrice();

        BigDecimal getDiscountPercent();

        BigDecimal getLineTotal();

        UUID getUserId();

        String getUserName();

        UUID getStoreId();

        String getStoreName();

        UUID getWarehouseId();

        String getWarehouseName();
    }

    @EntityGraph(attributePaths = {"lineas"})
    List<CommercialDocument> findByTiendaIdAndTipoOrderByFechaDescNumeroDesc(
            UUID storeId,
            CommercialDocumentType type);
}
