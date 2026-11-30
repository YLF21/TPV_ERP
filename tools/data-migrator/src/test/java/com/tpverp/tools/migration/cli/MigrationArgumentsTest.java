package com.tpverp.tools.migration.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MigrationArgumentsTest {

    @Test
    void preservesTheAnalysisCommandAndOutputOption() {
        var arguments = MigrationArguments.parse(new String[]{
                "analizar", "source.dat", "--output", "report.json"
        });

        assertThat(arguments.command()).isEqualTo(MigrationCommand.ANALYZE);
        assertThat(arguments.source()).isEqualTo(Path.of("source.dat"));
        assertThat(arguments.output()).isEqualTo(Path.of("report.json"));
        assertThat(arguments.companyId()).isNull();
        assertThat(arguments.storeId()).isNull();
        assertThat(arguments.backupDirectory()).isNull();
    }

    @Test
    void requiresAnExplicitCompanyAndStoreForPreflight() {
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{"comprobar", "source.dat"}))
                .isInstanceOf(IllegalArgumentException.class);

        UUID companyId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "comprobar", "source.dat", "--tienda", storeId.toString()
        })).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "comprobar", "source.dat", "--empresa", companyId.toString()
        })).isInstanceOf(IllegalArgumentException.class);

        var arguments = MigrationArguments.parse(new String[]{
                "comprobar", "source.dat",
                "--empresa", companyId.toString(),
                "--tienda", storeId.toString()
        });
        assertThat(arguments.command()).isEqualTo(MigrationCommand.CHECK);
        assertThat(arguments.companyId()).isEqualTo(companyId);
        assertThat(arguments.storeId()).isEqualTo(storeId);
        assertThat(arguments.backupDirectory()).isNull();
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "comprobar", "source.dat",
                "--empresa", companyId.toString(),
                "--tienda", storeId.toString(),
                "--backup-dir", "backup"
        })).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requiresCompanyStoreAndBackupDirectoryForPreparation() {
        UUID companyId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "preparar", "source.dat",
                "--empresa", companyId.toString(),
                "--tienda", storeId.toString()
        })).isInstanceOf(IllegalArgumentException.class);

        var arguments = MigrationArguments.parse(new String[]{
                "preparar", "source.dat",
                "--backup-dir", "backups",
                "--tienda", storeId.toString(),
                "--empresa", companyId.toString(),
                "--output", "manifest.json"
        });

        assertThat(arguments.command()).isEqualTo(MigrationCommand.PREPARE);
        assertThat(arguments.companyId()).isEqualTo(companyId);
        assertThat(arguments.storeId()).isEqualTo(storeId);
        assertThat(arguments.backupDirectory()).isEqualTo(Path.of("backups"));
        assertThat(arguments.output()).isEqualTo(Path.of("manifest.json"));
    }

    @Test
    void rejectsUnknownOrRepeatedOptions() {
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "analizar", "source.dat", "--unknown"
        })).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "analizar", "source.dat", "--output", "one", "--output", "two"
        })).isInstanceOf(IllegalArgumentException.class);
        UUID companyId = UUID.randomUUID();
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "comprobar", "source.dat",
                "--empresa", companyId.toString(),
                "--empresa", companyId.toString(),
                "--tienda", UUID.randomUUID().toString()
        })).isInstanceOf(IllegalArgumentException.class);
        UUID storeId = UUID.randomUUID();
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "preparar", "source.dat",
                "--empresa", companyId.toString(),
                "--tienda", storeId.toString(),
                "--backup-dir", "one",
                "--backup-dir", "two"
        })).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requiresExplicitFilesForTheTechnicianResolutionWorkflow() {
        var create = MigrationArguments.parse(new String[]{
                "crear-resolucion", "source.dat", "--output", "template.json"
        });
        assertThat(create.command()).isEqualTo(MigrationCommand.CREATE_RESOLUTION);
        assertThat(create.resolution()).isNull();
        assertThat(create.output()).isEqualTo(Path.of("template.json"));

        var seal = MigrationArguments.parse(new String[]{
                "sellar-resolucion", "source.dat",
                "--resolucion", "template.json",
                "--output", "sealed.json"
        });
        assertThat(seal.command()).isEqualTo(MigrationCommand.SEAL_RESOLUTION);
        assertThat(seal.resolution()).isEqualTo(Path.of("template.json"));
        assertThat(seal.output()).isEqualTo(Path.of("sealed.json"));

        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "crear-resolucion", "source.dat"
        })).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MigrationArguments.parse(new String[]{
                "sellar-resolucion", "source.dat", "--output", "sealed.json"
        })).isInstanceOf(IllegalArgumentException.class);
    }
}
