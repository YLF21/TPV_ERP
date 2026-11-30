package com.tpverp.backend.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;

class DatabaseMigrationSharedLeaseTest {

    @Test
    void startsAndStopsUsingTheDedicatedConnectionFactory() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement acquireStatement = mock(PreparedStatement.class);
        PreparedStatement releaseStatement = mock(PreparedStatement.class);
        ResultSet acquireResult = mock(ResultSet.class);
        ResultSet releaseResult = mock(ResultSet.class);

        when(connection.prepareStatement(DatabaseMigrationSharedLease.ACQUIRE_SQL))
                .thenReturn(acquireStatement);
        when(connection.prepareStatement(DatabaseMigrationSharedLease.RELEASE_SQL))
                .thenReturn(releaseStatement);
        when(acquireStatement.executeQuery()).thenReturn(acquireResult);
        when(acquireResult.next()).thenReturn(true);
        when(acquireResult.getBoolean(1)).thenReturn(true);
        when(releaseStatement.executeQuery()).thenReturn(releaseResult);

        var lease = new DatabaseMigrationSharedLease(() -> connection,
                DatabaseMigrationSharedLease.LOCK_KEY);
        lease.start();
        assertThat(lease.isRunning()).isTrue();
        lease.destroy();

        verify(connection).close();
    }

    @Test
    void usesTheSharedTextualKeyAgreedWithTheOfflineProcess() {
        assertThat(DatabaseMigrationSharedLease.LOCK_KEY)
                .isEqualTo("TPV_ERP_MIGRACION_DATOS");
    }

    @Test
    void holdsTheDedicatedConnectionUntilLifecycleStop() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement acquireStatement = mock(PreparedStatement.class);
        PreparedStatement releaseStatement = mock(PreparedStatement.class);
        ResultSet acquireResult = mock(ResultSet.class);
        ResultSet releaseResult = mock(ResultSet.class);

        when(connection.prepareStatement(DatabaseMigrationSharedLease.ACQUIRE_SQL))
                .thenReturn(acquireStatement);
        when(connection.prepareStatement(DatabaseMigrationSharedLease.RELEASE_SQL))
                .thenReturn(releaseStatement);
        when(acquireStatement.executeQuery()).thenReturn(acquireResult);
        when(acquireResult.next()).thenReturn(true);
        when(acquireResult.getBoolean(1)).thenReturn(true);
        when(releaseStatement.executeQuery()).thenReturn(releaseResult);

        var factory = mock(DatabaseMigrationSharedLease.LeaseConnectionFactory.class);
        when(factory.open()).thenReturn(connection);
        var lease = new DatabaseMigrationSharedLease(factory,
                DatabaseMigrationSharedLease.LOCK_KEY);
        lease.start();
        lease.start();

        assertThat(lease.isRunning()).isTrue();
        verify(factory, times(1)).open();
        verify(acquireStatement).setString(1, DatabaseMigrationSharedLease.LOCK_KEY);
        verify(connection, never()).close();

        lease.stop();

        assertThat(lease.isRunning()).isFalse();
        verify(releaseStatement).setString(1, DatabaseMigrationSharedLease.LOCK_KEY);
        verify(releaseResult).close();
        verify(connection).close();
    }

    @Test
    void failsStartupAndClosesTheCandidateWhenExclusiveLeaseIsHeld() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);

        when(connection.prepareStatement(DatabaseMigrationSharedLease.ACQUIRE_SQL))
                .thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getBoolean(1)).thenReturn(false);

        var lease = new DatabaseMigrationSharedLease(() -> connection,
                DatabaseMigrationSharedLease.LOCK_KEY);

        assertThatThrownBy(lease::start)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mantenimiento");
        assertThat(lease.isRunning()).isFalse();
        verify(connection, times(1)).close();
    }
}
