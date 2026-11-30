package com.tpverp.tools.migration.cli;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;

public final class MigrationRunner implements ApplicationRunner, ExitCodeGenerator {

    private final MigrationCommandExecutor executor;
    private int exitCode;

    public MigrationRunner(MigrationCommandExecutor executor) {
        this.executor = executor;
    }

    @Override
    public void run(ApplicationArguments args) {
        exitCode = executor.execute(args.getSourceArgs(), System.out, System.err);
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }
}
