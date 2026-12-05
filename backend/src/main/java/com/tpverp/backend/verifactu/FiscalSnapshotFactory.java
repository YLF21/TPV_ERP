package com.tpverp.backend.verifactu;

import com.tpverp.backend.document.CommercialDocument;
import com.tpverp.backend.document.CommercialDocumentType;
import com.tpverp.backend.document.DocumentLine;
import com.tpverp.backend.document.DocumentPayment;
import com.tpverp.backend.organization.SpanishTaxId;
import com.tpverp.backend.party.Customer;
import com.tpverp.backend.party.CustomerDocumentIdentity;
import com.tpverp.backend.party.FiscalAddress;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class FiscalSnapshotFactory {

    private static final ObjectMapper JSON = new ObjectMapper();

    // Congela todos los datos fiscales persistidos con un orden estable para su huella.
    public Map<String, Object> create(
            CommercialDocument document,
            String issuerTaxId,
            FiscalRecordOperation operation,
            FiscalDocumentType fiscalType,
            Customer customer) {
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("identificador", document.getId().toString());
        snapshot.put("tipo", document.getTipo().name());
        snapshot.put("estado", document.getEstado().name());
        snapshot.put("numero", document.getNumero());
        snapshot.put("numTicket", document.getNumTicket());
        snapshot.put("fecha", document.getFecha().toString());
        snapshot.put("tiendaId", document.getTiendaId().toString());
        snapshot.put("clienteId", id(document.getClienteId()));
        snapshot.put("cliente", customer(document, customer));
        snapshot.put("nifEmisor", SpanishTaxId.validate(issuerTaxId));
        snapshot.put("operacionFiscal", operation.name());
        snapshot.put("tipoFiscal", fiscalType.name());
        var invoiceFiscalProfile = invoiceFiscalProfile(document);
        if (invoiceFiscalProfile != null) {
            snapshot.put("perfilFiscalFactura", invoiceFiscalProfile);
        }
        snapshot.put("proveedorId", id(document.getProveedorId()));
        snapshot.put("moneda", document.getMoneda());
        snapshot.put("descuentoGlobal", document.getDescuentoGlobal());
        snapshot.put("baseTotal", document.getBaseTotal());
        snapshot.put("impuestoTotal", document.getImpuestoTotal());
        snapshot.put("total", document.getTotal());
        snapshot.put("lineas", document.getLineas().stream()
                .sorted(Comparator.comparingInt(DocumentLine::getPosicion))
                .map(FiscalSnapshotFactory::line)
                .toList());
        snapshot.put("pagos", document.getPagos().stream()
                .sorted(Comparator.comparingInt(DocumentPayment::getPosicion))
                .map(FiscalSnapshotFactory::payment)
                .toList());
        return ImmutableJson.copy(snapshot);
    }

    private static Map<String, Object> customer(CommercialDocument document, Customer customer) {
        if (customer == null) {
            return null;
        }
        var value = new LinkedHashMap<String, Object>();
        value.put("id", customer.getId().toString());
        value.put("tipoDocumento", customer.getDocumentType() == null ? null : customer.getDocumentType().name());
        var number = customer.getDocumentNumber();
        boolean invoice = document.getTipo() == CommercialDocumentType.FACTURA_VENTA
                || document.getTipo() == CommercialDocumentType.RECTIFICATIVA_VENTA;
        value.put("numeroDocumento", invoice && number != null
                ? CustomerDocumentIdentity.normalizeNumber(number) : number);
        if (document.getTipo() == CommercialDocumentType.TICKET) {
            // A customer selected for loyalty on a ticket has not been identified for invoicing.
            value.put("destinatarioFiscal", false);
        }
        value.put("nombreFiscal", customer.getFiscalName());
        value.put("direccion", address(com.tpverp.backend.document.DocumentCustomerContact.addressFor(document, customer)));
        return value;
    }

    private static Map<String, Object> address(FiscalAddress address) {
        if (address == null) {
            return null;
        }
        var value = new LinkedHashMap<String, Object>();
        value.put("calle", address.getAddress());
        value.put("codigoPostal", address.getPostalCode());
        value.put("ciudad", address.getCity());
        value.put("provincia", address.getProvince());
        value.put("pais", address.getCountry());
        return value;
    }

    private static Map<String, Object> line(DocumentLine line) {
        var value = new LinkedHashMap<String, Object>();
        value.put("productoId", id(line.getProductoId()));
        value.put("tipoLinea", line.getLineType().name());
        value.put("promocionId", id(line.getPromotionId()));
        value.put("cuponPromocionalId", id(line.getPromotionalCouponId()));
        value.put("posicion", line.getPosicion());
        value.put("cantidad", line.getCantidad());
        value.put("codigo", line.getCodigo());
        value.put("nombre", line.getNombre());
        value.put("tarifa", line.getTarifa());
        value.put("precioUnitario", line.getPrecioUnitario());
        value.put("descuento", line.getDescuento());
        value.put("impuestosIncluidos", line.isImpuestosIncluidos());
        value.put("regimenImpuesto", line.getRegimenImpuesto());
        value.put("porcentajeImpuesto", line.getPorcentajeImpuesto());
        value.put("base", line.getBase());
        value.put("impuesto", line.getImpuesto());
        value.put("total", line.getTotal());
        return value;
    }

    private static Map<String, Object> payment(DocumentPayment payment) {
        var value = new LinkedHashMap<String, Object>();
        value.put("metodoPagoId", payment.getMetodoPago().getId().toString());
        value.put("metodoPagoNombre", payment.getMetodoPago().getNombre());
        value.put("posicion", payment.getPosicion());
        value.put("importe", payment.getImporte());
        value.put("principal", payment.isPrincipal());
        value.put("entregado", payment.getEntregado());
        value.put("cambio", payment.getCambio());
        value.put("codigoVale", payment.getVoucherCode());
        return value;
    }

    private static String invoiceFiscalProfile(CommercialDocument document) {
        String value = document.getInvoicePrintSnapshot();
        if (value == null || value.isBlank()) return null;
        try {
            String profile = JSON.readTree(value).path("fiscalProfile").asText(null);
            return profile == null || profile.isBlank() ? null : profile;
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IllegalStateException("invoice_print_snapshot_invalid", error);
        }
    }

    private static String id(Object value) {
        return value == null ? null : value.toString();
    }

}
