package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Read-only aggregate analysis of operational state that needs a policy. */
public final class OperationalStateDryRunAnalyzer {

    static final Set<String> SOURCE_TABLES = Set.of(
            "clientediariototal", "proveedordiariototal", "cobro", "pago",
            "ticketsincobrado", "otrosincobrado", "otrosinpagado", "vale",
            "punto", "puntoentrada", "puntosalida", "ticketdiariototal",
            "stockentrada", "stockentradaarticulo", "stockajuste", "stockajustearticulo");

    public OperationalStateDryRunReport analyze(Path archivePath) {
        var accumulator = new Accumulator();
        new LegacyArchiveTableReader().read(archivePath, SOURCE_TABLES, accumulator::accept);
        return accumulator.report();
    }

    OperationalStateDryRunReport analyzeRows(Iterable<LegacyBackupRow> sourceRows) {
        if (sourceRows == null) {
            throw new IllegalArgumentException("OPERATIONAL_STATE_ROWS_REQUIRED");
        }
        var accumulator = new Accumulator();
        sourceRows.forEach(accumulator::accept);
        return accumulator.report();
    }

    OperationalStateDryRunReport analyzeRows(java.util.function.Consumer<java.util.function.Consumer<LegacyBackupRow>> rows) {
        var accumulator = new Accumulator();
        rows.accept(row -> { if (SOURCE_TABLES.contains(row.table())) accumulator.accept(row); });
        return accumulator.report();
    }

    private static final class Accumulator {

        private final EnumMap<OperationalStateEntityCode, Long> rows =
                initialized(OperationalStateEntityCode.class);
        private final EnumMap<OperationalStateFindingCode, Long> findings =
                initialized(OperationalStateFindingCode.class);
        private final EnumMap<OperationalStateAmountCode, BigDecimal> amounts =
                initializedAmounts();
        private final Map<String, Long> voucherDocumentNumbers = new HashMap<>();
        private final Map<String, VoucherLocalizerUsage> voucherLocalizers = new HashMap<>();

        private void accept(LegacyBackupRow row) {
            switch (row.table()) {
                case "clientediariototal" -> balance(row, true);
                case "proveedordiariototal" -> balance(row, false);
                case "cobro" -> amountRow(row, OperationalStateEntityCode.CUSTOMER_RECEIPT,
                        OperationalStateAmountCode.CUSTOMER_RECEIPT_TOTAL, "Importe");
                case "pago" -> amountRow(row, OperationalStateEntityCode.SUPPLIER_PAYMENT,
                        OperationalStateAmountCode.SUPPLIER_PAYMENT_TOTAL, "Importe");
                case "ticketsincobrado" -> outstanding(row,
                        OperationalStateEntityCode.OPEN_TICKET_RECEIVABLE, "CobroTotal", true);
                case "otrosincobrado" -> outstanding(row,
                        OperationalStateEntityCode.OPEN_OTHER_RECEIVABLE, "CobroTotal", true);
                case "otrosinpagado" -> outstanding(row,
                        OperationalStateEntityCode.OPEN_OTHER_PAYABLE, "PagoTotal", false);
                case "vale" -> voucher(row);
                case "punto" -> loyaltyAccount(row);
                case "puntoentrada" -> amountRow(row,
                        OperationalStateEntityCode.LOYALTY_EARNING, null, "Total");
                case "puntosalida" -> amountRow(row,
                        OperationalStateEntityCode.LOYALTY_REDEMPTION, null, "Total");
                case "ticketdiariototal" -> increment(
                        OperationalStateEntityCode.DAILY_SALES_SUMMARY);
                case "stockentrada" -> increment(OperationalStateEntityCode.STOCK_ENTRY);
                case "stockentradaarticulo" -> increment(
                        OperationalStateEntityCode.STOCK_ENTRY_LINE);
                case "stockajuste" -> increment(OperationalStateEntityCode.STOCK_ADJUSTMENT);
                case "stockajustearticulo" -> increment(
                        OperationalStateEntityCode.STOCK_ADJUSTMENT_LINE);
                default -> throw new IllegalArgumentException("OPERATIONAL_STATE_ENTITY_INVALID");
            }
        }

        private void balance(LegacyBackupRow row, boolean customer) {
            var values = LegacyHistoricalValueReader.forTable(
                    row, customer ? "clientediariototal" : "proveedordiariototal");
            BigDecimal total = values.decimal("Total");
            increment(customer
                    ? OperationalStateEntityCode.CUSTOMER_DAILY_BALANCE
                    : OperationalStateEntityCode.SUPPLIER_DAILY_BALANCE);
            add(customer
                    ? OperationalStateAmountCode.CUSTOMER_DAILY_BALANCE_TOTAL
                    : OperationalStateAmountCode.SUPPLIER_DAILY_BALANCE_TOTAL, total);
            classifySign(total,
                    customer ? OperationalStateFindingCode.CUSTOMER_BALANCE_NEGATIVE
                            : OperationalStateFindingCode.SUPPLIER_BALANCE_NEGATIVE,
                    customer ? OperationalStateFindingCode.CUSTOMER_BALANCE_ZERO
                            : OperationalStateFindingCode.SUPPLIER_BALANCE_ZERO,
                    customer ? OperationalStateFindingCode.CUSTOMER_BALANCE_POSITIVE
                            : OperationalStateFindingCode.SUPPLIER_BALANCE_POSITIVE);
        }

        private void amountRow(
                LegacyBackupRow row,
                OperationalStateEntityCode entity,
                OperationalStateAmountCode amountCode,
                String column) {
            BigDecimal amount = LegacyHistoricalValueReader.forTable(row, row.table())
                    .decimal(column);
            increment(entity);
            if (amountCode != null) {
                add(amountCode, amount);
            }
        }

        private void outstanding(
                LegacyBackupRow row,
                OperationalStateEntityCode entity,
                String paidColumn,
                boolean receivable) {
            var values = LegacyHistoricalValueReader.forTable(row, row.table());
            BigDecimal outstanding = values.decimal("Total").subtract(values.decimal(paidColumn));
            increment(entity);
            add(receivable
                    ? OperationalStateAmountCode.OPEN_RECEIVABLE_OUTSTANDING_TOTAL
                    : OperationalStateAmountCode.OPEN_PAYABLE_OUTSTANDING_TOTAL, outstanding);
        }

        private void voucher(LegacyBackupRow row) {
            var values = LegacyHistoricalValueReader.forTable(row, "vale");
            BigDecimal amount = values.decimal("Importe");
            boolean used = values.bool("Usado");
            boolean expired = values.bool("Caducado");
            String code = row.hasColumn("DocumentoNo") ? row.value("DocumentoNo") : null;
            if (!DesktopVoucherProjection.validCode(code)) {
                finding(OperationalStateFindingCode.VOUCHER_DOCUMENT_NUMBER_INVALID);
            } else {
                voucherDocumentNumbers.merge(code.toUpperCase(Locale.ROOT), 1L, Long::sum);
            }
            boolean unusedActive = !used && !expired;
            VoucherFingerprint fingerprint = unusedActive
                    ? new VoucherFingerprint(
                            amount,
                            values.optionalDate("Fecha"),
                            values.optionalText("DocumentoOrigenTipo"),
                            values.optionalNonZeroId("DocumentoOrigenNo"))
                    : null;
            values.optionalText("Localizador")
                    .map(value -> value.toLowerCase(Locale.ROOT))
                    .ifPresentOrElse(
                            value -> voucherLocalizers
                                    .computeIfAbsent(value, ignored -> new VoucherLocalizerUsage())
                                    .record(unusedActive, fingerprint),
                            () -> finding(OperationalStateFindingCode.VOUCHER_LOCALIZER_MISSING));
            increment(OperationalStateEntityCode.VOUCHER);
            classifySign(amount,
                    OperationalStateFindingCode.VOUCHER_AMOUNT_NEGATIVE,
                    OperationalStateFindingCode.VOUCHER_AMOUNT_ZERO,
                    OperationalStateFindingCode.VOUCHER_AMOUNT_POSITIVE);
            if (used) {
                finding(OperationalStateFindingCode.VOUCHER_USED);
                add(OperationalStateAmountCode.VOUCHER_USED_TOTAL, amount);
            } else if (expired) {
                finding(OperationalStateFindingCode.VOUCHER_UNUSED_EXPIRED);
                add(OperationalStateAmountCode.VOUCHER_UNUSED_EXPIRED_TOTAL, amount);
            } else {
                finding(OperationalStateFindingCode.VOUCHER_UNUSED_ACTIVE);
                finding(values.optionalDate("FechaCaducada").isPresent()
                        ? OperationalStateFindingCode.VOUCHER_UNUSED_EXPIRY_DATE_PRESENT
                        : OperationalStateFindingCode.VOUCHER_UNUSED_EXPIRY_DATE_MISSING);
                add(OperationalStateAmountCode.VOUCHER_UNUSED_ACTIVE_TOTAL, amount);
            }
        }

        private void loyaltyAccount(LegacyBackupRow row) {
            BigDecimal balance = LegacyHistoricalValueReader.forTable(row, "punto")
                    .decimal("Saldo");
            increment(OperationalStateEntityCode.LOYALTY_ACCOUNT);
            add(OperationalStateAmountCode.LOYALTY_BALANCE_TOTAL, balance);
            classifySign(balance,
                    OperationalStateFindingCode.LOYALTY_BALANCE_NEGATIVE,
                    OperationalStateFindingCode.LOYALTY_BALANCE_ZERO,
                    OperationalStateFindingCode.LOYALTY_BALANCE_POSITIVE);
        }

        private void classifySign(
                BigDecimal amount,
                OperationalStateFindingCode negative,
                OperationalStateFindingCode zero,
                OperationalStateFindingCode positive) {
            int sign = amount.compareTo(BigDecimal.ZERO);
            finding(sign < 0 ? negative : sign == 0 ? zero : positive);
        }

        private void increment(OperationalStateEntityCode code) {
            rows.merge(code, 1L, Long::sum);
        }

        private void finding(OperationalStateFindingCode code) {
            findings.merge(code, 1L, Long::sum);
        }

        private void add(OperationalStateAmountCode code, BigDecimal value) {
            amounts.merge(code, value, BigDecimal::add);
        }

        private OperationalStateDryRunReport report() {
            findings.put(OperationalStateFindingCode.VOUCHER_DOCUMENT_NUMBER_DUPLICATE,
                    voucherDocumentNumbers.values().stream().filter(count -> count > 1).mapToLong(Long::longValue).sum());
            findings.put(OperationalStateFindingCode.VOUCHER_DUPLICATE_LOCALIZER,
                    voucherLocalizers.values().stream()
                            .filter(usage -> usage.total > 1)
                            .count());
            findings.put(
                    OperationalStateFindingCode.VOUCHER_UNUSED_ACTIVE_DUPLICATE_LOCALIZER_GROUP,
                    voucherLocalizers.values().stream()
                            .filter(usage -> usage.unusedActive > 1)
                            .count());
            findings.put(
                    OperationalStateFindingCode.VOUCHER_UNUSED_ACTIVE_DUPLICATE_LOCALIZER,
                    voucherLocalizers.values().stream()
                            .filter(usage -> usage.unusedActive > 1)
                            .mapToLong(usage -> usage.unusedActive)
                            .sum());
            findings.put(
                    OperationalStateFindingCode
                            .VOUCHER_UNUSED_ACTIVE_DUPLICATE_IDENTICAL_PAYLOAD_GROUP,
                    voucherLocalizers.values().stream()
                            .filter(usage -> usage.unusedActive > 1)
                            .filter(usage -> usage.activeFingerprints.size() == 1)
                            .count());
            findings.put(
                    OperationalStateFindingCode
                            .VOUCHER_UNUSED_ACTIVE_DUPLICATE_CONFLICTING_PAYLOAD_GROUP,
                    voucherLocalizers.values().stream()
                            .filter(usage -> usage.unusedActive > 1)
                            .filter(usage -> usage.activeFingerprints.size() > 1)
                            .count());
            return new OperationalStateDryRunReport(rows, findings, amounts);
        }

        private static final class VoucherLocalizerUsage {

            private long total;
            private long unusedActive;
            private final Set<VoucherFingerprint> activeFingerprints = new HashSet<>();

            private void record(boolean active, VoucherFingerprint fingerprint) {
                total++;
                if (active) {
                    unusedActive++;
                    activeFingerprints.add(fingerprint);
                }
            }
        }

        private record VoucherFingerprint(
                BigDecimal amount,
                Optional<LocalDate> date,
                Optional<String> originType,
                Optional<String> originId) {
        }

        private static <E extends Enum<E>> EnumMap<E, Long> initialized(Class<E> type) {
            var values = new EnumMap<E, Long>(type);
            for (E code : type.getEnumConstants()) {
                values.put(code, 0L);
            }
            return values;
        }

        private static EnumMap<OperationalStateAmountCode, BigDecimal> initializedAmounts() {
            var values = new EnumMap<OperationalStateAmountCode, BigDecimal>(
                    OperationalStateAmountCode.class);
            for (OperationalStateAmountCode code : OperationalStateAmountCode.values()) {
                values.put(code, BigDecimal.ZERO);
            }
            return values;
        }
    }
}
