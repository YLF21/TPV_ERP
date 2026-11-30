package com.tpverp.tools.migration.cli;

import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

record MigrationArguments(
        MigrationCommand command,
        Path source,
        UUID companyId,
        UUID storeId,
        Path backupDirectory,
        Path resolution,
        Path output) {

    static MigrationArguments parse(String[] args) {
        if (args == null || args.length < 2) {
            throw new IllegalArgumentException("Argumentos incompletos");
        }
        MigrationCommand command = command(args[0]);
        Path source = Path.of(args[1]);
        UUID companyId = null;
        UUID storeId = null;
        Path backupDirectory = null;
        Path resolution = null;
        Path output = null;
        for (int index = 2; index < args.length; index++) {
            String option = args[index];
            if ("--output".equals(option)) {
                if (output != null || ++index >= args.length) {
                    throw new IllegalArgumentException("Opción de informe inválida");
                }
                output = Path.of(args[index]);
            } else if ("--empresa".equals(option)) {
                if (companyId != null || ++index >= args.length) {
                    throw new IllegalArgumentException("Opción de empresa inválida");
                }
                companyId = uuid(args[index], "La empresa no es válida");
            } else if ("--tienda".equals(option)) {
                if (storeId != null || ++index >= args.length) {
                    throw new IllegalArgumentException("Opción de tienda inválida");
                }
                storeId = uuid(args[index], "La tienda no es válida");
            } else if ("--backup-dir".equals(option)) {
                if (backupDirectory != null || ++index >= args.length) {
                    throw new IllegalArgumentException("Opción de backup inválida");
                }
                backupDirectory = Path.of(args[index]);
            } else if ("--resolucion".equals(option)) {
                if (resolution != null || ++index >= args.length) {
                    throw new IllegalArgumentException("Opción de resolución inválida");
                }
                resolution = Path.of(args[index]);
            } else {
                throw new IllegalArgumentException("Opción no admitida");
            }
        }
        switch (command) {
            case ANALYZE -> {
                if (companyId != null || storeId != null || backupDirectory != null
                        || resolution != null) {
                    throw new IllegalArgumentException(
                            "La empresa, tienda y backup no corresponden al análisis");
                }
            }
            case CHECK -> {
                if (companyId == null || storeId == null || backupDirectory != null
                        || resolution != null) {
                    throw new IllegalArgumentException(
                            "La comprobación requiere empresa y tienda, sin backup");
                }
            }
            case PREPARE -> {
                if (companyId == null || storeId == null || backupDirectory == null
                        || resolution != null) {
                    throw new IllegalArgumentException(
                            "La preparación requiere empresa, tienda y directorio de backup");
                }
            }
            case CREATE_RESOLUTION -> {
                if (companyId != null || storeId != null || backupDirectory != null
                        || resolution != null || output == null) {
                    throw new IllegalArgumentException(
                            "La plantilla requiere únicamente un destino explícito");
                }
            }
            case SEAL_RESOLUTION -> {
                if (companyId != null || storeId != null || backupDirectory != null
                        || resolution == null || output == null) {
                    throw new IllegalArgumentException(
                            "El sellado requiere plantilla y destino explícitos");
                }
            }
        }
        return new MigrationArguments(
                command,
                source,
                companyId,
                storeId,
                backupDirectory,
                resolution,
                output);
    }

    private static UUID uuid(String raw, String message) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(message, exception);
        }
    }

    private static MigrationCommand command(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "analizar", "analyze" -> MigrationCommand.ANALYZE;
            case "comprobar", "preflight" -> MigrationCommand.CHECK;
            case "preparar", "prepare" -> MigrationCommand.PREPARE;
            case "crear-resolucion", "create-resolution" ->
                    MigrationCommand.CREATE_RESOLUTION;
            case "sellar-resolucion", "seal-resolution" ->
                    MigrationCommand.SEAL_RESOLUTION;
            default -> throw new IllegalArgumentException("Comando no admitido");
        };
    }
}
