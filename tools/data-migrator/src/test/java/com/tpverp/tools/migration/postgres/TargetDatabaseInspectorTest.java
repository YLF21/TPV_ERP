package com.tpverp.tools.migration.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TargetDatabaseInspectorTest {

    @Test
    void rejectsEveryNonRevokedErpSessionGlobally() {
        assertThat(TargetDatabaseInspector.ACTIVE_ERP_SESSIONS_SQL)
                .contains("from sesion", "revocada_en is null")
                .doesNotContain("tienda_id", "usuario_tienda", "?");
    }

    @Test
    void requiresTheExplicitCompanyAndStorePair() {
        assertThat(TargetDatabaseInspector.STORE_SQL)
                .contains("id = ?", "empresa_id = ?");
    }

    @Test
    void obtainsTheDatabaseSizeFromPostgreSql() {
        assertThat(TargetDatabaseInspector.DATABASE_SIZE_SQL)
                .isEqualTo("select pg_database_size(current_database())");
        assertThat(TargetDatabaseInspector.SERVER_VERSION_SQL)
                .isEqualTo("select current_setting('server_version_num')::integer");
    }
}
