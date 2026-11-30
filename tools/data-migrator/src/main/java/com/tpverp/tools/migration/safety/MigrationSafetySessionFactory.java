package com.tpverp.tools.migration.safety;

import com.tpverp.tools.migration.config.MigrationProperties;
import com.tpverp.tools.migration.postgres.TargetConnectionFactory;

public final class MigrationSafetySessionFactory {

    private final MigrationProperties properties;
    private final TargetConnectionFactory connections;

    public MigrationSafetySessionFactory(
            MigrationProperties properties,
            TargetConnectionFactory connections) {
        this.properties = properties;
        this.connections = connections;
    }

    public MigrationSafetySession open() {
        return MigrationSafetySession.open(properties.getLockDirectory(), connections);
    }
}
