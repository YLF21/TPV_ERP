package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tpverp.backend.catalog.DiscountType;
import com.tpverp.backend.catalog.PriceTier;
import com.tpverp.backend.catalog.PriceUseMode;
import com.tpverp.backend.catalog.Product;
import com.tpverp.backend.catalog.ProductType;
import com.tpverp.backend.promotion.AuthoritativePromotionPricing;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Mirrors the persisted desktop-import offer contract against the ERP's actual price resolver. */
class ImportedOfferPricingContractTest {
    @Test void explicitImportedOfferUsesItsPriceOnlyInsideTheChosenDates() {
        Product product = importedProduct(new BigDecimal("9.990"));
        var pricing = new AuthoritativePromotionPricing(null, null);
        var anonymous = AuthoritativePromotionPricing.CustomerContext.anonymous();
        assertThat(pricing.basePrice(product, LocalDate.of(2026, 8, 19), anonymous)).isEqualByComparingTo("12.340");
        assertThat(pricing.basePrice(product, LocalDate.of(2026, 8, 20), anonymous)).isEqualByComparingTo("9.990");
        assertThat(pricing.basePrice(product, LocalDate.of(2026, 12, 31), anonymous)).isEqualByComparingTo("9.990");
        assertThat(pricing.basePrice(product, LocalDate.of(2027, 1, 1), anonymous)).isEqualByComparingTo("12.340");
    }

    @Test void offersKeepTheExistingMinimumOptionalPrice() {
        assertThatThrownBy(() -> importedProduct(BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> importedProduct(new BigDecimal("0.005"))).isInstanceOf(IllegalArgumentException.class);
        var pricing = new AuthoritativePromotionPricing(null, null);
        assertThat(pricing.basePrice(importedProduct(new BigDecimal("0.010")), LocalDate.of(2026, 9, 22),
                AuthoritativePromotionPricing.CustomerContext.anonymous())).isEqualByComparingTo("0.010");
    }

    private static Product importedProduct(BigDecimal offerPrice) {
        var product = new Product(UUID.randomUUID(), UUID.randomUUID(), null, UUID.randomUUID(),
                ProductType.UNIT, DiscountType.DISCOUNT_PRICE, "Synthetic migration product", null, null,
                new BigDecimal("5.670"), true);
        product.setPrice(PriceTier.VENTA, new BigDecimal("12.340"));
        product.setPrice(PriceTier.OFERTA, offerPrice);
        product.configurePriceUse(PriceUseMode.OFFER_PRICE, null);
        product.configureOffer(true, LocalDate.of(2026, 8, 20), LocalDate.of(2026, 12, 31));
        return product;
    }
}
