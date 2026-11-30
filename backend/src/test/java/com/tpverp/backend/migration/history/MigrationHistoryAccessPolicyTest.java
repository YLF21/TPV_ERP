package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.core.authority.AuthorityUtils.createAuthorityList;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

class MigrationHistoryAccessPolicyTest {

    @Test
    void separatesSalesAndPurchaseHistoryUsingTheExistingErpPermissions() {
        Authentication sales = authentication("APP_GESTION_ACCESS", "GESTION_VENTAS");
        Authentication product = authentication("APP_GESTION_ACCESS", "GESTION_PRODUCTO");
        Authentication warehouse = authentication("APP_GESTION_ACCESS", "GESTION_ALMACEN");
        Authentication accounts = authentication("APP_GESTION_ACCESS", "GESTION_CUENTAS");

        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                sales, MigrationHistoryCategory.VENTA)).isTrue();
        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                sales, MigrationHistoryCategory.COMPRA)).isFalse();
        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                product, MigrationHistoryCategory.COMPRA)).isTrue();
        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                warehouse, MigrationHistoryCategory.COMPRA)).isTrue();
        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                product, MigrationHistoryCategory.VENTA)).isFalse();
        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                accounts, MigrationHistoryCategory.VENTA)).isTrue();
        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                accounts, MigrationHistoryCategory.COMPRA)).isTrue();
    }

    @Test
    void appAccessIsRequiredUnlessTheUserIsAnAdministrator() {
        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                authentication("GESTION_VENTAS"), MigrationHistoryCategory.VENTA)).isFalse();
        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                authentication("ROLE_ADMIN"), MigrationHistoryCategory.VENTA)).isTrue();
        assertThat(MigrationHistoryAccessPolicy.canReadCategory(
                authentication("ROLE_ADMIN"), MigrationHistoryCategory.COMPRA)).isTrue();
    }

    private static Authentication authentication(String... authorities) {
        return new UsernamePasswordAuthenticationToken(
                "user", "password", createAuthorityList(authorities));
    }
}
