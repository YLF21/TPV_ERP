# Validación del paquete técnico V308 · 25/11/2026

Rama `codex/data-migration-v307`. El ejecutable escribe por JDBC solamente
desde la herramienta técnica. No se habilitó importación en Ventas ni Gestión,
no se añadieron tablas persistentes para la entrega y no se publicó una versión.

## Paquete comprobado

| Componente | SHA-256 |
|---|---|
| Aplicación (ASAR) | `69C6BF2FF3826F8AB3B388AF7DFA2618C89598B0E12D1CB342E79E74B19805F5` |
| Motor incluido y JAR construido | `6BEC0EB7A6E4693E5B6B3F577E1935FFD9C4C0FE3E60A75D992CF0ADFE12FD9D` |
| ZIP técnico, 509 archivos | `63E364EE20358A52F086CDCDC9292EB2D11A5E0C956186D17C76A65D1330D598` |

El ZIP es portátil, **no firmado**. No contiene copias de clientes ni archivos
del ensayo. Se verificaron por lectura del ZIP las huellas de ASAR y motor.

## Ensayo integral, ficticio y reproducible

Se ejecutó el paquete Windows y se crearon bases locales desechables con
nombres únicos y OID comprobados. Desde la UI se preparó, respaldó e importó
una instalación V307 actualizada a V308, con 10.000 productos. Se validaron
maestros y existencias, vales, conversión de fidelización, deudas de cliente y
proveedor e histórico con línea e IVA. Las consultas se verificaron mediante
los repositorios reales del ERP sobre la misma base importada.

Se forzó un fallo antes del commit (sin datos parciales) y se perdió
intencionadamente la respuesta después de un commit real. Al reiniciar el
ejecutable, se recuperó el comprobante sin abrir de nuevo la copia. La base ya
cargada rechazó una segunda migración. Se restauró el backup previo en la
segunda base y se comprobó el estado anterior. Ambas bases se eliminaron tras
verificar su identidad. No se generaron cobros reales ni se abrieron sesiones
de tienda en producción.

Se comprobaron ES/EN/ZH y escalas de escritorio del 125 y 150 %. Un ensayo
adicional del ejecutable, sin credenciales de destino, exportó la matriz,
guardó una plantilla de columnas, reabrió la copia en un plan limpio, revisó
la diferencia y comprobó la asignación resultante. También pasaron 51 pruebas
de interfaz y 30 de aislamiento y protocolo. No se simularon una caída física
del equipo ni una sincronización oficial de fidelización y no se recorrieron
las pantallas operativas de Ventas o Gestión.

Evidencia técnica local (no distribuida en el ZIP): `verified.json`,
`erp-read-paths.json` y capturas bajo
`frontend/output/playwright/migration-packaged-*/`.
Reproducción: [ensayo del paquete](PACKAGED_E2E.md).

## Copia de implantación: solo lectura

Con el motor del paquete se leyó y simuló una copia de implantación sin reglas
ni decisiones comerciales. Su SHA-256 no cambió. Resultado: **importación
bloqueada**, no ejecutada. Los recuentos, diagnósticos y referencias asociados
a esa copia permanecen exclusivamente en la evidencia técnica local.

El técnico debe decidir la interpretación de precios con/sin impuestos y
resolver las incidencias correspondientes a cada origen. Los contadores de
incidencias no deben sumarse como si fueran filas únicas ni interpretarse como
importaciones efectivas. Cualquier matriz o informe generado para esa copia
requiere revisión antes de compartirse.
