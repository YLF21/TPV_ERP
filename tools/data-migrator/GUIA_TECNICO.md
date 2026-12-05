# Migración de datos · guía de primera instalación

Esta herramienta local escribe directamente en la base de la tienda. No se
instala dentro de Ventas o Gestión. Utilice la **carpeta técnica completa** y
un perfil del técnico protegido. La versión de destino debe ser V310; no
actualice una tienda desde el migrador. No use una tienda en explotación.
Si recibe el paquete portátil ZIP, extráigalo completo en una carpeta local
del técnico y ejecute **Migración de datos.exe** desde ella. El ZIP no incluye
credenciales, planes de clientes ni copias. No confunda el paquete interno
de pruebas sin firma con un instalador firmado para distribución.

**Incidencias de clientes y proveedores.** Abra la copia y cargue su plan anterior si existe.
Desde la bandeja fiscal, seleccione un caso. Compare las fichas de origen, sus direcciones
y el número de documentos. Para titulares distintos, mantenga las fichas separadas y corrija la
razón social, el tipo y el número fiscal con documentación. Para un mismo titular agrupe solo
las fichas confirmadas y elija la principal; también puede formar subgrupos. Cuando todos los
clientes del caso comparten el mismo CIF, «Unificar clientes con este CIF» prepara un solo
titular, sin confirmar el cambio. «Escribir razón social» permite introducir el nombre oficial
aunque no figure en ninguna ficha. El selector de titular sirve para agrupar, no limita los nombres.

Si el número de **origen** es erróneo y el NIF correcto ya pertenece a un cliente de la copia,
use **Unir a un cliente existente**. Busque el NIF correcto, compruebe el titular de destino y las
fichas seleccionadas antes de confirmar. La búsqueda no une por nombre. Los documentos y las
direcciones de las fichas seleccionadas se reúnen en el titular elegido; si hay condiciones
económicas incompatibles, el migrador indica el bloqueo en vez de escoger unas por su cuenta.

Si no puede identificarse al cliente de una venta antigua, **Conservar solo el histórico** conserva
el documento con los datos de origen disponibles, sus líneas e impuestos, sin crear un cliente
operativo ni declarar válido su NIF. No cambia qué ventas cuentan en los totales. Esta opción
requiere un documento histórico verificable y no permite dejar sin titular deudas, vales o saldos.
Guarde el plan y repita la simulación: resolver la bandeja fiscal no implica que el resto de la
migración esté listo.
Nunca se fusiona por semejanza de nombres ni se inventan identificadores. Revise el resultado, valide el caso y
guarde el plan en una carpeta privada para retomarlo. Esto no cambia la copia ni escribe en el ERP.
Al importar, las referencias de origen conservan su vínculo a la identidad elegida; las direcciones
distintas se guardan en la libreta operativa y la primera es la principal. Un conflicto de saldos,
tarjetas o capacidad impide la carga. Antes de importar, ejecute la simulación y revise también
productos, vales y los demás bloqueos. Actualice el ERP con su mecanismo habitual, no desde esta herramienta.

**Excluir clientes con erratas.** En la revisión de titulares, seleccione solo las
fichas de cliente en las que haya comprobado una errata. Una dirección distinta o
un nombre parecido no bastan por sí solos. El contador de documentos es orientativo:
antes de aceptar la decisión, el motor contrasta los vínculos originales. Un ticket,
factura o albarán asociado impide la exclusión; también se protegen los saldos,
vales, fidelización y deudas. Si no puede verificarse la ausencia de vínculos, no
se excluye. Una decisión validada evita crear la ficha operativa cuando se importe;
no elimina la ficha del respaldo ni escribe en la tienda en ese momento.
Puede deshacerla durante la revisión antes de importar. Guarde el plan en un nuevo
archivo para conservar la decisión. Esta regla (`sourceOnlyTypoCustomers`) es
independiente de la selección antigua de fichas sin número fiscal.

**Fichas sin número fiscal.** Si el cliente autoriza no crear determinadas
fichas operativas, cargue un perfil técnico preparado para la huella exacta de
esa copia. El campo opcional `plan.sourceOnlyParties` identifica por separado
filas lógicas de `cliente` y `proveedor` (ordinales desde 1, no códigos de
cliente/proveedor). No es una regla global: solo admite fichas seleccionadas
con los dos números de origen vacíos y sin vínculos económicos incompatibles.
El histórico sigue leyendo los maestros de origen para conservar los nombres.
Los artículos no se omiten: los afectados quedan sin la asociación al proveedor
excluido. Conserve localmente el listado de correspondencias para su posterior
reasignación. Antes de preparar una carga, contraste las cifras de clientes,
proveedores y enlaces del perfil simulado con el alcance autorizado. Una
simulación con otros bloqueos no autoriza una carga parcial.

**Artículos con un valor de barras compartido.** Compare el código propio y la
columna de barras. Por ejemplo, si los artículos `001` y `002` tienen el valor
`MODELO` en esa columna, ambos conservan su código propio y ninguno recibe
`MODELO` como barra en esPOS. No hay que elegir un propietario. La regla se
aplica a los identificadores resultantes de la asignación y no cambia la copia.
Las barras únicas se conservan. Los nombres y precios pueden ser idénticos en
cualquier número de fichas: no se usan para comparar, descartar ni unir productos.
En la simulación consulte el número de valores omitidos y abra las filas para
comparar el origen con el resultado. Una coincidencia que implique un código
propio sigue siendo un bloqueo independiente; el migrador nunca borra ese código.

**Vales: un único código para caja e impresión.** La carga guarda para cada vale
su número original (`DocumentoNo`) en el campo de código de esPOS, respetando
los ceros iniciales. Es el valor que imprime el código de barras. En Ventas →
Cobro → Vale, escanee las barras o escriba ese código. El localizador solo se
consulta en la copia: ni los repetidos ni los únicos se canjean. No hay que
elegir propietario, asignar números nuevos ni reemitir vales.

En **Datos → Vales** se pueden comparar número, importe, saldo, estado y fechas.
Un código único ausente, no válido o duplicado impide la carga; el localizador
no lo sustituye. Los usados o caducados no recuperan saldo. En un canje parcial
el remanente sigue el flujo normal de esPOS y no reutiliza el vale consumido.
La reimpresión es una copia con el modelo de esPOS, no una reproducción del
impreso antiguo. El vale mantiene la fecha de caducidad de origen y no recibe nuevas
condiciones de canje. Si el origen identifica un documento histórico que se puede
comprobar, se conserva su referencia. No se crea un ticket ficticio. Si la tienda
utiliza una plantilla personalizada, compruebe que su versión activa imprime el
código del vale en las barras antes de entregar el terminal.

Use una instalación nueva. Abrir un plan antiguo con reasignaciones de vales
requiere confirmación; guárdelo con otro nombre si desea conservar el original.
Para verificar impresión y cobro use un vale sintético, no un saldo del cliente.

1. **Abrir la copia.** La revisión se hace en local y no requiere conexión al
   destino. En **Datos → Cobertura de la copia**, revise cada tabla y despliegue
   sus campos. Puede guardar la matriz base en JSON sin valores de registros.
   Un recuento desconocido no significa cero. «Solo en el origen» no significa
   que el dato se conservará en la base de esPOS.
2. **Ajustar las equivalencias y conversiones.** Elija el apartado y asigne
   atributos desde las cabeceras. Compare la fila original con el resultado.
   En Conversiones, confirme si la regla afecta a toda la tabla, al filtro
   actual o a la selección. El intercambio código/barras y la relación
   puntos/euro se deciden en cada instalación. Si no hay caducidad, no se
   inventa. No confunda el saldo de fidelización con saldo de devoluciones.
3. **Reutilizar columnas, no datos.** En **Conversiones → Plantilla de columnas**
   guarde las equivalencias explícitas que quiera reutilizar. Al abrir una
   plantilla en otra copia, revise las diferencias antes de aplicarla.
   Se añaden solo las nuevas y compatibles; las asignaciones existentes no se
   reemplazan. No contiene registros, identificadores de clientes, resolución
   de vales, importes, literal alguno, regla de puntos ni tienda de destino.
   El **plan** en cambio sí es confidencial y solo sirve para esa copia.
4. **Simular.** Resuelva las incidencias indicadas en pantalla y repita la
   simulación después de modificar el plan. El efecto por regla distingue
   alcance y filas realmente modificadas. Las localizaciones pueden señalar
   una fila exacta o una tabla que requiera investigación; no son campos
   editables del histórico. No se pueden aceptar todos los bloqueos juntos.
   Para un saldo diario ambiguo, consulte el
   [formato del extracto y sus límites](DESKTOP.md#conciliar-resúmenes-diarios-sin-crear-deudas-duplicadas).
   No fabrique justificantes a partir del resumen que se quiere verificar.
   Para un país o código postal que no cabe, abra **Ubicaciones** en la
   simulación y seleccione la ficha. **Dejar vacío** afecta solo al campo
   indicado de esa fila en el destino. Compruebe origen y resultado,
   guarde el plan y repita la simulación. **Deshacer omisión** restaura
   la decisión anterior a la importación. La copia no cambia; esta
   decisión no forma parte de las plantillas reutilizables.
5. **Preparar y confirmar.** Use la conexión técnica y compruebe la empresa,
   tienda, base y versión que devuelve el destino. Verifique el backup previo.
   Cambiar de destino o de plan invalida la comprobación. Si la preparación
   caduca, vuelva a comprobar y preparar. La carga se concilia y confirma en
   una única transacción; no hay sincronización fiscal ni de caja por histórico.
6. **Tras una interrupción.** Reabra con el mismo perfil, sin borrar ni
   modificar sus archivos. Use **Consultar comprobante (solo lectura)**.
   «Sin coincidencia» y «No se puede verificar» requieren intervención;
   no repita ni restaure automáticamente. Un comprobante de otro plan o
   ejecución no puede confirmar el intento.
7. **Entrega de tienda.** Conserve el informe agregado, la copia técnica y
   el plan en su ubicación protegida. Verifique artículos y cantidades,
   clientes, proveedores, vales, deudas, histórico e impuestos. El ticket
   original y su factura derivada no deben contribuir dos veces a ventas.
   Un vale existente mantiene su condición; los vales emitidos en adelante
   siguen las reglas de esPOS. Complete la
   [verificación de ofertas y sincronización de fidelización](POST_IMPORT.md)
   antes de declarar la instalación lista. No realice cobros reales de prueba.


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
