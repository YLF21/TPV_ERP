# Migración de datos: aplicación técnica

Aplicación externa para la primera instalación. No se incluye en los menús ni
en el instalador de los usuarios de APP VENTA o APP GESTIÓN. No se conecta al
servidor del programa de origen ni envía datos a servicios externos.

## Acceso independiente y escritura directa

La herramienta se abre mediante su ejecutable técnico independiente. El motor
Java escribe directamente en PostgreSQL por JDBC, usando las credenciales del
técnico; no utiliza la API HTTP ni el inicio de sesión de EsPOS Ventas o EsPOS
Gestión para importar. El backend debe estar detenido durante la carga.

Ventas y Gestión no exponen botones, rutas ni canales IPC para abrir o ejecutar
el importador. Sus paquetes excluyen el código Electron del migrador, su
pantalla y su motor. La verificación de distribución rechaza esos componentes
tanto dentro del ASAR como entre los recursos externos del paquete de usuario.
El paquete técnico no forma parte del empaquetado general ni de sus instaladores.

Esta separación no impide utilizar los datos después de migrarlos: clientes,
productos, stock, vales y deudas siguen en sus tablas operativas; la consulta
y exportación del histórico conserva los permisos del ERP. Consultar lo ya
migrado no permite iniciar otra migración.

Solo se entrega la herramienta al técnico autorizado. Sus credenciales de base
de datos y clave de sellado no se entregan al usuario ni se guardan en el plan.
La instalación nueva, simulación, backup y transacción única siguen siendo
obligatorios: escritura directa no significa SQL libre ni omitir validaciones.

## Flujo

1. Abrir una copia local. Se verifica su SHA-256 y se indexa en una carpeta
   temporal cifrada con una clave aleatoria de sesión. Las tablas técnicas y
   credenciales no se convierten en usuarios, permisos ni configuración del ERP.
2. Explorar por tabla, buscar, filtrar, ordenar y paginar. Todas las columnas
   aparecen en su orden de origen, con desplazamiento horizontal; las filas
   siguen paginadas para no cargar millones de registros en pantalla.
   La cabecera permite asignar un atributo compatible del ERP a cada columna.
   Las filas se comparan con su resultado propuesto y conservan sus originales.
3. Configurar reglas globales, por filtro o por selección. El plan queda ligado
   a la huella de la copia. Guardar no sobrescribe un fichero existente.
4. Resolver las incoherencias de la propia copia, sin fusionar automáticamente terceros o productos.
   En «Revisión de titulares», comparar las fichas y sus documentos, asignar
   las fuentes al titular correspondiente y corregir su razón social y CIF.
   «Revisar cambios» muestra el resultado; «Validar y confirmar caso» lo aplica
   al plan en memoria. Usar «Guardar plan» para poder retomar la revisión al
   cerrar. Las direcciones distintas se conservan en la libreta del titular.
   Los vales se guardan individualmente con su código único original (el del código de barras).
   El localizador, repetido o no, es solo de origen. No se asignan titulares ni se reactivan saldos.
5. Simular. Los códigos de error y los conteos son agregados; las decisiones
   sensibles solo se presentan en la pantalla técnica y en el plan guardado.
6. Comprobar empresa/tienda de destino con el ERP detenido y las credenciales
   configuradas por el técnico. El destino debe estar inicializado, actualizado
   a V310 (histórico protegido, libreta de proveedores e identidad fiscal opcional) y sin operaciones ni otra
   migración. No se migra sobre una tienda en uso.
7. Preparar la copia PostgreSQL. Se mantiene el bloqueo exclusivo desde la
   comprobación hasta importar o cancelar; la autorización preparada caduca a
   los quince minutos. Cerrar la aplicación libera sus recursos.
8. Confirmar la importación. Se verifican de nuevo las huellas de fuente y
   backup y el sello de las decisiones. Todos los escritores usan una misma
   transacción y deben reconciliar los 20 ámbitos antes de confirmar.
   Las correspondencias y comprobaciones usan una zona de trabajo temporal de
   PostgreSQL (`ON COMMIT DROP`), no tablas persistentes nuevas. El comprobante
   agregado se guarda en `tienda.migracion_datos` en la misma transacción.

Cambiar el plan exige volver a simular y preparar. No hay un botón para omitir
los bloqueos. Un plan JSON no es una credencial: hacen falta el acceso técnico
al destino y la clave de sellado local.

## Conversiones

- La asignación de cabeceras (`COLUMN_MAPPING`) afecta a toda la tabla y se
  guarda en el plan. El catálogo del motor solo ofrece atributos que el
  escritor realmente consume: nombres, descripción, observaciones, dirección,
  contacto y los campos operativos compatibles. Un destino no puede asignarse
  a dos columnas ni solaparse con otra correspondencia explícita.
  Elegir «Original» elimina esa asignación y recupera la correspondencia base.
  Los obligatorios vacíos, longitudes, tipos o referencias inválidas bloquean;
  un opcional vacío se limpia, sin recuperar silenciosamente el dato anterior.
  También se bloquean las colisiones de existencias creadas al cambiar el
  almacén y las asignaciones de documento que contradigan una resolución
  fiscal: no se suman cantidades ni prevalece una decisión silenciosamente.
  Las credenciales, identidades internas y documentos históricos no se
  convierten en atributos editables. Los códigos y puntos usan sus reglas
  específicas, no una reasignación libre de sus relaciones.
- Código y código de barras se tratan como texto y conservan ceros iniciales.
  Permiten conservar, intercambiar o copiar el código de barras al código.
  Si coinciden **en una misma ficha**, se omite el identificador redundante.
  Si el valor de la columna de barras se repite **entre fichas diferentes**,
  con códigos propios únicos, el identificador secundario repetido no se
  escribe en **ninguna** de esas fichas. La simulación lo muestra como aviso
  por valor compartido y permite consultar las filas. No se elige un propietario,
  no se fusionan fichas por nombre ni precio y no se omiten las barras únicas.
  Las colisiones que implican códigos propios siguen bloqueadas. No se cambian
  referencias históricas por los códigos actuales ni se rompen las relaciones por ID fuente.
- Los puntos se convierten a saldo `LOYALTY`, no a crédito de devoluciones.
  La equivalencia se introduce en cada migración: no hay un factor fijo.
  La vista previa muestra el saldo y los puntos que dejan de estar disponibles.
  No se inventa caducidad cuando no existe; se conserva una fecha explícita.
  La migración no simula una sincronización oficial con el SaaS.
- El tipo y número fiscal son opcionales en los maestros. Los valores informados
  quedan pendientes de comprobar al facturar; el migrador no comprueba su formato
  ni carácter de control. Si no hay número, ambos campos quedan en SQL NULL.
  Los precios con impuestos siguen requiriendo una elección expresa.
- Familias, impuestos, almacenes, unidades y tarifas admiten correspondencias
  en los campos compatibles. El redondeo requiere una elección explícita cuando
  la precisión no cabe en el destino. Los importes documentales no se recalculan.
- El stock negativo se conserva. Las existencias sin producto se omiten con
  evidencia específica; nunca generan productos ficticios.

## Alcance y bloqueos

Los escritores disponibles cubren impuestos, almacenes, familias/subfamilias,
clientes, proveedores/contactos, productos/identificadores/precios/vínculos,
existencias, vales y fidelización. El histórico documental conserva tickets,
facturas, documentos extra y albaranes de venta/compra, sus líneas y relaciones.
APP GESTIÓN permite consultarlo y exportarlo con los permisos correspondientes,
sin imprimirlo ni contabilizarlo como documentos operativos nuevos.

El alcance excluye expresamente resúmenes diarios de ventas y ganancias,
cobros de tickets separados, tickets aparcados, movimientos antiguos de almacén,
abonos, artículos eliminados del catálogo, personal, clasificaciones de terceros,
definiciones de pagos y campos auxiliares sin equivalencia confirmada. Se muestran
como excluidos, con su motivo; no generan un archivo histórico paralelo. Las
líneas de productos eliminados siguen conservándose dentro de sus documentos.
`stock` es la fuente principal actual; `stockextra` permanece visible como auxiliar
para revisión, no se suma ni sustituye silenciosamente sus cantidades.
Las cabeceras y líneas de `stockentrada` y `stockajuste` se excluyen como
movimientos históricos: se cuentan sin indexar ni conservar sus valores.
Si contienen registros pero `stock` falta o está vacío, se bloquea con
`STOCK_SNAPSHOT_REQUIRES_VERIFICATION`; nunca se reconstruyen existencias
reproduciendo esos movimientos. `inventariodocstock` no se asume equivalente
al estado actual. `totalRows` cuenta filas indexadas, `countedExcludedRows`
las cuatro tablas históricas contadas y `scannedRows` la suma; no representan
el total de otras tablas excluidas cuyo contenido no se analiza.

Las tablas desconocidas o los datos necesarios sin interpretación comprobada
siguen bloqueando. La exclusión de una tabla conocida no autoriza a descartar
otras tablas con nombres parecidos ni a aceptar versiones no verificadas.

El histórico se guarda en `documento`, `documento_linea` y `documento_relacion`,
con procedencia explícita, precisión original y estado `HISTORICO`. Sus acciones
operativas, fiscalidad, cobros y movimientos de stock están bloqueados. El total
histórico utiliza los mismos filtros de consulta: cuenta ticket original y
factura independiente, no factura derivada, anulados ni albaranes. No incluye
abonos excluidos ni reconstruye ganancias usando costes actuales.

Las deudas de las tablas explícitas de pendientes se abren en `documento` como
`APERTURA_DEUDA_CLIENTE` o `APERTURA_DEUDA_PROVEEDOR`, sin venta, stock, fidelización
ni caja inicial. Se liquidan posteriormente con pagos idempotentes; solo efectivo
y transferencia están soportados en este circuito. El efectivo requiere caja
abierta y registra ingreso del cliente o retirada para pago al proveedor. Los
pagos en efectivo a proveedores conservan los controles actuales de
`CASH_MOVEMENT`: permisos, autorización, desglose de denominaciones cuando
sea obligatorio y efectivo disponible. Sus cobros/pagos no son ventas nuevas.
Los resúmenes diarios de deuda no se suman como una deuda adicional: si no pueden
conciliarse, la simulación bloquea y solicita revisión.

Por tanto, disponer de la aplicación no significa que una copia concreta ya
esté lista para importar. Es necesario resolver todos sus bloqueos y revisar
los resultados de la simulación con el responsable de los datos.

## Arranque y empaquetado técnico

Requisitos de desarrollo: Java 25 y Node compatible con las versiones fijadas
en `frontend/package-lock.json` (Node 24 usado en la validación).

Desde la raíz del worktree, en PowerShell:

```powershell
Set-Location .\backend
.\mvnw.cmd -f ..\tools\data-migrator\pom.xml package
Set-Location ..\frontend
node .\node_modules\electron\install.js
npm run build:desktop:migration
npm run app:migration
```

En desarrollo, `TPV_MIGRATION_JAVA` puede indicar la ruta absoluta a `java.exe`.
El paquete técnico se prepara con `npm run package:desktop:migration`; es una
carpeta separada, no una publicación ni un instalador firmado para clientes.
El script de preparación incluye el motor y un runtime Java local.

Para ensayar con un perfil nuevo del migrador, el técnico puede crear una
carpeta local vacía y pasar su ruta absoluta en
`TPV_MIGRATION_PROFILE_DIRECTORY`. El host separa `user-data`, `session-data`,
`logs` y `crash-dumps` antes del bloqueo de instancia. Se rechazan rutas
relativas, raíces de unidad, enlaces simbólicos y archivos en esas posiciones.
La variable no llega al renderer ni al motor Java. Sin ella se conserva el
perfil habitual de la herramienta. **Un perfil nuevo no crea una base de datos
ni una empresa de prueba**: el destino PostgreSQL se configura por separado.

Las variables del destino son `TPV_DB_URL`, `TPV_DB_USERNAME`,
`TPV_DB_PASSWORD`, `TPV_PG_DUMP_COMMAND`, `TPV_PG_RESTORE_COMMAND` y
`TPV_MIGRATION_RESOLUTION_KEY` (Base64 de al menos 32 bytes aleatorios).
No guardar secretos en planes, argumentos de proceso ni en este repositorio.
Las rutas PostgreSQL deben señalar ejecutables absolutos de la misma versión
principal que el servidor. La interfaz no recibe las credenciales.

El protocolo interno se ejecuta con `java -jar migracion-datos.jar escritorio`.
Utiliza JSON por stdin/stdout y no abre ningún puerto HTTP. El renderer no
puede ejecutar SQL, indicar ejecutables ni enviar comandos arbitrarios.

## Fallos y recuperación

La instalación inicial puede contener su artículo de precio abierto, código `0`.
Solo se admite si conserva exactamente el estado inicial, sin cambios, precios
adicionales ni existencias; se conserva y no se reemplaza. La comprobación del
destino rechaza códigos de la copia que entren en conflicto antes de crear el backup.

Después de importar fidelización, aplicar la comprobación de
[sincronización y puesta en servicio](POST_IMPORT.md). La importación local no
inventa saldos oficiales ni habilita el descuento antes de la sincronización.

- Un error anterior al `COMMIT` provoca `ROLLBACK`; no se reanuda a mitad de
  una escritura. El reintento empieza desde el destino vacío comprobado.
- Si se pierde la conexión al confirmar, el resultado es
  `IMPORT_OUTCOME_UNKNOWN`. No repetir. En el mismo perfil técnico, use
  **Consultar comprobante (solo lectura)** en la pantalla inicial, incluso si
  la copia ya no está disponible. En Destino también puede consultarse para
  la empresa, tienda y copia abiertas. El comprobante almacenado en
  `tienda.migracion_datos` se contrasta con el intento pendiente: origen,
  empresa, tienda, plan e identificador de ejecución. Un resultado ausente
  o no verificable nunca demuestra rollback ni autoriza un nuevo intento.
- Una migración completada impide ejecutar otra sobre los mismos datos. Sus
  evidencias y documentos históricos son inmutables.
- El backup previo se conserva. La comprobación `pg_restore --list` acredita
  lectura del catálogo, no una restauración completa probada. Una restauración
  real requiere el procedimiento técnico de recuperación del ERP y no se lanza
  automáticamente sobre una base que pueda contener trabajo nuevo.

## Protección y conservación

### Matriz de alcance y evidencias de simulación

`OPEN` y `TABLES` devuelven la matriz calculada del esquema completo leído,
incluidas las tablas excluidas y sus columnas; no es una lista de ejemplos.
El número de tablas depende de la copia. `scopeStatus` distingue `MIGRATED`
(destino definido, todavía sujeto a validación), `EXCLUDED`, `EMPTY`,
`UNSUPPORTED` y `RECONCILIATION_ONLY`. `scopeReason` explica la decisión.
Cada columna contiene `disposition` y `targetFields`: mapeada, conservada
original, identidad/referencia, conversión operativa, solo reconciliación,
excluida, sin destino, solo disponible en origen (`SOURCE_ONLY`) o disponible
para asignación explícita (`AVAILABLE_TO_MAP`). Solo los históricos con snapshot
se anuncian como `PRESERVED_ORIGINAL`: la huella de un maestro no conserva sus
campos no utilizados. Las fuentes de puntos se eligen mediante la regla, no se
deducen de un nombre de columna. Esta matriz no contiene valores personales ni secretos.

Las incidencias de `SIMULATE` incluyen gravedad, localizaciones y precisión
(`ROW`, `TABLE` o `SOURCE`). Una localización de tabla no afirma haber localizado
una fila concreta. Las localizaciones se limitan a 100 por código y marcan la
truncación; `ROWS` admite `sourceRowId` exacto, además de los filtros existentes.
`ruleImpacts` separa filas coincidentes y realmente cambiadas por cada regla.
Sus ejemplos se limitan a campos numéricos permitidos; nunca muestran contactos,
documentos personales, contraseñas o texto libre.

### Conciliar resúmenes diarios sin crear deudas duplicadas

`clientediariototal` y `proveedordiariototal` nunca se importan como deuda. Un
`Total` no nulo distinto de cero, incluso si coincide numéricamente con documentos
pendientes, sigue bloqueado sin evidencia de su significado y fecha de corte.
No se interpreta un total de ventas diario como saldo pendiente.

Opcionalmente, el técnico puede aportar un estado de cuenta JSON verificado del
tercero, referido a esa misma copia y fecha de cierre. El plan lo conserva en
`debtReconciliationEvidence: {sha256, json}`. `sha256` es la huella SHA-256 de
los bytes UTF-8 exactos del texto `json`; el límite es 512 KiB. La huella acredita
integridad y vinculación al plan, **no autentica al emisor del estado de cuenta**.
La referencia externa debe ser real y revisada por el responsable de los datos.

Formato del archivo, con valores sintéticos:

```json
{
  "format": "MIGRACION_DATOS_DEBT_STATEMENT_V1",
  "sourceSha256": "<huella de 64 caracteres de la copia>",
  "statements": [{
    "dailyTable": "clientediariototal",
    "dailySourceRowId": "clientediariototal:7",
    "partyId": "1",
    "cutoffDate": "2026-08-11",
    "meaning": "CLOSING_OUTSTANDING",
    "statementReference": "referencia del estado de cuenta verificado",
    "documents": [{
      "table": "ticketsincobrado", "sourceId": "10", "date": "2026-08-10",
      "originalTotal": "100.00", "paidAtCutoff": "30.00", "outstandingAtCutoff": "70.00"
    }]
  }]
}
```

La fila diaria debe contener realmente `EmpresaID` y `Fecha`: el anexo no puede
inventarlas. Se comprueba identidad, fecha, significado explícito de saldo al
cierre, conjunto exhaustivo de documentos abiertos del mismo tercero y tipo,
total original, pagos y pendiente exactos, y suma idéntica al total diario.
Se rechazan documentos posteriores al corte, duplicados, huérfanos, conjuntos
incompletos, huellas distintas y cualquier discrepancia en el estado de pago.
Los documentos cancelados económicamente por pagos completos no se añaden al
conjunto pendiente. Simulación, preparación y escritura comparten el validador;
el anexo no modifica el saldo importado ni admite aprobar diferencias.

Si la copia real no identifica tercero/fecha o el estado de pago no corresponde
al corte, permanece bloqueada aunque se adjunte un anexo. Hace falta otra
evidencia de origen compatible o una revisión del adaptador, no una casilla de
aceptación global. Estos anexos son sensibles y requieren la misma protección
que el plan.

Los planes contienen datos personales. Guardarlos solo en una carpeta local
restringida al técnico; no usar carpetas sincronizadas ni adjuntarlos a tickets.
La caché cifrada se elimina al cerrar la sesión. Un cierre forzado puede dejar
un fichero cifrado sin su clave; no debe intentarse reutilizarlo.

Los registros fiscales originales y la copia fuente deben conservarse según
el procedimiento aplicable. Este importador de consultas no sustituye esa
obligación ni certifica cumplimiento normativo por pasar pruebas locales.
Referencias oficiales verificadas el 22/09/2026:
[integridad y conservación de registros, AEAT](https://sede.agenciatributaria.gob.es/Sede/iva/sistemas-informaticos-facturacion-verifactu/preguntas-frecuentes/caracteristicas-requisitos-sif-integridad-inalterabilidad.html)
y [protección de datos por defecto, AEPD](https://www.aepd.es/derechos-y-deberes/cumple-tus-deberes/medidas-de-cumplimiento/proteccion-de-datos-por-defecto).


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
