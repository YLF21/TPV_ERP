# Ensayo reproducible del paquete técnico Windows

`DesktopPackagedElectronPostgreSqlTest` ejecuta el `.exe` empaquetado mediante
Playwright/Electron. No arranca un Vite ni sustituye el puente IPC o el motor por
datos simulados. Requiere Java 25, Node, dependencias de `frontend`, PostgreSQL 18,
`pg_dump` y `pg_restore`, y el paquete reconstruido con el JAR actual.

Desde `tools/data-migrator`, configure en el entorno (nunca en argumentos ni
archivos publicados) `TPV_ERP_TEST_DB_URL`, `TPV_ERP_TEST_DB_USER`,
`TPV_ERP_TEST_DB_PASSWORD`, `TPV_PG_DUMP_COMMAND`, `TPV_PG_RESTORE_COMMAND` y:

```powershell
$env:TPV_MIGRATION_PACKAGED_E2E = '1'
$env:TPV_MIGRATION_PACKAGED_EXE = (Resolve-Path '../../frontend/output/technician/migration/win-unpacked/Migración de datos.exe').Path
$env:TPV_MIGRATION_ERP_TEST_CLASSPATH_FILE = (Resolve-Path '../../backend/target/migration-e2e-classpath.txt').Path
../../backend/mvnw.cmd -Dtest=DesktopPackagedElectronPostgreSqlTest test
```

Prepare antes el verificador de consultas del ERP desde `backend` (no lo ejecute
en paralelo con otra compilación Maven del mismo módulo):

```powershell
./mvnw.cmd -DskipTests test-compile dependency:build-classpath -Dmdep.includeScope=test -Dmdep.outputFile=target/migration-e2e-classpath.txt
```

La URL debe ser local, sin parámetros. El test conecta a `/postgres` para crear
dos bases `migrator_fresh_test_<UUID>_source|restore`, registra sus OID y jamás
importa, restaura ni elimina la base indicada en la URL. Solo elimina las bases
que creó y cuyo OID sigue coincidiendo; no utiliza `FORCE` ni termina sesiones
ajenas. Necesita permisos de creación de bases y extensiones.

## Cobertura

- Instalación sintética V307, bootstrap local y actualización a V308; 10.000
  productos, clientes/proveedor, stock, vales, fidelización, histórico y deudas.
- Apertura de copia y plan, simulación, comprobación de destino, preparación de
  backup e importación mediante botones y formularios del paquete real.
- Cancelación de confirmación nativa sin enviar `IMPORT` al motor.
- Error PostgreSQL tardío mediante un `CHECK` temporal exclusivamente en la
  base propiedad del test; comprueba rollback de maestros, estado e histórico.
- Pérdida de respuesta después del commit: el harness envuelve temporalmente
  `MigrationProtocolClient.request` en el proceso de pruebas y lanza un error
  después del resultado real de `IMPORT`. No es un cierre de alimentación, una
  pérdida de red física ni un hook distribuido en producción.
- Cierre/reapertura del ejecutable y recuperación del comprobante durable desde
  la UI; bloqueo de segunda importación tanto por estado pendiente como por
  comprobación de la base ya cargada.
- Conciliación SQL exacta, ausencia de pagos/fiscalidad/sincronización, mismas
  tablas persistentes, y `pg_restore --single-transaction` del backup previo en
  la segunda base desechable, con verificación SHA-256 antes y después.
- Capturas ES/EN/ZH con escalado de dispositivo Chromium 125 % y 150 %;
  `devicePixelRatio` se comprueba. No cambia la configuración global DPI de
  Windows. Detecta desbordamiento horizontal del documento.
- Consultas reales del ERP sobre la base recién importada, en una transacción
  PostgreSQL `READ ONLY`: `MigrationHistoryRepository` (listado, detalle, importes
  de IVA originales y totales una sola vez), `OpeningDebtRepository`, y
  repositorios Spring Data de productos, existencias y vales. Una fábrica JPA
  mínima carga las entidades reales sin iniciar la aplicación ni crear tablas.

Los diálogos nativos de selección/confirmación reciben respuestas controladas
en el proceso principal; su texto queda registrado. El resto de la interacción
usa la UI real. El hash del ASAR se comprueba sin cambios y el JAR empaquetado
debe coincidir con el JAR construido. No se registra el entorno ni credenciales.

## Evidencia y límites

`frontend/output/playwright/migration-packaged-*/` conserva capturas, logs,
plan/origen sintéticos, backup técnico y resultados JSON. `verified.json` solo
se escribe tras superar todas las comprobaciones. Los artefactos de ejecuciones
fallidas se conservan para diagnóstico; una captura por sí sola no acredita un
ensayo correcto. No publicar indiscriminadamente perfiles ni copias técnicas.

Este ensayo no inicia el ERP operativo, no autentica un usuario real, no hace
cobros y no valida sus endpoints HTTP ni navegación de APP VENTA/APP GESTIÓN.
La verificación del ERP combina SQL y sus repositorios reales sobre la misma
base importada; no equivale a recorrer sus pantallas. No valida un instalador firmado, una
restauración sobre producción ni la recuperación tras caída física de Windows.
