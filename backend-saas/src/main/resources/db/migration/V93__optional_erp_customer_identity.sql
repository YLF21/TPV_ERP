-- Only retail customer master data; subscriber/company fiscal identities are unchanged.
alter table saas_customer_identity_operation drop constraint ck_saas_customer_identity_operation_reservation;
alter table saas_customer_identity_operation add constraint ck_saas_customer_identity_operation_reservation
    check (status = 'CANCELLED' or (customer_id is not null and revision is not null
        and request_hash is not null and client_code is not null and prepared_profile_hash is not null));

create or replace function saas_guard_customer_document_identity() returns trigger
language plpgsql as $$
declare
    new_key text;
    old_key text;
    claim_owner uuid;
    material_change boolean;
begin
    -- Same lock order as reservation/finalization and existing master plan limit.
    perform pg_advisory_xact_lock(hashtextextended(coalesce(new.company_id, old.company_id)::text, 0));
    if tg_op = 'DELETE' then
        if exists (select 1 from saas_customer_identity_operation
                   where customer_id = old.id and status = 'RESERVED') then
            raise exception 'CUSTOMER_IDENTITY_CONFLICT' using errcode = '23514';
        end if;
        delete from saas_customer_document_claim where company_id = old.company_id and customer_id = old.id;
        delete from saas_customer_code_claim where company_id = old.company_id and customer_id = old.id;
        return old;
    end if;
    new_key := saas_customer_document_key(new.tax_id);
    if tg_op = 'UPDATE' then
        old_key := saas_customer_document_key(old.tax_id);
        if new.company_id <> old.company_id or new.id <> old.id then
            raise exception 'CUSTOMER_IDENTITY_CONFLICT' using errcode = '23514';
        end if;
        material_change := row(new.code, new.name, new.tax_id, new.document_type, new.phone, new.email, new.address_json, new.active)
                is distinct from row(old.code, old.name, old.tax_id, old.document_type, old.phone, old.email, old.address_json, old.active);
        if material_change and exists (select 1 from saas_customer_identity_operation
                            where customer_id = old.id and status = 'RESERVED') then
            raise exception 'CUSTOMER_IDENTITY_CONFLICT' using errcode = '23514';
        end if;
        if material_change then
            -- Finalization writes the whole prepared profile, so optimistic
            -- concurrency must include central CSV/profile edits, not just NIF.
            new.identity_revision := old.identity_revision + 1;
        else
            -- Explicit changes to revision are only made by a finalized operation.
            if new.identity_revision <> old.identity_revision and not exists (
                select 1 from saas_customer_identity_operation
                where customer_id = new.id and status = 'COMMITTED' and revision = new.identity_revision
                  and coalesce(document_number, '') = new_key and document_type is not distinct from new.document_type
            ) then
                raise exception 'CUSTOMER_IDENTITY_CONFLICT' using errcode = '23514';
            end if;
        end if;

    end if;
    if new_key <> '' then
        insert into saas_customer_document_claim(company_id, document_number, customer_id)
        values (new.company_id, new_key, new.id) on conflict do nothing;
        select customer_id into claim_owner from saas_customer_document_claim
        where company_id = new.company_id and document_number = new_key;
        if claim_owner <> new.id then
            raise exception 'CUSTOMER_DOCUMENT_DUPLICATE' using errcode = '23505';
        end if;
    end if;
    insert into saas_customer_code_claim(company_id, code, customer_id)
    values (new.company_id, new.code, new.id) on conflict do nothing;
    select customer_id into claim_owner from saas_customer_code_claim
    where company_id = new.company_id and code = new.code;
    if claim_owner <> new.id then
        raise exception 'CUSTOMER_IDENTITY_CONFLICT' using errcode = '23505';
    end if;
    if tg_op = 'UPDATE' and old_key is distinct from new_key then
        delete from saas_customer_document_claim
        where company_id = old.company_id and customer_id = old.id and document_number = old_key;
    end if;
    if tg_op = 'UPDATE' and old.code is distinct from new.code then
        delete from saas_customer_code_claim
        where company_id = old.company_id and customer_id = old.id and code = old.code;
    end if;
    return new;
end;
$$;

update saas_erp_customer set tax_id = null, document_type = null
where saas_customer_document_key(tax_id) = '' and (tax_id is not null or document_type is not null);
alter table saas_erp_customer add constraint ck_saas_customer_optional_document
    check ((tax_id is null and document_type is null)
        or (tax_id is not null and saas_customer_document_key(tax_id) <> ''));

-- Portal-created customers have their own namespace; local store codes and explicit imports stay intact.
create table saas_customer_code_counter (
    company_id uuid primary key references saas_company(id),
    last_value bigint not null check (last_value > 0)
);
create function next_saas_customer_code(target_company uuid) returns text
language plpgsql as $$
declare
    sequence_value bigint;
    candidate text;
begin
    -- Same lock as identity reservations and master writes: a pending reservation also owns its code.
    perform pg_advisory_xact_lock(hashtextextended(target_company::text, 0));
    loop
        insert into saas_customer_code_counter(company_id, last_value) values (target_company, 1)
        on conflict (company_id) do update set last_value = saas_customer_code_counter.last_value + 1
        returning last_value into sequence_value;
        candidate := 'C-CENTRAL-' || lpad(sequence_value::text, greatest(6, length(sequence_value::text)), '0');
        if not exists (select 1 from saas_customer_code_claim where company_id = target_company and code = candidate)
           and not exists (select 1 from saas_erp_customer where company_id = target_company and code = candidate) then
            return candidate;
        end if;
    end loop;
end;
$$;
