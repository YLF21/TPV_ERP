package com.tpverp.backend.maintenance;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class DatabaseMigrationFlywayStrategyTest {

    @Test
    void acquiresTheSharedLeaseBeforeFlywayAndRetainsItAfterSuccess() {
        var lease = mock(DatabaseMigrationSharedLease.class);
        var flyway = mock(Flyway.class);
        var strategy = new DatabaseMigrationFlywayStrategy(lease);

        strategy.migrate(flyway);

        var order = inOrder(lease, flyway);
        order.verify(lease).start();
        order.verify(flyway).migrate();
        verify(lease, never()).stop();
    }

    @Test
    void releasesTheLeaseWhenFlywayFailsDuringStartup() {
        var lease = mock(DatabaseMigrationSharedLease.class);
        var flyway = mock(Flyway.class);
        RuntimeException failure = new IllegalStateException("migration failed");
        when(flyway.migrate()).thenThrow(failure);
        var strategy = new DatabaseMigrationFlywayStrategy(lease);

        assertThatThrownBy(() -> strategy.migrate(flyway)).isSameAs(failure);

        var order = inOrder(lease, flyway);
        order.verify(lease).start();
        order.verify(flyway).migrate();
        order.verify(lease).stop();
    }
}
