# Cierre técnico selectivo de sesiones antiguas de alta

Esta utilidad es una entrada CLI local del JAR técnico. No existe una ruta HTTP, comando del protocolo de escritorio ni acción Electron para invocarla. No autentica ni suplanta a un usuario ERP, no reutiliza tokens y no modifica cuentas, claves o licencias. No cambia el preflight de migración ni actualiza el esquema. Admite esquemas 308, 309 y 310.

## Condiciones obligatorias

- Backend y aplicaciones detenidos; ninguna otra conexión cliente a esa base PostgreSQL ni transacciones preparadas. La herramienta no detiene procesos ni conexiones.
- Destino local explícito por UUID: una única instalación, empresa y tienda; una sola licencia activa aceptada, ligada por `import_metadata.source=SAAS_LINK` y UUID de empresa/tienda SaaS exactos. No se usan nombres, código local o código interno SaaS como autorización.
- Tienda inicial: las consultas operativas del preflight deben devolver cero (se conserva su excepción ya existente para el artículo básico de instalación). Esta herramienta no flexibiliza esas consultas.
- IDs de sesiones explícitos, entre 1 y 100, sin duplicados. Solo sesiones aún no revocadas del ADMIN global activo y protegido, cuyo rol ADMIN también sea global y protegido, sin terminal ni vínculo de terminal.
- Ninguna sesión no revocada, seleccionada o no, puede tener actividad en las últimas 12 horas. Se aplica el timeout oficial desde `ultima_actividad_en`, no desde la fecha de creación. No existe opción para reducirlo.
- Actor técnico nominal atribuible, razón concreta y confirmación SHA-256 de una comprobación previa con idénticos parámetros. El informe incluye identidad OS del proceso y usuario de base de datos. `--actor` es una declaración del operador, no una autenticación ni autorización ERP; la autoridad efectiva es el acceso técnico local a PostgreSQL.

`sesion` no contiene un campo que certifique el propósito original del login. El contexto de alta se restringe a una tienda inicial vinculada y a la forma de sesión anterior; el operador debe corroborar los IDs y su motivo. La herramienta no descubre ni selecciona sesiones automáticamente.

## Ejecución

Usar Java 25 y el JAR recién verificado. Configurar `TPV_DB_URL`, `TPV_DB_USERNAME`, `TPV_DB_PASSWORD` en el entorno técnico del proceso, sin poner contraseñas en argumentos ni informes. URL permitida: `jdbc:postgresql://localhost:5432/<base>` (también `127.0.0.1` o `[::1]`), sin parámetros JDBC. No usar una URL remota. El secreto no se imprime.

Desde PowerShell, con UUID y datos técnicos verificados:

```powershell
$scope = @(
  'cerrar-sesiones-alta',
  '--empresa', '<uuid-empresa-local>', '--tienda', '<uuid-tienda-local>',
  '--empresa-saas', '<uuid-empresa-saas>', '--tienda-saas', '<uuid-tienda-saas>',
  '--sesiones', '<uuid-sesion-1>,<uuid-sesion-2>',
  '--actor', '<identidad-nominal-del-tecnico>',
  '--motivo', '<referencia-autorizacion-y-razon-del-cierre>'
)
java -jar .\migracion-datos.jar @scope --dry-run
```

Comprobar `mode=DRY_RUN`, el destino completo y cada estado `before`. Esta ejecución utiliza una transacción PostgreSQL `READ ONLY`, no revoca ni inserta auditoría. Conservar la salida y copiar su `confirmationSha256` tras revisar la selección. El digest no es un secreto ni sustituye una autorización operativa.

```powershell
java -jar .\migracion-datos.jar @scope --aplicar --confirmar '<confirmationSha256-revisado>'
```

La aplicación vuelve a comprobar todos los límites con bloqueos `NOWAIT` y una transacción serializable. La confirmación queda invalidada si cambian destino, licencia, versiones, actividad, selección, actor OS/técnico, actor de base de datos o razón. No depende de la hora exacta de las dos invocaciones. Conservar el informe `mode=APPLIED` y sus `auditIds`.

En una única transacción se actualizan exclusivamente `revocada_en`, `revoke_reason` y `version` de las sesiones seleccionadas; `revocada_por_usuario_id` permanece NULL. Cada sesión genera un evento `BOOTSTRAP_ORPHAN_SESSION_REVOKED` con estado anterior/después, razón, digest, selección completa y actores técnico/OS/DB. `auditoria.usuario_id` y `terminal_id` permanecen NULL: el usuario afectado aparece como sujeto en los datos, nunca como autor. Un fallo de auditoría revierte toda la selección. Nunca se leen hashes de tokens ni contraseñas para el informe.

Las sesiones no seleccionadas permanecen intactas. El preflight normal puede seguir bloqueado por ellas y debe repetirse tras la operación autorizada; esta utilidad no garantiza por sí sola que una migración sea admisible.

## Fallo, resultado incierto y recuperación

Salida 0: operación confirmada o dry-run correcto. Salida 2: argumentos inválidos. Salida 1: rechazo/fallo; se informa un código cerrado sin SQL ni credenciales.

Un error de comunicación al confirmar puede ocurrir después de que PostgreSQL haya hecho COMMIT. No interpretar toda salida 1 como ausencia de cambios y **no reintentar `--aplicar` automáticamente**. Ante resultado incierto:

1. Mantener el ERP detenido y conservar salida, digest, IDs y hora de ejecución.
2. Un técnico autorizado debe inspeccionar en modo de solo lectura los IDs exactos y los eventos `BOOTSTRAP_ORPHAN_SESSION_REVOKED` con ese `confirmationSha256` en `auditoria.datos`.
3. Si todas las sesiones constan revocadas con sus auditorías correspondientes, considerar la operación completada; no repetirla. Si todas siguen intactas y no hay auditorías, hacer un nuevo dry-run, revisar y obtener nueva confirmación antes de otra ejecución.
4. Si hay incoherencia o no se puede verificar el estado, detener el procedimiento y escalar. No borrar auditorías, reactivar sesiones ni editar cuentas para arreglarlo.

La herramienta no convierte a autocommit una conexión cuyo rollback haya fallado: se cierra sin emitir una confirmación implícita. Un segundo intento sobre IDs ya revocados se rechaza.
