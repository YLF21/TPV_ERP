-- A master can be saved before fiscal data is available. Preserve UUIDs, codes and central claims.
alter table cliente alter column tipo_documento drop not null;
alter table cliente alter column numero_documento drop not null;
alter table proveedor alter column tipo_documento drop not null;
alter table proveedor alter column numero_documento drop not null;

update cliente set tipo_documento = null, numero_documento = null
where customer_document_key(numero_documento) = '';
update proveedor set tipo_documento = null, numero_documento = null
where customer_document_key(numero_documento) = '';

-- Several customers without a number are distinct identities; informed keys remain unique.
drop index ux_cliente_documento_empresa;
create unique index ux_cliente_documento_empresa on cliente
    (empresa_id, customer_document_key(numero_documento))
    where numero_documento is not null;
alter table cliente add constraint ck_cliente_optional_document
    check ((numero_documento is null and tipo_documento is null)
        or (numero_documento is not null and customer_document_key(numero_documento) <> ''));
alter table proveedor add constraint ck_proveedor_optional_document
    check ((numero_documento is null and tipo_documento is null)
        or (numero_documento is not null and customer_document_key(numero_documento) <> ''));

-- Registration no longer depends on a tax number. Unknown outcomes retain durable cancellation intents.
alter table customer_identity_operation alter column document_type drop not null;
alter table customer_identity_operation alter column document_number drop not null;

create table customer_identity_queue (
    customer_id uuid primary key references cliente(id) on delete cascade,
    company_id uuid not null references empresa(id),
    store_id uuid not null references tienda(id),
    next_attempt_at timestamptz not null default now(),
    last_error varchar(80)
);
create index ix_customer_identity_queue_due on customer_identity_queue(next_attempt_at);
