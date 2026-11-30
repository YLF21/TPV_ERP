package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class LegacyMasterRowMappersTest {

    @Test
    void mapsEveryMasterEntityWithTypedValuesAndPreservedIdentifiers() {
        LegacyVatType vatType = LegacyMasterRowMappers.vatType(
                MasterDataTestFixtures.row("ivatipo", MasterDataTestFixtures.vatType("0003")));
        LegacyWarehouse warehouse = LegacyMasterRowMappers.warehouse(
                MasterDataTestFixtures.row("almacen", MasterDataTestFixtures.warehouse("0001")));
        LegacyProductCategory category = LegacyMasterRowMappers.productCategory(
                MasterDataTestFixtures.row(
                        "articuloclase", MasterDataTestFixtures.category("0010", "0003")));
        LegacyCustomer customer = LegacyMasterRowMappers.customer(
                MasterDataTestFixtures.row("cliente", withLegacyTrue(
                        MasterDataTestFixtures.customer("0000401"), "NecesitaFactura")));
        LegacySupplier supplier = LegacyMasterRowMappers.supplier(
                MasterDataTestFixtures.row("proveedor", MasterDataTestFixtures.supplier("0000071")));
        var productValues = MasterDataTestFixtures.product("0000123", "", "0000071", "0010");
        productValues.put("MultiCodigo", null);
        productValues.put("FechaCaducada", "0000-00-00");
        LegacyProduct product = LegacyMasterRowMappers.product(
                MasterDataTestFixtures.row("articulo", productValues));
        var unassignedProductValues = MasterDataTestFixtures.product("0000124", "", "0", "");
        LegacyProduct unassignedProduct = LegacyMasterRowMappers.product(
                MasterDataTestFixtures.row("articulo", unassignedProductValues));
        LegacyStock stock = LegacyMasterRowMappers.stock(
                MasterDataTestFixtures.row(
                        "stock", MasterDataTestFixtures.stock("0001", "0000123", "-3.2500")));

        assertEquals("0003", vatType.id());
        assertEquals(new BigDecimal("7.00"), vatType.rate());
        assertEquals("0001", warehouse.id());
        assertEquals("0010", category.id());
        assertEquals("0003", category.taxTypeId().orElseThrow());
        assertEquals("0000401", customer.id());
        assertTrue(customer.invoiceRequired());
        assertEquals(LocalDate.of(2000, 1, 2), customer.birthday().orElseThrow());
        assertEquals("0000071", supplier.id());
        assertEquals("0000123", product.id());
        assertEquals("0000071", product.supplierId().orElseThrow());
        assertEquals("0010", product.categoryId().orElseThrow());
        assertEquals(new BigDecimal("12.3400"), product.retailPrice());
        assertEquals(LocalDate.of(2026, 8, 19), product.purchasePriceDate().orElseThrow());
        assertTrue(product.barcode().isEmpty());
        assertTrue(product.multipleBarcodes().isEmpty());
        assertTrue(product.expirationDate().isEmpty());
        assertTrue(product.offer());
        assertFalse(product.privateProduct());
        assertTrue(unassignedProduct.supplierId().isEmpty());
        assertTrue(unassignedProduct.categoryId().isEmpty());
        assertEquals("0001", stock.warehouseId());
        assertEquals("0000123", stock.productId());
        assertEquals(new BigDecimal("-3.2500"), stock.quantity());
        assertTrue(stock.firstPropertyId().isEmpty());
    }

    @Test
    void conversionErrorsUseOnlyStableCodes() {
        var productValues = MasterDataTestFixtures.product("0000123", "private-barcode", "7", "1");
        productValues.put("PrecioDetalle", "private-invalid-decimal");

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> LegacyMasterRowMappers.product(
                        MasterDataTestFixtures.row("articulo", productValues)));

        assertEquals("MASTER_DECIMAL_INVALID", exception.getMessage());
        assertFalse(exception.getMessage().contains("private"));
    }

    private static java.util.Map<String, String> withLegacyTrue(
            java.util.Map<String, String> values, String column) {
        values.put(column, "-1");
        return values;
    }
}
