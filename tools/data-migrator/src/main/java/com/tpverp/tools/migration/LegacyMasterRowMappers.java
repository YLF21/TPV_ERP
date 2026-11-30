package com.tpverp.tools.migration;

final class LegacyMasterRowMappers {

    private LegacyMasterRowMappers() {
    }

    static LegacyVatType vatType(LegacyBackupRow row) {
        var values = LegacyMasterValueReader.forTable(row, "ivatipo");
        return new LegacyVatType(
                values.requiredString("IVAID"),
                values.optionalText("Nombre"),
                values.decimal("IVA"),
                values.decimal("REQ"),
                values.bool("Bloqueado"),
                values.optionalText("Observacion"));
    }

    static LegacyWarehouse warehouse(LegacyBackupRow row) {
        var values = LegacyMasterValueReader.forTable(row, "almacen");
        return new LegacyWarehouse(
                values.requiredString("AlmacenID"),
                values.optionalText("NombreES"),
                values.optionalText("NombreCN"),
                values.bool("SoloSubTienda"),
                values.bool("Bloqueado"),
                values.optionalText("Observacion"));
    }

    static LegacyProductCategory productCategory(LegacyBackupRow row) {
        var values = LegacyMasterValueReader.forTable(row, "articuloclase");
        return new LegacyProductCategory(
                values.requiredString("ClaseID"),
                values.requiredString("PadreID"),
                values.optionalText("NombreES"),
                values.optionalText("NombreCN"),
                values.optionalId("IVAID"),
                values.decimal("Descuento"),
                values.decimal("FacturaPorcentaje"),
                values.requiredString("UnidadUsarRegla"),
                values.optionalText("UnidadNombre"),
                values.bool("ContarGanancias"),
                values.bool("ContarVolumenPeso"),
                values.bool("StockBloqueado"),
                values.bool("NecesitaSerialNo"),
                values.bool("DescuentoCambioProhibido"),
                values.bool("ClienteInvisible"),
                values.bool("Oferta"),
                values.bool("Privado"),
                values.requiredString("ArticuloTipo"),
                values.bool("Bloqueado"),
                values.optionalText("Observacion"));
    }

    static LegacyCustomer customer(LegacyBackupRow row) {
        PartyValues party = party(row, "cliente");
        return new LegacyCustomer(
                party.id(), party.spanishName(), party.chineseName(), party.fiscalIdentifier(),
                party.vatIdentifier(), party.address(), party.postalCode(), party.city(), party.province(),
                party.country(), party.countryCode(), party.contactPerson(), party.genderCode(), party.birthday(),
                party.primaryPhone(), party.secondaryPhone(), party.fax(), party.email(), party.web(),
                party.instantMessaging(), party.vatClassCode(), party.vatRuleCode(), party.invoicePercentage(),
                party.invoiceDiscount(), party.bankAccount(), party.invoiceRequired(),
                party.automaticDocumentEmail(), party.discount(), party.extraDiscount(), party.maximumOverdraft(),
                party.member(), party.memberCardId(), party.categoryId(), party.agentId(), party.carrierId(),
                party.transportModeId(), party.shippingCost(), party.foreignParty(), party.loginEnabled(),
                party.blocked(), party.notes());
    }

    static LegacySupplier supplier(LegacyBackupRow row) {
        PartyValues party = party(row, "proveedor");
        return new LegacySupplier(
                party.id(), party.spanishName(), party.chineseName(), party.fiscalIdentifier(),
                party.vatIdentifier(), party.address(), party.postalCode(), party.city(), party.province(),
                party.country(), party.countryCode(), party.contactPerson(), party.genderCode(), party.birthday(),
                party.primaryPhone(), party.secondaryPhone(), party.fax(), party.email(), party.web(),
                party.instantMessaging(), party.vatClassCode(), party.vatRuleCode(), party.invoicePercentage(),
                party.invoiceDiscount(), party.bankAccount(), party.invoiceRequired(),
                party.automaticDocumentEmail(), party.discount(), party.extraDiscount(), party.maximumOverdraft(),
                party.member(), party.memberCardId(), party.categoryId(), party.agentId(), party.carrierId(),
                party.transportModeId(), party.shippingCost(), party.foreignParty(), party.loginEnabled(),
                party.blocked(), party.notes());
    }

    static LegacyProduct product(LegacyBackupRow row) {
        var values = LegacyMasterValueReader.forTable(row, "articulo");
        return new LegacyProduct(
                values.requiredString("ArticuloID"),
                values.optionalText("CodigoBarra"),
                values.optionalText("MultiCodigo"),
                values.optionalText("NombreES"),
                values.optionalText("NombreCN"),
                values.optionalText("Descripcion"),
                values.decimal("PrecioDetalle"),
                values.decimal("PrecioDomicilio"),
                values.decimal("PrecioSocio"),
                values.decimal("PrecioMayor"),
                values.decimal("PrecioFactura"),
                values.decimal("PrecioInternet"),
                values.decimal("PrecioAmigo"),
                values.decimal("PrecioEspecial"),
                values.decimal("PrecioOferta"),
                values.decimal("PrecioCoste"),
                values.decimal("CantidadPorUnidad"),
                values.decimal("CantidadPorUnidad2"),
                values.decimal("VolumenPeso"),
                values.requiredString("UnidadUsarRegla"),
                values.optionalId("ClaseID"),
                values.optionalText("UnidadNombre"),
                values.optionalDate("FechaPrecioCoste"),
                values.decimal("Descuento"),
                values.decimal("FacturaPorcentaje"),
                values.optionalDate("FechaCaducada"),
                values.optionalNonZeroId("EmpresaID"),
                values.bool("Oferta"),
                values.bool("Privado"),
                values.bool("UsarPrecioPorCantidad"),
                values.bool("UsarDescuentoPorCantidad"),
                values.decimal("MiniStock"),
                values.decimal("MaxiStock"),
                values.bool("Recomendado"),
                values.bool("DescuentoCambioProhibido"),
                values.bool("Bloqueado"),
                values.optionalText("Observacion"));
    }

    static LegacyStock stock(LegacyBackupRow row) {
        var values = LegacyMasterValueReader.forTable(row, "stock");
        return new LegacyStock(
                values.requiredString("AlmacenID"),
                values.requiredString("ArticuloID"),
                values.integer("PropCount"),
                values.optionalText("PropID1"),
                values.optionalText("PropID2"),
                values.decimal("stock"),
                values.optionalText("SitioEnAlmacen"),
                values.optionalText("SitioEnEstante"),
                values.decimal("MiniStock"),
                values.decimal("MaxiStock"));
    }

    private static PartyValues party(LegacyBackupRow row, String table) {
        var values = LegacyMasterValueReader.forTable(row, table);
        return new PartyValues(
                values.requiredString("EmpresaID"),
                values.optionalText("NombreES"),
                values.optionalText("NombreCN"),
                values.optionalText("CIF"),
                values.optionalText("NumeroIVA"),
                values.optionalText("Domicilio"),
                values.optionalText("CodigoPostal"),
                values.optionalText("Poblacion"),
                values.optionalText("Provincia"),
                values.optionalText("Pais"),
                values.optionalText("CountryID"),
                values.optionalText("PersonaContacto"),
                values.requiredString("Sexo"),
                values.optionalDate("Cumpleano"),
                values.optionalText("Telefono"),
                values.optionalText("Telefono2"),
                values.optionalText("Fax"),
                values.optionalText("Email"),
                values.optionalText("Web"),
                values.optionalText("IM"),
                values.requiredString("IVAClase"),
                values.requiredString("ReglaIVA"),
                values.decimal("FacturaPorcentaje"),
                values.decimal("FacturaDescuento"),
                values.optionalText("BancoCuentaNo"),
                values.bool("NecesitaFactura"),
                values.bool("AutoEmailDocumento"),
                values.decimal("Descuento"),
                values.decimal("DescuentoExtra"),
                values.decimal("MaxSobregiro"),
                values.bool("SerSocio"),
                values.optionalText("TarjetaSocioID"),
                values.requiredString("ClaseID"),
                values.requiredString("AgenteID"),
                values.requiredString("TransportistaID"),
                values.requiredString("TransporteModoID"),
                values.decimal("EnvioGasto"),
                values.bool("Extrajero"),
                values.bool("LoginEnabled"),
                values.bool("Bloqueado"),
                values.optionalText("Observacion"));
    }

    private record PartyValues(
            String id,
            java.util.Optional<String> spanishName,
            java.util.Optional<String> chineseName,
            java.util.Optional<String> fiscalIdentifier,
            java.util.Optional<String> vatIdentifier,
            java.util.Optional<String> address,
            java.util.Optional<String> postalCode,
            java.util.Optional<String> city,
            java.util.Optional<String> province,
            java.util.Optional<String> country,
            java.util.Optional<String> countryCode,
            java.util.Optional<String> contactPerson,
            String genderCode,
            java.util.Optional<java.time.LocalDate> birthday,
            java.util.Optional<String> primaryPhone,
            java.util.Optional<String> secondaryPhone,
            java.util.Optional<String> fax,
            java.util.Optional<String> email,
            java.util.Optional<String> web,
            java.util.Optional<String> instantMessaging,
            String vatClassCode,
            String vatRuleCode,
            java.math.BigDecimal invoicePercentage,
            java.math.BigDecimal invoiceDiscount,
            java.util.Optional<String> bankAccount,
            boolean invoiceRequired,
            boolean automaticDocumentEmail,
            java.math.BigDecimal discount,
            java.math.BigDecimal extraDiscount,
            java.math.BigDecimal maximumOverdraft,
            boolean member,
            java.util.Optional<String> memberCardId,
            String categoryId,
            String agentId,
            String carrierId,
            String transportModeId,
            java.math.BigDecimal shippingCost,
            boolean foreignParty,
            boolean loginEnabled,
            boolean blocked,
            java.util.Optional<String> notes) {
    }
}
