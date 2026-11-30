package com.tpverp.tools.migration.config;

import com.tpverp.tools.migration.LegacyArchiveAnalyzer;
import com.tpverp.tools.migration.ConservativeMigrationPolicyAnalyzer;
import com.tpverp.tools.migration.MigrationResolutionTemplateGenerator;
import com.tpverp.tools.migration.MigrationResolutionValidator;
import com.tpverp.tools.migration.application.CreateMigrationResolutionUseCase;
import com.tpverp.tools.migration.application.SealMigrationResolutionUseCase;
import com.tpverp.tools.migration.resolution.MigrationResolutionFileReader;
import com.tpverp.tools.migration.resolution.MigrationResolutionSealService;
import com.tpverp.tools.migration.application.AnalyzeBackupUseCase;
import com.tpverp.tools.migration.application.PrepareMigrationUseCase;
import com.tpverp.tools.migration.application.PreflightMigrationUseCase;
import com.tpverp.tools.migration.backup.ExternalCommandRunner;
import com.tpverp.tools.migration.backup.PostgreSqlBackupService;
import com.tpverp.tools.migration.backup.ProcessExternalCommandRunner;
import com.tpverp.tools.migration.cli.MigrationCommandExecutor;
import com.tpverp.tools.migration.cli.MigrationRunner;
import com.tpverp.tools.migration.postgres.TargetConnectionFactory;
import com.tpverp.tools.migration.postgres.TargetDatabaseInspector;
import com.tpverp.tools.migration.report.SafeReportWriter;
import com.tpverp.tools.migration.safety.MigrationSafetySessionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
public class MigrationConfiguration {

    @Bean
    LegacyArchiveAnalyzer legacyArchiveAnalyzer() {
        return new LegacyArchiveAnalyzer();
    }

    @Bean
    AnalyzeBackupUseCase analyzeBackupUseCase(LegacyArchiveAnalyzer analyzer) {
        return new AnalyzeBackupUseCase(analyzer);
    }

    @Bean
    TargetConnectionFactory targetConnectionFactory(MigrationProperties properties) {
        return new TargetConnectionFactory(properties);
    }

    @Bean
    TargetDatabaseInspector targetDatabaseInspector() {
        return new TargetDatabaseInspector();
    }

    @Bean
    MigrationSafetySessionFactory migrationSafetySessionFactory(
            MigrationProperties properties,
            TargetConnectionFactory connections) {
        return new MigrationSafetySessionFactory(properties, connections);
    }

    @Bean
    ConservativeMigrationPolicyAnalyzer conservativeMigrationPolicyAnalyzer() {
        return new ConservativeMigrationPolicyAnalyzer();
    }

    @Bean
    PreflightMigrationUseCase preflightMigrationUseCase(
            AnalyzeBackupUseCase analyze,
            TargetDatabaseInspector inspector,
            MigrationProperties properties,
            MigrationSafetySessionFactory sessions,
            ConservativeMigrationPolicyAnalyzer policyAnalyzer) {
        return new PreflightMigrationUseCase(
                analyze, inspector, properties, sessions, policyAnalyzer);
    }

    @Bean
    ExternalCommandRunner externalCommandRunner() {
        return new ProcessExternalCommandRunner();
    }

    @Bean
    PostgreSqlBackupService postgreSqlBackupService(
            MigrationProperties properties,
            ExternalCommandRunner commands) {
        return new PostgreSqlBackupService(properties, commands);
    }

    @Bean
    PrepareMigrationUseCase prepareMigrationUseCase(
            PreflightMigrationUseCase preflight,
            MigrationSafetySessionFactory sessions,
            PostgreSqlBackupService backups) {
        return new PrepareMigrationUseCase(preflight, sessions, backups);
    }

    @Bean
    ObjectMapper migrationObjectMapper() {
        return JsonMapper.builder().build();
    }

    @Bean
    SafeReportWriter safeReportWriter(ObjectMapper mapper) {
        return new SafeReportWriter(mapper);
    }

    @Bean
    MigrationResolutionTemplateGenerator migrationResolutionTemplateGenerator() {
        return new MigrationResolutionTemplateGenerator();
    }

    @Bean
    MigrationResolutionValidator migrationResolutionValidator(
            MigrationResolutionTemplateGenerator generator) {
        return new MigrationResolutionValidator(generator);
    }

    @Bean
    MigrationResolutionFileReader migrationResolutionFileReader(ObjectMapper mapper) {
        return new MigrationResolutionFileReader(mapper);
    }

    @Bean
    MigrationResolutionSealService migrationResolutionSealService(
            ObjectMapper mapper,
            MigrationProperties properties) {
        return new MigrationResolutionSealService(mapper, properties.getResolutionSealKey());
    }

    @Bean
    CreateMigrationResolutionUseCase createMigrationResolutionUseCase(
            AnalyzeBackupUseCase analyze,
            ConservativeMigrationPolicyAnalyzer policy,
            MigrationResolutionTemplateGenerator generator) {
        return new CreateMigrationResolutionUseCase(analyze, policy, generator);
    }

    @Bean
    SealMigrationResolutionUseCase sealMigrationResolutionUseCase(
            AnalyzeBackupUseCase analyze,
            MigrationResolutionFileReader reader,
            MigrationResolutionValidator validator,
            MigrationResolutionSealService seals) {
        return new SealMigrationResolutionUseCase(analyze, reader, validator, seals);
    }

    @Bean
    MigrationCommandExecutor migrationCommandExecutor(
            AnalyzeBackupUseCase analyze,
            PreflightMigrationUseCase preflight,
            PrepareMigrationUseCase prepare,
            SafeReportWriter reports,
            CreateMigrationResolutionUseCase createResolution,
            SealMigrationResolutionUseCase sealResolution) {
        return new MigrationCommandExecutor(
                analyze, preflight, prepare, reports, createResolution, sealResolution);
    }

    @Bean
    MigrationRunner migrationRunner(MigrationCommandExecutor executor) {
        return new MigrationRunner(executor);
    }
}
