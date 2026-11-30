package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Read-only aggregate analysis of the master-data source tables. */
public final class MasterDataDryRunAnalyzer {

    static final Set<String> SOURCE_TABLES = Set.of(
            "ivatipo", "almacen", "articuloclase", "cliente", "proveedor", "articulo", "stock");

    public MasterDataDryRunReport analyze(Path archivePath) {
        var accumulator = new Accumulator();
        new LegacyArchiveTableReader().read(archivePath, SOURCE_TABLES, accumulator::accept);
        return accumulator.report();
    }

    MasterDataDryRunReport analyzeRows(java.util.function.Consumer<java.util.function.Consumer<LegacyBackupRow>> rows) {
        var accumulator = new Accumulator();
        rows.accept(row -> { if (SOURCE_TABLES.contains(row.table())) accumulator.accept(row); });
        return accumulator.report();
    }

    private static final class Accumulator {

        private final EnumMap<MasterDataEntityCode, Long> rowCounts =
                new EnumMap<>(MasterDataEntityCode.class);
        private final Set<String> taxTypeIds = new HashSet<>();
        private final Set<String> categoryIds = new HashSet<>();
        private final Set<String> supplierIds = new HashSet<>();
        private final Set<String> productIds = new HashSet<>();
        private final List<java.util.Optional<String>> categoryTaxTypeIds = new ArrayList<>();
        private final List<ProductReference> productReferences = new ArrayList<>();
        private final List<String> stockProductIds = new ArrayList<>();
        private final Map<String, Long> barcodeOccurrences = new HashMap<>();
        private final Map<String, Long> primaryIdentifierOccurrences = new HashMap<>();
        private final Map<String, Map<String, Long>> barcodeIdentifierOwners = new HashMap<>();
        private final Map<String, Long> customerFiscalIdentifiers = new HashMap<>();
        private final Map<String, Long> supplierFiscalIdentifiers = new HashMap<>();
        private final Map<String, Long> stockTargetKeys = new HashMap<>();
        private long negativeStock;
        private long zeroStock;
        private long positiveStock;
        private long taxPercentageOutOfRange;
        private long taxPercentageCentRoundingRequired;
        private long warehouseNameMissing;
        private long categoryNameMissing;
        private long customerNameMissing;
        private long customerFiscalIdentifierMissing;
        private long supplierNameMissing;
        private long supplierFiscalIdentifierMissing;
        private long productNameMissing;
        private long productPurchasePriceNegative;
        private long productTargetPriceNegative;
        private long productPriceCentRoundingRequired;
        private long productMultipleBarcodePresent;
        private long productRedundantBarcodeEqualsCode;
        private long stockPropertyVariantUnsupported;
        private long stockQuantityMilliRoundingRequired;

        private Accumulator() {
            for (MasterDataEntityCode code : MasterDataEntityCode.values()) {
                rowCounts.put(code, 0L);
            }
        }

        private void accept(LegacyBackupRow row) {
            switch (row.table()) {
                case "ivatipo" -> acceptVatType(LegacyMasterRowMappers.vatType(row));
                case "almacen" -> acceptWarehouse(LegacyMasterRowMappers.warehouse(row));
                case "articuloclase" -> acceptCategory(LegacyMasterRowMappers.productCategory(row));
                case "cliente" -> acceptCustomer(LegacyMasterRowMappers.customer(row));
                case "proveedor" -> acceptSupplier(LegacyMasterRowMappers.supplier(row));
                case "articulo" -> acceptProduct(LegacyMasterRowMappers.product(row));
                case "stock" -> acceptStock(LegacyMasterRowMappers.stock(row));
                default -> throw new IllegalArgumentException("MASTER_ROW_ENTITY_INVALID");
            }
        }

        private void acceptVatType(LegacyVatType vatType) {
            increment(MasterDataEntityCode.TAX_TYPE);
            taxTypeIds.add(normalizedKey(vatType.id()));
            if (vatType.rate().compareTo(BigDecimal.ZERO) < 0
                    || vatType.rate().compareTo(new BigDecimal("100")) > 0) {
                taxPercentageOutOfRange++;
            }
            if (requiresRounding(vatType.rate(), 2)) {
                taxPercentageCentRoundingRequired++;
            }
        }

        private void acceptWarehouse(LegacyWarehouse warehouse) {
            increment(MasterDataEntityCode.WAREHOUSE);
            if (bothMissing(warehouse.spanishName(), warehouse.chineseName())) {
                warehouseNameMissing++;
            }
        }

        private void acceptCategory(LegacyProductCategory category) {
            increment(MasterDataEntityCode.PRODUCT_CATEGORY);
            categoryIds.add(normalizedKey(category.id()));
            categoryTaxTypeIds.add(category.taxTypeId().map(Accumulator::normalizedKey));
            if (bothMissing(category.spanishName(), category.chineseName())) {
                categoryNameMissing++;
            }
        }

        private void acceptCustomer(LegacyCustomer customer) {
            increment(MasterDataEntityCode.CUSTOMER);
            if (bothMissing(customer.spanishName(), customer.chineseName())) {
                customerNameMissing++;
            }
            selectedFiscalIdentifier(customer.fiscalIdentifier(), customer.vatIdentifier())
                    .ifPresentOrElse(
                            value -> customerFiscalIdentifiers.merge(
                                    normalizedKey(value), 1L, Long::sum),
                            () -> customerFiscalIdentifierMissing++);
        }

        private void acceptSupplier(LegacySupplier supplier) {
            increment(MasterDataEntityCode.SUPPLIER);
            supplierIds.add(normalizedKey(supplier.id()));
            if (bothMissing(supplier.spanishName(), supplier.chineseName())) {
                supplierNameMissing++;
            }
            selectedFiscalIdentifier(supplier.fiscalIdentifier(), supplier.vatIdentifier())
                    .ifPresentOrElse(
                            value -> supplierFiscalIdentifiers.merge(
                                    normalizedKey(value), 1L, Long::sum),
                            () -> supplierFiscalIdentifierMissing++);
        }

        private void acceptProduct(LegacyProduct product) {
            increment(MasterDataEntityCode.PRODUCT);
            productIds.add(normalizedKey(product.id()));
            String productKey = normalizedKey(product.id());
            primaryIdentifierOccurrences.merge(productKey, 1L, Long::sum);
            productReferences.add(new ProductReference(
                    product.supplierId().map(Accumulator::normalizedKey),
                    product.categoryId().map(Accumulator::normalizedKey)));
            product.barcode()
                    .map(Accumulator::normalizedKey)
                    .ifPresent(barcode -> {
                        barcodeOccurrences.merge(barcode, 1L, Long::sum);
                        barcodeIdentifierOwners.computeIfAbsent(barcode, ignored -> new HashMap<>())
                                .merge(productKey, 1L, Long::sum);
                        if (barcode.equals(productKey)) {
                            productRedundantBarcodeEqualsCode++;
                        }
                    });
            if (product.multipleBarcodes().isPresent()) {
                productMultipleBarcodePresent++;
            }
            if (bothMissing(product.spanishName(), product.chineseName())) {
                productNameMissing++;
            }
            if (product.purchasePrice().signum() < 0) {
                productPurchasePriceNegative++;
            }
            List<BigDecimal> targetPrices = List.of(
                    product.purchasePrice(),
                    product.retailPrice(),
                    product.memberPrice(),
                    product.wholesalePrice(),
                    product.offerPrice());
            if (targetPrices.stream().anyMatch(value -> value.signum() < 0)) {
                productTargetPriceNegative++;
            }
            if (targetPrices.stream().anyMatch(value -> requiresRounding(value, 2))) {
                productPriceCentRoundingRequired++;
            }
        }

        private void acceptStock(LegacyStock stock) {
            increment(MasterDataEntityCode.STOCK);
            stockProductIds.add(normalizedKey(stock.productId()));
            stockTargetKeys.merge(
                    normalizedKey(stock.warehouseId()) + "\u0000" + normalizedKey(stock.productId()),
                    1L,
                    Long::sum);
            if (stock.propertyCount() > 0
                    || stock.firstPropertyId().isPresent()
                    || stock.secondPropertyId().isPresent()) {
                stockPropertyVariantUnsupported++;
            }
            if (requiresRounding(stock.quantity(), 3)) {
                stockQuantityMilliRoundingRequired++;
            }
            int sign = stock.quantity().compareTo(BigDecimal.ZERO);
            if (sign < 0) {
                negativeStock++;
            } else if (sign == 0) {
                zeroStock++;
            } else {
                positiveStock++;
            }
        }

        private MasterDataDryRunReport report() {
            var findings = new EnumMap<MasterDataFindingCode, Long>(MasterDataFindingCode.class);
            findings.put(MasterDataFindingCode.DUPLICATE_BARCODE_VALUE,
                    barcodeOccurrences.values().stream().filter(count -> count > 1).count());
            findings.put(MasterDataFindingCode.STOCK_PRODUCT_NOT_FOUND,
                    stockProductIds.stream().filter(productId -> !productIds.contains(productId)).count());
            findings.put(MasterDataFindingCode.STOCK_NEGATIVE, negativeStock);
            findings.put(MasterDataFindingCode.STOCK_ZERO, zeroStock);
            findings.put(MasterDataFindingCode.STOCK_POSITIVE, positiveStock);
            findings.put(MasterDataFindingCode.PRODUCT_SUPPLIER_MISSING,
                    productReferences.stream()
                            .filter(reference -> reference.supplierId()
                                    .filter(supplierId -> !supplierIds.contains(supplierId))
                                    .isPresent())
                            .count());
            findings.put(MasterDataFindingCode.PRODUCT_CATEGORY_MISSING,
                    productReferences.stream()
                            .filter(reference -> reference.categoryId()
                                    .filter(categoryId -> !categoryIds.contains(categoryId))
                                    .isPresent())
                            .count());
            findings.put(MasterDataFindingCode.PRODUCT_CATEGORY_TAX_MISSING,
                    categoryTaxTypeIds.stream()
                            .filter(reference -> reference
                                    .filter(taxTypeId -> !taxTypeIds.contains(taxTypeId))
                                    .isPresent())
                            .count());
            findings.put(MasterDataFindingCode.TAX_PERCENTAGE_OUT_OF_RANGE,
                    taxPercentageOutOfRange);
            findings.put(MasterDataFindingCode.TAX_PERCENTAGE_CENT_ROUNDING_REQUIRED,
                    taxPercentageCentRoundingRequired);
            findings.put(MasterDataFindingCode.WAREHOUSE_NAME_MISSING, warehouseNameMissing);
            findings.put(MasterDataFindingCode.PRODUCT_CATEGORY_NAME_MISSING, categoryNameMissing);
            findings.put(MasterDataFindingCode.CUSTOMER_NAME_MISSING, customerNameMissing);
            findings.put(MasterDataFindingCode.CUSTOMER_FISCAL_IDENTIFIER_MISSING,
                    customerFiscalIdentifierMissing);
            findings.put(MasterDataFindingCode.CUSTOMER_FISCAL_IDENTIFIER_DUPLICATE_GROUP,
                    duplicateGroups(customerFiscalIdentifiers));
            findings.put(MasterDataFindingCode.CUSTOMER_FISCAL_IDENTIFIER_DUPLICATE_ROW,
                    duplicateRows(customerFiscalIdentifiers));
            findings.put(MasterDataFindingCode.SUPPLIER_NAME_MISSING, supplierNameMissing);
            findings.put(MasterDataFindingCode.SUPPLIER_FISCAL_IDENTIFIER_MISSING,
                    supplierFiscalIdentifierMissing);
            findings.put(MasterDataFindingCode.SUPPLIER_FISCAL_IDENTIFIER_DUPLICATE_GROUP,
                    duplicateGroups(supplierFiscalIdentifiers));
            findings.put(MasterDataFindingCode.SUPPLIER_FISCAL_IDENTIFIER_DUPLICATE_ROW,
                    duplicateRows(supplierFiscalIdentifiers));
            findings.put(MasterDataFindingCode.PRODUCT_NAME_MISSING, productNameMissing);
            findings.put(MasterDataFindingCode.PRODUCT_PURCHASE_PRICE_NEGATIVE,
                    productPurchasePriceNegative);
            findings.put(MasterDataFindingCode.PRODUCT_TARGET_PRICE_NEGATIVE,
                    productTargetPriceNegative);
            findings.put(MasterDataFindingCode.PRODUCT_PRICE_CENT_ROUNDING_REQUIRED,
                    productPriceCentRoundingRequired);
            findings.put(MasterDataFindingCode.PRODUCT_MULTIPLE_BARCODE_PRESENT,
                    productMultipleBarcodePresent);
            findings.put(MasterDataFindingCode.PRODUCT_REDUNDANT_BARCODE_EQUALS_CODE,
                    productRedundantBarcodeEqualsCode);
            findings.put(MasterDataFindingCode.PRODUCT_SHARED_BARCODE_OMITTED_GROUP,
                    barcodeIdentifierOwners.entrySet().stream()
                            .filter(entry -> sharedSecondaryOnly(entry.getKey(), entry.getValue()))
                            .count());
            findings.put(MasterDataFindingCode.PRODUCT_SHARED_BARCODE_OMITTED_PRODUCT,
                    barcodeIdentifierOwners.entrySet().stream()
                            .filter(entry -> sharedSecondaryOnly(entry.getKey(), entry.getValue()))
                            .mapToLong(entry -> barcodeOccurrences.get(entry.getKey()))
                            .sum());
            findings.put(MasterDataFindingCode.PRODUCT_IDENTIFIER_COLLISION_GROUP,
                    primaryIdentifierOccurrences.keySet().stream()
                            .filter(identifier -> collisionRows(identifier) > 0)
                            .count());
            findings.put(MasterDataFindingCode.PRODUCT_IDENTIFIER_COLLISION_PRODUCT,
                    primaryIdentifierOccurrences.keySet().stream()
                            .mapToLong(this::collisionRows)
                            .sum());
            findings.put(MasterDataFindingCode.STOCK_TARGET_KEY_DUPLICATE_GROUP,
                    duplicateGroups(stockTargetKeys));
            findings.put(MasterDataFindingCode.STOCK_PROPERTY_VARIANT_UNSUPPORTED,
                    stockPropertyVariantUnsupported);
            findings.put(MasterDataFindingCode.STOCK_QUANTITY_MILLI_ROUNDING_REQUIRED,
                    stockQuantityMilliRoundingRequired);
            return new MasterDataDryRunReport(rowCounts, findings);
        }

        private void increment(MasterDataEntityCode code) {
            rowCounts.merge(code, 1L, Long::sum);
        }

        private boolean sharedSecondaryOnly(String barcode, Map<String, Long> owners) {
            return !primaryIdentifierOccurrences.containsKey(barcode)
                    && owners.size() > 1
                    && owners.keySet().stream().allMatch(
                            owner -> primaryIdentifierOccurrences.getOrDefault(owner, 0L) == 1);
        }

        private long collisionRows(String identifier) {
            long primaryRows = primaryIdentifierOccurrences.get(identifier);
            long otherProductBarcodeRows = barcodeIdentifierOwners
                    .getOrDefault(identifier, Map.of()).entrySet().stream()
                    .filter(entry -> !identifier.equals(entry.getKey()))
                    .mapToLong(Map.Entry::getValue).sum();
            return primaryRows > 1 || otherProductBarcodeRows > 0
                    ? primaryRows + otherProductBarcodeRows : 0;
        }

        private static String normalizedKey(String value) {
            return value.strip().toLowerCase(Locale.ROOT);
        }

        private static boolean bothMissing(
                java.util.Optional<String> first,
                java.util.Optional<String> second) {
            return first.isEmpty() && second.isEmpty();
        }

        private static java.util.Optional<String> selectedFiscalIdentifier(
                java.util.Optional<String> fiscalIdentifier,
                java.util.Optional<String> vatIdentifier) {
            return fiscalIdentifier.or(() -> vatIdentifier);
        }

        private static boolean requiresRounding(BigDecimal value, int scale) {
            return value.compareTo(value.setScale(scale, java.math.RoundingMode.HALF_UP)) != 0;
        }

        private static long duplicateGroups(Map<String, Long> occurrences) {
            return occurrences.values().stream().filter(count -> count > 1).count();
        }

        private static long duplicateRows(Map<String, Long> occurrences) {
            return occurrences.values().stream()
                    .filter(count -> count > 1)
                    .mapToLong(Long::longValue)
                    .sum();
        }
    }

    private record ProductReference(
            java.util.Optional<String> supplierId,
            java.util.Optional<String> categoryId) {
    }
}
