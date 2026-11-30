# Migración de datos

Aplicación de escritorio externa para técnicos de implantación. No forma parte
de APP VENTA ni APP GESTIÓN. Reutiliza el motor Java mediante un proceso local
con mensajes JSON por entrada/salida estándar; no abre un servidor HTTP.

## Desarrollo

Desde `frontend`, con las dependencias del repositorio instaladas y Node 24:

```powershell
npm run build --workspace @tpverp/app-migration
node scripts/start-migration-app.mjs
```

El motor debe estar compilado en `tools/data-migrator/target/migracion-datos.jar`.
El host usa `TPV_MIGRATION_JAVA` como ruta absoluta del ejecutable, o
`JAVA_HOME/bin/java.exe`. El comando del motor es `escritorio`.
La conexión PostgreSQL, las herramientas de backup y la clave del manifiesto se
aprovisionan en el entorno de la sesión técnica siguiendo la documentación del
motor. Nunca se solicitan ni se entregan al renderer.

## Uso

1. Abra una copia mediante el selector de archivos nativo. Los datos se muestran
   por áreas y tablas, con búsqueda, filtro exacto, ordenación y paginación.
   En Cobertura, el técnico puede autorizar individualmente que `country`,
   `documentono`, `hanzipinyin`, `informeespecial`, `inventariodocstock` y
   `tablapropiedad` permanezcan solo en esta copia, tras revisar sus recuentos.
   Ninguna se autoriza por defecto; la decisión pertenece al plan V1 asociado
   a esta copia y no se incluye en las plantillas reutilizables de columnas.
2. Revise las columnas origen/resultado y el detalle completo de cada registro.
   La selección se identifica por la fila original, aunque cambie el código.
3. Añada reglas sobre toda una tabla, el filtro actual o las filas seleccionadas.
   La equivalencia de puntos se indica en cada migración y genera saldo de
   fidelización. Los tipos fiscales y el tratamiento de impuestos en precios
   exigen una decisión explícita. El redondeo se configura por regla.
   Las ofertas también requieren decidir si permanecen activas: una oferta
   activa necesita fecha de inicio indicada por el técnico y puede tener fecha
   de fin. No se supone que la fecha de migración sea el comienzo de una oferta.
   En la tabla `articulo`, la acción específica «Artículo inicial de precio
   abierto · código 0» requiere seleccionar una fila original `articulo:N`
   cuyo código es `0` y tiene nombre. El técnico comprueba la tasa
   predeterminada activa real del destino y la introduce expresamente
   (0–100 %, hasta dos decimales; se guarda con dos). No se propone tasa por defecto. La
   decisión queda en el plan V1 como `openPriceBootstrap` con `rowId`,
   `sourceCode`, `sourceName` y `targetTaxPercent`; nunca en una plantilla
   reutilizable. Se puede retirar antes de importar. Conserva código, nombre,
   precio, stock e histórico de origen, sin derivar el código de la barra.
   Toda edición de esta decisión invalida la simulación previa.
4. Resuelva los conflictos de terceros, identificadores y vales. La simulación
   reconstruye y valida estas decisiones contra la copia.
5. Guarde el plan en un archivo nuevo. Contiene información sensible; use una
   carpeta técnica protegida. El archivo está asociado al SHA-256 de la copia,
   y no puede abrirse con otra fuente. No se sobrescribe un plan existente.
6. Simule, compruebe la empresa/tienda de destino y prepare la copia de seguridad
   en una carpeta elegida mediante el selector nativo. La preparación congela
   el plan; puede liberarse para continuar editando.
   Si `pg_dump` o `pg_restore` no pueden arrancar por falta de dependencias,
   repare el runtime oficial de PostgreSQL/Visual C++ x64 en el equipo y
   revalide `--version` desde las rutas técnicas configuradas. No abra el
   `PATH` ni sustituya las herramientas por ejecutables arbitrarios. Si
   `PREPARE` falla antes del intento de importación, no se ha importado nada;
   revise la causa, conservando cualquier backup ya publicado.
7. La importación requiere una confirmación nativa con empresa, tienda, conteos
   y huella de la copia. Se entrega al motor el token retenido por el host. El
   renderer no puede construir directamente una orden de escritura.

El histórico conserva sus datos fuente y no admite reglas que lo recalculen.
Las tablas excluidas se identifican expresamente. No hay datos de demostración
ni sustitución de respuestas del motor en la aplicación.

## Paquete técnico independiente

Defina `TPV_MIGRATION_RUNTIME` con una carpeta absoluta de runtime Java 25 o
superior para Windows, incluyendo `release` y `bin/java.exe`.

```powershell
node scripts/prepare-migration-app.mjs
npx electron-builder --projectDir desktop-staging/migration --config ../../build/electron-builder.migration.cjs --win --x64 --dir --publish never
```

El staging solo incluye la pantalla de migración, cuatro archivos del host, el
motor y el runtime. No se distribuye automáticamente con los instaladores del
ERP. El empaquetado no implica publicación ni firma del ejecutable.

## Validación focalizada

```powershell
npx vitest run apps/app-migration/src
node --test desktop/migration-protocol.node-test.mjs
npm run build --workspace @tpverp/app-migration
```

Las pruebas verifican separación de IPC, validación del emisor, correlación de
respuestas, mensajes fragmentados UTF-8, límites, asociación del plan a su copia,
selección estable, conversión configurable y el flujo de preparación del destino.
Los fixtures de prueba no se empaquetan en la aplicación.
