package com.tpverp.tools.migration;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Exact fixed consumers in the desktop writers, separate from user-selectable mappings. */
final class DesktopSourceFieldCatalog {
    private DesktopSourceFieldCatalog() {}

    static boolean identity(String table, String column) {
        return switch (table) {
            case "ivatipo" -> column.equals("IVAID");
            case "almacen" -> column.equals("AlmacenID");
            case "articuloclase" -> Set.of("ClaseID", "PadreID", "IVAID").contains(column);
            case "articulo" -> Set.of("ArticuloID", "CodigoBarra", "ClaseID", "EmpresaID").contains(column);
            case "cliente", "proveedor" -> column.equals("EmpresaID");
            case "stock" -> Set.of("ArticuloID", "AlmacenID").contains(column);
            case "vale" -> column.equals("DocumentoNo");
            case "ticketsincobrado", "otrosincobrado", "otrosinpagado" -> Set.of("DocumentoNo", "EmpresaID").contains(column);
            default -> false;
        };
    }

    static List<String> targets(String table, String column) {
        if ("vale".equals(table)) {
            if ("DocumentoNo".equals(column)) return List.of("migracion_apertura_operativa.identificador_origen", "targetVoucherDocumentNumber", "targetVoucherCode");
            if ("Localizador".equals(column)) return List.of("targetVoucherOriginalLocalizer");
        }
        String target = switch (table) {
            case "ivatipo" -> Map.of("IVAID", "migracion_correspondencia.identificador_origen", "IVA", "impuesto_tienda.porcentaje", "Bloqueado", "impuesto_tienda.activo").get(column);
            case "almacen" -> Map.of("AlmacenID", "migracion_correspondencia.identificador_origen", "Bloqueado", "almacen.activo").get(column);
            case "articuloclase" -> Map.of("ClaseID", "migracion_correspondencia.identificador_origen", "PadreID", "subfamilia.familia_id",
                    "IVAID", "producto.impuesto_id", "NecesitaSerialNo", "producto.requires_serial_number").get(column);
            case "articulo" -> Map.ofEntries(Map.entry("ArticuloID", "targetCode"), Map.entry("CodigoBarra", "targetBarcode"),
                    Map.entry("EmpresaID", "producto_proveedor.proveedor_id"), Map.entry("MiniStock", "producto.stock_min"),
                    Map.entry("MaxiStock", "producto.stock_max"), Map.entry("CantidadPorUnidad", "producto.package_quantity"),
                    Map.entry("Bloqueado", "producto.activo")).get(column);
            case "cliente" -> Map.of("EmpresaID", "migracion_correspondencia.identificador_origen", "Descuento", "cliente.descuento",
                    "Bloqueado", "cliente.activo", "Cumpleano", "cliente.birthday", "MaxSobregiro", "cliente.credit_limit",
                    "SerSocio", "miembro", "Fecha", "miembro.member_since", "TarjetaSocioID", "miembro.num_member").get(column);
            case "proveedor" -> Map.of("EmpresaID", "migracion_correspondencia.identificador_origen", "Bloqueado", "proveedor.activo").get(column);
            case "stock" -> Map.of("ArticuloID", "existencia.producto_id", "AlmacenID", "targetWarehouseId",
                    "stock", "existencia.cantidad", "MiniStock", "stock_minimo_almacen.cantidad_minima").get(column);
            case "vale" -> Map.of("Importe", "vale.importe_inicial", "Usado", "vale.saldo/status", "Fecha", "vale.creado_en", "FechaCaducada", "vale.caduca_el").get(column);
            case "ticketsincobrado", "otrosincobrado", "otrosinpagado" -> Map.of("DocumentoNo", "documento.origen_apertura.id",
                    "EmpresaID", "documento.cliente_id/proveedor_id", "Fecha", "documento.fecha", "Total", "documento.origen_apertura.total_original",
                    "CobroTotal", "documento.origen_apertura.pagado_original", "PagoTotal", "documento.origen_apertura.pagado_original").get(column);
            default -> null;
        };
        if (target != null) return List.of(target);
        if (Set.of("cliente", "proveedor").contains(table)
                && Set.of("NombreCN", "Telefono2", "Fax", "Web", "IM", "Pais", "PersonaContacto", "BancoCuentaNo", "DescuentoExtra",
                        "FacturaDescuento", "ReglaIVA", "IVAClase", "NumeroIVA", "TarjetaSocioID").contains(column)) return List.of("targetComments");
        if (table.equals("articulo") && Set.of("NombreCN", "PrecioDomicilio", "PrecioFactura", "PrecioInternet", "PrecioAmigo", "PrecioEspecial",
                "UnidadNombre", "CantidadPorUnidad2", "VolumenPeso", "FechaCaducada", "FechaPrecioCoste", "FacturaPorcentaje", "Privado", "Oferta").contains(column)) return List.of("targetComments");
        return List.of();
    }
}
