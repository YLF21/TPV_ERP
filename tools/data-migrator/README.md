# Migración de datos

Reanudación del 25/11/2026: se ha reforzado la separación de la herramienta
técnica respecto de EsPOS Ventas y EsPOS Gestión. La importación escribe por
JDBC directamente en PostgreSQL; no es una función accesible desde esas apps.
Véase [Acceso independiente](DESKTOP.md#acceso-independiente-y-escritura-directa).

**Herramienta de primera instalación.** El ejecutable técnico ofrece una matriz
por tabla y campo, navegación por apartado, incidencias con acceso al origen,
simulación con impacto por regla, plantillas de columnas sin registros de otras tiendas,
identificación del destino y recuperación de comprobantes sin repetir una carga.
Las modificaciones se entregan juntas: no hay modos de importación parcial.
Consulte la [guía operativa](GUIA_TECNICO.md), el [resultado de la entrega](VALIDACION_ENTREGA_V308.md)
y el [ensayo del paquete Windows](PACKAGED_E2E.md).

**País fiscal opcional de clientes.** Seleccione la tabla de clientes y abra
**Conversiones → País de clientes sin país fiscal**. La opción inicial, «No
asignar país», conserva el comportamiento anterior. Si elige, por ejemplo,
España (ES), vuelva a simular antes de importar. Se cuentan fichas de destino
tras las unificaciones, no filas del fichero original. Se completa solo el
país que falte en la dirección fiscal principal y en su reflejo en la libreta.
No se sustituyen países existentes ni se modifican direcciones adicionales,
proveedores o documentos históricos. No se resuelven automáticamente países
de origen inválidos ni se deducen los demás datos necesarios para facturar.

Para trasladarlo a otro equipo técnico, después de construir y comprobar el
paquete, `Crear-paquete-tecnico.ps1` comprime únicamente el directorio
`win-unpacked`, sin perfiles ni datos de ensayo. Verifica el número de
archivos y las huellas del ASAR y del JAR dentro del ZIP. No firma ni publica.

**Compatibilidad:** adaptación sobre `main` V307 con la extensión V308 incluida
en esta rama. V308 añade procedencia, histórico protegido y deudas de apertura
en las tablas existentes; no crea nuevas tablas persistentes. El destino debe
haber aplicado también V309, que añade la libreta local de proveedores sin crear una tabla:
la herramienta rechaza una instalación anterior sin actualizar. Se conserva
la corrección de duración de demo que `main` ya incorporó en V279.

Comprobación focal de aislamiento: `npm run test:desktop:isolation`, desde
`frontend`. Los paquetes de usuario se preparan sin los
componentes del migrador y su verificador rechaza que aparezcan en ASAR o
recursos externos. Las pruebas usan directorios temporales. La verificación
actual figura abajo. Los informes de la base anterior V251–V253 se conservan
únicamente en el archivo técnico local y no acreditan por sí solos esta adaptación.

## Ensayo de instalación nueva sobre V307 — 25/11/2026

Trabajo en `codex/data-migration-v307`, basado en `main` (`ad861b5`). La rama
antigua se conserva intacta. No se han actualizado bases de clientes, iniciado
una vinculación SaaS, emitido licencias ni publicado una versión de producción.

El test `DesktopGatewayFreshInstallationPostgreSqlTest` crea una base local
vacía, aplica V307, prepara una instalación ficticia y después aplica V308.
El bootstrap reproduce la estructura comercial con ADMIN no autenticable;
el arranque real del ERP se valida por separado con `TpvErpBackendApplicationTests`.
No se sustituye el procedimiento real de alta/vinculación de una tienda.

Ejecuta el gateway de escritorio real por `OPEN`, resolución explícita de
identidades sintéticas, `CHECK_TARGET`, `PREPARE` e `IMPORT`, sin mocks del
importador ni de PostgreSQL. Comprueba lo siguiente:

- 10.000 productos, 20.000 identificadores, 40.000 precios y 10.000 existencias;
  se conserva además el artículo inicial de precio abierto del ERP.
- Intercambio código/código de barras, precios y cantidades exactos, incluida
  una existencia negativa. Un registro de stock huérfano queda omitido y conciliado.
- Dos clientes, un proveedor, direcciones locales y sus relaciones nativas.
- Un vale activo de 8,25 EUR sin caducidad y otro consumido con saldo cero.
- Conversión configurable 20:1: 21 puntos dan 1,05 EUR `LOYALTY` sin caducidad.
  Los campos oficiales y las capturas SaaS no se falsean.
- Un ticket histórico de 12,34 EUR con su línea, y deudas de apertura de
  30 EUR de cliente y 50 EUR de proveedor; sin generar caja, stock ni registros
  fiscales por esos documentos de origen.
- Veinte ámbitos conciliados, manifiesto `COMPLETADA`, histórico inmutable y
  rechazo de una segunda importación.
- Mismo conjunto de tablas persistentes en V307, V308 y después de importar.
- `pg_dump` real antes de importar, huella verificada y `pg_restore` real en
  una segunda base nueva. La restauración recupera el estado previo a la carga.

El ensayo completo pasó en unos 68 segundos en este equipo; no constituye una
garantía de duración. Ambas bases ficticias se eliminan al terminar mediante
nombre y OID verificados, sin `FORCE`. No se restaura sobre una base existente.

El primer ensayo detectó un plan de conciliación muy lento con estadísticas
vacías del bootstrap. Se canceló únicamente esa consulta de prueba, se revirtió
la transacción y se añadió `ANALYZE` en la misma conexión antes de conciliar.
No se han omitido controles, forzado el planificador ni introducido commits parciales.
El test conserva estadísticas iniciales obsoletas y limita cada consulta a 120 s
solo en sus bases efímeras para detectar una regresión de este comportamiento.

La revisión de integridad también corrigió dos puntos operativos: los pagos
en efectivo de deudas a proveedores reutilizan íntegramente la autorización,
desglose y disponible de caja; los cobros de deudas de clientes aparecen en el
informe diario como deuda anterior cobrada, nunca como ventas nuevas.

El ensayo de carga es sintético, no una importación de datos de un cliente.
La conversión de fidelización necesita después el bootstrap/sincronización
oficial y una compra de prueba según [POST_IMPORT.md](POST_IMPORT.md).

### Resultado de las comprobaciones de la adaptación inicial (anterior a la entrega conjunta)

- Motor: 168 pruebas superadas de 170; dos pruebas de enlaces simbólicos
  omitidas por las capacidades/permisos del entorno Windows. Incluye la
  lectura de origen, concurrencia, rollback, backup/restauración
  y volumen. JAR empaquetado correctamente.
- Backend: 278 pruebas focales/de contratos superadas, sin omisiones, incluido
  contexto completo, V308, deudas, informes, permisos, sincronización documental
  y duración de demo. No es una ejecución de toda la suite del ERP.
- Interfaz: 39 pruebas del migrador y 31 de consulta/deudas en Gestión;
  24 pruebas adicionales de aislamiento del paquete y protocolo. Compilaciones
  de migrador, Ventas y Gestión correctas, con staging real de ambas apps
  comprobado sin artefactos técnicos.
- Las pruebas ya válidas se reutilizaron; tras cada corrección se repitieron
  las afectadas. Los recuentos son casos distintos, no suma de reintentos.

Evidencia local en `output/migration-v308-*.log` y los informes Surefire.
Estos registros de desarrollo no deben publicarse indiscriminadamente.
La CI incorpora el motor independiente y contratos nativos PostgreSQL;
no se ha publicado una rama/PR ni ejecutado esa CI remota en este trabajo.

La lectura de una copia de implantación se realizó **solo en modo lectura**.
La simulación sin plan requiere resolver incidencias propias del origen,
confirmar asignaciones fiscales/comerciales (por ejemplo, impuestos incluidos)
y revisar discrepancias documentales. Ninguna decisión se toma automáticamente:
la importación queda bloqueada hasta completar y validar el plan específico.
Los recuentos y diagnósticos de esa copia se conservan exclusivamente en la
evidencia técnica local, fuera de esta documentación pública.

Paquete técnico Windows generado en
`frontend/output/technician/migration/win-unpacked/Migración de datos.exe`.
Debe conservarse **toda** la carpeta de recursos; no basta copiar el ejecutable.
ASAR comprobado con sus cuatro módulos propios de escritorio y sin las apps
Ventas/Gestión. El JAR incluido coincide por SHA-256 con el motor validado:
`A0AA3EDABE207E4D81E42FC8458EF7FB074196ACE197860350BF1EB4FDA9F2E6`.
Este paquete inicial era `NotSigned`: no era un instalador firmado para clientes.
En ese ensayo inicial no se repitió una migración completa mediante clics en la interfaz empaquetada;
la carga completa validada usa su gateway real y la UI tiene las pruebas indicadas.

### Repetir el ensayo técnico

Desde `tools/data-migrator`, con Java 25, PostgreSQL y las variables técnicas
de pruebas `TPV_ERP_TEST_DB_URL`, `TPV_ERP_TEST_DB_USER`,
`TPV_ERP_TEST_DB_PASSWORD`, `TPV_PG_DUMP_COMMAND` y `TPV_PG_RESTORE_COMMAND`:

```powershell
$env:TPV_MIGRATION_FRESH_INSTALLATION = "1"
..\..\backend\mvnw.cmd -Dtest=DesktopGatewayFreshInstallationPostgreSqlTest test
```

La URL de prueba debe ser local, sin opciones. Este test deriva la conexión
administrativa `/postgres`, crea sus dos bases UUID y no carga datos en la
base indicada por la variable. Requiere permisos para crear bases y extensiones.
No usar credenciales productivas ni dejar secretos en argumentos o archivos.

## Validaciones históricas

Los informes históricos de V251–V253 se conservan en el archivo técnico local;
no forman parte de la documentación pública de esta adaptación. Para reproducir
el ensayo sintético actual, consulte [el ensayo del paquete Windows](PACKAGED_E2E.md).

Aplicación Spring Boot de una sola ejecución y uso técnico. Funciona sin
servidor HTTP, JPA, seguridad web, planificadores ni procesos asíncronos. No se
distribuye con APP VENTA, APP GESTIÓN ni con el instalador de usuario.

Los comandos de consola permiten analizar, generar y sellar una resolución
técnica, comprobar el destino y preparar un backup técnico. El modo `escritorio`
añade el explorador local, conversiones, simulación y escritura transaccional
mediante una aplicación Electron separada. Consulte [DESKTOP.md](DESKTOP.md)
para sus requisitos y límites. No hay restauración automática sobre el destino.

## Compilar

Desde `backend`:

```powershell
.\mvnw.cmd -f ..\tools\data-migrator\pom.xml clean package
```

## Analizar una copia

```powershell
java -jar ..\tools\data-migrator\target\migracion-datos.jar `
  analizar "C:\ruta\copia" `
  --output "C:\ruta\analisis-migracion.json"
```

El comando es de solo lectura. El informe contiene metadatos, tablas, número de
filas y errores estructurales, pero no vuelca nombres, documentos fiscales,
productos ni importes.

## Comprobar el destino

Antes de ejecutar la comprobación, detenga el servicio `TPVERPBackend` y defina
las credenciales PostgreSQL en la sesión técnica. No introduzca la contraseña
como argumento de línea de comandos ni la guarde en este repositorio.

```powershell
$env:TPV_DB_URL = "jdbc:postgresql://localhost:5432/tpv_erp"
$env:TPV_DB_USERNAME = "<usuario>"
$env:TPV_DB_PASSWORD = "<contraseña>"
$env:TPV_MIGRATION_LOCK_DIRECTORY = "C:\ProgramData\TPV ERP\Migration"
$env:TPV_PG_DUMP_COMMAND = "C:\Program Files\PostgreSQL\18\bin\pg_dump.exe"
$env:TPV_PG_RESTORE_COMMAND = "C:\Program Files\PostgreSQL\18\bin\pg_restore.exe"
$env:TPV_PG_COMMAND_TIMEOUT = "10m"

java -jar ..\tools\data-migrator\target\migracion-datos.jar `
  comprobar "C:\ruta\copia" `
  --empresa "00000000-0000-0000-0000-000000000000" `
  --tienda "00000000-0000-0000-0000-000000000000" `
  --output "C:\ruta\comprobacion-migracion.json"
```

La conexión utiliza una transacción PostgreSQL `READ ONLY`. Además obtiene un
bloqueo local y un bloqueo advisory exclusivo, y rechaza el destino cuando:

- Flyway no está exactamente en V310 o contiene migraciones fallidas;
- faltan columnas, índices, funciones o triggers de integración en las tablas existentes;
- no existe exactamente una instalación inicializada;
- la pareja empresa-tienda indicada no existe o la tienda no utiliza EUR;
- la copia contiene datos ambiguos que la política conservadora no permite
  transformar automáticamente;
- existen productos, clientes, proveedores, miembros, documentos, movimientos,
  caja, vales, operaciones de almacén o migraciones anteriores;
- existe una sesión ERP activa u otra sesión cliente conectada a la misma base.

El informe no conserva la ruta ni el nombre de la copia, nombres de terceros,
credenciales ni valores de las filas. La empresa y la tienda se utilizan para
las consultas, pero sus UUID tampoco se escriben en el informe.

La política conservadora bloquea la preparación antes de crear el dump cuando
encuentra identificadores fiscales informados repetidos,
identificadores de producto compartidos entre productos o números únicos de vale
inválidos o duplicados. Los localizadores de vales no son códigos de canje. Solo devuelve códigos y
conteos agregados. Nunca selecciona arbitrariamente una fila ni inventa datos
fiscales.

No son bloqueantes, pero se incluyen como advertencias reconciliables: las
existencias sin producto, las cantidades negativas que se conservarán, los
precios que requieren revisar su precisión, los códigos de
barras idénticos al código interno y los vales activos históricos sin fecha de
caducidad. Las existencias huérfanas no generan productos ficticios.

El destino del informe no puede ser la propia copia, un alias de ella ni un
enlace simbólico. Debe ser un fichero nuevo: la herramienta nunca reemplaza un
informe existente y rechaza las extensiones `.dump` y `.partial`.

## Resolver conflictos antes de migrar

Si la política conservadora encuentra conflictos bloqueantes, el técnico puede
generar una plantilla vinculada al SHA-256 de esa copia exacta:

```powershell
java -jar ..\tools\data-migrator\target\migracion-datos.jar `
  crear-resolucion "C:\ruta\copia" `
  --output "C:\ruta-tecnica\plantilla-resolucion.json"
```

La plantilla contiene datos personales, fiscales y económicos. Debe guardarse
en una carpeta local con permisos limitados al técnico, fuera del repositorio y
de carpetas sincronizadas. No debe enviarse por correo ni conservarse más tiempo
del necesario. La herramienta nunca muestra su contenido en la consola.

Solo deben editarse los campos de decisión de cada cliente o proveedor:
`resolvedDocumentType` y el identificador fiscal corregido en `resolvedDocumentNumber`.
Los datos de productos son informativos: no asigne ningún `selectedOwnerSourceId`.

Los vales no admiten asignaciones ni reemisiones. `vale.codigo` conserva exactamente el
`DocumentoNo` original: se escanea e imprime como cualquier otro vale de esPOS. El
`Localizador` del origen no se usa para buscar, canjear ni imprimir el vale.

La plantilla de resolución clásica no permite fusiones. En la bandeja de la herramienta de escritorio,
el técnico puede autorizar grupos o subgrupos mediante decisiones del plan ligadas a la copia.
No se permiten eliminaciones del inventario de conflictos, nuevos
elementos ni cambios en los datos fuente de la plantilla. Los tipos de documento
admitidos son `NIF`, `CIF`, `NIE`, `PASAPORTE` y `OTRO`.

Antes de sellarla, aprovisione una clave aleatoria de al menos 32 bytes en la
sesión técnica. No la pase como argumento, no la escriba en el repositorio y no
la muestre en registros:

```powershell
$keyBytes = [byte[]]::new(32)
[Security.Cryptography.RandomNumberGenerator]::Fill($keyBytes)
$env:TPV_MIGRATION_RESOLUTION_KEY = [Convert]::ToBase64String($keyBytes)

java -jar ..\tools\data-migrator\target\migracion-datos.jar `
  sellar-resolucion "C:\ruta\copia" `
  --resolucion "C:\ruta-tecnica\plantilla-resolucion.json" `
  --output "C:\ruta-tecnica\resolucion-sellada.json"
```

El sellado vuelve a leer la copia, reconstruye el inventario de conflictos y
rechaza decisiones incompletas, duplicadas, manipuladas o pertenecientes a otra
copia. El resultado lleva HMAC-SHA-256 para acreditar su integridad. No está
cifrado: continúa siendo un fichero sensible y requiere la misma protección que
la plantilla. Mantenga la misma clave disponible de forma segura hasta finalizar
la migración; sin ella no podrá verificarse el sello. La escritura de escritorio
verifica otra vez la copia, el inventario y el sello antes de iniciar cualquier
transacción. Tras una migración validada,
elimine de forma segura la plantilla y la resolución cuando ya no sean necesarias.

## Preparar el backup PostgreSQL

`preparar` repite el análisis y el preflight. Mantiene el bloqueo local y el
advisory exclusivo desde antes del análisis hasta terminar el backup. Solo crea
el archivo cuando el preflight devuelve `APTO`.

```powershell
java -jar ..\tools\data-migrator\target\migracion-datos.jar `
  preparar "C:\ruta\copia" `
  --empresa "00000000-0000-0000-0000-000000000000" `
  --tienda "00000000-0000-0000-0000-000000000000" `
  --backup-dir "D:\Backups\Migracion" `
  --output "D:\Backups\manifiesto-preparacion.json"
```

El directorio debe existir, ser un directorio real, no contener enlaces
simbólicos y permitir escritura. El espacio libre mínimo es el 125 % del tamaño
reportado por PostgreSQL más 512 MiB. El volumen debe admitir hard links; si no
puede garantizar una publicación sin sobrescritura, la preparación se rechaza.

Las dos herramientas PostgreSQL se configuran mediante rutas absolutas a los
ejecutables oficiales `pg_dump.exe` y `pg_restore.exe`. No se admiten scripts,
aliases, enlaces simbólicos ni puntos de reanálisis. Antes de crear el staging se
comprueba `--version`, con salida acotada, y ambos binarios deben tener el mismo
major que `server_version_num`. El timeout se aplica al proceso y al copiador de
salida; ante un bloqueo se cierra stdin, termina todo el árbol y se espera su
cierre.

La herramienta ejecuta `pg_dump` en formato custom sobre un snapshot
`REPEATABLE READ, READ ONLY`. La contraseña se entrega al proceso únicamente
mediante `PGPASSWORD`, conservando exactamente su valor; nunca forma parte del
comando o del manifiesto. El proceso hijo parte de una allowlist mínima de
variables de entorno. La URL para `pg_dump` se reconstruye desde host, puerto y
base; solo se conserva el parámetro no sensible `sslmode` y se rechazan parámetros
desconocidos o de credenciales, incluso si están codificados.

Java crea y mantiene abierto el fichero `.partial`; `pg_dump` escribe en él por
stdout, sin reabrirlo por nombre. Se conserva un anclaje de identidad, se valida
antes y después de `pg_restore --list`, se fuerza a disco y se calculan tamaño y
SHA-256. La publicación crea un hard link final con semántica `CREATE_NEW` y
elimina los nombres de staging. Una carrera nunca puede sustituir un fichero ya
existente.

El manifiesto indica `ARCHIVE_CATALOG_READABLE`: significa que PostgreSQL puede
leer el catálogo del archivo, no que se haya realizado una restauración. No
incluye rutas, nombres de la copia, base de datos, empresa, tienda, PII ni
credenciales. No se realiza ninguna restauración automática.

`--output`, cuando se usa con `preparar`, debe quedar fuera de `--backup-dir` y
se prevalida antes de iniciar el dump. Si el backup ya fue publicado y después
falla el informe, la limpieza o el cierre de locks, la salida es `11`: el backup
se conserva, requiere intervención técnica y el comando no debe reintentarse.
Los demás códigos relevantes son `3` para copia bloqueada, `4` para preflight
rechazado, `5` para destino ocupado y `6` para fallo anterior a la publicación.

El dump sí contiene la base de datos completa y, por tanto, información
sensible. Debe conservarse únicamente en un volumen técnico protegido y cifrado.

Los registros multilínea solo se reconstruyen cuando dos fragmentos adyacentes
completan exactamente las columnas declaradas en el esquema. Las filas variables
de tablas técnicas excluidas permanecen visibles en el informe, pero no bloquean
el análisis de los datos de negocio.

El modo de escritorio escribe en PostgreSQL con preparación, zona temporal y
reconciliación materializada. No agrega tablas persistentes a la aplicación:
reutiliza los datos operativos y documentales existentes y guarda el comprobante
de carga en la tienda. Consulte DESKTOP.md para el alcance, exclusiones y límites
vigentes; compilar el paquete no acredita una importación completa de una copia real.


**Alta operativa con datos fiscales pendientes (V310).** Clientes y proveedores se
crean por defecto aunque falte el NIF o contenga errores. No se comprueba su formato
ni el último carácter durante la migración. Un número informado sin tipo conserva
el número y deja el tipo sin asignar. Ausencias y marcadores formados solo por espacios
y guiones se guardan como SQL NULL en ambos campos; nunca como cadenas vacías o NIF
ficticios. Las fichas sin número o con el mismo nombre no se fusionan. Los números
informados repetidos requieren decidir explícitamente: corregir, retirar el número
o unir las fuentes que sean del mismo titular. Las decisiones guardadas de omisión,
solo histórico y fusión se mantienen. El original se conserva en la copia, su huella
por correspondencia y las observaciones de la ficha/dirección importada.

Cada cliente operativo creado encola su UUID una sola vez en `customer_identity_queue`,
dentro de la misma transacción; histórico y omisiones no encolan clientes. El migrador
no contacta con SaaS. El backend procesa la cola al activar la sincronización de la
instalación; los clones de prueba deben mantener `tpv.sync.worker-enabled=false`.
La conciliación, rollback y reintento conservan las relaciones, saldos y códigos C-/S-.
