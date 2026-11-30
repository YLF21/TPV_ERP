-- Local operational supplier address book. Existing scalar fields remain the default address.
alter table proveedor add column addresses_json jsonb not null default '[]'::jsonb;

create function proveedor_sync_legacy_address() returns trigger language plpgsql as $$
declare entry_id text;
begin
    if tg_op = 'UPDATE' then
        if new.addresses_json is distinct from old.addresses_json then return new; end if;
    end if;
    if tg_op = 'INSERT' and new.addresses_json <> '[]'::jsonb then return new; end if;
    entry_id := coalesce(new.addresses_json->0->>'id', new.id::text);
    new.addresses_json := jsonb_build_array(jsonb_build_object(
        'id', entry_id, 'address', jsonb_build_object('address',new.direccion,'postalCode',new.codigo_postal,
            'city',new.poblacion,'province',new.provincia,'country',new.pais),
        'phone',new.telefono,'email',new.email,'notes',new.observaciones)) || (new.addresses_json - 0);
    return new;
end; $$;
create trigger trg_proveedor_address_book before insert or update of direccion,codigo_postal,poblacion,provincia,pais,telefono,email,observaciones
    on proveedor for each row execute function proveedor_sync_legacy_address();
update proveedor set direccion=direccion;
alter table proveedor add constraint ck_proveedor_address_book
    check (jsonb_typeof(addresses_json)='array' and jsonb_array_length(addresses_json) between 1 and 50);
