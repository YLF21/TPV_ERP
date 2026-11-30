package com.tpverp.tools.migration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;

final class MasterDataTestFixtures {

    private MasterDataTestFixtures() {
    }

    static Map<String, String> vatType(String id) {
        return values(
                "IVAID", id,
                "Nombre", "Tax",
                "IVA", "7.00",
                "REQ", "0.70",
                "Bloqueado", "0",
                "Observacion", "");
    }

    static Map<String, String> warehouse(String id) {
        return values(
                "AlmacenID", id,
                "NombreES", "Warehouse",
                "NombreCN", "",
                "SoloSubTienda", "0",
                "Bloqueado", "0",
                "Observacion", "");
    }

    static Map<String, String> category(String id, String taxTypeId) {
        return values(
                "ClaseID", id,
                "PadreID", "0",
                "NombreES", "Category",
                "NombreCN", "",
                "IVAID", taxTypeId,
                "Descuento", "1.25",
                "FacturaPorcentaje", "0.00",
                "UnidadUsarRegla", "0",
                "UnidadNombre", "unit",
                "ContarGanancias", "1",
                "ContarVolumenPeso", "0",
                "StockBloqueado", "0",
                "NecesitaSerialNo", "0",
                "DescuentoCambioProhibido", "1",
                "ClienteInvisible", "0",
                "Oferta", "0",
                "Privado", "0",
                "ArticuloTipo", "0",
                "Bloqueado", "0",
                "Observacion", "");
    }

    static Map<String, String> customer(String id) {
        return party(id);
    }

    static Map<String, String> supplier(String id) {
        return party(id);
    }

    static Map<String, String> product(
            String id, String barcode, String supplierId, String categoryId) {
        return values(
                "ArticuloID", id,
                "CodigoBarra", barcode,
                "MultiCodigo", "",
                "NombreES", "Product",
                "NombreCN", "",
                "Descripcion", "",
                "PrecioDetalle", "12.3400",
                "PrecioDomicilio", "12.3400",
                "PrecioSocio", "11.0000",
                "PrecioMayor", "10.0000",
                "PrecioFactura", "12.3400",
                "PrecioInternet", "12.3400",
                "PrecioAmigo", "12.3400",
                "PrecioEspecial", "12.3400",
                "PrecioOferta", "9.9900",
                "PrecioCoste", "5.6700",
                "CantidadPorUnidad", "1.0000",
                "CantidadPorUnidad2", "1.0000",
                "VolumenPeso", "0.0000",
                "UnidadUsarRegla", "0",
                "ClaseID", categoryId,
                "UnidadNombre", "unit",
                "FechaPrecioCoste", "2026-08-19",
                "Descuento", "0.00",
                "FacturaPorcentaje", "0.00",
                "FechaCaducada", "",
                "EmpresaID", supplierId,
                "Oferta", "1",
                "Privado", "0",
                "UsarPrecioPorCantidad", "0",
                "UsarDescuentoPorCantidad", "0",
                "MiniStock", "2.0000",
                "MaxiStock", "20.0000",
                "Recomendado", "1",
                "DescuentoCambioProhibido", "0",
                "Bloqueado", "0",
                "Observacion", "");
    }

    static Map<String, String> stock(String warehouseId, String productId, String quantity) {
        return values(
                "AlmacenID", warehouseId,
                "ArticuloID", productId,
                "PropCount", "0",
                "PropID1", "",
                "PropID2", "",
                "stock", quantity,
                "SitioEnAlmacen", "",
                "SitioEnEstante", "",
                "MiniStock", "0.0000",
                "MaxiStock", "0.0000");
    }

    static LegacyBackupRow row(String table, Map<String, String> values) {
        LegacyBackupSchema schema = new LegacyBackupSchema("1", Map.of(table, List.copyOf(values.keySet())));
        List<String> physicalValues = schema.physicalColumns(table).stream().map(values::get).toList();
        return new LegacyBackupRow(schema.table(table), physicalValues, 1, 1);
    }

    static void createArchive(Path target, Map<String, List<Map<String, String>>> rowsByTable)
            throws IOException {
        var entries = new LinkedHashMap<String, byte[]>();
        var schema = new StringBuilder("<Root><DBVersion>3.30</DBVersion>");
        for (var tableEntry : rowsByTable.entrySet()) {
            List<Map<String, String>> rows = tableEntry.getValue();
            if (rows.isEmpty()) {
                throw new IllegalArgumentException("TEST_ROWS_REQUIRED");
            }
            List<String> columns = new ArrayList<>(rows.getFirst().keySet());
            schema.append("<Table Name=\"").append(tableEntry.getKey())
                    .append("\" CreateSQL=\"CREATE TABLE ").append(tableEntry.getKey()).append(" (");
            for (int index = 0; index < columns.size(); index++) {
                if (index > 0) {
                    schema.append(',');
                }
                schema.append(columns.get(index)).append(" varchar(255)");
            }
            schema.append(")\"/>");

            columns.sort(String.CASE_INSENSITIVE_ORDER);
            var data = new StringBuilder();
            for (Map<String, String> row : rows) {
                if (!row.keySet().equals(rows.getFirst().keySet())) {
                    throw new IllegalArgumentException("TEST_COLUMNS_MISMATCH");
                }
                for (int index = 0; index < columns.size(); index++) {
                    if (index > 0) {
                        data.append(',');
                    }
                    String value = row.get(columns.get(index));
                    data.append(value == null ? "\\N" : value);
                }
                data.append("\r\n");
            }
            entries.put(tableEntry.getKey() + ".dat", data.toString().getBytes(StandardCharsets.UTF_8));
        }
        schema.append("</Root>");
        entries.put("STRU.XML", schema.toString().getBytes(StandardCharsets.UTF_8));

        try (var output = new SevenZOutputFile(target.toFile())) {
            for (var entryData : entries.entrySet()) {
                var entry = new SevenZArchiveEntry();
                entry.setName(entryData.getKey());
                entry.setSize(entryData.getValue().length);
                output.putArchiveEntry(entry);
                output.write(entryData.getValue());
                output.closeArchiveEntry();
            }
        }
    }

    private static Map<String, String> party(String id) {
        return values(
                "EmpresaID", id,
                "NombreES", "Party",
                "NombreCN", "",
                "CIF", "",
                "NumeroIVA", "",
                "Domicilio", "",
                "CodigoPostal", "",
                "Poblacion", "",
                "Provincia", "",
                "Pais", "",
                "CountryID", "",
                "PersonaContacto", "",
                "Sexo", "0",
                "Cumpleano", "2000-01-02",
                "Telefono", "",
                "Telefono2", "",
                "Fax", "",
                "Email", "",
                "Web", "",
                "IM", "",
                "IVAClase", "0",
                "ReglaIVA", "0",
                "FacturaPorcentaje", "0.00",
                "FacturaDescuento", "0.00",
                "BancoCuentaNo", "",
                "NecesitaFactura", "0",
                "AutoEmailDocumento", "0",
                "Descuento", "0.00",
                "DescuentoExtra", "0.00",
                "MaxSobregiro", "0.0000",
                "SerSocio", "0",
                "TarjetaSocioID", "",
                "ClaseID", "1",
                "AgenteID", "0",
                "TransportistaID", "0",
                "TransporteModoID", "0",
                "EnvioGasto", "0.0000",
                "Extrajero", "0",
                "LoginEnabled", "0",
                "Bloqueado", "0",
                "Observacion", "");
    }

    private static Map<String, String> values(String... pairs) {
        var result = new LinkedHashMap<String, String>();
        for (int index = 0; index < pairs.length; index += 2) {
            result.put(pairs[index], pairs[index + 1]);
        }
        return result;
    }
}
