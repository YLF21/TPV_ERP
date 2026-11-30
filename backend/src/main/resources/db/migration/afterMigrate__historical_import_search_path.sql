-- V308 is already installed in import laboratories: do not change its checksum.
-- Run also when migrate has no pending versions (including installations at V309).
-- The schema is Flyway's active default schema, not a caller-controlled table path.
do $$
declare
    migration_schema text := pg_catalog.current_schema();
    function_name text;
    function_signature text;
    expected_path text;
begin
    -- Targets <= V307 do not contain this V308-only function. Do not mark a
    -- repeatable migration as applied before the functions it repairs exist.
    if pg_catalog.to_regprocedure(pg_catalog.format(
        '%I.exigir_contexto_importacion(text,uuid,text)', migration_schema)) is null then
        return;
    end if;

    expected_path := pg_catalog.format('pg_catalog, %I, pg_temp', migration_schema);
    foreach function_name in array array[
        'exigir_contexto_importacion',
        'validar_identificador_producto_cruzado',
        'proteger_documento_historico',
        'proteger_documento_apertura',
        'proteger_linea_historica',
        'proteger_relacion_historica',
        'rechazar_efecto_documento_importado',
        'proteger_pago_historico',
        'proteger_manifest_migracion'
    ] loop
        function_signature := pg_catalog.format('%I.%I(%s)', migration_schema, function_name,
            case when function_name = 'exigir_contexto_importacion' then 'text,uuid,text' else '' end);
        -- Avoid catalog writes on subsequent starts, and retain every unrelated
        -- function option (ALTER ... SET only replaces this one setting).
        if not coalesce((select p.proconfig @> array['search_path=' || expected_path]
            from pg_catalog.pg_proc p
            where p.oid = pg_catalog.to_regprocedure(function_signature)), false) then
            execute pg_catalog.format('alter function %s set search_path to %s', function_signature, expected_path);
        end if;
    end loop;
    -- pg_temp must be explicit and last, otherwise temporary tables/types take
    -- precedence. exigir_contexto_importacion still explicitly uses pg_temp.migracion_origen.
end $$;
