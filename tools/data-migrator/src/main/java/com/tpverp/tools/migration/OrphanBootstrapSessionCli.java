package com.tpverp.tools.migration;

import com.tpverp.tools.migration.config.MigrationProperties;
import com.tpverp.tools.migration.postgres.PostgreSqlMigrationLease;
import com.tpverp.tools.migration.safety.MigrationInstanceLock;
import java.io.PrintStream;
import java.sql.DriverManager;
import java.util.Map;
import java.util.Properties;
import tools.jackson.databind.json.JsonMapper;

/** Local process entry point only: deliberately absent from DesktopMigrationGateway and stdio protocol. */
public final class OrphanBootstrapSessionCli {
    private OrphanBootstrapSessionCli() { }

    public static int run(String[] args, Map<String, String> environment, PrintStream out, PrintStream err) {
        OrphanBootstrapSessionRequest request;
        try { request = OrphanBootstrapSessionRequest.parse(args); }
        catch (RuntimeException e) {
            err.println("Uso: cerrar-sesiones-alta --empresa <uuid> --tienda <uuid> --empresa-saas <uuid> "
                    + "--tienda-saas <uuid> --sesiones <uuid,uuid> --actor <tecnico> --motivo <razon> "
                    + "(--dry-run | --aplicar --confirmar <sha256-del-dry-run>)");
            return 2;
        }
        var configuration = MigrationProperties.fromEnvironment(environment);
        var db = configuration.getDatabase();
        try {
            requireLocalUrl(db.getUrl());
            if (db.getUsername().isBlank() || db.getPassword().isBlank())
                throw new IllegalStateException("BOOTSTRAP_SESSION_DATABASE_CONFIGURATION_REQUIRED");
            var properties = new Properties();
            properties.setProperty("user", db.getUsername());
            properties.setProperty("password", db.getPassword());
            properties.setProperty("ApplicationName", "esPOS technical orphan session closure");
            properties.setProperty("connectTimeout", "10");
            properties.setProperty("socketTimeout", "30");
            try (var localLock = MigrationInstanceLock.acquire(configuration.getLockDirectory());
                    var connection = DriverManager.getConnection(db.getUrl(), properties);
                    var lease = PostgreSqlMigrationLease.acquire(connection)) {
                String osUser = ProcessHandle.current().info().user().orElseThrow(
                        () -> new IllegalStateException("BOOTSTRAP_SESSION_OS_ACTOR_UNAVAILABLE"));
                var result = new OrphanBootstrapSessionCloser().execute(connection, request, osUser);
                out.println(JsonMapper.builder().build().writeValueAsString(result));
                return 0;
            }
        } catch (Exception e) {
            // No SQL exceptions, credentials, connection URLs or arbitrary exception text reach the console.
            String code = e instanceof IllegalStateException && e.getMessage() != null
                    && e.getMessage().matches("BOOTSTRAP_SESSION_[A-Z_]+")
                    ? e.getMessage() : "BOOTSTRAP_SESSION_FAILED";
            err.println(code + ". No reintente aplicar sin comprobar el estado y la auditoria: "
                    + "un fallo de conexion durante COMMIT puede dejar un resultado incierto.");
            return 1;
        }
    }

    static void requireLocalUrl(String url) {
        if (url == null || !url.matches("jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1|\\[::1\\])(?::[0-9]{1,5})?/[A-Za-z0-9_-]+"))
            throw new IllegalStateException("BOOTSTRAP_SESSION_LOCAL_DATABASE_REQUIRED");
    }
}
