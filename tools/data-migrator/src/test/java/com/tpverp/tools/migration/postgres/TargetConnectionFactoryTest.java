package com.tpverp.tools.migration.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TargetConnectionFactoryTest {

    @Test
    void startsAnExportableRepeatableReadOnlyTransaction() {
        assertThat(TargetConnectionFactory.READ_ONLY_TRANSACTION_SQL)
                .isEqualTo("set transaction isolation level repeatable read, read only");
    }

    @Test
    void neverTrimsTheDatabasePassword() {
        assertThat(TargetConnectionFactory.requiredPassword(" secret with spaces "))
                .isEqualTo(" secret with spaces ");
    }
}
