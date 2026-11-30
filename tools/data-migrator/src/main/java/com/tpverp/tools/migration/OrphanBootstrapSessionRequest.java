package com.tpverp.tools.migration;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Strict technical CLI request. No account names, SQL, tokens or timeout overrides. */
record OrphanBootstrapSessionRequest(UUID company, UUID store, UUID saasCompany, UUID saasStore,
        List<UUID> sessions, String actor, String reason, boolean apply, String confirmation) {
    static OrphanBootstrapSessionRequest parse(String[] args) {
        if (args.length == 0 || !"cerrar-sesiones-alta".equals(args[0])) reject();
        var values = new HashMap<String, String>();
        var allowed = Set.of("--empresa", "--tienda", "--empresa-saas", "--tienda-saas",
                "--sesiones", "--actor", "--motivo", "--confirmar", "--dry-run", "--aplicar");
        for (int i = 1; i < args.length; i++) {
            String key = args[i];
            if (!allowed.contains(key) || values.containsKey(key)) reject();
            if (Set.of("--dry-run", "--aplicar").contains(key)) values.put(key, "true");
            else {
                if (++i >= args.length || args[i].startsWith("--")) reject();
                values.put(key, args[i]);
            }
        }
        boolean apply = values.containsKey("--aplicar");
        if (apply == values.containsKey("--dry-run")) reject();
        String confirmation = values.get("--confirmar");
        if (apply ? confirmation == null || !confirmation.matches("[a-f0-9]{64}") : confirmation != null) reject();
        String raw = required(values.get("--sesiones"), 3600);
        List<UUID> sessions = Arrays.stream(raw.split(",", -1)).map(OrphanBootstrapSessionRequest::uuid)
                .sorted().toList();
        if (sessions.isEmpty() || sessions.size() > 100 || sessions.stream().distinct().count() != sessions.size()) reject();
        return new OrphanBootstrapSessionRequest(uuid(values.get("--empresa")), uuid(values.get("--tienda")),
                uuid(values.get("--empresa-saas")), uuid(values.get("--tienda-saas")), sessions,
                required(values.get("--actor"), 160), required(values.get("--motivo"), 1000), apply, confirmation);
    }

    private static UUID uuid(String value) {
        String raw = required(value, 36);
        UUID id = UUID.fromString(raw);
        if (!id.toString().equalsIgnoreCase(raw) || id.equals(new UUID(0, 0))) reject();
        return id;
    }

    private static String required(String value, int maximum) {
        if (value == null || value.isBlank() || value.length() > maximum
                || value.chars().anyMatch(Character::isISOControl)) reject();
        return value.trim();
    }

    private static void reject() { throw new IllegalArgumentException("BOOTSTRAP_SESSION_ARGUMENTS_INVALID"); }
}
