# Comprobaciones después de importar

Una importación reconciliada confirma que se han guardado los datos previstos.
No confirma que la instalación esté lista para cobrar ni sustituye las
comprobaciones operativas del técnico.

## Saldo de fidelización

La conversión de puntos crea saldo local de tipo `LOYALTY`, su lote y un
movimiento de apertura. Los puntos convertidos no permanecen como puntos
disponibles. Si no hay fecha de caducidad elegida o informada en el origen, el
lote no caduca. No se crea saldo a favor de devoluciones (`RETURN_CREDIT`).

El importador no modifica `official_member_balance`, `official_member_points`
ni `official_synced_at`. No se deben rellenar manualmente para habilitar el uso
del saldo: estos campos pertenecen a la autoridad central del monedero.

Antes de entregar la tienda:

1. Reinicie el backend mediante el procedimiento habitual, una vez liberada la
   preparación y finalizada la herramienta técnica.
2. Complete el procedimiento existente de bootstrap y sincronización del
   monedero para la empresa y tienda correctas. La captura incluye los saldos
   locales y sus lotes; no vuelva a cargar el importe como un ajuste adicional.
3. Compruebe la finalización de la sincronización oficial y que coincidan el
   socio, el saldo de fidelización, sus lotes y su caducidad. Verifique una
   cuenta convertida y, si las hay, una cuenta sin saldo y otra con caducidad.
4. Compruebe el uso del saldo en una venta de prueba de un entorno de pruebas
   autorizado, incluyendo descuento aplicado y saldo restante. No cree cobros
   reales para realizar esta comprobación.

El checkout exige una sincronización oficial reciente (actualmente, dentro de
los últimos cinco minutos). Si falta la conexión, el bootstrap o esa
sincronización, la importación puede estar correcta pero el saldo todavía no
podrá descontarse. Mantenga el incidente abierto y no declare este flujo listo
para producción. No falsee la fecha oficial ni relaje este control.

## Ofertas

El indicador `Oferta` y el precio de origen no acreditan una fecha de inicio.
El técnico debe elegir explícitamente `OFFER_PRICE` y su fecha inicial, con
fecha final opcional y precio de al menos 0,01 €, o elegir `NORMAL` para
desactivar esa oferta. La elección
queda asociada al plan de migración. No se utiliza la fecha de importación ni
la caducidad del artículo como inicio de promoción.

Compruebe que el precio efectivo en caja coincide con la oferta dentro de las
fechas elegidas y con la tarifa normal fuera de ellas. Conserve el plan y la
evidencia de reconciliación en la ubicación técnica protegida.
