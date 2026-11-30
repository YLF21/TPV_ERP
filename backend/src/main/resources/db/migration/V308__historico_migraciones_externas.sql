-- New installations only: reuse the ERP document book. No persistent import tables.
-- A product may reuse a value across identifier types; uniqueness remains cross-product only.
create index ix_producto_identificador_tienda_valor
    on producto_identificador(tienda_id, valor);

-- Atomic bulk imports serialize all identifier writes with one relation lock. Normal
-- transactions retain V4's per-value advisory locks and the duplicate check is never skipped.
create or replace function validar_identificador_producto_cruzado()
returns trigger
language plpgsql
as $$
begin
    if not exists (
        select 1 from pg_catalog.pg_locks held
        where held.pid = pg_backend_pid()
          and held.locktype = 'relation'
          and held.database = (select oid from pg_catalog.pg_database where datname = current_database())
          and held.relation = tg_relid
          and held.granted
          and held.mode in ('ShareRowExclusiveLock', 'ExclusiveLock', 'AccessExclusiveLock')
    ) then
        perform pg_advisory_xact_lock(
            hashtextextended(new.tienda_id::text || ':' || new.valor, 0));
    end if;
    if exists (
        select 1
        from producto_identificador existente
        where existente.tienda_id = new.tienda_id
          and existente.valor = new.valor
          and existente.producto_id <> new.producto_id
    ) then
        raise exception 'El identificador ya pertenece a otro producto'
            using errcode = '23505';
    end if;
    return new;
end;
$$;

alter table tienda add column migracion_datos jsonb;
alter table tienda add constraint ck_tienda_migracion_datos
    check (migracion_datos is null or (jsonb_typeof(migracion_datos) = 'object'
        and migracion_datos ->> 'estado' = 'COMPLETADA'
        and migracion_datos ->> 'tiendaId' = id::text
        and migracion_datos ->> 'empresaId' = empresa_id::text));

alter table documento
    add column origen_externo jsonb,
    add column origen_apertura jsonb,
    alter column almacen_id drop not null,
    alter column creado_por drop not null,
    alter column base_total drop not null,
    alter column impuesto_total drop not null,
    alter column base_total type numeric,
    alter column impuesto_total type numeric,
    alter column total type numeric,
    drop constraint documento_estado_check,
    drop constraint documento_tipo_check;
alter table documento
    add constraint documento_estado_check check (estado in
        ('BORRADOR','CONFIRMADO','ANULADO','PENDIENTE','PARCIAL','PAGADO','HISTORICO')),
    add constraint documento_tipo_check check (tipo in
        ('ALBARAN_VENTA','ALBARAN_COMPRA','TICKET','FACTURA_VENTA','FACTURA_COMPRA',
         'RECTIFICATIVA_VENTA','RECTIFICATIVA_COMPRA','APERTURA_DEUDA_CLIENTE','APERTURA_DEUDA_PROVEEDOR')),
    add constraint ck_documento_origen_externo check (
        (estado = 'HISTORICO' and origen_externo is not null
            and jsonb_typeof(origen_externo) = 'object'
            and origen_externo ?& array['migracion_id','empresa_id','tabla','id','categoria','anulado','incluir_en_agregados','sha256','fuente']
            and origen_externo ->> 'categoria' in ('VENTA','COMPRA')
            and jsonb_typeof(origen_externo -> 'anulado') = 'boolean'
            and jsonb_typeof(origen_externo -> 'incluir_en_agregados') = 'boolean'
            and length(origen_externo ->> 'tabla') > 0 and length(origen_externo ->> 'id') > 0
            and origen_externo ->> 'sha256' ~ '^[0-9A-F]{64}$'
            and jsonb_typeof(origen_externo -> 'fuente') = 'object'
            and not origen_stock and not cuenta_cobrar and origen_apertura is null
            and numero is null and confirmado_en is null and confirmado_por is null)
        or (estado <> 'HISTORICO' and origen_externo is null)),
    add constraint ck_documento_precision_operativa check (estado = 'HISTORICO' or (
        ((almacen_id is not null and creado_por is not null)
            or tipo in ('APERTURA_DEUDA_CLIENTE','APERTURA_DEUDA_PROVEEDOR'))
        and base_total is not null and impuesto_total is not null
        and base_total = round(base_total,2) and abs(base_total) < 1e17
        and impuesto_total = round(impuesto_total,2) and abs(impuesto_total) < 1e17
        and total = round(total,2) and abs(total) < 1e17)),
    add constraint ck_documento_apertura check (
        (tipo in ('APERTURA_DEUDA_CLIENTE','APERTURA_DEUDA_PROVEEDOR')
            and origen_apertura is not null and jsonb_typeof(origen_apertura) = 'object'
            and origen_apertura ?& array['migracion_id','empresa_id','tabla','id','sha256']
            and estado in ('PENDIENTE','PARCIAL','PAGADO') and not origen_stock
            and total > 0 and base_total = 0 and impuesto_total = 0
            and ((tipo = 'APERTURA_DEUDA_CLIENTE' and cliente_id is not null and proveedor_id is null)
              or (tipo = 'APERTURA_DEUDA_PROVEEDOR' and proveedor_id is not null and cliente_id is null)))
        or (tipo not in ('APERTURA_DEUDA_CLIENTE','APERTURA_DEUDA_PROVEEDOR') and origen_apertura is null));

create unique index ux_documento_origen_externo
    on documento(tienda_id,(origen_externo ->> 'migracion_id'),(origen_externo ->> 'tabla'),(origen_externo ->> 'id'))
    where origen_externo is not null;
create index ix_documento_historico_fecha on documento(tienda_id,fecha desc,id)
    where estado = 'HISTORICO';
create unique index ux_documento_origen_apertura
    on documento(tienda_id,(origen_apertura ->> 'migracion_id'),(origen_apertura ->> 'tabla'),(origen_apertura ->> 'id'))
    where origen_apertura is not null;

alter table documento_linea
    add column origen_externo jsonb,
    alter column cantidad type numeric,
    alter column precio_unitario type numeric,
    alter column descuento type numeric,
    alter column porcentaje_impuesto type numeric,
    alter column base type numeric,
    alter column impuesto type numeric,
    alter column total type numeric,
    alter column base drop not null,
    alter column impuesto drop not null,
    alter column total drop not null,
    alter column regimen_impuesto drop not null,
    alter column impuestos_incluidos drop not null,
    drop constraint ck_documento_linea_product_integrity,
    drop constraint documento_linea_cantidad_check;
alter table documento_linea
    add constraint ck_documento_linea_product_integrity check (
        origen_externo is not null or tipo_linea <> 'PRODUCT' or
        (producto_id is not null and promocion_id is null and promocion_version_id is null and cupon_promocional_id is null)),
    add constraint documento_linea_cantidad_check check (origen_externo is not null or cantidad <> 0),
    add constraint ck_documento_linea_historica check (origen_externo is null or (
        jsonb_typeof(origen_externo) = 'object' and origen_externo ?& array['migracion_id','sha256','fuente']
        and tipo_linea = 'PRODUCT' and promocion_id is null and promocion_version_id is null
        and cupon_promocional_id is null and documento_ajuste_id is null)),
    add constraint ck_documento_linea_precision_operativa check (origen_externo is not null or (
        base is not null and impuesto is not null and total is not null
        and regimen_impuesto is not null and impuestos_incluidos is not null
        and cantidad = round(cantidad,3) and abs(cantidad) < 1e16
        and precio_unitario = round(precio_unitario,3) and abs(precio_unitario) < 1e17
        and descuento = round(descuento,2) and abs(descuento) < 1e3
        and porcentaje_impuesto = round(porcentaje_impuesto,2) and abs(porcentaje_impuesto) < 1e3
        and base = round(base,2) and abs(base) < 1e17
        and impuesto = round(impuesto,2) and abs(impuesto) < 1e17
        and total = round(total,2) and abs(total) < 1e17));
alter table documento_relacion add column origen_externo jsonb;

create function exigir_contexto_importacion(p_id text, p_tienda uuid, p_empresa text) returns void
language plpgsql as $$
begin
    if to_regclass('pg_temp.migracion_origen') is null then
        raise exception 'MIGRATION_CONTEXT_REQUIRED';
    end if;
    perform 1 from pg_temp.migracion_origen
     where id::text = p_id and tienda_id = p_tienda and empresa_id::text = p_empresa and estado = 'INICIADA';
    if not found or not exists (select 1 from tienda
            where id = p_tienda and empresa_id::text = p_empresa and migracion_datos is null) then
        raise exception 'MIGRATION_CONTEXT_MISMATCH';
    end if;
end $$;

create function proteger_documento_historico() returns trigger language plpgsql as $$
begin
    if tg_op <> 'INSERT' and old.origen_externo is not null then
        raise exception 'HISTORICAL_DOCUMENT_IMMUTABLE';
    end if;
    if tg_op <> 'DELETE' and new.origen_externo is not null then
        if tg_op <> 'INSERT' then raise exception 'HISTORICAL_DOCUMENT_INSERT_ONLY'; end if;
        perform exigir_contexto_importacion(new.origen_externo ->> 'migracion_id',new.tienda_id,new.origen_externo ->> 'empresa_id');
        if (new.cliente_id is not null and not exists (select 1 from cliente where id = new.cliente_id and empresa_id::text = new.origen_externo ->> 'empresa_id'))
            or (new.proveedor_id is not null and not exists (select 1 from proveedor where id = new.proveedor_id and empresa_id::text = new.origen_externo ->> 'empresa_id')) then
            raise exception 'HISTORICAL_PARTY_TENANT_MISMATCH';
        end if;
    end if;
    if tg_op = 'DELETE' then return old; end if;
    return new;
end $$;
create trigger documento_historico_inmutable before insert or update or delete on documento
    for each row execute function proteger_documento_historico();

create function proteger_documento_apertura() returns trigger language plpgsql as $$
declare paid numeric; expected text;
begin
    if tg_op <> 'INSERT' and old.origen_apertura is not null then
        if tg_op = 'DELETE' then raise exception 'OPENING_DEBT_IMMUTABLE'; end if;
        if (to_jsonb(new) - 'estado' - 'version') is distinct from (to_jsonb(old) - 'estado' - 'version')
            or new.version <> old.version + 1 then raise exception 'OPENING_DEBT_IMMUTABLE'; end if;
        select coalesce(sum(importe),0) into paid from documento_pago where documento_id = old.id;
        expected := case when paid = 0 then 'PENDIENTE' when paid = old.total then 'PAGADO' else 'PARCIAL' end;
        if paid > old.total or new.estado <> expected then raise exception 'OPENING_DEBT_PAYMENT_STATE_MISMATCH'; end if;
    elsif tg_op <> 'DELETE' and new.origen_apertura is not null then
        if tg_op <> 'INSERT' or new.estado <> 'PENDIENTE' or new.version <> 0 then raise exception 'OPENING_DEBT_INSERT_ONLY'; end if;
        perform exigir_contexto_importacion(new.origen_apertura ->> 'migracion_id',new.tienda_id,new.origen_apertura ->> 'empresa_id');
        if (new.cliente_id is not null and not exists(select 1 from cliente where id = new.cliente_id and empresa_id::text = new.origen_apertura ->> 'empresa_id'))
            or (new.proveedor_id is not null and not exists(select 1 from proveedor where id = new.proveedor_id and empresa_id::text = new.origen_apertura ->> 'empresa_id')) then
            raise exception 'OPENING_DEBT_PARTY_TENANT_MISMATCH';
        end if;
    end if;
    if tg_op = 'DELETE' then return old; end if;
    return new;
end $$;
create trigger documento_apertura_inmutable before insert or update or delete on documento
    for each row execute function proteger_documento_apertura();

create function proteger_linea_historica() returns trigger language plpgsql as $$
declare parent documento;
begin
    if tg_op <> 'INSERT' and old.origen_externo is not null then raise exception 'HISTORICAL_LINE_IMMUTABLE'; end if;
    if tg_op = 'DELETE' then return old; end if;
    select * into parent from documento where id = new.documento_id;
    if (parent.origen_externo is null) <> (new.origen_externo is null) then raise exception 'HISTORICAL_LINE_PARENT_MISMATCH'; end if;
    if parent.origen_externo is not null then
        if tg_op <> 'INSERT' or new.origen_externo ->> 'migracion_id' is distinct from parent.origen_externo ->> 'migracion_id' then
            raise exception 'HISTORICAL_LINE_PARENT_MISMATCH';
        end if;
        perform exigir_contexto_importacion(parent.origen_externo ->> 'migracion_id',parent.tienda_id,parent.origen_externo ->> 'empresa_id');
        if new.producto_id is not null and not exists(select 1 from producto where id = new.producto_id and tienda_id = parent.tienda_id) then
            raise exception 'HISTORICAL_PRODUCT_TENANT_MISMATCH';
        end if;
    end if;
    if parent.origen_apertura is not null then raise exception 'OPENING_DEBT_HAS_NO_LINES'; end if;
    return new;
end $$;
create trigger documento_linea_historica_inmutable before insert or update or delete on documento_linea
    for each row execute function proteger_linea_historica();

create function proteger_relacion_historica() returns trigger language plpgsql as $$
declare target documento; source documento;
begin
    if tg_op <> 'INSERT' and old.origen_externo is not null then raise exception 'HISTORICAL_RELATION_IMMUTABLE'; end if;
    if tg_op = 'DELETE' then return old; end if;
    select * into target from documento where id = new.documento_id;
    select * into source from documento where id = new.origen_id;
    if target.origen_apertura is not null or source.origen_apertura is not null then raise exception 'OPENING_DEBT_NOT_TRANSFORMABLE'; end if;
    if target.origen_externo is not null or source.origen_externo is not null or new.origen_externo is not null then
        if tg_op <> 'INSERT' or target.origen_externo is null or source.origen_externo is null or new.origen_externo is null
            or target.tienda_id <> source.tienda_id
            or target.origen_externo ->> 'migracion_id' is distinct from source.origen_externo ->> 'migracion_id'
            or new.origen_externo ->> 'migracion_id' is distinct from target.origen_externo ->> 'migracion_id'
            or new.origen_externo ->> 'empresa_id' is distinct from target.origen_externo ->> 'empresa_id'
            or target.origen_externo ->> 'categoria' is distinct from source.origen_externo ->> 'categoria'
            or new.tipo <> 'FACTURA_DE' then raise exception 'HISTORICAL_RELATION_MISMATCH'; end if;
        perform exigir_contexto_importacion(target.origen_externo ->> 'migracion_id',target.tienda_id,target.origen_externo ->> 'empresa_id');
    end if;
    return new;
end $$;
create trigger documento_relacion_historica_inmutable before insert or update or delete on documento_relacion
    for each row execute function proteger_relacion_historica();

create function rechazar_efecto_documento_importado() returns trigger language plpgsql as $$
begin
    if exists(select 1 from documento where id = new.documento_id
        and (origen_externo is not null or origen_apertura is not null)) then
        raise exception 'IMPORTED_DOCUMENT_NOT_OPERATIONAL';
    end if;
    return new;
end $$;
create trigger registro_fiscal_rechazar_importado before insert or update on registro_fiscal
    for each row execute function rechazar_efecto_documento_importado();
create trigger movimiento_stock_rechazar_importado before insert or update on movimiento_stock
    for each row execute function rechazar_efecto_documento_importado();
create trigger documento_ajuste_rechazar_importado before insert or update on documento_ajuste
    for each row execute function rechazar_efecto_documento_importado();

create function proteger_pago_historico() returns trigger language plpgsql as $$
declare parent documento; paid numeric;
begin
    if tg_op = 'DELETE' then
        if exists(select 1 from documento where id = old.documento_id and (origen_externo is not null or origen_apertura is not null)) then
            raise exception 'IMPORTED_DOCUMENT_PAYMENT_IMMUTABLE';
        end if;
        return old;
    end if;
    if tg_op = 'UPDATE' and tg_table_name = 'documento_pago'
        and exists(select 1 from documento where id = old.documento_id and (origen_externo is not null or origen_apertura is not null)) then
        raise exception 'IMPORTED_DOCUMENT_PAYMENT_IMMUTABLE';
    end if;
    if exists(select 1 from documento where id = new.documento_id and origen_externo is not null) then
        raise exception 'HISTORICAL_DOCUMENT_NOT_PAYABLE';
    end if;
    if tg_table_name = 'documento_pago' then
        select * into parent from documento where id = new.documento_id for update;
        if parent.origen_apertura is not null then
            if tg_op <> 'INSERT' then raise exception 'OPENING_DEBT_PAYMENT_IMMUTABLE'; end if;
            if not exists(select 1 from tienda where id = parent.tienda_id
                and migracion_datos ->> 'estado' = 'COMPLETADA'
                and migracion_datos ->> 'id' = parent.origen_apertura ->> 'migracion_id') then
                raise exception 'OPENING_DEBT_NOT_PAYABLE_DURING_IMPORT';
            end if;
            select coalesce(sum(importe),0) into paid from documento_pago where documento_id = parent.id;
            if new.importe <= 0 or paid + new.importe > parent.total then raise exception 'OPENING_DEBT_PAYMENT_EXCEEDS_BALANCE'; end if;
        end if;
    end if;
    return new;
end $$;
create trigger documento_pago_rechazar_historico before insert or update or delete on documento_pago
    for each row execute function proteger_pago_historico();
create trigger movimiento_caja_rechazar_historico before insert or update on movimiento_caja
    for each row execute function proteger_pago_historico();
create trigger pos_cash_checkout_rechazar_historico before insert or update on pos_cash_checkout
    for each row execute function proteger_pago_historico();
create trigger pos_card_checkout_rechazar_historico before insert or update on pos_card_checkout
    for each row execute function proteger_pago_historico();

create function proteger_manifest_migracion() returns trigger language plpgsql as $$
begin
    if old.migracion_datos is not null and new.migracion_datos is distinct from old.migracion_datos then
        raise exception 'MIGRATION_MANIFEST_IMMUTABLE';
    end if;
    if old.migracion_datos is null and new.migracion_datos is not null then
        perform exigir_contexto_importacion(new.migracion_datos ->> 'id',new.id,new.empresa_id::text);
        if exists(select 1 from documento d where d.tienda_id = new.id and d.estado = 'HISTORICO'
            and (d.origen_externo ->> 'migracion_id' is distinct from new.migracion_datos ->> 'id'
                or (d.origen_externo ->> 'incluir_en_agregados')::boolean is distinct from
                    (d.origen_externo ->> 'categoria' = 'VENTA'
                        and d.tipo in ('TICKET','FACTURA_VENTA')
                        and not (d.origen_externo ->> 'anulado')::boolean
                        and not exists(select 1 from documento_relacion r join documento source on source.id = r.origen_id
                            where r.documento_id = d.id and r.tipo = 'FACTURA_DE' and source.tipo = 'TICKET')))) then
            raise exception 'HISTORICAL_TOTALS_RECONCILIATION_FAILED';
        end if;
    end if;
    return new;
end $$;
create trigger tienda_manifest_migracion_inmutable before update on tienda
    for each row execute function proteger_manifest_migracion();
