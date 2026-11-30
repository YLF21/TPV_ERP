package com.tpverp.tools.migration;

import com.tpverp.tools.migration.postgres.TargetConnectionFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Read-only recovery of the atomic store receipt. Absence is never evidence that retry is safe. */
final class DesktopReceiptRecovery {
    private final ObjectMapper mapper;
    private final TargetConnectionFactory connections;
    DesktopReceiptRecovery(ObjectMapper mapper, TargetConnectionFactory connections) {
        this.mapper=mapper; this.connections=connections;
    }

    Map<String,Object> read(UUID company, UUID store, String hash) {
        return read(company,store,hash,"","");
    }
    Map<String,Object> read(UUID company, UUID store, String hash, String expectedPlan, String expectedMigration) {
        try (var connection=connections.openReadOnly(); var query=connection.prepareStatement(
                "select migracion_datos::text from tienda where id=? and empresa_id=?")) {
            query.setQueryTimeout(30);
            query.setObject(1,store); query.setObject(2,company);
            try (var row=query.executeQuery()) {
                if (!row.next()) return status("UNVERIFIABLE");
                String raw=row.getString(1);
                if (raw == null) return status("NOT_FOUND");
                if (raw.length()>1024*1024) return status("UNVERIFIABLE");
                return decode(mapper.readTree(raw),company,store,hash,expectedPlan,expectedMigration);
            }
        } catch (Exception ignored) { return status("UNVERIFIABLE"); }
    }

    static Map<String,Object> decode(JsonNode data, UUID company, UUID store, String hash) {
        return decode(data,company,store,hash,"","");
    }
    static Map<String,Object> decode(JsonNode data, UUID company, UUID store, String hash, String expectedPlan, String expectedMigration) {
        try {
            if (!data.isObject() || data.path("version").asInt()!=1
                    || !company.toString().equals(data.path("empresaId").asText())
                    || !store.toString().equals(data.path("tiendaId").asText())) return status("UNVERIFIABLE");
            String source=hash(data,"sourceSha256"), plan=hash(data,"planSha256");
            if (!hash.equalsIgnoreCase(source)) return status("NOT_FOUND");
            if (!"COMPLETADA".equals(data.path("estado").asText())) return status("UNVERIFIABLE");
            String id=UUID.fromString(data.path("id").asText()).toString();
            // A receipt from an older import or a restored clone must never release an uncertain attempt.
            if ((!expectedPlan.isEmpty() && !expectedPlan.equalsIgnoreCase(plan))
                    || (!expectedMigration.isEmpty() && !expectedMigration.equalsIgnoreCase(id))) return status("UNVERIFIABLE");
            String finalized=Instant.parse(data.path("finalizadoEn").asText()).toString();
            JsonNode rows=data.path("reconciliaciones");
            if (!rows.isArray() || rows.size()!=MigrationRunLedger.SCOPES.size()) return status("UNVERIFIABLE");
            var seen=new HashSet<String>(); var safeRows=new ArrayList<Map<String,Object>>();
            for (JsonNode row: rows) {
                String scope=row.path("ambito").asText();
                if (!MigrationRunLedger.SCOPES.contains(scope) || !seen.add(scope)) return status("UNVERIFIABLE");
                long original=count(row,"registrosOrigen"), imported=count(row,"registrosImportados"), omitted=count(row,"registrosOmitidos");
                if (original!=Math.addExact(imported,omitted)) return status("UNVERIFIABLE");
                String total=decimal(row,"totalOrigen"), loaded=decimal(row,"totalImportado");
                if ((total==null)!=(loaded==null) || total!=null && new BigDecimal(total).compareTo(new BigDecimal(loaded))!=0)
                    return status("UNVERIFIABLE");
                String reason=row.path("resultadoCodigo").isNull() ? null : row.path("resultadoCodigo").asText();
                if (reason!=null && !reason.matches("[A-Z][A-Z0-9_]{0,100}") || omitted>0 && reason==null)
                    return status("UNVERIFIABLE");
                var safe=new LinkedHashMap<String,Object>();
                safe.put("ambito",scope); safe.put("registrosOrigen",original); safe.put("registrosImportados",imported);
                safe.put("registrosOmitidos",omitted); safe.put("totalOrigen",total); safe.put("totalImportado",loaded);
                safe.put("resultadoCodigo",reason); safeRows.add(safe);
            }
            // Project only aggregate receipt fields. Never forward arbitrary JSON stored in the database.
            var receipt = new LinkedHashMap<String,Object>(Map.of(
                    "completed",true,"recovered",true,"migrationId",id,"sourceSha256",source,"planSha256",plan,
                    "reconciliation",Map.of("estado","COMPLETADA","finalizadoEn",finalized,"reconciliaciones",safeRows)));
            var sourceOnly = DesktopSourceOnlyTables.audit(data.path("sourceOnlyTables"));
            if (!sourceOnly.isEmpty()) receipt.put("sourceOnlyTables",sourceOnly);
            var partyAudit = DesktopPartyOmissionReceipt.read(data.path("sourceOnlyParties"));
            if (!partyAudit.isEmpty()) receipt.put("sourceOnlyParties",partyAudit);
            for (var row : safeRows) {
                String countKey = MigrationSourceExpectations.PARTY_OMISSION_SCOPES.get((String)row.get("ambito"));
                if (countKey==null) continue;
                long omitted=(long)row.get("registrosOmitidos");
                if (omitted!=(long)partyAudit.getOrDefault(countKey,0L)
                        || omitted>0 && !MigrationSourceExpectations.PARTY_OMISSION_CODE.equals(row.get("resultadoCodigo")))
                    return status("UNVERIFIABLE");
            }
            return Map.of("status","CONFIRMED","retryAllowed",false,"receipt",receipt);
        } catch (RuntimeException invalid) { return status("UNVERIFIABLE"); }
    }

    private static String hash(JsonNode data,String field) {
        String value=data.path(field).asText();
        if (!value.matches("[a-fA-F0-9]{64}")) throw new IllegalArgumentException();
        return value;
    }
    private static long count(JsonNode row,String field) {
        JsonNode value=row.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong()<0 || value.asLong()>9007199254740991L)
            throw new IllegalArgumentException();
        return value.asLong();
    }
    private static String decimal(JsonNode row,String field) {
        JsonNode value=row.path(field);
        if (value.isNull()) return null;
        if (!value.isTextual() || !value.asText().matches("-?[0-9]{1,100}(\\.[0-9]{1,100})?")) throw new IllegalArgumentException();
        return value.asText();
    }
    private static Map<String,Object> status(String status) { return Map.of("status",status,"retryAllowed",false); }
}
