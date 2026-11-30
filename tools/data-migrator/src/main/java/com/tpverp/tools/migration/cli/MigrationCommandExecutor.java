package com.tpverp.tools.migration.cli;

import com.tpverp.tools.migration.application.AnalyzeBackupUseCase;
import com.tpverp.tools.migration.application.PrepareMigrationUseCase;
import com.tpverp.tools.migration.application.PreflightMigrationUseCase;
import com.tpverp.tools.migration.application.CreateMigrationResolutionUseCase;
import com.tpverp.tools.migration.application.SealMigrationResolutionUseCase;
import com.tpverp.tools.migration.backup.BackupException;
import com.tpverp.tools.migration.backup.PostBackupFailureException;
import com.tpverp.tools.migration.report.SafeReportWriter;
import com.tpverp.tools.migration.safety.MigrationLockUnavailableException;
import java.io.PrintStream;

public final class MigrationCommandExecutor {

    private final AnalyzeBackupUseCase analyze;
    private final PreflightMigrationUseCase preflight;
    private final PrepareMigrationUseCase prepare;
    private final SafeReportWriter reports;
    private final CreateMigrationResolutionUseCase createResolution;
    private final SealMigrationResolutionUseCase sealResolution;

    public MigrationCommandExecutor(
            AnalyzeBackupUseCase analyze,
            PreflightMigrationUseCase preflight,
            PrepareMigrationUseCase prepare,
            SafeReportWriter reports,
            CreateMigrationResolutionUseCase createResolution,
            SealMigrationResolutionUseCase sealResolution) {
        this.analyze = analyze;
        this.preflight = preflight;
        this.prepare = prepare;
        this.reports = reports;
        this.createResolution = createResolution;
        this.sealResolution = sealResolution;
    }

    public MigrationCommandExecutor(
            AnalyzeBackupUseCase analyze,
            PreflightMigrationUseCase preflight,
            PrepareMigrationUseCase prepare,
            SafeReportWriter reports) {
        this(analyze, preflight, prepare, reports, null, null);
    }

    public MigrationCommandExecutor(
            AnalyzeBackupUseCase analyze,
            PreflightMigrationUseCase preflight,
            SafeReportWriter reports) {
        this(analyze, preflight, null, reports);
    }

    public int execute(String[] args, PrintStream output, PrintStream error) {
        MigrationArguments arguments;
        try {
            arguments = MigrationArguments.parse(args);
        } catch (Exception exception) {
            usage(error);
            return MigrationExitCode.USAGE.value();
        }
        try {
            return switch (arguments.command()) {
                case ANALYZE -> analyze(arguments, output);
                case CHECK -> preflight(arguments, output);
                case PREPARE -> prepare(arguments, output);
                case CREATE_RESOLUTION -> createResolution(arguments, output);
                case SEAL_RESOLUTION -> sealResolution(arguments, output);
            };
        } catch (MigrationLockUnavailableException exception) {
            error.println("La comprobación no puede iniciarse porque el destino está en uso.");
            return MigrationExitCode.LOCK_UNAVAILABLE.value();
        } catch (PostBackupFailureException exception) {
            error.println("El backup fue creado, pero la preparación no pudo cerrarse. "
                    + "No vuelva a ejecutarla; requiere intervención técnica.");
            return MigrationExitCode.POST_BACKUP_FAILURE.value();
        } catch (BackupException exception) {
            error.println("No se pudo crear el backup de preparación.");
            return MigrationExitCode.BACKUP_FAILED.value();
        } catch (Exception exception) {
            error.println("No se pudo completar la migración de datos.");
            return switch (arguments.command()) {
                case CHECK -> MigrationExitCode.PREFLIGHT_REJECTED.value();
                case PREPARE -> MigrationExitCode.BACKUP_FAILED.value();
                case ANALYZE -> MigrationExitCode.ERROR.value();
                case CREATE_RESOLUTION, SEAL_RESOLUTION ->
                        MigrationExitCode.RESOLUTION_INVALID.value();
            };
        }
    }

    private int createResolution(MigrationArguments arguments, PrintStream output)
            throws Exception {
        if (createResolution == null) {
            throw new IllegalStateException("La creación de resolución no está disponible");
        }
        var template = createResolution.execute(arguments.source());
        reports.write(template, arguments.source(), arguments.output(), output);
        return MigrationExitCode.SUCCESS.value();
    }

    private int sealResolution(MigrationArguments arguments, PrintStream output)
            throws Exception {
        if (sealResolution == null) {
            throw new IllegalStateException("El sellado de resolución no está disponible");
        }
        var sealed = sealResolution.execute(arguments.source(), arguments.resolution());
        reports.write(sealed, arguments.resolution(), arguments.output(), output);
        return MigrationExitCode.SUCCESS.value();
    }

    private int analyze(MigrationArguments arguments, PrintStream output) throws Exception {
        var report = analyze.execute(arguments.source());
        reports.write(report, arguments.source(), arguments.output(), output);
        return report.blockingMalformedRows() > 0
                ? MigrationExitCode.SOURCE_BLOCKED.value()
                : MigrationExitCode.SUCCESS.value();
    }

    private int preflight(MigrationArguments arguments, PrintStream output) throws Exception {
        var result = preflight.execute(
                arguments.source(),
                arguments.companyId(),
                arguments.storeId());
        if (result.sourceBlocked()) {
            reports.write(result.source(), arguments.source(), arguments.output(), output);
            return MigrationExitCode.SOURCE_BLOCKED.value();
        }
        reports.write(result.report(), arguments.source(), arguments.output(), output);
        return result.report().accepted()
                ? MigrationExitCode.SUCCESS.value()
                : MigrationExitCode.PREFLIGHT_REJECTED.value();
    }

    private int prepare(MigrationArguments arguments, PrintStream output) throws Exception {
        var preparedOutput = reports.prevalidate(
                arguments.source(),
                arguments.output(),
                arguments.backupDirectory());
        var result = prepare.execute(
                arguments.source(),
                arguments.companyId(),
                arguments.storeId(),
                arguments.backupDirectory());
        if (result.sourceBlocked()) {
            reports.write(
                    result.preflight().source(),
                    preparedOutput,
                    output);
            return MigrationExitCode.SOURCE_BLOCKED.value();
        }
        if (result.targetRejected()) {
            reports.write(
                    result.preflight().report(),
                    preparedOutput,
                    output);
            return MigrationExitCode.PREFLIGHT_REJECTED.value();
        }
        try {
            reports.write(result.manifest(), preparedOutput, output);
        } catch (Exception exception) {
            throw new PostBackupFailureException(result.manifest(), exception);
        }
        return MigrationExitCode.SUCCESS.value();
    }

    private static void usage(PrintStream error) {
        error.println("Uso:");
        error.println("  java -jar migracion-datos.jar analizar <copia> [--output informe.json]");
        error.println("  java -jar migracion-datos.jar comprobar <copia> --empresa <uuid> "
                + "--tienda <uuid> [--output informe.json]");
        error.println("  java -jar migracion-datos.jar preparar <copia> --empresa <uuid> "
                + "--tienda <uuid> --backup-dir <directorio> [--output informe.json]");
        error.println("  java -jar migracion-datos.jar crear-resolucion <copia> "
                + "--output plantilla.json");
        error.println("  java -jar migracion-datos.jar sellar-resolucion <copia> "
                + "--resolucion plantilla.json --output resolucion.json");
    }
}
