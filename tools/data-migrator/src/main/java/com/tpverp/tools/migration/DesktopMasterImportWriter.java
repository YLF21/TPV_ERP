package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopMigrationTransform.require;
import static com.tpverp.tools.migration.MigrationImportSql.id;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;

/** Writes one validated desktop plan. The caller owns rollback, the lease and the transaction. */
public final class DesktopMasterImportWriter {
    private final Connection connection;
    private final UUID migration;
    private final UUID company;
    private final UUID store;
    private final Map<String, PreparedStatement> statements = new HashMap<>();
    private CatalogInsertBatch catalogBatch;
    private boolean catalogDirect;
    private final Map<String, UUID> taxes = new HashMap<>();
    private final Map<String, UUID> warehouses = new HashMap<>();
    private String adoptNativeGeneralSourceId;
    private UUID nativeGeneralWarehouse;
    private final Map<String, Category> categories = new HashMap<>();
    private String adoptNativeGeneralCategorySourceId;
    private UUID nativeGeneralCategory;
    private final Map<String, UUID> customers = new HashMap<>();
    private final Map<String, UUID> suppliers = new HashMap<>();
    private final Map<String, UUID> products = new HashMap<>();
    private final Map<String, UUID> members = new HashMap<>();
    private final Map<String, Counts> counts = new LinkedHashMap<>();
    private final Map<String, JsonNode> partyResolutions = new HashMap<>();
    private final Map<String, Boolean> identifierValues = new HashMap<>();
    private DesktopPartyOmissions partyOmissions;
    private DesktopPartyReviews partyReviews;
    private DesktopPartyImportSafety partySafety;
    private DesktopOpenPriceBootstrap.Target openPriceBootstrap;
    private final Map<UUID, UUID> customerMembers = new HashMap<>();
    private final Map<String, UUID> supplierContacts = new HashMap<>();
    private final Set<UUID> suppliersWithContact = new java.util.HashSet<>();
    private final Set<String> writtenDocuments = new java.util.HashSet<>();
    private final Set<UUID> writtenParties = new java.util.HashSet<>();
    private final String storeCode;
    private final ZoneId timezone;
    private final Instant importedAt;

    public DesktopMasterImportWriter(Connection connection, UUID migrationId, UUID companyId, UUID storeId) {
        this.connection = connection; this.migration = migrationId; this.company = companyId; this.store = storeId;
        try {
            require(!connection.getAutoCommit(), "IMPORT_TRANSACTION_REQUIRED");
            try (var query = connection.prepareStatement("""
                    select t.codigo_tienda,t.timezone,m.importado_en
                    from tienda t join migracion_origen m on m.tienda_id=t.id and m.empresa_id=t.empresa_id
                    where t.id=? and t.empresa_id=? and m.id=? and m.estado='INICIADA'
                    """)) {
                MigrationImportSql.bind(query, store, company, migration);
                try (var row = query.executeQuery()) {
                    require(row.next(), "IMPORT_TENANT_STATE_INVALID");
                    storeCode = row.getString(1); timezone = ZoneId.of(row.getString(2));
                    importedAt = row.getTimestamp(3).toInstant();
                }
            }
        } catch (SQLException e) { throw rejected(e); }
        for (String scope : List.of("IMPUESTOS", "ALMACENES", "FAMILIAS", "SUBFAMILIAS", "CLIENTES",
                "PROVEEDORES", "CONTACTOS_PROVEEDOR", "PRODUCTOS", "IDENTIFICADORES_PRODUCTO",
                "PRECIOS_PRODUCTO", "PRODUCTOS_PROVEEDORES", "ESTADO_EXISTENCIAS", "ESTADO_VALES", "ESTADO_FIDELIZACION")) {
            counts.put(scope, new Counts());
        }
    }

    public void write(DesktopMigrationSession session, JsonNode plan, JsonNode resolution) {
        session.verifyStockSnapshot();
        try {
            openPriceBootstrap = DesktopOpenPriceBootstrap.verifyTarget(connection, store, session, plan);
            loadResolutions(resolution);
            partyOmissions = DesktopPartyOmissions.inspect(session, plan);
            partyReviews = plan != null && plan.has("partyReviews") ? DesktopPartyReviews.inspect(session, plan) : null;
            partySafety = DesktopPartyImportSafety.inspect(session, plan, partyReviews, partyOmissions);
            partySafety.requireSafe();
            if (DesktopVoucherProjection.verifyTarget(connection, store, session, plan)) voucherPrintSnapshot();
            MigrationRunLedger.voucherPolicy(connection, migration, company, store,
                    DesktopVoucherProjection.policy());
            rows(session, "ivatipo", plan, this::tax);
            prepareWarehouseAdoption(session, plan);
            rows(session, "almacen", plan, this::warehouse);
            prepareCategoryAdoption(session, plan);
            List<DesktopMigrationTransform.Preview> children = new ArrayList<>();
            rows(session, "articuloclase", plan, row -> {
                if (isZero(text(row.result(), "PadreID"))) category(row, null); else children.add(row);
            });
            for (var child : children) {
                Category parent = categories.get(text(child.result(), "PadreID"));
                require(parent != null && parent.subfamily == null, "CATEGORY_HIERARCHY_UNSUPPORTED");
                category(child, parent);
            }
            partyRows(session, "cliente", plan, true);
            partyRows(session, "proveedor", plan, false);
            catalogBatch = new CatalogInsertBatch(connection);
            rows(session, "articulo", plan, row -> {
                try {
                    product(row);
                    if (!catalogDirect) catalogBatch.completeProduct();
                } catch (SQLException e) { throw rejected(e); }
                finally { catalogDirect = false; }
            });
            flushCatalogBatch();
            try { catalogBatch.close(); } catch (SQLException e) { throw rejected(e); }
            catalogBatch = null;
            rows(session, "stock", plan, this::stock);
            rows(session, "vale", plan, this::voucher);
            rows(session, "punto", plan, this::loyalty);
            for (var entry : counts.entrySet()) {
                Counts value = entry.getValue();
                boolean money = Set.of("ESTADO_VALES", "ESTADO_FIDELIZACION").contains(entry.getKey());
                MigrationImportSql.reconciliation(connection, migration, company, store, entry.getKey(),
                        value.source, value.imported, value.omitted, money ? value.total : null,
                        money ? value.total : null, value.code);
            }
        } finally {
            SQLException failure = null;
            if (catalogBatch != null) {
                try { catalogBatch.close(); } catch (SQLException e) { failure = e; }
                catalogBatch = null;
            }
            for (var statement : statements.values()) {
                try { statement.close(); } catch (SQLException e) { failure = e; }
            }
            statements.clear();
            if (failure != null) throw rejected(failure);
        }
    }

    private void loadResolutions(JsonNode resolution) {
        if (resolution == null || resolution.isNull()) return;
        JsonNode data = resolution.has("resolution") ? resolution.path("resolution") : resolution;
        for (JsonNode party : data.path("parties")) partyResolutions.put(party.path("kind").asText() + ":" + party.path("sourceId").asText(), party);
        for (JsonNode group : data.path("productIdentifiers"))
            require(group.path("selectedOwnerSourceId").asText("").isBlank(), "RESOLUTION_PRODUCT_OWNER_UNSUPPORTED");
        DesktopVoucherProjection.rejectLegacyDecisions(data);
    }

    private void tax(DesktopMigrationTransform.Preview row) {
        Map<String, String> value = row.result(); String sourceId = required(value, "IVAID");
        BigDecimal rate = number(value, "IVA", 2); UUID target = id(migration, "IMPUESTO", sourceId);
        UUID existing = uuidQuery("select id from impuesto_tienda where tienda_id=? and porcentaje=?", store, rate);
        if (existing != null) target = existing;
        else update("insert into impuesto_tienda(id,tienda_id,porcentaje,activo) values (?,?,?,?)", target, store, rate, !flag(value, "Bloqueado"));
        require(taxes.putIfAbsent(sourceId, target) == null, "SOURCE_TAX_DUPLICATE");
        mapping("IMPUESTOS", "IMPUESTO", "ivatipo", sourceId, target, row.source());
    }

    private void prepareWarehouseAdoption(DesktopMigrationSession session, JsonNode plan) {
        List<String> generalSources = new ArrayList<>();
        rows(session, "almacen", plan, row -> {
            if ("GENERAL".equalsIgnoreCase(name(row.result()).strip())) generalSources.add(required(row.result(), "AlmacenID"));
        });
        if (generalSources.size() != 1) return;
        String sourceId = generalSources.get(0);
        // A blocked source warehouse cannot become the active ERP default.
        rows(session, "almacen", plan, row -> {
            if (sourceId.equals(required(row.result(), "AlmacenID")) && !flag(row.result(), "Bloqueado")) {
                UUID nativeId = uuidQuery("""
                        select a.id from almacen a where a.tienda_id=? and a.predeterminado and a.activo
                          and upper(trim(a.nombre))='GENERAL'
                          and not exists (select 1 from existencia e where e.almacen_id=a.id)
                          and not exists (select 1 from movimiento_stock m where m.almacen_id=a.id)
                          and not exists (select 1 from stock_minimo_almacen s where s.almacen_id=a.id)
                        for update of a
                        """, store);
                if (nativeId != null) { adoptNativeGeneralSourceId = sourceId; nativeGeneralWarehouse = nativeId; }
            }
        });
    }

    private void warehouse(DesktopMigrationTransform.Preview row) {
        Map<String, String> value = row.result(); String sourceId = required(value, "AlmacenID");
        require(!warehouses.containsKey(sourceId), "SOURCE_WAREHOUSE_DUPLICATE");
        UUID target;
        if (sourceId.equals(adoptNativeGeneralSourceId)) target = nativeGeneralWarehouse;
        else {
            target = id(migration, "ALMACEN", sourceId);
            String sourceName = name(value);
            String targetName = WarehouseImportNames.choose(sourceName, sourceId, target, this::warehouseNameExists);
            String provenance = sourceName.equals(targetName) ? null
                    : "Migración de datos · almacén origen " + sourceId + " · nombre original: " + sourceName;
            update("insert into almacen(id,tienda_id,nombre,activo,notas) values (?,?,?,?,?)",
                    target, store, targetName, !flag(value, "Bloqueado"), provenance);
        }
        warehouses.put(sourceId, target);
        mapping("ALMACENES", "ALMACEN", "almacen", sourceId, target, row.source());
    }

    private boolean warehouseNameExists(String candidate) {
        return uuidQuery("select id from almacen where tienda_id=? and upper(trim(nombre))=upper(trim(?))",
                store, candidate) != null;
    }

    private void prepareCategoryAdoption(DesktopMigrationSession session, JsonNode plan) {
        List<String> generalRoots = new ArrayList<>();
        rows(session, "articuloclase", plan, row -> {
            var value = row.result();
            if (isZero(text(value, "PadreID")) && "GENERAL".equalsIgnoreCase(name(value).strip()))
                generalRoots.add(required(value, "ClaseID"));
        });
        if (generalRoots.size() != 1) return;
        String sourceId = generalRoots.get(0);
        // The protected ERP GENERAL explicitly forbids subfamilies. A source root
        // with children is distinct and must keep its own normal family.
        List<String> children = new ArrayList<>();
        rows(session, "articuloclase", plan, row -> {
            if (sourceId.equals(text(row.result(), "PadreID"))) children.add(required(row.result(), "ClaseID"));
        });
        if (!children.isEmpty()) return;
        rows(session, "articuloclase", plan, row -> {
            var value = row.result();
            if (!sourceId.equals(required(value, "ClaseID")) || flag(value, "Bloqueado")) return;
            UUID nativeId = uuidQuery("""
                    select f.id from familia f where f.tienda_id=? and f.predeterminada
                      and f.family_id='GENERAL' and f.family_code='000' and f.nombre='GENERAL'
                      and f.version=0
                      and not exists (select 1 from subfamilia s where s.familia_id=f.id)
                      and not exists (select 1 from producto p where p.familia_id=f.id
                        and not exists (select 1 from producto_identificador i where i.producto_id=p.id
                          and i.tienda_id=f.tienda_id and i.tipo='CODIGO' and i.valor='0'))
                    for update of f
                    """, store);
            if (nativeId != null) { adoptNativeGeneralCategorySourceId = sourceId; nativeGeneralCategory = nativeId; }
        });
    }

    private void category(DesktopMigrationTransform.Preview row, Category parent) {
        var value = row.result(); String sourceId = required(value, "ClaseID");
        require(!categories.containsKey(sourceId), "SOURCE_CATEGORY_DUPLICATE");
        UUID target = parent == null && sourceId.equals(adoptNativeGeneralCategorySourceId)
                ? nativeGeneralCategory : id(migration, parent == null ? "FAMILIA" : "SUBFAMILIA", sourceId);
        // Legacy aliases have unique indexes and GENERAL/SUBFAMILIA defaults. The
        // immutable numeric display codes remain allocated by the catalog triggers.
        String alias = target.toString().replace("-", "");
        if (parent == null && !sourceId.equals(adoptNativeGeneralCategorySourceId)) {
            String display = CategoryImportNames.choose(name(value), sourceId, target,
                    candidate -> uuidQuery("select id from familia where tienda_id=? and upper(trim(nombre))=upper(trim(?))",
                            store, candidate) != null);
            update("insert into familia(id,tienda_id,family_id,nombre) values (?,?,?,?)", target, store, alias, display);
        } else if (parent != null) {
            String display = CategoryImportNames.choose(name(value), sourceId, target,
                    candidate -> uuidQuery("select id from subfamilia where familia_id=? and upper(trim(nombre))=upper(trim(?))",
                            parent.family, candidate) != null);
            update("insert into subfamilia(id,familia_id,subfamily_id,nombre) values (?,?,?,?)", target, parent.family, alias, display);
        }
        String tax = first(value, "targetTaxId", "IVAID");
        Category result = new Category(parent == null ? target : parent.family, parent == null ? null : target,
                tax == null && parent != null ? parent.taxSourceId : tax, value);
        categories.put(sourceId, result);
        mapping(parent == null ? "FAMILIAS" : "SUBFAMILIAS", parent == null ? "FAMILIA" : "SUBFAMILIA",
                "articuloclase", sourceId, target, row.source());
    }

    private void party(DesktopMigrationTransform.Preview row, boolean customer) {
        var value = row.result(); String sourceId = required(value, "EmpresaID");
        if (partyOmissions.excludesRow(row.sourceRowId())) {
            omit(customer ? "CLIENTES" : "PROVEEDORES", MigrationSourceExpectations.PARTY_OMISSION_CODE);
            if (!customer && mappedText(value, "targetContactName", "PersonaContacto") != null)
                omit("CONTACTOS_PROVEEDOR", MigrationSourceExpectations.PARTY_OMISSION_CODE);
            return;
        }
        String role = customer ? "cliente" : "proveedor";
        var primary = partySafety.primary(role, sourceId);
        require(primary != null, "PARTY_REVIEW_PRIMARY_UNRESOLVED");
        String primaryId = required(primary.result(), "EmpresaID");
        String entity = customer ? "CLIENTE" : "PROVEEDOR"; UUID target = id(migration, entity, primaryId);
        boolean firstParty = writtenParties.add(target);
        if (firstParty && !primary.sourceRowId().equals(row.sourceRowId())) {
            // The principal owns scalar fields even when it appears later in the source archive.
            insertParty(primary, customer, target);
        } else if (firstParty) insertParty(row, customer, target);
        require((customer ? customers : suppliers).putIfAbsent(sourceId, target) == null,
                customer ? "SOURCE_CUSTOMER_DUPLICATE" : "SOURCE_SUPPLIER_DUPLICATE");
        if (customer && flag(value, "SerSocio")) createMember(sourceId, target, date(value, "Fecha"), text(value, "TarjetaSocioID"), !flag(value, "Bloqueado"));
        if (!customer) supplierContact(row, target);
        mapping(customer ? "CLIENTES" : "PROVEEDORES", entity, role, sourceId, target, row.source());
    }

    private void partyRows(DesktopMigrationSession session, String role, JsonNode plan, boolean customer) {
        var parties = new ArrayList<DesktopMigrationTransform.Preview>();
        rows(session, role, plan, parties::add);
        parties.sort(java.util.Comparator.comparingInt(row -> {
            var decision = partyReviews == null ? null : partyReviews.reviewForRow(row.sourceRowId());
            return decision == null || decision.primary().equals(row.sourceRowId()) ? 0 : 1;
        }));
        parties.forEach(row -> party(row, customer));
    }

    private void insertParty(DesktopMigrationTransform.Preview row, boolean customer, UUID target) {
        var value = row.result(); String sourceId = required(value, "EmpresaID");
        var review = partyReviews == null ? null : partyReviews.reviewForRow(row.sourceRowId());
        JsonNode resolved = partyResolutions.get((customer ? "CUSTOMER:" : "SUPPLIER:") + sourceId);
        if (resolved != null && review == null) require(DesktopMigrationSession.fiscalResolutionConflicts(value,
                resolved.path("resolvedDocumentType").asText(), resolved.path("resolvedDocumentNumber").asText()).isEmpty(), "MAPPING_RESOLUTION_CONFLICT");
        String type = resolved == null ? text(value, "targetDocumentType") : resolved.path("resolvedDocumentType").asText();
        String document = resolved == null ? DesktopPartyDocument.number(value) : resolved.path("resolvedDocumentNumber").asText();
        if (review != null) { type = review.documentType(); document = review.documentNumber(); }
        String legalName = review == null ? name(value) : review.legalName();
        document = DesktopPartyDocument.nullable(document);
        type = document == null ? null : DesktopPartyDocument.nullable(type);
        require(DesktopPartyDocument.storable(customer ? "cliente" : "proveedor", type, document), "FISCAL_DOCUMENT_INVALID");
        if (document != null) {
            String key = customer ? DesktopMigrationSession.customerDocumentKey(document)
                    : java.util.Objects.toString(type, "") + ":" + document.toUpperCase(Locale.ROOT);
            require(writtenDocuments.add((customer ? "cliente:" : "proveedor:") + key),
                    customer ? "CUSTOMER_DOCUMENT_COLLISION" : "SUPPLIER_DOCUMENT_COLLISION");
        }
        String country = customer ? partySafety.customerCountry(row.sourceRowId()) : partySafety.defaultCountry(row.sourceRowId());
        String notes = partySafety.defaultNotes(row.sourceRowId());
        if (customer) {
            String code = "C-" + storeCode + "-" + String.format(Locale.ROOT, "%06d", nextCounter(store, "CLIENT"));
            update("""
                    insert into cliente(id,empresa_id,client_id,client_code_store_id,nombre_fiscal,tipo_documento,
                        numero_documento,direccion,codigo_postal,poblacion,provincia,pais,telefono,email,observaciones,
                        descuento,activo,birthday,credit_limit)
                    values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """, target, company, code, store, legalName, type, document,
                    mappedText(value, "targetAddress", "Domicilio"), mappedText(value, "targetPostalCode", "CodigoPostal"), mappedText(value, "targetCity", "Poblacion"), mappedText(value, "targetProvince", "Provincia"),
                    normal(country), mappedText(value, "targetPhone", "Telefono"), mappedText(value, "targetEmail", "Email"), notes,
                    number(value, "Descuento", 2), !flag(value, "Bloqueado"), date(value, "Cumpleano"), positiveOrNull(value, "MaxSobregiro", 2));
            update("insert into customer_identity_queue(customer_id,company_id,store_id) values (?,?,?)",
                    target, company, store);
        } else {
            String code = "S-" + String.format(Locale.ROOT, "%06d", nextCounter(company, "SUPPLIER"));
            update("""
                    insert into proveedor(id,empresa_id,supplier_id,razon_social,nombre_comercial,tipo_documento,
                        numero_documento,direccion,codigo_postal,poblacion,provincia,pais,telefono,email,observaciones,activo)
                    values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """, target, company, code, legalName, mappedText(value, "targetTradeName", "NombreCN"), type, document,
                    mappedText(value, "targetAddress", "Domicilio"), mappedText(value, "targetPostalCode", "CodigoPostal"), mappedText(value, "targetCity", "Poblacion"), mappedText(value, "targetProvince", "Provincia"),
                    normal(country), mappedText(value, "targetPhone", "Telefono"), mappedText(value, "targetEmail", "Email"), notes, !flag(value, "Bloqueado"));
        }
        String table = customer ? "cliente" : "proveedor";
        update("update " + table + " set addresses_json=cast(? as jsonb) where id=? and empresa_id=?",
                partySafety.addressesJson(row.sourceRowId(), migration, target), target, company);
    }

    private void supplierContact(DesktopMigrationTransform.Preview row, UUID target) {
        var value = row.result(); String sourceId = required(value, "EmpresaID");
        if (mappedText(value, "targetContactName", "PersonaContacto") != null) {
            var contactValues = new LinkedHashMap<String, String>();
            contactValues.put("name", mappedText(value, "targetContactName", "PersonaContacto"));
            contactValues.put("phone", mappedText(value, "targetContactPhone", "Telefono2"));
            contactValues.put("email", mappedText(value, "targetEmail", "Email"));
            String key = target + ":" + MigrationImportSql.hash(contactValues);
            UUID contact = supplierContacts.get(key);
            if (contact == null) {
                contact = id(migration, "CONTACTO_PROVEEDOR", sourceId);
                String contactCode = "CO-" + String.format(Locale.ROOT, "%06d", nextCounter(company, "COMMERCIAL"));
                update("insert into comercial(id,empresa_id,commercial_id,nombre,telefono,email) values (?,?,?,?,?,?)",
                        contact, company, contactCode, mappedText(value, "targetContactName", "PersonaContacto"), mappedText(value, "targetContactPhone", "Telefono2"), mappedText(value, "targetEmail", "Email"));
                update("insert into proveedor_comercial(proveedor_id,comercial_id,principal) values (?,?,?)", target, contact, suppliersWithContact.add(target));
                supplierContacts.put(key, contact);
            }
            mapping("CONTACTOS_PROVEEDOR", "CONTACTO_PROVEEDOR", "proveedor", sourceId, contact, row.source());
        }
    }

    private void product(DesktopMigrationTransform.Preview row) {
        var value = row.result(); String sourceId = required(value, "ArticuloID"); UUID target = id(migration, "PRODUCTO", sourceId);
        boolean adopt = openPriceBootstrap != null && "0".equals(sourceId);
        if (adopt) { flushCatalogBatch(); catalogDirect = true; target = openPriceBootstrap.product(); }
        Category category = categories.get(first(value, "targetCategoryId", "ClaseID"));
        require(category != null, "PRODUCT_CATEGORY_UNRESOLVED");
        String taxSource = first(value, "targetTaxId"); if (taxSource == null) taxSource = category.taxSourceId;
        UUID tax = adopt ? openPriceBootstrap.tax() : taxes.get(taxSource); require(tax != null, "PRODUCT_TAX_UNRESOLVED");
        String unit = text(value, "targetUnit");
        if (unit == null) { require(isZero(text(value, "UnidadUsarRegla")) && isZero(text(category.source, "ArticuloTipo")), "PRODUCT_UNIT_REQUIRES_MAPPING"); unit = "UNIT"; }
        require(Set.of("UNIT", "WEIGHT", "SERVICE").contains(unit), "PRODUCT_UNIT_INVALID");
        String taxesIncluded = text(value, "targetTaxesIncluded");
        if (adopt) {
            require("UNIT".equals(unit) && !flag(category.source, "NecesitaSerialNo"), "OPEN_PRICE_BOOTSTRAP_SOURCE_CONFIGURATION_INVALID");
            if (taxesIncluded == null) taxesIncluded = "true";
        }
        require(Set.of("true", "false").contains(taxesIncluded == null ? "" : taxesIncluded), "PRODUCT_TAX_INCLUSION_REQUIRED");
        require(text(value, "MultiCodigo") == null, "MULTIPLE_BARCODES_REQUIRE_MAPPING");
        OfferConfiguration offer = offer(value);
        String description = mappedText(value, "targetDescription", "Descripcion");
        String comments = notes(value, List.of("NombreCN", "PrecioDomicilio", "PrecioFactura", "PrecioInternet", "PrecioAmigo", "PrecioEspecial",
                "UnidadNombre", "CantidadPorUnidad2", "VolumenPeso", "FechaCaducada", "FechaPrecioCoste", "FacturaPorcentaje", "Privado", "Oferta"));
        if (adopt) {
            // Preserve all ordinarily mapped catalog fields; only the existing native identity,
            // zero retail-price row and explicitly verified destination tax are reused.
            update("""
                    update producto set familia_id=?,subfamilia_id=?,nombre=?,descripcion=?,comments=?,
                        stock_min=?,stock_max=?,package_quantity=?,product_type='UNIT',version=version+1
                    where id=? and tienda_id=?
                    """, category.family, category.subfamily, name(value), description, comments,
                    number(value,"MiniStock",3),number(value,"MaxiStock",3),number(value,"CantidadPorUnidad",3),target,store);
        } else catalogUpdate(CatalogInsertBatch.Phase.PRODUCT, """
                insert into producto(id,tienda_id,familia_id,subfamilia_id,impuesto_id,nombre,descripcion,comments,
                    precio_compra,stock_min,stock_max,package_quantity,activo,product_type,requires_serial_number,
                    oferta_activa,impuestos_incluidos,price_use_mode,discount_type,oferta_desde,oferta_hasta)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, target, store, category.family, category.subfamily, tax, name(value), description, comments,
                number(value, firstField(value, "targetCostPrice", "PrecioCoste"), 3),
                number(value, "MiniStock", 3), number(value, "MaxiStock", 3), number(value, "CantidadPorUnidad", 3),
                !flag(value, "Bloqueado"), unit, flag(category.source, "NecesitaSerialNo"), offer.active(), Boolean.parseBoolean(taxesIncluded),
                offer.mode(), offer.active() ? "DISCOUNT_PRICE" : "NORMAL", offer.startsOn(), offer.endsOn());
        require(products.putIfAbsent(sourceId, target) == null, "SOURCE_PRODUCT_DUPLICATE");
        mapping("PRODUCTOS", "PRODUCTO", "articulo", sourceId, target, row.source());
        if (adopt) {
            require(identifierValues.putIfAbsent("0", true) == null, "PRODUCT_IDENTIFIER_COLLISION");
            mapping("IDENTIFICADORES_PRODUCTO", "IDENTIFICADOR_PRODUCTO", "articulo", sourceId + ":CODIGO",
                    openPriceBootstrap.identifier(), row.source());
        } else identifier(row, sourceId, target, "CODIGO", required(value, "targetCode"));
        String barcode = text(value, "targetBarcode");
        if (barcode != null && !normal(barcode).equals(normal(required(value, "targetCode")))) {
            identifier(row, sourceId, target, "CODIGO_BARRAS", barcode);
        }
        if (adopt) mapping("PRECIOS_PRODUCTO", "PRECIO_PRODUCTO", "articulo", sourceId + ":VENTA", openPriceBootstrap.retailPrice(), row.source());
        else price(row, target, sourceId, "VENTA", firstField(value, "targetRetailPrice", "PrecioDetalle"), true);
        price(row, target, sourceId, "MEMBER", firstField(value, "targetMemberPrice", "PrecioSocio"), false);
        price(row, target, sourceId, "MAYORISTA", firstField(value, "targetWholesalePrice", "PrecioMayor"), false);
        price(row, target, sourceId, "OFERTA", firstField(value, "targetOfferPrice", "PrecioOferta"), offer.active());
        String supplierSource = text(value, "EmpresaID");
        if (!isZero(supplierSource)) {
            if (partyOmissions.excludes("proveedor", supplierSource)) {
                omit("PRODUCTOS_PROVEEDORES", MigrationSourceExpectations.PARTY_OMISSION_CODE);
                return;
            }
            UUID supplier = suppliers.get(supplierSource); require(supplier != null, "PRODUCT_SUPPLIER_UNRESOLVED");
            UUID relation = id(migration, "PRODUCTO_PROVEEDOR", sourceId);
            catalogUpdate(CatalogInsertBatch.Phase.SUPPLIER, "insert into producto_proveedor(id,producto_id,proveedor_id) values (?,?,?)", relation, target, supplier);
            mapping("PRODUCTOS_PROVEEDORES", "PRODUCTO_PROVEEDOR", "articulo", sourceId, relation, row.source());
        }
    }

    private static OfferConfiguration offer(Map<String, String> value) {
        String mode = text(value, "targetPriceUseMode");
        if (mode == null) {
            require(!flag(value, "Oferta"), "PRODUCT_OFFER_CONFIGURATION_REQUIRED");
            mode = "NORMAL";
        }
        require(Set.of("NORMAL", "OFFER_PRICE").contains(mode), "PRODUCT_OFFER_MODE_INVALID");
        LocalDate startsOn = date(value, "targetOfferStartsOn");
        LocalDate endsOn = date(value, "targetOfferEndsOn");
        boolean active = "OFFER_PRICE".equals(mode);
        if (active) {
            require(startsOn != null, "PRODUCT_OFFER_START_REQUIRED");
            require(endsOn == null || !endsOn.isBefore(startsOn), "PRODUCT_OFFER_DATES_INVALID");
            require(number(value, firstField(value, "targetOfferPrice", "PrecioOferta"), 3)
                    .compareTo(new BigDecimal("0.01")) >= 0, "PRODUCT_OFFER_PRICE_INVALID");
        } else require(startsOn == null && endsOn == null && text(value, "targetOfferPrice") == null,
                "PRODUCT_OFFER_FIELDS_WITH_NORMAL_MODE");
        return new OfferConfiguration(mode, active, startsOn, endsOn);
    }

    private void identifier(DesktopMigrationTransform.Preview row, String sourceId, UUID product, String type, String raw) {
        String value = normal(raw); require(identifierValues.putIfAbsent(value, true) == null, "PRODUCT_IDENTIFIER_COLLISION");
        UUID target = id(migration, "IDENTIFICADOR_PRODUCTO", sourceId + ":" + type);
        catalogUpdate(CatalogInsertBatch.Phase.IDENTIFIER, "insert into producto_identificador(id,tienda_id,producto_id,tipo,valor) values (?,?,?,?,?)", target, store, product, type, value);
        mapping("IDENTIFICADORES_PRODUCTO", "IDENTIFICADOR_PRODUCTO", "articulo", sourceId + ":" + type, target, row.source());
    }

    private void price(DesktopMigrationTransform.Preview row, UUID product, String sourceId, String rate, String field, boolean required) {
        BigDecimal amount = number(row.result(), field, 3); require(amount.signum() >= 0, "PRICE_NEGATIVE");
        if (!required && amount.signum() == 0) return;
        require("VENTA".equals(rate) || amount.compareTo(new BigDecimal("0.01")) >= 0, "PRODUCT_OPTIONAL_PRICE_MINIMUM");
        UUID target = id(migration, "PRECIO_PRODUCTO", sourceId + ":" + rate);
        catalogUpdate(CatalogInsertBatch.Phase.PRICE, "insert into producto_precio(id,producto_id,tarifa,importe) values (?,?,?,?)", target, product, rate, amount);
        mapping("PRECIOS_PRODUCTO", "PRECIO_PRODUCTO", "articulo", sourceId + ":" + rate, target, row.source());
    }

    private void stock(DesktopMigrationTransform.Preview row) {
        var value = row.result(); UUID product = products.get(required(value, "ArticuloID"));
        if (product == null) { omit("ESTADO_EXISTENCIAS", "OMISION_EXISTENCIA_SIN_PRODUCTO"); return; }
        require(isZero(text(value, "PropCount")), "STOCK_PROPERTY_UNSUPPORTED");
        UUID warehouse = warehouses.get(first(value, "targetWarehouseId", "AlmacenID")); require(warehouse != null, "STOCK_WAREHOUSE_UNRESOLVED");
        UUID target = id(migration, "EXISTENCIA", product + ":" + warehouse); BigDecimal quantity = number(value, "stock", 3);
        update("insert into existencia(id,producto_id,almacen_id,cantidad) values (?,?,?,?)", target, product, warehouse, quantity);
        BigDecimal minimum = positiveOrNull(value, "MiniStock", 3);
        if (minimum != null) update("insert into stock_minimo_almacen(id,tienda_id,producto_id,almacen_id,cantidad_minima) values (?,?,?,?,?)",
                id(migration, "STOCK_MINIMO", target.toString()), store, product, warehouse, minimum);
        opening("ESTADO_EXISTENCIAS", "EXISTENCIA", "stock", row.sourceRowId(), target, quantity, null, null, null, row.source());
    }

    private void voucher(DesktopMigrationTransform.Preview row) {
        var value = row.result(); String sourceId = row.source().get("DocumentoNo");
        require(DesktopVoucherProjection.validCode(sourceId), "VOUCHER_DOCUMENT_NUMBER_INVALID");
        UUID target = id(migration, "VALE", sourceId);
        var state = DesktopVoucherProjection.state(row.source(), importedAt.atZone(timezone).toLocalDate());
        BigDecimal amount = state.amount(), balance = state.balance();
        LocalDate expiry = state.expiry();
        String code = value.get("targetVoucherCode");
        require(sourceId.equals(code), "VOUCHER_CANONICAL_CODE_MISMATCH");
        UUID family = id(migration, "VALE_FAMILIA", sourceId); long sequence = nextVoucherFamily();
        LocalDate sourceDate = state.created();
        Timestamp createdAt = Timestamp.from(sourceDate.atStartOfDay(timezone).toInstant());
        update("insert into vale_familia(id,empresa_id,tienda_origen_id,consecutivo,identificador,creado_en) values (?,?,?,?,?,?)",
                family, company, store, sequence, storeCode + "-" + String.format(Locale.ROOT, "%06d", sequence), createdAt);
        update("""
                insert into vale(id,tienda_id,codigo,importe_inicial,saldo,status,creado_en,tickets_origen,familia_id,caduca_el,impresion_snapshot)
                values (?,?,?,?,?,?,?,'[]',?,?,?::jsonb)
                """, target, store, code, amount, balance, state.status(), createdAt, family, expiry,
                voucherPrintSnapshot().create(sourceId, sourceDate));
        opening("ESTADO_VALES", "VALE", "vale", sourceId, target, balance, null, expiry, null, row.source());
    }

    private DesktopVoucherPrintSnapshot voucherPrintSnapshot;
    private DesktopVoucherPrintSnapshot voucherPrintSnapshot() {
        if (voucherPrintSnapshot == null) voucherPrintSnapshot = new DesktopVoucherPrintSnapshot(connection, store);
        return voucherPrintSnapshot;
    }

    private void loyalty(DesktopMigrationTransform.Preview row) {
        var value = row.result(); String amountValue = text(value, "targetLoyaltyBalance");
        require(amountValue != null, "POINTS_CONVERSION_REQUIRED");
        BigDecimal amount = number(value, "targetLoyaltyBalance", 2);
        String customerSource = required(value, "targetLoyaltyCustomerId"); UUID customer = customers.get(customerSource);
        require(customer != null, "LOYALTY_CUSTOMER_UNRESOLVED");
        UUID member = members.get(customerSource);
        if (member == null) member = createMember(customerSource, customer, null, null, true);
        UUID movement = id(migration, "MEMBER_MOVEMENT", row.sourceRowId()); UUID lot = id(migration, "MEMBER_BALANCE_LOT", row.sourceRowId());
        long points = number(value, "convertedSourcePoints", 0).longValueExact();
        require(points >= 0 && amount.signum() >= 0, "POINTS_CONVERSION_INVALID");
        LocalDate expiryDate = date(value, "targetLoyaltyExpiry");
        Timestamp expiry = expiryDate == null ? null : Timestamp.from(expiryDate.plusDays(1).atStartOfDay(timezone).toInstant());
        update("""
                insert into member_movement(id,empresa_id,tienda_id,miembro_id,type,balance_amount,reason,created_at,source_event_id)
                values (?,?,?,?,'AJUSTE_MANUAL_SALDO',?,'Migracion de datos',?,?)
                """, movement, company, store, member, amount, Timestamp.from(importedAt), movement);
        update("""
                insert into member_balance_lot(id,miembro_id,source_movement_id,balance_type,amount_original,amount_remaining,created_at,expires_at)
                values (?,?,?,'LOYALTY',?,?,?,?)
                """, lot, member, movement, amount, amount, Timestamp.from(importedAt), expiry);
        update("update miembro set member_balance=member_balance+?,member_points=0,version=version+1 where id=? and empresa_id=?", amount, member, company);
        opening("ESTADO_FIDELIZACION", "SALDO_FIDELIZACION", "punto", row.sourceRowId(), lot, amount, points, null, expiry, row.source());
    }

    private UUID createMember(String sourceId, UUID customer, LocalDate since, String card, boolean active) {
        UUID existing = customerMembers.get(customer);
        if (existing != null) {
            update("update miembro set num_member=coalesce(num_member,?),member_since=least(member_since,coalesce(?,member_since)) where id=? and empresa_id=?",
                    card, since, existing, company);
            members.put(sourceId, existing); return existing;
        }
        UUID member = id(migration, "MIEMBRO", sourceId);
        String code = "M-" + storeCode + "-" + String.format(Locale.ROOT, "%06d", nextCounter(store, "MEMBER"));
        update("""
                insert into miembro(id,empresa_id,cliente_id,member_id,member_code_store_id,num_member,member_since,active)
                values (?,?,?,?,?,?,?,?)
                """, member, company, customer, code, store, card,
                since == null ? importedAt.atZone(timezone).toLocalDate() : since, active);
        members.put(sourceId, member); customerMembers.put(customer, member); return member;
    }

    private void mapping(String scope, String entity, String table, String sourceId, UUID target, Map<String, String> source) {
        catalogUpdate(CatalogInsertBatch.Phase.MAPPING, """
                insert into migracion_correspondencia(id,migracion_id,empresa_id,tienda_id,entidad_destino,
                    tabla_origen,identificador_origen,identificador_destino,contenido_origen_sha256)
                values (?,?,?,?,?,?,?,?,?)
                """, id(migration, "MAP:" + entity, sourceId), migration, company, store, entity, table, sourceId, target, MigrationImportSql.hash(source));
        Counts count = counts.get(scope); count.source++; count.imported++;
    }

    private void opening(String scope, String entity, String table, String sourceId, UUID target, BigDecimal value,
            Long points, LocalDate expiryDate, Timestamp expiryTime, Map<String, String> source) {
        update("""
                insert into migracion_apertura_operativa(id,migracion_id,empresa_id,tienda_id,ambito,tabla_origen,
                    identificador_origen,contenido_origen_sha256,entidad_destino,identificador_destino,
                    valor_destino,puntos_convertidos,caduca_el,caduca_en)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, id(migration, "OPEN:" + entity, sourceId), migration, company, store, scope, table, sourceId,
                MigrationImportSql.hash(source), entity, target, value, points, expiryDate, expiryTime);
        Counts count = counts.get(scope); count.source++; count.imported++; count.total = count.total.add(value);
    }

    private void omit(String scope, String code) { Counts value = counts.get(scope); value.source++; value.omitted++; value.code = code; }

    private long nextCounter(UUID scope, String type) {
        return longQuery("""
                insert into party_code_counter(scope_id,code_type,last_number) values (?,?,1)
                on conflict(scope_id,code_type) do update set last_number=party_code_counter.last_number+1
                returning last_number
                """, scope, type);
    }

    private long nextVoucherFamily() {
        return longQuery("""
                insert into vale_familia_contador(tienda_id,ultimo_consecutivo) values (?,1)
                on conflict(tienda_id) do update set ultimo_consecutivo=vale_familia_contador.ultimo_consecutivo+1
                returning ultimo_consecutivo
                """, store);
    }

    private long longQuery(String sql, Object... parameters) {
        try (var query = connection.prepareStatement(sql)) {
            MigrationImportSql.bind(query, parameters); try (var row = query.executeQuery()) { require(row.next(), "COUNTER_ALLOCATION_FAILED"); long value = row.getLong(1); require(value <= 999999, "PARTY_CODE_EXHAUSTED"); return value; }
        } catch (SQLException e) { throw rejected(e); }
    }

    private UUID uuidQuery(String sql, Object... parameters) {
        try (var query = connection.prepareStatement(sql)) {
            MigrationImportSql.bind(query, parameters); try (var row = query.executeQuery()) { return row.next() ? row.getObject(1, UUID.class) : null; }
        } catch (SQLException e) { throw rejected(e); }
    }

    private void update(String sql, Object... parameters) {
        try {
            PreparedStatement statement = statements.get(sql);
            if (statement == null) { statement = connection.prepareStatement(sql); statements.put(sql, statement); }
            MigrationImportSql.bind(statement, parameters); statement.executeUpdate();
        } catch (SQLException e) { throw rejected(e); }
    }

    private void catalogUpdate(CatalogInsertBatch.Phase phase, String sql, Object... parameters) {
        if (catalogBatch == null || catalogDirect) { update(sql, parameters); return; }
        try { catalogBatch.add(phase, sql, parameters); }
        catch (SQLException e) { throw rejected(e); }
    }

    private void flushCatalogBatch() {
        if (catalogBatch == null) return;
        try { catalogBatch.flush(); } catch (SQLException e) { throw rejected(e); }
    }

    private void rows(DesktopMigrationSession session, String table, JsonNode plan, Consumer<DesktopMigrationTransform.Preview> consumer) {
        session.forEachTable(table, plan, row -> {
            var effective = partyOmissions.excludesRow(row.sourceRowId())
                    ? new DesktopMigrationTransform().apply(table,row.sourceRowId(),row.source(),plan,true) : row;
            require(row.issues().stream().noneMatch(issue -> "MAPPING_REFERENCE_UNRESOLVED".equals(issue.code())), "IMPORT_PREVIEW_HAS_ERRORS");
            require(effective.issues().stream().noneMatch(issue -> "BLOCKING".equals(issue.severity())), "IMPORT_PREVIEW_HAS_ERRORS");
            consumer.accept(effective);
        });
    }
    private static String required(Map<String, String> row, String field) { String value = text(row, field); require(value != null, "IMPORT_REQUIRED_FIELD_MISSING"); return value; }
    private static String text(Map<String, String> row, String field) { String value = row.get(field); return value == null || value.isBlank() ? null : value.strip(); }
    private static String first(Map<String, String> row, String... fields) { for (String field : fields) if (text(row, field) != null) return text(row, field); return null; }
    private static String firstField(Map<String, String> row, String preferred, String fallback) { return text(row, preferred) != null ? preferred : fallback; }
    private static String mappedText(Map<String, String> row, String target, String source) { return text(row, row.containsKey(target) ? target : source); }
    private static String name(Map<String, String> row) { String value = row.containsKey("targetName") ? text(row, "targetName") : first(row, "NombreES", "NombreCN"); require(value != null, "IMPORT_NAME_REQUIRED"); return value; }
    private static String normal(String value) { return value == null ? null : value.strip().toUpperCase(Locale.ROOT); }
    private static boolean isZero(String value) { return value == null || value.isBlank() || "0".equals(value); }
    private static boolean flag(Map<String, String> row, String field) { String value = text(row, field); require(value == null || Set.of("0", "1", "-1").contains(value), "IMPORT_BOOLEAN_INVALID"); return "1".equals(value) || "-1".equals(value); }
    private static BigDecimal number(Map<String, String> row, String field, int scale) { String value = text(row, field); require(value != null, "IMPORT_DECIMAL_REQUIRED"); try { return new BigDecimal(value).setScale(scale, RoundingMode.UNNECESSARY); } catch (NumberFormatException | ArithmeticException e) { throw DesktopMigrationTransform.invalid("IMPORT_DECIMAL_PRECISION_INVALID"); } }
    private static BigDecimal positiveOrNull(Map<String, String> row, String field, int scale) { if (text(row, field) == null) return null; BigDecimal value = number(row, field, scale); return value.signum() > 0 ? value : null; }
    private static LocalDate date(Map<String, String> row, String field) { String value = text(row, field); return value == null || "0000-00-00".equals(value) ? null : LocalDate.parse(value); }
    private static String notes(Map<String, String> row, List<String> fields) { if (row.containsKey("targetComments")) return text(row, "targetComments"); StringBuilder result = new StringBuilder(first(row, "Observacion") == null ? "" : first(row, "Observacion")); for (String field : fields) { String value = text(row, field); if (value != null) result.append("\nMigracion de datos - ").append(field).append(": ").append(value); } return result.isEmpty() ? null : result.toString().strip(); }
    private static IllegalStateException rejected(SQLException e) { return new IllegalStateException("IMPORT_WRITE_REJECTED", e); }
    private record Category(UUID family, UUID subfamily, String taxSourceId, Map<String, String> source) {}
    private record OfferConfiguration(String mode, boolean active, LocalDate startsOn, LocalDate endsOn) {}
    private static final class Counts { long source; long imported; long omitted; String code; BigDecimal total = BigDecimal.ZERO; }
}
