package com.tpverp.backend.maintenance;

import java.util.Objects;
import org.flywaydb.core.Flyway;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.stereotype.Component;

/** Acquires the backend lease before Flyway is allowed to inspect or mutate the schema. */
@Component
public final class DatabaseMigrationFlywayStrategy implements FlywayMigrationStrategy {

    private final DatabaseMigrationSharedLease lease;

    public DatabaseMigrationFlywayStrategy(DatabaseMigrationSharedLease lease) {
        this.lease = Objects.requireNonNull(lease, "lease");
    }

    @Override
    public void migrate(Flyway flyway) {
        Objects.requireNonNull(flyway, "flyway");
        lease.start();
        try {
            flyway.migrate();
        } catch (RuntimeException | Error failure) {
            lease.stop();
            throw failure;
        }
    }
}
