package com.tpverp.tools.migration;

import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** One local, encrypted, disk-backed session. It never opens a destination database. */
public final class DesktopMigrationSession implements AutoCloseable {
    private static final Set<String> MASTERS = Set.of("articulo", "cliente", "proveedor", "clientesucursal", "proveedorsucursal", "almacen", "articuloclase", "ivatipo", "stock", "punto", "vale");
    private static final Set<String> WRITTEN_HISTORY = Set.of("ticket", "ticketarticulo", "ticketivatotal", "factura", "facturaarticulo", "facturaivatotal", "extra", "extraarticulo", "extraivatotal", "albaran", "albaranarticulo", "albaranivatotal", "albaranproveedor", "albaranproveedorarticulo");
    private static final Set<String> OPEN_BALANCES = Set.of("clientediariototal", "proveedordiariototal", "ticketsincobrado", "otrosincobrado", "otrosinpagado");
    private static final Set<String> OPENING_DEBT_TABLES = Set.of("ticketsincobrado", "otrosincobrado", "otrosinpagado");
    private static final Set<HistoricalDocumentFindingCode> EXCLUDED_TICKET_PAYMENT_FINDINGS = Set.of(
            HistoricalDocumentFindingCode.ORPHAN_TICKET_PAYMENT,
            HistoricalDocumentFindingCode.TICKET_WITHOUT_PAYMENT,
            HistoricalDocumentFindingCode.TICKET_WITHOUT_PAYMENT_NON_ZERO_TOTAL,
            HistoricalDocumentFindingCode.TICKET_PAYMENT_TOTAL_MISMATCH);
    private static final Set<String> RESOLUTION_TABLES = Set.of("cliente", "proveedor", "articulo", "vale");
    private final ObjectMapper json;
    private final DesktopMigrationTransform transform = new DesktopMigrationTransform();
    private final Map<String, IndexedTable> tables = new LinkedHashMap<>();
    private final Map<String, Set<String>> mappingReferenceValues = new LinkedHashMap<>();
    // Retain both saved-plan and draft-preview inventories; paging never scans products per row.
    private final Map<String, DesktopProductBarcodeProjection> barcodeProjections = new LinkedHashMap<>(4, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, DesktopProductBarcodeProjection> eldest) { return size() > 2; }
    };
    private Connection database;
    private Path directory;
    private Path source;
    private String sourceHash;
    private String sessionId;
    private LegacyBackupSchema schema;
    private MigrationResolutionTemplate resolutions;
    private DesktopVoucherProjection voucherProjection;
    private String reviewPlanHash;
    private DesktopPartyReviews reviewCache;
    private MigrationAnalysisReport analysis;
    private HistoricalDocumentDryRunReport historyReport;
    private MasterDataDryRunReport masterReport;
    private OperationalStateDryRunReport operationalReport;
    private String lastSimulationPlanHash;
    private long sourceBytes;

    public DesktopMigrationSession() { this(JsonMapper.builder().build()); }
    public DesktopMigrationSession(ObjectMapper mapper) { this.json = mapper; }

    public synchronized Object dispatch(String command, JsonNode args) {
        return switch (command) {
            case "OPEN" -> open(Path.of(DesktopMigrationTransform.required(args, "source")));
            case "TABLES" -> { requireOpen(); yield inventory(); }
            case "ROWS" -> rows(args);
            case "RESOLUTIONS" -> resolutions(args.get("plan"));
            case "PARTY_REVIEW" -> reviewPage(args);
            case "SIMULATE" -> simulate(args.path("plan"), args.get("resolution"));
            case "CLOSE" -> { close(); yield Map.of("closed", true); }
            default -> throw DesktopMigrationTransform.invalid("DESKTOP_COMMAND_INVALID");
        };
    }

    public synchronized Object open(Path input) {
        close();
        DesktopMigrationTransform.require(input != null && Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(input), "SOURCE_FILE_INVALID");
        source = input.toAbsolutePath().normalize();
        sourceHash = hash(source); sessionId = UUID.randomUUID().toString();
        try {
            sourceBytes = Files.size(source);
            directory = Files.createTempDirectory("migration-session-");
            byte[] key = new byte[32]; new SecureRandom().nextBytes(key);
            String password = HexFormat.of().formatHex(key);
            database = DriverManager.getConnection("jdbc:h2:file:" + directory.resolve("index").toString().replace('\\', '/')
                    + ";CIPHER=AES;DB_CLOSE_ON_EXIT=FALSE;MAX_MEMORY_ROWS=10000;CACHE_SIZE=16384", "session", password + " " + password);
            java.util.Arrays.fill(key, (byte) 0);
            database.setAutoCommit(false);
            var read = new LegacyArchiveTableReader().readAll(source, name -> !MigrationScopePolicy.excluded(name) || MigrationScopePolicy.countExcludedStockHistory(name), this::createTables, this::insert);
            for (IndexedTable table : tables.values()) table.finish();
            database.commit();
            if (!sourceHash.equals(hash(source)) || sourceBytes != Files.size(source)) throw DesktopMigrationTransform.invalid("SOURCE_CHANGED");
            long count = indexedRows();
            var analyzedTables = tables.values().stream().map(table -> new MigrationTableAnalysis(table.name,
                    read.entryBytesByTable().getOrDefault(table.name, 0L), table.columns.size(), table.rows, 0,
                    read.reconstructedRowsByTable().getOrDefault(table.name, 0L), MigrationScopePolicy.excluded(table.name),
                    MigrationScopePolicy.excluded(table.name) ? Map.of() : Map.of(table.columns.size(), table.rows))).toList();
            analysis = new MigrationAnalysisReport("Migración de datos", sourceBytes, read.uncompressedBytes(), sourceHash,
                    Instant.now().toString(), Map.of("Schema.DBVersion", schema.databaseVersion()), read.archiveEntries(),
                    tables.size(), (int) tables.values().stream().filter(table -> table.rows > 0).count(), count, 0, 0,
                    List.of("EXCLUDED_TABLE_ROWS_NOT_INDEXED", "HISTORICAL_STOCK_MOVEMENTS_COUNTED_ONLY"), analyzedTables);
            return Map.of("sessionId", sessionId, "sourceSha256", sourceHash, "sourceBytes", sourceBytes,
                    "tableCount", tables.size(), "totalRows", count, "tables", inventory(), "sourceSchemaVersion", schema.databaseVersion(),
                    "countedExcludedRows", countedStockHistoryRows(), "scannedRows", count + countedStockHistoryRows());
        } catch (RuntimeException exception) {
            close(); throw exception;
        } catch (Exception exception) {
            close(); throw DesktopMigrationTransform.invalid("SESSION_OPEN_FAILED");
        }
    }

    public Path sourcePath() { requireOpen(); return source; }
    public String sourceSha256() { requireOpen(); return sourceHash; }
    public MigrationAnalysisReport sourceAnalysis() { requireOpen(); return analysis; }
    public HistoricalDocumentDryRunReport historicalReport() {
        requireOpen(); if (historyReport == null) historyReport = new HistoricalDocumentDryRunAnalyzer().analyzeRows(consumer -> sourceRows(HistoricalDocumentDryRunAnalyzer.SOURCE_TABLES, consumer)); return historyReport;
    }
    public MasterDataDryRunReport masterReport() {
        requireOpen(); if (masterReport == null) masterReport = new MasterDataDryRunAnalyzer().analyzeRows(consumer -> sourceRows(MasterDataDryRunAnalyzer.SOURCE_TABLES, consumer)); return masterReport;
    }
    public OperationalStateDryRunReport operationalReport() {
        requireOpen(); if (operationalReport == null) operationalReport = new OperationalStateDryRunAnalyzer().analyzeRows(consumer -> sourceRows(OperationalStateDryRunAnalyzer.SOURCE_TABLES, consumer)); return operationalReport;
    }
    public Map<String, List<String>> schemaColumns() {
        requireOpen(); Map<String, List<String>> result = new LinkedHashMap<>();
        tables.forEach((name, table) -> { if (!MigrationScopePolicy.excluded(name)) result.put(name, table.columns); });
        return java.util.Collections.unmodifiableMap(result);
    }

    Map<String, List<String>> sourceEvidenceColumns() {
        requireOpen(); Map<String, List<String>> result = new LinkedHashMap<>();
        schema.tableNames().forEach(name -> result.put(name, schema.physicalColumns(name)));
        return Map.copyOf(result);
    }

    public String planSha256(JsonNode plan) {
        requireOpen(); transform.validatePlan(plan, sourceHash, schemaColumns());
        return digest(json.writeValueAsBytes(canonical(plan)));
    }

    DesktopPartyReviews partyReviews(JsonNode plan) {
        String key = planSha256(plan);
        if (!key.equals(reviewPlanHash)) {
            DesktopPartyReviews candidate = DesktopPartyReviews.inspect(this,plan);
            reviewCache = candidate;
            reviewPlanHash = key;
        }
        return reviewCache;
    }
    private DesktopPartyReviews savedPartyReviews(JsonNode plan) {
        return plan != null && plan.path("partyReviews").isArray() && !plan.path("partyReviews").isEmpty() ? partyReviews(plan) : null;
    }

    private Object reviewPage(JsonNode args) {
        JsonNode plan=args.path("plan");
        if (args.has("targetDocumentNumber")) {
            JsonNode target = args.path("targetDocumentNumber");
            DesktopMigrationTransform.require(target.isTextual() && target.asText().matches("[A-Za-z0-9 .-]{1,64}")
                    && target.asText().matches(".*[A-Za-z0-9].*") && !args.has("validateMembers")
                    && !args.has("page") && !args.has("size"), "PLAN_PARTY_REVIEW_TARGET_INVALID");
            return partyReviews(plan).targets(target.asText());
        }
        var reviews=partyReviews(plan);
        if (args.has("validateMembers")) {
            var members=args.path("validateMembers"); var selected=new java.util.LinkedHashSet<String>();
            DesktopMigrationTransform.require(members.isArray() && !members.isEmpty() && members.size()<=500,"PLAN_PARTY_REVIEW_MEMBERS_INVALID");
            for (var id:members) DesktopMigrationTransform.require(id.isTextual() && reviews.reviewForRow(id.asText())!=null && selected.add(id.asText()),"PLAN_PARTY_REVIEW_MEMBERS_INVALID");
            var safety=DesktopPartyImportSafety.inspect(this,plan,reviews,DesktopPartyOmissions.inspect(this,plan));
            var errors=safety.issuesForRows(selected);
            if(!errors.isEmpty())throw DesktopMigrationTransform.invalid(errors.getFirst());
        }
        return reviews.queue(args.path("page").asInt(0),args.path("size").asInt(100));
    }

    public void forEachRow(JsonNode plan, Consumer<DesktopMigrationTransform.Preview> consumer) {
        requireOpen();
        if (plan != null) transform.validatePlan(plan, sourceHash, schemaColumns());
        for (IndexedTable table : tables.values()) {
            if (MigrationScopePolicy.excluded(table.name)) continue;
            forEachTable(table.name, plan, consumer);
        }
    }

    public void forEachTable(String name, JsonNode plan, Consumer<DesktopMigrationTransform.Preview> consumer) {
        requireOpen();
        if (plan != null) transform.validatePlan(plan, sourceHash, schemaColumns());
        IndexedTable table = tables.get(name);
        if (table == null) return;
        DesktopMigrationTransform.require(!MigrationScopePolicy.excluded(name), "TABLE_NOT_AVAILABLE");
        var barcodeProjection = "articulo".equals(name) ? barcodeProjection(plan) : null;
            try (var statement = database.prepareStatement("SELECT * FROM " + table.sqlName + " ORDER BY row_id")) {
                statement.setFetchSize(250);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        var row = withReferenceIssues(transform.apply(table.name, table.name + ":" + rows.getLong(1), values(table, rows), plan));
                        if ("vale".equals(name)) row = voucherProjection().apply(row);
                        consumer.accept(barcodeProjection == null ? row : barcodeProjection.apply(row));
                    }
                }
            } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SESSION_READ_FAILED"); }
    }

    private DesktopProductBarcodeProjection barcodeProjection(JsonNode plan) {
        String key = digest(json.writeValueAsBytes(canonical(plan == null ? json.nullNode() : plan)));
        return barcodeProjections.computeIfAbsent(key, ignored -> DesktopProductBarcodeProjection.inspect(consumer -> {
            IndexedTable table = tables.get("articulo");
            if (table == null) return;
            try (var statement = database.prepareStatement("SELECT * FROM " + table.sqlName + " ORDER BY row_id")) {
                statement.setFetchSize(250);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) consumer.accept(transform.apply("articulo", "articulo:" + rows.getLong(1), values(table, rows), plan));
                }
            } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SESSION_READ_FAILED"); }
        }));
    }

    private DesktopVoucherProjection voucherProjection() {
        if (voucherProjection == null) voucherProjection = DesktopVoucherProjection.inspect(consumer ->
                sourceRows(Set.of("vale"), row -> {
                    Map<String,String> values = new LinkedHashMap<>();
                    for (String column : tables.get("vale").columns) values.put(column, row.value(column));
                    consumer.accept(transform.apply("vale", "vale:" + row.logicalRowNumber(), values, null));
                }));
        return voucherProjection;
    }

    private void createTables(LegacyBackupSchema definition) {
        schema = definition; int index = 0;
        try {
            for (String name : schema.tableNames().stream().sorted().toList()) {
                IndexedTable table = new IndexedTable(name, "source_" + index++, schema.physicalColumns(name)); tables.put(name, table);
                if (MigrationScopePolicy.excluded(name)) continue;
                StringBuilder ddl = new StringBuilder("CREATE TABLE ").append(table.sqlName).append(" (row_id BIGINT PRIMARY KEY, search_text VARCHAR");
                for (int i = 0; i < table.columns.size(); i++) ddl.append(", c").append(i).append(" VARCHAR");
                ddl.append(")");
                try (var statement = database.createStatement()) { statement.execute(ddl.toString()); }
                table.insert = database.prepareStatement("INSERT INTO " + table.sqlName + " VALUES (" + String.join(",", java.util.Collections.nCopies(table.columns.size() + 2, "?")) + ")");
            }
        } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SESSION_INDEX_FAILED"); }
    }

    private void insert(LegacyBackupRow row) {
        IndexedTable table = tables.get(row.table());
        if (MigrationScopePolicy.countExcludedStockHistory(row.table())) { table.rows++; return; }
        try {
            table.insert.setLong(1, row.logicalRowNumber());
            StringBuilder search = new StringBuilder();
            for (int i = 0; i < table.columns.size(); i++) {
                String column = table.columns.get(i);
                String value = masked(column) ? "[REDACTED]" : row.value(column);
                table.insert.setString(i + 3, value);
                if (value != null && !masked(column)) search.append(value.toLowerCase(Locale.ROOT)).append('\n');
            }
            table.insert.setString(2, search.toString()); table.insert.addBatch(); table.rows++;
            if (table.rows % 500 == 0) { table.insert.executeBatch(); database.commit(); }
        } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SESSION_INDEX_FAILED"); }
    }

    private Object rows(JsonNode args) {
        requireOpen(); String name = DesktopMigrationTransform.required(args, "table");
        IndexedTable table = tables.get(name);
        DesktopMigrationTransform.require(table != null && !MigrationScopePolicy.excluded(name), "TABLE_NOT_AVAILABLE");
        int page = args.path("page").asInt(0); int size = args.path("size").asInt(50);
        DesktopMigrationTransform.require(page >= 0 && page <= 100000000 && size >= 1 && size <= 200, "PAGE_INVALID");
        String sortBy = args.path("sortBy").asText(""); int sortIndex = table.columns.indexOf(sortBy);
        DesktopMigrationTransform.require(sortBy.isEmpty() || (sortIndex >= 0 && !masked(sortBy)), "SORT_INVALID");
        String direction = args.path("direction").asText("ASC");
        DesktopMigrationTransform.require(Set.of("ASC", "DESC").contains(direction), "SORT_INVALID");
        String query = args.path("query").asText("");
        DesktopMigrationTransform.require(query.length() <= 200, "QUERY_TOO_LONG");
        JsonNode plan = args.get("plan"); if (plan != null && !plan.isNull()) transform.validatePlan(plan, sourceHash, schemaColumns());
        var barcodeProjection = "articulo".equals(name) ? barcodeProjection(plan) : null;
        boolean addGlobalIssues = plan != null && !plan.isNull() && lastSimulationPlanHash != null && lastSimulationPlanHash.equals(planSha256(plan));
        StringBuilder where = new StringBuilder(" WHERE 1=1"); List<String> parameters = new ArrayList<>();
        if (args.has("sourceRowId")) {
            String sourceRowId = args.path("sourceRowId").asText();
            DesktopMigrationTransform.require(sourceRowId.matches(java.util.regex.Pattern.quote(name) + ":[1-9][0-9]{0,17}"), "ROW_ID_INVALID");
            where.append(" AND row_id = ?"); parameters.add(sourceRowId.substring(name.length() + 1));
        }
        if (!query.isBlank()) { where.append(" AND LOCATE(?, search_text) > 0"); parameters.add(query.toLowerCase(Locale.ROOT)); }
        JsonNode filters = args.path("filters");
        if (!filters.isMissingNode() && !filters.isNull()) {
            DesktopMigrationTransform.require(filters.isObject() && filters.size() <= table.columns.size(), "FILTER_INVALID");
            for (var filter : filters.properties()) {
                int column = table.columns.indexOf(filter.getKey());
                DesktopMigrationTransform.require(column >= 0 && !masked(filter.getKey()), "FILTER_INVALID");
                if (filter.getValue().isNull()) where.append(" AND c").append(column).append(" IS NULL");
                else { where.append(" AND c").append(column).append(" = ?"); parameters.add(filter.getValue().asText()); }
            }
        }
        try {
            long total;
            try (var count = database.prepareStatement("SELECT COUNT(*) FROM " + table.sqlName + where)) {
                bind(count, parameters); try (var counts = count.executeQuery()) { counts.next(); total = counts.getLong(1); }
            }
            List<JsonNode> result = new ArrayList<>();
            String order = sortBy.isEmpty() ? "row_id" : "c" + sortIndex;
            try (var statement = database.prepareStatement("SELECT * FROM " + table.sqlName + where + " ORDER BY " + order + " " + direction + ", row_id ASC LIMIT ? OFFSET ?")) {
                bind(statement, parameters); statement.setInt(parameters.size() + 1, size); statement.setLong(parameters.size() + 2, (long) page * size);
                try (var records = statement.executeQuery()) {
                    while (records.next()) {
                        var preview = withReferenceIssues(transform.apply(name, name + ":" + records.getLong(1), values(table, records), plan));
                        if (barcodeProjection != null) preview = barcodeProjection.apply(preview);
                        if ("vale".equals(name)) preview = voucherProjection().apply(preview);
                        if (addGlobalIssues && Set.of("articulo", "cliente", "proveedor", "stock").contains(name)) preview = withCollisionIssues(preview);
                        tools.jackson.databind.node.ObjectNode presented = json.valueToTree(preview);
                        presented.set("addressFieldOmissionCandidates", json.valueToTree(DesktopAddressFieldOmission.candidates(preview)));
                        result.add(presented);
                    }
                }
            }
            return Map.of("table", name, "page", page, "size", size, "total", total, "columns", columns(table), "rows", result,
                    "mappingTargets", DesktopMappingCatalog.targets(name));
        } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SESSION_READ_FAILED"); }
    }

    public Object simulate(JsonNode plan, JsonNode suppliedResolution) {
        requireOpen(); String planHash = planSha256(plan);
        DesktopOpenPriceBootstrap.inspect(this, plan);
        DesktopPartyReviews reviews = savedPartyReviews(plan);
        DesktopPartyOmissions partyOmissions = DesktopPartyOmissions.inspect(this, plan);
        boolean hasPartyOmissions = partyOmissions.counts().get("customers") + partyOmissions.counts().get("suppliers") > 0;
        Set<String> sourceOnly = DesktopSourceOnlyTables.read(plan);
        List<Map<String,Object>> sourceOnlyAudit = sourceOnly.stream().sorted().map(name -> Map.<String,Object>of(
                "table", name, "rowCount", tables.containsKey(name) ? tables.get(name).rows : 0L, "status", "SOLO_ORIGEN")).toList();
        lastSimulationPlanHash = null;
        Map<String, Long> issues = new LinkedHashMap<>(); long[] counts = new long[4];
        var evidence = new DesktopSimulationEvidence(plan);
        counts[0] = indexedRows();
        java.math.BigDecimal[] loyalty = { java.math.BigDecimal.ZERO };
        MigrationResolutionTemplate resolution = null;
        long resolutionBlocking = 0;
        if (hasResolutionSchema() && suppliedResolution != null && !suppliedResolution.isNull()) {
            try { resolution = validatedResolution(suppliedResolution, plan); }
            catch (IllegalArgumentException exception) {
                // Preview remains useful for incomplete proposals; none of their decisions is applied.
                // CHECK/PREPARE continue calling the strict validatedResolution entry point.
                String code = exception.getMessage();
                issues.put(code != null && code.matches("RESOLUTION_[A-Z_]+") ? code : "RESOLUTION_PROPOSAL_INVALID", 1L);
                resolutionBlocking++;
            }
        }
        Map<String, MigrationResolutionTemplate.PartyConflict> resolvedParties = new LinkedHashMap<>();
        if (resolution != null) {
            resolution.parties().forEach(party -> resolvedParties.put((party.kind() == MigrationResolutionTemplate.PartyKind.CUSTOMER ? "cliente:" : "proveedor:") + party.sourceId(), party));
        }
        try (var statement = database.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS simulation_identifiers");
            statement.execute("CREATE TABLE simulation_identifiers (identifier VARCHAR, source_id VARCHAR, field_name VARCHAR)");
            statement.execute("CREATE INDEX simulation_identifier_lookup ON simulation_identifiers(identifier)");
            statement.execute("DROP TABLE IF EXISTS simulation_blocked");
            statement.execute("CREATE TABLE simulation_blocked (source_id VARCHAR PRIMARY KEY)");
            statement.execute("DROP TABLE IF EXISTS simulation_collisions");
            statement.execute("CREATE TABLE simulation_collisions (source_id VARCHAR, field_name VARCHAR, identifier VARCHAR, issue_code VARCHAR)");
            statement.execute("CREATE INDEX simulation_collision_row_lookup ON simulation_collisions(source_id)");
            statement.execute("DROP TABLE IF EXISTS simulation_documents");
            statement.execute("CREATE TABLE simulation_documents (party_kind VARCHAR, type_key VARCHAR, document_key VARCHAR, source_id VARCHAR)");
            statement.execute("CREATE INDEX simulation_documents_lookup ON simulation_documents(party_kind,type_key,document_key)");
            statement.execute("DROP TABLE IF EXISTS simulation_document_collisions");
            statement.execute("CREATE TABLE simulation_document_collisions (source_id VARCHAR, issue_code VARCHAR)");
            statement.execute("CREATE INDEX simulation_document_collision_row_lookup ON simulation_document_collisions(source_id)");
            statement.execute("DROP TABLE IF EXISTS simulation_stock_keys");
            statement.execute("CREATE TABLE simulation_stock_keys (product_key VARCHAR, warehouse_key VARCHAR, source_id VARCHAR)");
            statement.execute("CREATE INDEX simulation_stock_key_lookup ON simulation_stock_keys(product_key,warehouse_key)");
            statement.execute("DROP TABLE IF EXISTS simulation_stock_collisions");
            statement.execute("CREATE TABLE simulation_stock_collisions (source_id VARCHAR PRIMARY KEY)");
            statement.execute("DROP TABLE IF EXISTS simulation_resolution_conflicts");
            statement.execute("CREATE TABLE simulation_resolution_conflicts (source_id VARCHAR, field_name VARCHAR)");
            statement.execute("CREATE INDEX simulation_resolution_conflict_lookup ON simulation_resolution_conflicts(source_id)");
        } catch (SQLException ex) { throw DesktopMigrationTransform.invalid("SIMULATION_FAILED"); }
        try (PreparedStatement identifiers = database.prepareStatement("INSERT INTO simulation_identifiers VALUES (?,?,?)");
             PreparedStatement documents = database.prepareStatement("INSERT INTO simulation_documents VALUES (?,?,?,?)");
             PreparedStatement stockKeys = database.prepareStatement("INSERT INTO simulation_stock_keys VALUES (?,?,?)");
             PreparedStatement resolutionConflicts = database.prepareStatement("INSERT INTO simulation_resolution_conflicts VALUES (?,?)");
             PreparedStatement blockedRows = database.prepareStatement("MERGE INTO simulation_blocked KEY(source_id) VALUES (?)")) {
            long[] examined = {0};
            Consumer<DesktopMigrationTransform.Preview> examine = originalRow -> {
                boolean omittedParty = partyOmissions.excludesRow(originalRow.sourceRowId());
                var row = omittedParty ? withReferenceIssues(transform.apply(originalRow.sourceRowId().split(":")[0],
                        originalRow.sourceRowId(), originalRow.source(), plan, true)) : originalRow;
                examined[0]++;
                evidence.observe(row);
                var decision = reviews == null ? null : reviews.reviewForRow(row.sourceRowId());
                if (!row.changes().isEmpty() || decision != null) counts[1]++;
                boolean blocked = false;
                for (var issue : row.issues()) {
                    issues.merge(issue.code(), 1L, Long::sum);
                    evidence.add(issue.code(), row.sourceRowId(), issue.field());
                    if ("BLOCKING".equals(issue.severity())) blocked = true; else counts[3]++;
                }
                if (!omittedParty && (row.sourceRowId().startsWith("cliente:") || row.sourceRowId().startsWith("proveedor:"))) {
                    String tableName = row.sourceRowId().substring(0, row.sourceRowId().indexOf(':'));
                    var resolved = resolvedParties.get(tableName + ":" + row.source().get("EmpresaID"));
                    if (resolved != null) {
                        List<String> conflictFields = fiscalResolutionConflicts(row.result(), resolved.resolvedDocumentType(), resolved.resolvedDocumentNumber());
                        if (!conflictFields.isEmpty()) {
                            issues.merge("MAPPING_RESOLUTION_CONFLICT", 1L, Long::sum); blocked = true;
                            conflictFields.forEach(field -> evidence.add("MAPPING_RESOLUTION_CONFLICT", row.sourceRowId(), field));
                            for (String field : conflictFields) try {
                                resolutionConflicts.setString(1, row.sourceRowId()); resolutionConflicts.setString(2, field);
                                resolutionConflicts.addBatch();
                            } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SIMULATION_FAILED"); }
                        }
                    }
                    String documentType = resolved == null ? firstText(row.result(), "targetDocumentType") : resolved.resolvedDocumentType();
                    String documentNumber = resolved == null ? firstText(row.result(), "targetDocumentNumber", "CIF", "NumeroIVA") : resolved.resolvedDocumentNumber();
                    if (decision != null) { documentType = decision.documentType(); documentNumber = decision.documentNumber(); }
                    if (DesktopMigrationTransform.blank(documentType)) {
                        issues.merge("FISCAL_DOCUMENT_TYPE_REQUIRED", 1L, Long::sum); blocked = true;
                        evidence.add("FISCAL_DOCUMENT_TYPE_REQUIRED", row.sourceRowId(), "targetDocumentType");
                    }
                    if (DesktopMigrationTransform.blank(documentNumber)) {
                        issues.merge("FISCAL_DOCUMENT_NUMBER_REQUIRED", 1L, Long::sum); blocked = true;
                        evidence.add("FISCAL_DOCUMENT_NUMBER_REQUIRED", row.sourceRowId(), "targetDocumentNumber");
                    }
                    if (!DesktopMigrationTransform.blank(documentType) && !DesktopMigrationTransform.blank(documentNumber)) try {
                        if (!DesktopPartyReviews.validFiscal(tableName,documentType,documentNumber)) {
                            issues.merge("FISCAL_DOCUMENT_INVALID",1L,Long::sum); blocked=true;
                            evidence.add("FISCAL_DOCUMENT_INVALID",row.sourceRowId(),"targetDocumentNumber");
                        }
                        String writtenDocument = documentNumber.strip().toUpperCase(Locale.ROOT);
                        String documentKey = "cliente".equals(tableName) ? customerDocumentKey(writtenDocument) : writtenDocument;
                        documents.setString(1, tableName);
                        documents.setString(2, "cliente".equals(tableName) ? "" : documentType.strip().toUpperCase(Locale.ROOT));
                        documents.setString(3, documentKey); documents.setString(4, decision == null ? row.sourceRowId() : decision.primary()); documents.addBatch();
                    } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SIMULATION_FAILED"); }
                }
                if (row.result().get("targetLoyaltyBalance") != null && !blocked) loyalty[0] = loyalty[0].add(new java.math.BigDecimal(row.result().get("targetLoyaltyBalance")));
                if (row.sourceRowId().startsWith("punto:") && row.result().get("targetLoyaltyBalance") == null) {
                    issues.merge("POINTS_CONVERSION_REQUIRED", 1L, Long::sum); blocked = true;
                    evidence.add("POINTS_CONVERSION_REQUIRED", row.sourceRowId(), "targetLoyaltyBalance");
                }
                if (row.sourceRowId().startsWith("articulo:")) {
                    if (!Set.of("true", "false").contains(row.result().getOrDefault("targetTaxesIncluded", ""))) {
                        issues.merge("PRODUCT_TAX_INCLUDED_REQUIRED", 1L, Long::sum); blocked = true;
                        evidence.add("PRODUCT_TAX_INCLUDED_REQUIRED", row.sourceRowId(), "targetTaxesIncluded");
                    }
                    for (String field : List.of("targetCode", "targetBarcode")) {
                        String value = row.result().get(field);
                        if (!DesktopMigrationTransform.blank(value)) try {
                            identifiers.setString(1, value.strip().toUpperCase(Locale.ROOT)); identifiers.setString(2, row.sourceRowId()); identifiers.setString(3, field); identifiers.addBatch();
                        } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SIMULATION_FAILED"); }
                    }
                }
                if (row.sourceRowId().startsWith("stock:")) {
                    // Mirror the writer: source product identity stays fixed; the warehouse may be mapped.
                    String product = firstText(row.source(), "ArticuloID");
                    String warehouse = firstText(row.result(), "targetWarehouseId", "AlmacenID");
                    if (product != null && warehouse != null) try {
                        stockKeys.setString(1, product); stockKeys.setString(2, warehouse);
                        stockKeys.setString(3, row.sourceRowId()); stockKeys.addBatch();
                    } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SIMULATION_FAILED"); }
                }
                try {
                    if (blocked) { blockedRows.setString(1, row.sourceRowId()); blockedRows.addBatch(); }
                    if (examined[0] % 500 == 0) { identifiers.executeBatch(); documents.executeBatch(); stockKeys.executeBatch(); resolutionConflicts.executeBatch(); blockedRows.executeBatch(); database.commit(); }
                } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SIMULATION_FAILED"); }
            };
            for (String name : tables.keySet()) if (MASTERS.contains(name)) forEachTable(name, plan, examine);
            identifiers.executeBatch(); documents.executeBatch(); stockKeys.executeBatch(); resolutionConflicts.executeBatch(); blockedRows.executeBatch(); database.commit();
            try (var statement = database.createStatement()) {
                // Shared secondary-only bars have already been removed for every candidate.
                // All remaining collisions are unsafe; never remove or rename a primary code.
                statement.executeUpdate("""
                        INSERT INTO simulation_collisions
                        SELECT DISTINCT i.source_id,i.field_name,i.identifier,g.issue_code
                        FROM simulation_identifiers i JOIN
                          (SELECT identifier, 'PRODUCT_IDENTIFIER_COLLISION' issue_code
                           FROM simulation_identifiers GROUP BY identifier HAVING COUNT(DISTINCT source_id)>1) g
                        ON i.identifier=g.identifier
                        """);
                try (var rows = statement.executeQuery("SELECT issue_code, COUNT(DISTINCT source_id) FROM simulation_collisions GROUP BY issue_code")) {
                    while (rows.next()) issues.put(rows.getString(1), rows.getLong(2));
                }
                statement.executeUpdate("MERGE INTO simulation_blocked KEY(source_id) SELECT DISTINCT source_id FROM simulation_collisions");
                statement.executeUpdate("""
                        INSERT INTO simulation_document_collisions
                        SELECT DISTINCT d.source_id, CASE WHEN d.party_kind='cliente' THEN 'CUSTOMER_DOCUMENT_COLLISION' ELSE 'SUPPLIER_DOCUMENT_COLLISION' END
                        FROM simulation_documents d JOIN
                            (SELECT party_kind,type_key,document_key FROM simulation_documents
                             GROUP BY party_kind,type_key,document_key HAVING COUNT(DISTINCT source_id)>1) duplicates
                        ON duplicates.party_kind=d.party_kind AND duplicates.type_key=d.type_key AND duplicates.document_key=d.document_key
                        """);
                try (var rows = statement.executeQuery("SELECT issue_code,COUNT(DISTINCT source_id) FROM simulation_document_collisions GROUP BY issue_code")) {
                    while (rows.next()) issues.put(rows.getString(1), rows.getLong(2));
                }
                statement.executeUpdate("MERGE INTO simulation_blocked KEY(source_id) SELECT DISTINCT source_id FROM simulation_document_collisions");
                statement.executeUpdate("""
                        INSERT INTO simulation_stock_collisions
                        SELECT DISTINCT s.source_id FROM simulation_stock_keys s JOIN
                            (SELECT product_key,warehouse_key FROM simulation_stock_keys
                             GROUP BY product_key,warehouse_key HAVING COUNT(*)>1) duplicates
                        ON duplicates.product_key=s.product_key AND duplicates.warehouse_key=s.warehouse_key
                        """);
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM simulation_stock_collisions")) {
                    rows.next(); long collisions = rows.getLong(1);
                    if (collisions > 0) issues.put("STOCK_EFFECTIVE_KEY_COLLISION", collisions);
                }
                statement.executeUpdate("MERGE INTO simulation_blocked KEY(source_id) SELECT source_id FROM simulation_stock_collisions");
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM simulation_blocked")) { rows.next(); counts[2] = rows.getLong(1); }
                try (var rows = statement.executeQuery("SELECT source_id,field_name,issue_code FROM simulation_collisions ORDER BY source_id,field_name")) {
                    while (rows.next()) evidence.add(rows.getString(3), rows.getString(1), rows.getString(2));
                }
                try (var rows = statement.executeQuery("SELECT source_id,issue_code FROM simulation_document_collisions ORDER BY source_id,issue_code")) {
                    while (rows.next()) evidence.add(rows.getString(2), rows.getString(1), "targetDocumentNumber");
                }
                try (var rows = statement.executeQuery("SELECT source_id FROM simulation_stock_collisions ORDER BY source_id")) {
                    while (rows.next()) evidence.add("STOCK_EFFECTIVE_KEY_COLLISION", rows.getString(1), "targetWarehouseId");
                }
            }
        } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SIMULATION_FAILED"); }
        long omittedBarcodeGroups = barcodeProjection(plan).groups();
        if (omittedBarcodeGroups > 0) {
            issues.put(DesktopProductBarcodeProjection.CODE, omittedBarcodeGroups);
            evidence.warning(DesktopProductBarcodeProjection.CODE);
        }
        long pending = 0;
        if (hasResolutionSchema()) {
            if (resolution == null) {
                var needed = resolutions(plan);
                pending = needed.parties().size();
                if (pending > 0) issues.put("TECHNICIAN_RESOLUTIONS_REQUIRED", pending);
            }
        }
        long validationBlocking = resolutionBlocking;
        var partySafety = DesktopPartyImportSafety.inspect(this,plan,reviews,partyOmissions);
        for (String code : partySafety.issues()) {
            long affected=partySafety.rowIssues().entrySet().stream().filter(e->e.getValue().contains(code)).peek(e->evidence.add(code,e.getKey(),"")).count();
            issues.merge(code,Math.max(1,affected),Long::sum);
            validationBlocking++;
        }
        if (stockSnapshotRequiresVerification()) {
            issues.put("STOCK_SNAPSHOT_REQUIRES_VERIFICATION", 1L); validationBlocking++;
        }
        if (!"3.30".equals(schema.databaseVersion())) {
            issues.put("SOURCE_SCHEMA_VERSION_UNSUPPORTED", 1L); validationBlocking++;
        }
        if (!schema.tableNames().containsAll(Set.of("ivatipo", "almacen", "articuloclase", "cliente", "proveedor", "articulo", "stock", "vale", "punto"))) {
            issues.put("SOURCE_SCHEMA_INCOMPLETE", 1L); validationBlocking++;
        }
        // Existing full-schema analyzers validate relationships and exact original history from the disk index.
        if (schema.tableNames().containsAll(Set.of("ivatipo", "almacen", "articuloclase", "cliente", "proveedor", "articulo", "stock"))) {
            try {
                var historical = historicalReport();
                for (var item : historical.findingCounts().entrySet()) {
                    // ticketcobro is outside this first-install scope; its absence from the index
                    // cannot be reported as a missing or mismatched ticket payment.
                    if (EXCLUDED_TICKET_PAYMENT_FINDINGS.contains(item.getKey())) continue;
                    if (item.getValue() > 0) {
                        issues.put("HISTORY_" + item.getKey().name(), item.getValue());
                        if (Set.of(HistoricalDocumentFindingCode.DUPLICATE_DOCUMENT_ID,
                                HistoricalDocumentFindingCode.DOCUMENT_DATE_MISSING,
                                HistoricalDocumentFindingCode.ORPHAN_TICKET_LINE,
                                HistoricalDocumentFindingCode.ORPHAN_INVOICE_LINE,
                                HistoricalDocumentFindingCode.ORPHAN_SALES_DELIVERY_NOTE_LINE,
                                HistoricalDocumentFindingCode.ORPHAN_EXTRA_DOCUMENT_LINE,
                                HistoricalDocumentFindingCode.ORPHAN_SUPPLIER_DELIVERY_NOTE_LINE,
                                HistoricalDocumentFindingCode.TICKET_RELATION_INCOMPLETE,
                                HistoricalDocumentFindingCode.TICKET_RELATION_TARGET_MISSING,
                                HistoricalDocumentFindingCode.TICKET_RELATION_UNSUPPORTED).contains(item.getKey())) validationBlocking += item.getValue();
                        else { counts[3] += item.getValue(); evidence.warning("HISTORY_" + item.getKey().name()); }
                    }
                }
                var master = masterReport();
                for (MasterDataFindingCode code : Set.of(MasterDataFindingCode.STOCK_TARGET_KEY_DUPLICATE_GROUP,
                        MasterDataFindingCode.STOCK_PROPERTY_VARIANT_UNSUPPORTED,
                        MasterDataFindingCode.TAX_PERCENTAGE_OUT_OF_RANGE, MasterDataFindingCode.TAX_PERCENTAGE_CENT_ROUNDING_REQUIRED,
                        MasterDataFindingCode.PRODUCT_MULTIPLE_BARCODE_PRESENT)) {
                    long count = master.findingCount(code); if (count > 0) { issues.put(code.name(), count); validationBlocking += count; }
                }
            } catch (IllegalArgumentException exception) {
                issues.put("SOURCE_TYPED_VALIDATION_FAILED", 1L); validationBlocking++;
            }
        }
        try {
            LegacyOpeningDebtPlan.inspect(this, plan);
        } catch (IllegalArgumentException exception) {
            String code = exception.getMessage();
            issues.put(code != null && code.matches("DEBT_[A-Z_]+") ? code : "DEBT_VALIDATION_FAILED", 1L);
            if (exception instanceof LegacyOpeningDebtPlan.DailyBalanceNotComparable daily && !daily.sourceRowId().isBlank())
                evidence.add("DEBT_DAILY_BALANCE_REQUIRES_RECONCILIATION", daily.sourceRowId(), "Total");
            validationBlocking++;
        }
        for (IndexedTable table : tables.values()) {
            if (!MigrationScopePolicy.known(table.name)) {
                long affected = Math.max(1L, table.rows);
                issues.put("SOURCE_TABLE_UNREVIEWED_" + table.name.toUpperCase(Locale.ROOT), affected);
                validationBlocking += affected;
                continue;
            }
            if (table.rows > 0 && !MigrationScopePolicy.excluded(table.name) && !MASTERS.contains(table.name) && !WRITTEN_HISTORY.contains(table.name)
                    && !historical(table.name) && !OPEN_BALANCES.contains(table.name)) {
                if (sourceOnly.contains(table.name)) {
                    String code = "SOLO_ORIGEN_" + table.name.toUpperCase(Locale.ROOT);
                    issues.put(code, table.rows); evidence.warning(code); counts[3] += table.rows;
                    continue;
                }
                issues.put("UNMAPPED_TABLE_" + table.name.toUpperCase(Locale.ROOT), table.rows); validationBlocking += table.rows;
            }
        }
        var manifest = Map.of("format", "MIGRACION_DATOS_PLAN_V1", "sourceSha256", sourceHash, "planSha256", planHash,
                "createdAt", Instant.now().toString(), "plan", plan);
        Map<String, Object> result = new LinkedHashMap<>(Map.of("sourceSha256", sourceHash, "planSha256", planHash, "manifest", manifest,
                "counts", Map.of("rows", counts[0], "changed", counts[1], "blocked", counts[2], "warnings", counts[3]),
                "issues", issues.entrySet().stream().sorted(Map.Entry.comparingByKey()).map(entry -> evidence.issue(entry.getKey(), entry.getValue(), tables.keySet())).toList(),
                "loyaltyTotal", loyalty[0].setScale(2).toPlainString(), "pendingResolutions", pending,
                "ready", counts[2] == 0 && pending == 0 && validationBlocking == 0));
        result.put("accepted", result.get("ready"));
        result.put("validationBlocking", validationBlocking);
        result.put("ruleImpacts", evidence.ruleImpacts());
        String customerDefaultCountry = DesktopCustomerCountryConversion.read(plan);
        if (customerDefaultCountry != null) {
            long applied = partySafety.customerDefaultCountryAssignments();
            result.put("conversionImpacts", Map.of("customerDefaultCountry", Map.of(
                    "country", customerDefaultCountry, "customers", applied)));
            Map<String, Object> conversionCounts = new LinkedHashMap<>(json.convertValue(result.get("counts"), Map.class));
            conversionCounts.put("customerDefaultCountryApplied", applied);
            result.put("counts", conversionCounts);
        }
        if (hasPartyOmissions) {
            result.put("sourceOnlyParties", partyOmissions.audit());
            Map<String, Object> auditedCounts = new LinkedHashMap<>(json.convertValue(result.get("counts"), Map.class));
            auditedCounts.put("sourceOnlyCustomers", partyOmissions.counts().get("customers"));
            auditedCounts.put("sourceOnlySuppliers", partyOmissions.counts().get("suppliers"));
            auditedCounts.put("sourceOnlySupplierContacts", partyOmissions.counts().get("supplierContacts"));
            auditedCounts.put("sourceOnlyProductSupplierLinks", partyOmissions.counts().get("productSupplierLinks"));
            result.put("counts", auditedCounts);
        }
        // Keep historical simulation digests unchanged when no authorization was supplied.
        if (plan.has("sourceOnlyTables")) {
            result.put("sourceOnlyTables", sourceOnlyAudit);
            Map<String,Object> auditedCounts = new LinkedHashMap<>(json.convertValue(result.get("counts"), Map.class));
            auditedCounts.put("sourceOnlyTables", sourceOnlyAudit.size());
            auditedCounts.put("sourceOnlyRows", sourceOnlyAudit.stream().mapToLong(row -> (Long) row.get("rowCount")).sum());
            result.put("counts", auditedCounts);
        }
        Map<String, Object> simulationEvidence = new LinkedHashMap<>(Map.of("sourceSha256", sourceHash,
                "plan", plan, "resolution", suppliedResolution == null ? json.nullNode() : suppliedResolution,
                "counts", result.get("counts"), "issues", result.get("issues"), "loyaltyTotal", result.get("loyaltyTotal")));
        if (hasPartyOmissions) simulationEvidence.put("sourceOnlyParties", partyOmissions.audit());
        result.put("simulationSha256", digest(json.writeValueAsBytes(canonical(json.valueToTree(simulationEvidence)))));
        lastSimulationPlanHash = planHash;
        return result;
    }

    public MigrationResolutionTemplate resolutions() {
        requireOpen();
        if (!hasResolutionSchema()) return new MigrationResolutionTemplate(MigrationResolutionTemplate.FORMAT, sourceHash, Instant.now().toString(), true, List.of(), List.of(), List.of());
        if (resolutions == null) resolutions = MigrationResolutionTemplateGenerator.desktop().generate(sourceHash, this::resolutionRows);
        return resolutions;
    }

    public MigrationResolutionTemplate resolutions(JsonNode plan) {
        if (plan == null || plan.isNull() || plan.isMissingNode()) return resolutions();
        var omitted = DesktopPartyOmissions.inspect(this, plan);
        if (!hasResolutionSchema()) return resolutions();
        var reviews = savedPartyReviews(plan);
        return MigrationResolutionTemplateGenerator.desktop().generate(sourceHash, consumer -> resolutionRows(omitted, reviews, consumer));
    }

    public MigrationResolutionTemplate validatedResolution(JsonNode supplied) {
        return validatedResolution(supplied, null);
    }

    public MigrationResolutionTemplate validatedResolution(JsonNode supplied, JsonNode plan) {
        requireOpen();
        DesktopVoucherProjection.rejectLegacyDecisions(supplied);
        DesktopMigrationTransform.require(hasResolutionSchema(), "RESOLUTION_SOURCE_SCHEMA_INCOMPLETE");
        var omitted = DesktopPartyOmissions.inspect(this, plan);
        MigrationResolutionTemplate template = supplied == null || supplied.isNull() || supplied.isMissingNode()
                ? resolutions(plan) : json.treeToValue(supplied, MigrationResolutionTemplate.class);
        var reviews = savedPartyReviews(plan);
        return new MigrationResolutionValidator(MigrationResolutionTemplateGenerator.desktop()).validate(sourceHash,
                template, consumer -> resolutionRows(omitted, reviews, consumer));
    }

    private boolean hasResolutionSchema() { return tables.keySet().containsAll(RESOLUTION_TABLES); }
    private void resolutionRows(Consumer<LegacyBackupRow> consumer) {
        sourceRows(RESOLUTION_TABLES, consumer);
    }
    private void resolutionRows(DesktopPartyOmissions omitted, DesktopPartyReviews reviews, Consumer<LegacyBackupRow> consumer) {
        sourceRows(RESOLUTION_TABLES, row -> {
            String key = row.table() + ":" + row.logicalRowNumber();
            if (!omitted.excludesRow(key) && (reviews == null || reviews.reviewForRow(key) == null)) consumer.accept(row);
        });
    }
    private void sourceRows(Set<String> names, Consumer<LegacyBackupRow> consumer) {
        for (String name : names) {
            IndexedTable table = tables.get(name); if (table == null) continue;
            if (MigrationScopePolicy.excluded(name)) continue;
            try (var statement = database.prepareStatement("SELECT * FROM " + table.sqlName + " ORDER BY row_id"); var rows = statement.executeQuery()) {
                while (rows.next()) {
                    List<String> values = new ArrayList<>(); for (int i = 0; i < table.columns.size(); i++) values.add(rows.getString(i + 3));
                    consumer.accept(new LegacyBackupRow(schema.table(name), values, rows.getLong(1), 1));
                }
            } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SESSION_READ_FAILED"); }
        }
    }

    private List<Map<String, Object>> inventory() {
        List<Map<String, Object>> result = new ArrayList<>();
        tables.values().forEach(table -> {
            Map<String, Object> entry = new LinkedHashMap<>(Map.of("name", table.name, "category", category(table.name),
                "rowCount", table.rows, "rowCountKnown", !MigrationScopePolicy.excluded(table.name) || MigrationScopePolicy.countExcludedStockHistory(table.name),
                "exclusionReason", MigrationScopePolicy.excluded(table.name) ? MigrationScopePolicy.exclusionReason(table.name) : "",
                "columns", columns(table), "status", MigrationScopePolicy.excluded(table.name) ? "EXCLUDED" : "AVAILABLE",
                "mappingTargets", DesktopMappingCatalog.targets(table.name),
                "destination", MigrationScopePolicy.excluded(table.name) ? "EXCLUDED" : MASTERS.contains(table.name) ? "MASTER" : historical(table.name) ? "HISTORY" : OPENING_DEBT_TABLES.contains(table.name) ? "DEBT" : "REVIEW"));
            entry.put("scopeStatus", scopeStatus(table));
            entry.put("scopeReason", MigrationScopePolicy.excluded(table.name) ? MigrationScopePolicy.exclusionReason(table.name)
                    : !MigrationScopePolicy.known(table.name) ? "SOURCE_TABLE_UNREVIEWED"
                    : OPEN_BALANCES.contains(table.name) && !OPENING_DEBT_TABLES.contains(table.name) ? "DAILY_SUMMARY_NEVER_IMPORTED"
                    : table.rows == 0 ? "SOURCE_TABLE_EMPTY" : written(table.name) ? "DESTINATION_DEFINED_REQUIRES_VALIDATION" : "NO_CONFIRMED_DESTINATION");
            result.add(entry);
        });
        return result;
    }
    private static boolean written(String name) { return MASTERS.contains(name) || historical(name) || OPENING_DEBT_TABLES.contains(name); }
    private long indexedRows() { return tables.values().stream().filter(table -> !MigrationScopePolicy.excluded(table.name)).mapToLong(table -> table.rows).sum(); }
    private long countedStockHistoryRows() { return tables.values().stream().filter(table -> MigrationScopePolicy.countExcludedStockHistory(table.name)).mapToLong(table -> table.rows).sum(); }
    private boolean stockSnapshotRequiresVerification() {
        IndexedTable stock = tables.get("stock");
        return countedStockHistoryRows() > 0 && (stock == null || stock.rows == 0);
    }
    public void verifyStockSnapshot() {
        requireOpen(); DesktopMigrationTransform.require(!stockSnapshotRequiresVerification(), "STOCK_SNAPSHOT_REQUIRES_VERIFICATION");
    }
    private static String scopeStatus(IndexedTable table) {
        if (MigrationScopePolicy.excluded(table.name)) return "EXCLUDED";
        if (!MigrationScopePolicy.known(table.name)) return "UNSUPPORTED";
        if (OPEN_BALANCES.contains(table.name) && !OPENING_DEBT_TABLES.contains(table.name)) return "RECONCILIATION_ONLY";
        if (table.rows == 0) return "EMPTY";
        return written(table.name) ? "MIGRATED" : "UNSUPPORTED";
    }
    private DesktopMigrationTransform.Preview withCollisionIssues(DesktopMigrationTransform.Preview row) throws SQLException {
        List<DesktopMigrationTransform.Issue> findings = new ArrayList<>(row.issues());
        try (var statement = database.prepareStatement("SELECT field_name,issue_code FROM simulation_collisions WHERE source_id=?")) {
            statement.setString(1, row.sourceRowId());
            try (var fields = statement.executeQuery()) { while (fields.next()) findings.add(new DesktopMigrationTransform.Issue(fields.getString(2), "BLOCKING", fields.getString(1))); }
        }
        try (var statement = database.prepareStatement("SELECT issue_code FROM simulation_document_collisions WHERE source_id=?")) {
            statement.setString(1, row.sourceRowId());
            try (var rows = statement.executeQuery()) { while (rows.next()) findings.add(new DesktopMigrationTransform.Issue(rows.getString(1), "BLOCKING", "targetDocumentNumber")); }
        }
        try (var statement = database.prepareStatement("SELECT source_id FROM simulation_stock_collisions WHERE source_id=?")) {
            statement.setString(1, row.sourceRowId());
            try (var rows = statement.executeQuery()) {
                if (rows.next()) findings.add(new DesktopMigrationTransform.Issue("STOCK_EFFECTIVE_KEY_COLLISION", "BLOCKING", "targetWarehouseId"));
            }
        }
        try (var statement = database.prepareStatement("SELECT field_name FROM simulation_resolution_conflicts WHERE source_id=?")) {
            statement.setString(1, row.sourceRowId());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) findings.add(new DesktopMigrationTransform.Issue("MAPPING_RESOLUTION_CONFLICT", "BLOCKING", rows.getString(1)));
            }
        }
        return new DesktopMigrationTransform.Preview(row.sourceRowId(), row.source(), row.result(), row.changes(), findings);
    }
    /** Both decisions remain explicit: a fiscal resolution cannot silently override a mapped field. */
    static List<String> fiscalResolutionConflicts(Map<String, String> values, String resolvedType, String resolvedNumber) {
        if (DesktopMigrationTransform.blank(resolvedType) || DesktopMigrationTransform.blank(resolvedNumber)) return List.of();
        List<String> conflicts = new ArrayList<>();
        for (var field : Map.of("targetDocumentType", resolvedType, "targetDocumentNumber", resolvedNumber).entrySet()) {
            if (values.containsKey(field.getKey()) && !java.util.Objects.equals(fiscalWrittenValue(values.get(field.getKey())), fiscalWrittenValue(field.getValue())))
                conflicts.add(field.getKey());
        }
        return conflicts;
    }
    private static String fiscalWrittenValue(String value) { return value == null ? null : value.strip().toUpperCase(Locale.ROOT); }
    private DesktopMigrationTransform.Preview withReferenceIssues(DesktopMigrationTransform.Preview row) {
        List<DesktopMigrationTransform.Issue> findings = new ArrayList<>(row.issues());
        for (var reference : Map.of("targetCategoryId", "articuloclase:ClaseID", "targetTaxId", "ivatipo:IVAID",
                "targetWarehouseId", "almacen:AlmacenID").entrySet()) {
            String value = row.result().get(reference.getKey());
            if (value == null) continue;
            Set<String> permitted = mappingReferenceValues.computeIfAbsent(reference.getValue(), key -> {
                String[] parts = key.split(":"); IndexedTable table = tables.get(parts[0]);
                if (table == null || !table.columns.contains(parts[1])) return Set.of();
                Set<String> values = new java.util.HashSet<>();
                try (var statement = database.createStatement(); var records = statement.executeQuery(
                        "SELECT DISTINCT c" + table.columns.indexOf(parts[1]) + " FROM " + table.sqlName)) {
                    while (records.next()) { String item = records.getString(1); if (item != null) values.add(item.strip()); }
                } catch (SQLException exception) { throw DesktopMigrationTransform.invalid("SESSION_READ_FAILED"); }
                return Set.copyOf(values);
            });
            if (!permitted.contains(value)) findings.add(new DesktopMigrationTransform.Issue("MAPPING_REFERENCE_UNRESOLVED", "BLOCKING", reference.getKey()));
        }
        return findings.size() == row.issues().size() ? row
                : new DesktopMigrationTransform.Preview(row.sourceRowId(), row.source(), row.result(), row.changes(), findings);
    }
    /** Mirrors V242/customer identity: Java ASCII trim, then ASCII spaces and hyphens only. */
    static String customerDocumentKey(String value) { return (value == null ? "" : value).trim().replace(" ", "").replace("-", "").toUpperCase(Locale.ROOT); }
    private static String firstText(Map<String, String> values, String... fields) {
        for (String field : fields) { String value = values.get(field); if (value != null && !value.isBlank()) return value.strip(); }
        return null;
    }
    private static List<Map<String, Object>> columns(IndexedTable table) {
        return table.columns.stream().map(name -> Map.<String, Object>of("name", name, "masked", masked(name),
                "mappingAllowed", DesktopMappingCatalog.protectedReason(table.name, name).isEmpty(),
                "protectedReason", DesktopMappingCatalog.protectedReason(table.name, name),
                "disposition", disposition(table.name, name),
                "targetFields", targetFields(table.name, name),
                "defaultTargetFields", DesktopMappingCatalog.targets(table.name).stream()
                        .filter(target -> target.defaultSourceFields().contains(name)).map(DesktopMappingCatalog.Target::field).toList())).toList();
    }
    private static List<String> targetFields(String table, String column) {
        if (MigrationScopePolicy.excluded(table) || masked(column)) return List.of();
        if (historical(table)) return List.of(table.endsWith("ivatotal") ? "documento.origen_externo.impuestos[]." + column
                : table.endsWith("articulo") ? "documento_linea.origen_externo.fuente." + column : "documento.origen_externo.fuente." + column);
        return java.util.stream.Stream.concat(DesktopMappingCatalog.targets(table).stream().filter(target -> target.defaultSourceFields().contains(column))
                .map(DesktopMappingCatalog.Target::field), DesktopSourceFieldCatalog.targets(table, column).stream()).distinct().sorted().toList();
    }
    private static String disposition(String table, String column) {
        if (MigrationScopePolicy.excluded(table) || masked(column)) return "EXCLUDED";
        if (OPEN_BALANCES.contains(table) && !OPENING_DEBT_TABLES.contains(table)) return "RECONCILIATION_ONLY";
        if (!written(table)) return "UNSUPPORTED";
        if (historical(table)) return "PRESERVED_ORIGINAL";
        if (DesktopSourceFieldCatalog.identity(table, column)) return "IDENTITY_REFERENCE";
        if (!targetFields(table, column).isEmpty() && (Set.of("stock", "vale").contains(table) || OPENING_DEBT_TABLES.contains(table))) return "OPERATIONAL_CONVERSION";
        if (!targetFields(table, column).isEmpty()) return "MAPPED";
        if ((table.equals("punto") || !DesktopMappingCatalog.targets(table).isEmpty()) && !masked(column)
                && !DesktopMappingCatalog.protectedReason(table, column).equals("TECHNICAL_FIELD")) return "AVAILABLE_TO_MAP";
        return "SOURCE_ONLY";
    }
    private static Map<String, String> values(IndexedTable table, ResultSet rows) throws SQLException { Map<String, String> result = new LinkedHashMap<>(); for (int i = 0; i < table.columns.size(); i++) result.put(table.columns.get(i), rows.getString(i + 3)); return result; }
    private static void bind(PreparedStatement statement, List<String> parameters) throws SQLException { for (int i = 0; i < parameters.size(); i++) statement.setString(i + 1, parameters.get(i)); }
    static boolean masked(String name) { return name.toLowerCase(Locale.ROOT).matches(".*(password|passwd|passhash|pwd|clave|contras|secret|token|privatekey|certificado|smtp|credential).*" ); }
    private static boolean historical(String name) { return WRITTEN_HISTORY.contains(name); }
    private static String category(String name) {
        if (MigrationScopePolicy.excluded(name)) return "EXCLUDED";
        if (name.startsWith("articulo")) return "PRODUCTS";
        if (name.contains("stock") || name.contains("almacen")) return "STOCK";
        if (name.startsWith("cliente")) return "CUSTOMERS";
        if (name.startsWith("proveedor")) return "SUPPLIERS";
        if (name.startsWith("punto") || name.contains("socio")) return "LOYALTY";
        if (name.startsWith("vale")) return "VOUCHERS";
        if (historical(name)) return "HISTORY";
        return "OTHER";
    }
    private Object canonical(JsonNode value) {
        if (value.isObject()) { Map<String, Object> object = new java.util.TreeMap<>(); value.properties().forEach(entry -> object.put(entry.getKey(), canonical(entry.getValue()))); return object; }
        if (value.isArray()) { List<Object> array = new ArrayList<>(); value.forEach(item -> array.add(canonical(item))); return array; }
        return json.treeToValue(value, Object.class);
    }
    static String hash(Path path) { try (var input = Files.newInputStream(path)) { MessageDigest digest = MessageDigest.getInstance("SHA-256"); byte[] buffer = new byte[65536]; int read; while ((read = input.read(buffer)) >= 0) digest.update(buffer, 0, read); return HexFormat.of().withUpperCase().formatHex(digest.digest()); } catch (Exception exception) { throw DesktopMigrationTransform.invalid("SOURCE_HASH_FAILED"); } }
    private static String digest(byte[] bytes) { try { return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); } catch (Exception exception) { throw DesktopMigrationTransform.invalid("PLAN_HASH_FAILED"); } }
    private void requireOpen() { DesktopMigrationTransform.require(database != null, "SESSION_NOT_OPEN"); }
    @Override public synchronized void close() {
        for (IndexedTable table : tables.values()) { if (table.insert != null) try { table.insert.close(); } catch (SQLException ignored) {} }
        if (database != null) try { database.close(); } catch (SQLException ignored) {}
        database = null; tables.clear(); mappingReferenceValues.clear(); barcodeProjections.clear(); voucherProjection = null; resolutions = null; schema = null; analysis = null;
        historyReport = null; masterReport = null; operationalReport = null;
        reviewCache = null; reviewPlanHash = null;
        DesktopPartyReviews.release(this);
        DesktopTypoCustomerEvidence.release(this);
        lastSimulationPlanHash = null;
        if (directory != null) {
            // This directory is created by this instance and contains only the encrypted temporary index.
            try (var paths = Files.walk(directory)) { for (Path file : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file); }
            catch (IOException exception) { throw DesktopMigrationTransform.invalid("SESSION_CLEANUP_FAILED"); }
            finally { directory = null; }
        }
        source = null; sourceHash = null;
    }
    private final class IndexedTable {
        final String name; final String sqlName; final List<String> columns; PreparedStatement insert; long rows;
        IndexedTable(String name, String sqlName, List<String> columns) { this.name = name; this.sqlName = sqlName; this.columns = columns; }
        void finish() throws SQLException { if (insert != null) { insert.executeBatch(); insert.close(); insert = null; } }
    }
}
