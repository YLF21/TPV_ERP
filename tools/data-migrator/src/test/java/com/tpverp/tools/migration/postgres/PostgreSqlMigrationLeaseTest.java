package com.tpverp.tools.migration.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tpverp.tools.migration.safety.MigrationLockUnavailableException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;

class PostgreSqlMigrationLeaseTest {

    @Test
    void holdsAndExplicitlyReleasesTheSessionLock() throws Exception {
        assertThat(PostgreSqlMigrationLease.LOCK_KEY)
                .isEqualTo("TPV_ERP_MIGRACION_DATOS");
        assertThat(PostgreSqlMigrationLease.ACQUIRE_SQL)
                .contains("pg_try_advisory_lock(")
                .doesNotContain("_lock_shared");
        assertThat(PostgreSqlMigrationLease.RELEASE_SQL)
                .contains("pg_advisory_unlock(")
                .doesNotContain("_unlock_shared");
        Connection connection = mock(Connection.class);
        PreparedStatement acquire = mock(PreparedStatement.class);
        PreparedStatement release = mock(PreparedStatement.class);
        ResultSet acquired = mock(ResultSet.class);
        when(connection.prepareStatement(contains("pg_try_advisory_lock"))).thenReturn(acquire);
        when(connection.prepareStatement(contains("pg_advisory_unlock"))).thenReturn(release);
        when(acquire.executeQuery()).thenReturn(acquired);
        when(acquired.next()).thenReturn(true);
        when(acquired.getBoolean(1)).thenReturn(true);

        try (var ignored = PostgreSqlMigrationLease.acquire(connection)) {
            verify(acquire).setString(1, PostgreSqlMigrationLease.LOCK_KEY);
        }

        verify(release).setString(1, PostgreSqlMigrationLease.LOCK_KEY);
        verify(release).executeQuery();
    }

    @Test
    void rejectsAnAlreadyHeldDatabaseLock() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement acquire = mock(PreparedStatement.class);
        ResultSet acquired = mock(ResultSet.class);
        when(connection.prepareStatement(contains("pg_try_advisory_lock"))).thenReturn(acquire);
        when(acquire.executeQuery()).thenReturn(acquired);
        when(acquired.next()).thenReturn(true);
        when(acquired.getBoolean(1)).thenReturn(false);

        assertThatThrownBy(() -> PostgreSqlMigrationLease.acquire(connection))
                .isInstanceOf(MigrationLockUnavailableException.class);
    }
}
