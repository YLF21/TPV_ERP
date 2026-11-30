package com.tpverp.tools.migration;

import com.tpverp.tools.migration.backup.BackupManifest;
import com.tpverp.tools.migration.backup.PostgreSqlBackupService;
import com.tpverp.tools.migration.backup.ProcessExternalCommandRunner;
import com.tpverp.tools.migration.config.MigrationProperties;
import com.tpverp.tools.migration.postgres.TargetConnectionFactory;
import com.tpverp.tools.migration.postgres.TargetDatabaseInspector;
import com.tpverp.tools.migration.preflight.PreflightReport;
import com.tpverp.tools.migration.preflight.TargetInspection;
import com.tpverp.tools.migration.safety.MigrationSafetySession;
import com.tpverp.tools.migration.safety.MigrationSafetySessionFactory;
import com.tpverp.tools.migration.resolution.MigrationResolutionSealService;
import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import com.tpverp.tools.migration.resolution.SealedMigrationResolution;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** One technician session. An import uses exactly the simulated and backed-up frozen plan. */
public final class DesktopMigrationGateway implements AutoCloseable {
    private final DesktopMigrationSession source;
    private final ObjectMapper mapper;
    private final MigrationProperties properties;
    private final MigrationSafetySessionFactory safetyFactory;
    private final TargetDatabaseInspector inspector;
    private final PostgreSqlBackupService backups;
    private final ImportAction importer;
    private final ImportLedger ledger;
    private final Duration preparationLifetime;
    private final java.util.concurrent.ScheduledExecutorService expiryScheduler =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task,"migration-preparation-expiry"); thread.setDaemon(true); return thread;
            });
    private java.util.concurrent.ScheduledFuture<?> expiryTask;
    private Prepared prepared;

    public DesktopMigrationGateway(ObjectMapper mapper, MigrationProperties properties) {
        this(mapper,properties,new DesktopMigrationSession(mapper),
                new MigrationSafetySessionFactory(properties,new TargetConnectionFactory(properties)),
                new TargetDatabaseInspector(),new PostgreSqlBackupService(properties,new ProcessExternalCommandRunner()),
                (connection,migration,company,store,session,plan,resolution) -> {
                    new DesktopMasterImportWriter(connection,migration,company,store).write(session,plan,resolution);
                    new DesktopDebtImportWriter(connection,migration,company,store).write(session,plan);
                    new DesktopHistoryImportWriter(connection,migration,company,store).write(session,plan);
                });
    }

    DesktopMigrationGateway(ObjectMapper mapper, MigrationProperties properties, DesktopMigrationSession source,
            MigrationSafetySessionFactory safetyFactory, TargetDatabaseInspector inspector,
            PostgreSqlBackupService backups, ImportAction importer) {
        this(mapper,properties,source,safetyFactory,inspector,backups,importer,Duration.ofMinutes(15));
    }

    DesktopMigrationGateway(ObjectMapper mapper, MigrationProperties properties, DesktopMigrationSession source,
            MigrationSafetySessionFactory safetyFactory, TargetDatabaseInspector inspector,
            PostgreSqlBackupService backups, ImportAction importer, Duration preparationLifetime) {
        this(mapper,properties,source,safetyFactory,inspector,backups,importer,preparationLifetime,new MigrationRunLedger());
    }

    DesktopMigrationGateway(ObjectMapper mapper, MigrationProperties properties, DesktopMigrationSession source,
            MigrationSafetySessionFactory safetyFactory, TargetDatabaseInspector inspector,
            PostgreSqlBackupService backups, ImportAction importer, Duration preparationLifetime, ImportLedger ledger) {
        this.mapper = mapper; this.properties = properties;
        this.source=source; this.safetyFactory=safetyFactory; this.inspector=inspector; this.backups=backups; this.importer=importer;
        this.preparationLifetime=preparationLifetime;
        this.ledger=ledger;
    }

    public synchronized Object dispatch(String command, JsonNode args) {
        return switch (command) {
            case "CHECK_TARGET" -> check(args);
            case "PREPARE" -> prepare(args);
            case "IMPORT" -> executeImport(args);
            case "RECOVER_RECEIPT" -> recoverReceipt(args);
            case "CANCEL" -> { releasePrepared(); yield Map.of("cancelled",true); }
            case "OPEN" -> { releasePrepared(); yield source.dispatch(command,args); }
            default -> {
                if (prepared != null && ("SIMULATE".equals(command)
                        || ("PARTY_REVIEW".equals(command) && (args.has("validateMembers")
                            || !prepared.plan().equals(args.path("plan")))))) releasePrepared();
                yield source.dispatch(command,args);
            }
        };
    }

    private Object check(JsonNode args) {
        releasePrepared();
        UUID company = uuid(args,"companyId"), store = uuid(args,"storeId");
        JsonNode simulation = simulation(args);
        if (!simulation.path("accepted").asBoolean(false)) return Map.of("accepted",false,"simulation",simulation);
        try (var safety = safetyFactory.open()) {
            TargetInspection target = inspector.inspect(safety.connection(),company,store,properties.getExpectedSchemaVersion());
            PreflightReport report = PreflightReport.from(source.sourceAnalysis(),properties.getExpectedSchemaVersion(),target);
            if (report.accepted()) verifyTargetIdentifiers(safety.connection(),store,args.path("plan"),
                    source.validatedResolution(args.get("resolution"),args.path("plan")));
            return Map.of("accepted",report.accepted(),"simulation",simulation,"preflight",report,
                    "target",report.accepted() ? inspector.identity(safety.connection(),company,store) : Map.of());
        }
    }

    private Object prepare(JsonNode args) {
        releasePrepared();
        UUID company = uuid(args,"companyId"), store = uuid(args,"storeId");
        Path directory = Path.of(required(args,"backupDirectory")).toAbsolutePath().normalize();
        JsonNode simulation = simulation(args);
        if (!simulation.path("accepted").asBoolean(false)) return Map.of("accepted",false,"simulation",simulation);
        var seals = new MigrationResolutionSealService(mapper,properties.getResolutionSealKey());
        MigrationResolutionTemplate decisions = source.validatedResolution(args.get("resolution"),args.path("plan"));
        SealedMigrationResolution sealed = seals.seal(decisions);
        MigrationSafetySession safety = safetyFactory.open();
        boolean retained = false;
        try {
            TargetInspection target = inspector.inspect(safety.connection(),company,store,properties.getExpectedSchemaVersion());
            PreflightReport report = PreflightReport.from(source.sourceAnalysis(),properties.getExpectedSchemaVersion(),target);
            if (!report.accepted()) return Map.of("accepted",false,"preflight",report,"simulation",simulation);
            Map<String,String> identity = inspector.identity(safety.connection(),company,store);
            verifyTargetIdentifiers(safety.connection(),store,args.path("plan"),decisions);
            MigrationSourceExpectations expected;
            try { expected = MigrationSourceExpectations.freeze(source,args.path("plan")); }
            catch (RuntimeException exception) {
                if (exception.getMessage() != null && exception.getMessage().matches("[A-Z][A-Z0-9_]{0,79}")) throw exception;
                throw new IllegalStateException("PREPARE_SOURCE_EXPECTATIONS_FAILED", exception);
            }
            BackupManifest manifest = backups.create(source.sourcePath(),directory,target.databaseBytes(),
                    target.serverVersionNumber(),safety.exportSnapshot(),report);
            String token = UUID.randomUUID().toString();
            prepared = new Prepared(token,company,store,args.path("plan").deepCopy(),mapper.valueToTree(decisions),
                    sealed,simulation,expected,manifest,directory.resolve("migracion-datos-"+manifest.backupToken()+".dump"),safety,Instant.now(),identity,UUID.randomUUID());
            retained = true;
            Prepared scheduled = prepared;
            expiryTask = expiryScheduler.schedule(() -> expire(scheduled),preparationLifetime.toMillis(),java.util.concurrent.TimeUnit.MILLISECONDS);
            return Map.of("accepted",true,"preparedToken",token,"manifest",manifest,"simulation",simulation,
                    "expiresAt",prepared.created().plus(preparationLifetime).toString(),"target",identity,"preflight",report,
                    "expectedReceipt",Map.of("migrationId",prepared.migration().toString(),"planSha256",source.planSha256(prepared.plan())));
        } finally { if (!retained) safety.close(); }
    }

    private Object executeImport(JsonNode args) {
        Prepared selected = prepared;
        if (selected == null || !selected.token().equals(required(args,"preparedToken"))) throw invalid("PREPARATION_REQUIRED");
        if (!args.path("confirm").isBoolean() || !args.path("confirm").asBoolean()) throw invalid("IMPORT_CONFIRMATION_REQUIRED");
        if (Instant.now().isAfter(selected.created().plus(preparationLifetime))) {
            releasePrepared(); throw invalid("PREPARATION_EXPIRED");
        }
        boolean commitAttempted = false;
        Map<String,Object> receipt = new java.util.LinkedHashMap<>();
        try {
            if (!new MigrationResolutionSealService(mapper,properties.getResolutionSealKey()).verify(selected.sealed()))
                throw invalid("RESOLUTION_SEAL_INVALID");
            verifyFile(source.sourcePath(),source.sourceSha256());
            verifyFile(selected.backup(),selected.manifest().backupSha256());
            Connection connection = selected.safety().connection();
            // End the exported snapshot, retaining the session-level exclusive ERP lease.
            connection.rollback();
            TargetInspection target = inspector.inspect(connection,selected.company(),selected.store(),properties.getExpectedSchemaVersion());
            if (!target.accepted(properties.getExpectedSchemaVersion())) throw invalid("TARGET_CHANGED_AFTER_PREPARATION");
            if (!selected.identity().equals(inspector.identity(connection,selected.company(),selected.store())))
                throw invalid("TARGET_CHANGED_AFTER_PREPARATION");
            verifyTargetIdentifiers(connection,selected.store(),selected.plan(),
                    mapper.treeToValue(selected.resolution(),MigrationResolutionTemplate.class));
            connection.rollback();
            connection.setReadOnly(false);
            UUID migration = selected.migration();
            String resolutionHash = selected.resolution().isMissingNode() || selected.resolution().isNull() ? null
                    : MigrationImportSql.sha256(mapper.writeValueAsBytes(selected.resolution()));
            ledger.start(connection,migration,selected.company(),selected.store(),source.sourceSha256().toUpperCase(java.util.Locale.ROOT),
                    source.planSha256(selected.plan()),selected.simulation().path("simulationSha256").asText(),resolutionHash);
            importer.write(connection,migration,selected.company(),selected.store(),source,selected.plan(),selected.resolution());
            ledger.verifySource(connection,migration,selected.company(),selected.store(),selected.expected());
            var sourceOnly = DesktopSourceOnlyTables.audit(selected.simulation().path("sourceOnlyTables"));
            var omittedParties = DesktopPartyOmissionReceipt.read(selected.simulation().path("sourceOnlyParties"));
            Map<String,Object> reconciled = !omittedParties.isEmpty()
                    ? ledger.finish(connection,migration,selected.company(),selected.store(),sourceOnly,omittedParties)
                    : sourceOnly.isEmpty()
                    ? ledger.finish(connection,migration,selected.company(),selected.store())
                    : ledger.finish(connection,migration,selected.company(),selected.store(),sourceOnly);
            commitAttempted = true;
            connection.commit();
            receipt.putAll(Map.of("completed",true,"migrationId",migration.toString(),"backupToken",selected.manifest().backupToken(),
                    "sourceSha256",source.sourceSha256(),"planSha256",source.planSha256(selected.plan())));
            receipt.put("reconciliation",reconciled);
            if (!sourceOnly.isEmpty()) receipt.put("sourceOnlyTables",sourceOnly);
            if (!omittedParties.isEmpty()) receipt.put("sourceOnlyParties",omittedParties);
            return receipt;
        } catch (Exception exception) {
            if (commitAttempted) throw new IllegalStateException("IMPORT_OUTCOME_UNKNOWN",exception);
            try { selected.safety().connection().rollback(); }
            catch (Exception rollback) { throw new IllegalStateException("IMPORT_OUTCOME_UNKNOWN",rollback); }
            if (exception instanceof IllegalArgumentException argument) throw argument;
            throw new IllegalStateException("IMPORT_ROLLED_BACK",exception);
        } finally {
            try { releasePrepared(); }
            catch (RuntimeException cleanup) {
                // A confirmed COMMIT must not be reported as rolled back if releasing resources fails.
                if (!receipt.isEmpty()) receipt.put("cleanupWarning", "MIGRATION_CLEANUP_FAILED");
            }
        }
    }

    private Object recoverReceipt(JsonNode args) {
        UUID company=uuid(args,"companyId"), store=uuid(args,"storeId");
        String hash=required(args,"sourceSha256");
        if (!hash.matches("[a-fA-F0-9]{64}")) throw invalid("RECEIPT_SOURCE_HASH_REQUIRED");
        // Recovery is deliberately independent of source, simulation, initial-installation checks and write leases.
        // It cannot prepare, import or authorize a retry, even when no receipt is visible.
        if (prepared != null) throw invalid("PREPARATION_MUST_BE_RELEASED");
        String expectedPlan=args.path("expectedPlanSha256").asText("");
        String expectedMigration=args.path("expectedMigrationId").asText("");
        if (!expectedPlan.isEmpty() || !expectedMigration.isEmpty()) {
            if (!expectedPlan.matches("[a-fA-F0-9]{64}")) throw invalid("RECEIPT_EXPECTATION_INVALID");
            try { UUID.fromString(expectedMigration); } catch (IllegalArgumentException e) { throw invalid("RECEIPT_EXPECTATION_INVALID"); }
        }
        return new DesktopReceiptRecovery(mapper,new TargetConnectionFactory(properties)).read(company,store,hash,expectedPlan,expectedMigration);
    }

    private JsonNode simulation(JsonNode args) {
        verifyFile(source.sourcePath(),source.sourceSha256());
        var simulationArgs = mapper.createObjectNode().set("plan",args.path("plan"));
        if (args.hasNonNull("resolution")) simulationArgs.set("resolution",args.path("resolution"));
        return mapper.valueToTree(source.dispatch("SIMULATE",simulationArgs));
    }

    void verifyTargetIdentifiers(Connection connection,UUID store,JsonNode plan,MigrationResolutionTemplate resolution) {
        var openPrice = DesktopOpenPriceBootstrap.verifyTarget(connection, store, source, plan);
        if (DesktopVoucherProjection.verifyTarget(connection, store, source, plan)) new DesktopVoucherPrintSnapshot(connection, store);
        var existing = inspector.existingProductIdentifiers(connection,store);
        if (existing.isEmpty()) return;
        source.forEachTable("articulo",plan,row -> {
            String code = normalIdentifier(row.result().get("targetCode"));
            String barcode = normalIdentifier(row.result().get("targetBarcode"));
            boolean adoptedCode = openPrice != null && DesktopOpenPriceBootstrap.selected(plan, row) && "0".equals(code);
            if ((!adoptedCode && existing.contains(code)) || existing.contains(barcode))
                throw invalid("PRODUCT_IDENTIFIER_ALREADY_EXISTS_IN_TARGET");
        });
    }

    private static String normalIdentifier(String value) {
        return value == null ? "" : value.strip().toUpperCase(java.util.Locale.ROOT);
    }

    static void verifyFile(Path path, String expected) {
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) throw invalid("SOURCE_OR_BACKUP_CHANGED");
        try (var input = Files.newInputStream(path)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = new byte[65536]; int count;
            while ((count=input.read(bytes)) >= 0) if (count > 0) digest.update(bytes,0,count);
            if (!HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(expected)) throw invalid("SOURCE_OR_BACKUP_CHANGED");
        } catch (IllegalArgumentException e) { throw e; }
        catch (Exception e) { throw new IllegalStateException("SOURCE_OR_BACKUP_UNREADABLE",e); }
    }

    private void releasePrepared() {
        if (expiryTask != null) { expiryTask.cancel(false); expiryTask=null; }
        Prepared previous = prepared; prepared = null;
        if (previous != null) previous.safety().close();
    }
    private synchronized void expire(Prepared expected) {
        if (prepared != expected) return;
        try { releasePrepared(); } catch (RuntimeException ignored) { /* The owning JDBC connection has been closed best-effort. */ }
    }
    @Override public synchronized void close() {
        expiryScheduler.shutdownNow();
        try { releasePrepared(); } finally { source.close(); }
    }
    private static UUID uuid(JsonNode args,String field) {
        try { return UUID.fromString(required(args,field)); }
        catch (IllegalArgumentException e) { throw invalid("TARGET_SCOPE_REQUIRED"); }
    }
    private static String required(JsonNode args,String field) {
        if (!args.path(field).isTextual() || args.path(field).asText().isBlank()) throw invalid("REQUEST_FIELD_REQUIRED");
        return args.path(field).asText();
    }
    private static IllegalArgumentException invalid(String code) { return new IllegalArgumentException(code); }
    @FunctionalInterface interface ImportAction {
        void write(Connection connection,UUID migration,UUID company,UUID store,DesktopMigrationSession source,
                JsonNode plan,JsonNode resolution) throws Exception;
    }
    interface ImportLedger {
        void start(Connection connection,UUID migration,UUID company,UUID store,String sourceHash,
                String planHash,String simulationHash,String resolutionHash) throws Exception;
        Map<String,Object> finish(Connection connection,UUID migration,UUID company,UUID store) throws Exception;
        default Map<String,Object> finish(Connection connection,UUID migration,UUID company,UUID store,
                java.util.List<Map<String,Object>> sourceOnly) throws Exception {
            throw new IllegalStateException("SOURCE_ONLY_RECEIPT_UNSUPPORTED");
        }
        default Map<String,Object> finish(Connection connection,UUID migration,UUID company,UUID store,
                java.util.List<Map<String,Object>> sourceOnly,Map<String,Object> sourceOnlyParties) throws Exception {
            throw new IllegalStateException("PARTY_OMISSION_RECEIPT_UNSUPPORTED");
        }
        default void verifySource(Connection connection,UUID migration,UUID company,UUID store,
                MigrationSourceExpectations expected) throws Exception {
            MigrationRunLedger.verifyExpectedSource(connection,migration,company,store,expected);
        }
    }
    private record Prepared(String token,UUID company,UUID store,JsonNode plan,JsonNode resolution,SealedMigrationResolution sealed,
            JsonNode simulation,MigrationSourceExpectations expected,BackupManifest manifest,Path backup,MigrationSafetySession safety,Instant created,
            Map<String,String> identity,UUID migration) {}
}
