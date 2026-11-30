package com.tpverp.backend.migration.history;

import static com.tpverp.backend.security.application.CorePermissionBootstrap.APP_GESTION_ACCESS;
import static com.tpverp.backend.security.application.CorePermissionBootstrap.GESTION_CUENTAS;
import static com.tpverp.backend.security.application.CorePermissionBootstrap.GESTION_VENTAS;

import com.tpverp.backend.security.application.PermissionChecks;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;

final class MigrationHistoryAccessPolicy {

    private MigrationHistoryAccessPolicy() {
    }

    static boolean canReadCategory(
            Authentication authentication, MigrationHistoryCategory category) {
        if (PermissionChecks.hasRole(authentication, "ADMIN")) {
            return true;
        }
        if (category == null
                || !PermissionChecks.hasAuthority(authentication, APP_GESTION_ACCESS)) {
            return false;
        }
        return switch (category) {
            case VENTA -> PermissionChecks.hasAnyAuthority(
                    authentication, GESTION_VENTAS, GESTION_CUENTAS);
            case COMPRA -> PermissionChecks.hasPurchaseDocumentRead(authentication);
        };
    }

    static void requireCategory(
            Authentication authentication, MigrationHistoryCategory category) {
        if (!canReadCategory(authentication, category)) {
            throw new AccessDeniedException("migration.history.error.access_denied");
        }
    }
}
