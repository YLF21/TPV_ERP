package com.tpverp.tools.migration.backup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@FunctionalInterface
interface BackupPublisher {

    void publish(Path staging, Path destination) throws IOException;

    static BackupPublisher hardLinkCreateNew() {
        return (staging, destination) -> Files.createLink(destination, staging);
    }
}
