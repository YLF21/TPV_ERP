package com.tpverp.tools.migration.safety;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MigrationInstanceLockTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void excludesConcurrentExecutionsAndReleasesOnClose() throws Exception {
        try (var first = MigrationInstanceLock.acquire(temporaryDirectory)) {
            assertThatThrownBy(() -> MigrationInstanceLock.acquire(temporaryDirectory))
                    .isInstanceOf(MigrationLockUnavailableException.class);
        }

        assertThatCode(() -> {
            try (var ignored = MigrationInstanceLock.acquire(temporaryDirectory)) {
                // The previous owner released the operating-system lock.
            }
        }).doesNotThrowAnyException();
    }
}
