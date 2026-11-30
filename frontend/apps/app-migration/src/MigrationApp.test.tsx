// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MigrationApp } from "./MigrationApp";
import type { MigrationBridge, MigrationSource } from "./types";

const hash = "A".repeat(64);
const plan = { version: 1 as const, sourceSha256: hash, rules: [] };
const source: MigrationSource = { sessionId: "test", sourceSha256: hash, sourceBytes: 100, tableCount: 1, totalRows: 1,
  tables: [{ name: "articulo", category: "MASTER", destination: "MASTER", status: "AVAILABLE", rowCount: 1, columns: [{ name: "ArticuloID", masked: false }, { name: "CodigoBarra", masked: false }] }] };
const command = vi.fn(async (name: string) => {
  if (name === "RESOLUTIONS") return { format: "MIGRACION_DATOS_RESOLUCION_V1", sourceSha256: hash, generatedAt: "2026-01-01T00:00:00Z", sensitive: true, parties: [], productIdentifiers: [], vouchers: [] };
  if (name === "ROWS") return { table: "articulo", page: 0, size: 50, total: 1, columns: source.tables[0].columns,
    rows: [{ sourceRowId: "articulo:1", source: { ArticuloID: "001", CodigoBarra: "000111" }, result: { ArticuloID: "001", CodigoBarra: "000111" }, changes: [], issues: [] }] };
  return { accepted: true, ready: true, validationBlocking: 0, pendingResolutions: 0, sourceSha256: hash, planSha256: hash, counts: { rows: 1, changed: 0, blocked: 0, warnings: 0 }, issues: [], loyaltyTotal: "0.00" };
});
beforeEach(() => {
  vi.clearAllMocks();
  window.migration = { openSource: vi.fn().mockResolvedValue(source), command: command as MigrationBridge["command"],
    loadPlan: vi.fn().mockResolvedValue(null), savePlan: vi.fn().mockResolvedValue(true), confirmDiscard: vi.fn().mockResolvedValue(true),
    setDirty: vi.fn(), setLocale: vi.fn(), checkTarget: vi.fn(), prepareTarget: vi.fn(), importPrepared: vi.fn(), cancelPrepared: vi.fn(),
    recoverReceipt: vi.fn(), recoveryContext: vi.fn().mockResolvedValue(null), saveReceipt: vi.fn() };
});
afterEach(() => { cleanup(); delete window.migration; });

describe("migration desktop screen", () => {
  it("offers an unsealed simulation preview with a pending party and never sends a partial resolution", async () => {
    const partial = { format: "MIGRACION_DATOS_RESOLUCION_V1", sourceSha256: hash, generatedAt: "now", sensitive: true,
      parties: [{ token: "party", kind: "CUSTOMER", sourceId: "C1", displayName: "One", currentDocumentNumber: null,
        resolvedDocumentType: null, resolvedDocumentNumber: null }], productIdentifiers: [{ token: "p", identifier: "BAR", selectedOwnerSourceId: null,
        candidates: [{ sourceId: "P1", displayName: "One" }, { sourceId: "P2", displayName: "Two" }] }],
      vouchers: [{ token: "v", currentLocalizer: "V", retainedSourceId: null, candidates: [
        { sourceId: "V1", amount: "1.00", date: null, originType: null, originId: null, replacementLocalizer: null },
        { sourceId: "V2", amount: "2.00", date: null, originType: null, originId: null, replacementLocalizer: null }] }] };
    window.migration!.command = vi.fn(async (name: string) => name === "RESOLUTIONS" ? partial : command(name)) as MigrationBridge["command"];
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.click(screen.getAllByRole("button", { name: "Simulación" })[0]);
    fireEvent.click(screen.getByRole("button", { name: "Simular migración" }));
    await screen.findByText(/Vista previa: hay decisiones/);
    expect(window.migration!.command).toHaveBeenCalledWith("SIMULATE", { plan });
    expect(screen.queryByText("Simulación sin bloqueos")).toBeNull();
  });
  it("does not treat shared voucher locators as pending decisions", async () => {
    const template = { ...await command("RESOLUTIONS"), vouchers: [{ token:"v", currentLocalizer:"same", retainedSourceId:null,
      candidates:["0001","0002"].map(sourceId => ({sourceId, amount:"7.00",date:null,originType:null,originId:null,replacementLocalizer:null})) }] };
    window.migration!.command = vi.fn(async (name: string) => name === "RESOLUTIONS" ? template : command(name)) as MigrationBridge["command"];
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", {name:"Abrir copia"})[0]); await screen.findByText("000111");
    fireEvent.click(screen.getAllByRole("button", {name:"Simulación"})[0]); fireEvent.click(screen.getByRole("button", {name:"Simular migración"}));
    await waitFor(() => expect(window.migration!.command).toHaveBeenCalledWith("SIMULATE", {plan, resolution:template}));
    expect(screen.queryByText(/Vista previa: hay decisiones/)).toBeNull();
  });
  it("requires confirmation to replace old voucher assignments, never revives obsolete party conflicts", async () => {
    const previous = { format: "MIGRACION_DATOS_RESOLUCION_V1", sourceSha256: hash, generatedAt: "old", sensitive: true,
      parties: [{ token: "old-party", kind: "CUSTOMER", sourceId: "1", displayName: "Synthetic Test", currentDocumentNumber: "X001",
        resolvedDocumentType: "CIF", resolvedDocumentNumber: "X001" }],
      productIdentifiers: [{ token: "product-token", identifier: "CODE", selectedOwnerSourceId: "p1",
        candidates: [{ sourceId: "p1", displayName: "Product One" }, { sourceId: "p2", displayName: "Product Two" }] }],
      vouchers: [{ token: "voucher-token", currentLocalizer: "V-1", retainedSourceId: "v1", candidates: [
        { sourceId: "v1", amount: "5.00", date: null, originType: null, originId: null, replacementLocalizer: null },
        { sourceId: "v2", amount: "7.00", date: null, originType: null, originId: null, replacementLocalizer: "V-2" }] }] };
    const template = { ...previous, generatedAt: "new", parties: [],
      productIdentifiers: previous.productIdentifiers.map(item => ({ ...item, selectedOwnerSourceId: null })),
      vouchers: previous.vouchers.map(item => ({ ...item, retainedSourceId: null,
        candidates: item.candidates.map(candidate => ({ ...candidate, replacementLocalizer: null })) })) };
    vi.spyOn(window, "confirm").mockReturnValueOnce(false).mockReturnValueOnce(true);
    window.migration!.loadPlan = vi.fn().mockResolvedValue({ format: "MIGRACION_DATOS_PLAN_V1", plan, resolution: previous });
    window.migration!.command = vi.fn(async (name: string) => name === "RESOLUTIONS" ? template : command(name)) as MigrationBridge["command"];
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.click(screen.getByRole("button", { name: "Abrir plan" }));
    await waitFor(() => expect(window.confirm).toHaveBeenCalledTimes(1));
    expect(window.migration!.savePlan).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Abrir plan" }));
    await waitFor(() => expect(window.confirm).toHaveBeenCalledTimes(2));
    fireEvent.click(screen.getByRole("button", { name: "Guardar plan como…" }));
    await waitFor(() => expect(window.migration!.savePlan).toHaveBeenCalledWith(expect.objectContaining({ resolution: expect.objectContaining({
      parties: [], productIdentifiers: [expect.objectContaining({ selectedOwnerSourceId: null })],
      vouchers: [expect.objectContaining({ retainedSourceId: null, candidates: expect.arrayContaining([
        expect.objectContaining({ sourceId: "v2", replacementLocalizer: null })]) })],
    }) })));
    expect(screen.getByText(/Se han descartado esas elecciones en memoria/)).toBeTruthy();
  });
  it("saves confirmed party decisions in the plan and restores them when reopened", async () => {
    const partyCase = { id: "synthetic-case", role: "cliente", reasons: ["MISSING_DOCUMENT"], resolved: false,
      members: [{ rowId: "cliente:01", sourceId: "1", legalName: "Synthetic Test", documentType: "CIF",
        documentNumber: "X001", addresses: ["Sample Street"], documentCount: 2 }] };
    window.migration!.command = vi.fn(async (name: string, args?: Record<string, unknown>) => name === "PARTY_REVIEW"
      ? { cases: [{ ...partyCase, resolved: Boolean((args?.plan as { partyReviews?: unknown[] }).partyReviews?.length) }], total: 1, page: 0, size: 50, hasMore: false }
      : command(name)) as MigrationBridge["command"];
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.click(screen.getAllByRole("button", { name: "Incidencias" })[0]);
    await screen.findByText("Sample Street");
    fireEvent.change(screen.getByLabelText("Razón social"), { target: { value: "Synthetic Edited" } });
    await waitFor(() => expect(window.migration!.setDirty).toHaveBeenCalledWith(true));
    fireEvent.click(screen.getByRole("button", { name: "Revisar cambios" }));
    fireEvent.click(screen.getByRole("button", { name: "Validar y confirmar caso" }));
    await screen.findByText(/pendiente de guardar en archivo/);
    vi.mocked(window.migration!.savePlan).mockResolvedValueOnce(false);
    fireEvent.click(screen.getByRole("button", { name: "Guardar plan" }));
    await waitFor(() => expect(window.migration!.savePlan).toHaveBeenCalledTimes(1));
    expect(screen.getByText(/pendiente de guardar en archivo/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Guardar plan" }));
    await waitFor(() => expect(window.migration!.savePlan).toHaveBeenCalledWith(expect.objectContaining({
      plan: expect.objectContaining({ partyReviews: [expect.objectContaining({ members: ["cliente:01"], primary: "cliente:01" })] }),
    })));
    await screen.findByText(/Caso guardado en el archivo del plan/);
    const saved = vi.mocked(window.migration!.savePlan).mock.calls[0][0];
    window.migration!.loadPlan = vi.fn().mockResolvedValue(saved);
    fireEvent.click(screen.getByRole("button", { name: "Abrir plan" }));
    await waitFor(() => expect(window.migration!.command).toHaveBeenCalledWith("PARTY_REVIEW", expect.objectContaining({ plan: saved.plan })));
    expect((await screen.findByLabelText("Razón social") as HTMLInputElement).value).toBe("Synthetic Edited");
  });
  it("can look up an interrupted run from the start screen without reopening the backup or importing",async()=>{
    const scope={companyId:"a",storeId:"b",sourceSha256:hash};
    window.migration!.recoveryContext=vi.fn().mockResolvedValue(scope);
    window.migration!.recoverReceipt=vi.fn().mockResolvedValue({status:"NOT_FOUND",retryAllowed:false});
    render(<MigrationApp/>);
    fireEvent.click(await screen.findByRole("button",{name:/Consultar comprobante/}));
    expect(await screen.findByText(/no acredita una reversión/i)).toBeTruthy();
    expect(window.migration!.openSource).not.toHaveBeenCalled();
    expect(window.migration!.importPrepared).not.toHaveBeenCalled();
    expect(window.migration!.recoverReceipt).toHaveBeenCalledWith(scope);
  });
  it("loads real session rows through the bridge and delegates search to the engine", async () => {
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.change(screen.getByLabelText("Buscar en la tabla"), { target: { value: "000111" } });
    fireEvent.click(screen.getByRole("button", { name: "Buscar" }));
    await waitFor(() => expect(command).toHaveBeenCalledWith("ROWS", expect.objectContaining({ query: "000111", page: 0 })));
  });
  it("does not generate demo content without the desktop bridge", () => {
    delete window.migration;
    render(<MigrationApp />);
    expect(screen.getByText(/desde la herramienta de escritorio/)).toBeTruthy();
    expect((screen.getAllByRole("button", { name: "Abrir copia" })[0] as HTMLButtonElement).disabled).toBe(true);
  });
  it("explains explicit exclusions without opening rows or reporting them as issues", async () => {
    window.migration!.openSource = vi.fn().mockResolvedValue({ ...source, tableCount: 3,
      tables: [...source.tables,
        { name: "ticketcobro", category: "EXCLUDED", destination: "EXCLUDED", status: "EXCLUDED", rowCount: 0,
          rowCountKnown: false, exclusionReason: "SEPARATE_TICKET_PAYMENT", columns: [] },
        { name: "stockextra", category: "EXCLUDED", destination: "EXCLUDED", status: "EXCLUDED", rowCount: 0,
          rowCountKnown: false, exclusionReason: "AUXILIARY_STOCK", columns: [] }] });
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.click(screen.getByRole("button", { name: /ticketcobro/ }));
    expect(screen.getByText(/Cobros separados de tickets/)).toBeTruthy();
    expect(screen.getByText(/no genera una incidencia de simulación/)).toBeTruthy();
    expect(command).not.toHaveBeenCalledWith("ROWS", expect.objectContaining({ table: "ticketcobro" }));
    fireEvent.click(screen.getByRole("button", { name: /stockextra/ }));
    expect(screen.getByText(/Revise cualquier diferencia de cantidades/)).toBeTruthy();
    expect(command).not.toHaveBeenCalledWith("ROWS", expect.objectContaining({ table: "stockextra" }));
  });
  it("shows every source column, protects credentials and persists attribute assignments in the real plan", async () => {
    const fields = Array.from({ length: 14 }, (_, i) => `Field${i + 1}`);
    const columns = [...fields.map(name => ({ name, masked: false, mappingAllowed: true })),
      { name: "Password", masked: true, mappingAllowed: false }];
    const data = Object.fromEntries([...fields.map(name => [name, `Value-${name}`]), ["Password", "private-credential"]]);
    const extended: MigrationSource = { ...source, tables: [{ ...source.tables[0], columns,
      mappingTargets: [{ field: "targetName", label: "targetName", valueType: "TEXT", required: true, defaultSourceFields: [] }] }] };
    window.migration!.openSource = vi.fn().mockResolvedValue(extended);
    const mappedCommand = vi.fn(async (name: string, args?: Record<string, unknown>) => name === "ROWS"
      ? { table: "articulo", page: 0, size: 50, total: 1, columns,
          rows: [{ sourceRowId: "articulo:1", source: data, result: data, changes: [], issues: [] }] }
      : command(name));
    window.migration!.command = mappedCommand as MigrationBridge["command"];
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("Value-Field14");
    for (const field of fields) expect(screen.getByRole("combobox", { name: `Atributo en el ERP: ${field}` })).toBeTruthy();
    expect(screen.queryByText("private-credential")).toBeNull();
    expect(screen.queryByRole("combobox", { name: "Atributo en el ERP: Password" })).toBeNull();
    fireEvent.change(screen.getByRole("combobox", { name: "Atributo en el ERP: Field14" }), { target: { value: "targetName" } });
    await waitFor(() => expect(mappedCommand).toHaveBeenCalledWith("ROWS", expect.objectContaining({
      plan: expect.objectContaining({ rules: [expect.objectContaining({ type: "COLUMN_MAPPING", sourceField: "Field14", targetField: "targetName" })] })
    })));
    fireEvent.click(screen.getByRole("button", { name: "Guardar plan como…" }));
    await waitFor(() => expect(window.migration!.savePlan).toHaveBeenCalledWith(expect.objectContaining({
      plan: expect.objectContaining({ rules: [expect.objectContaining({ sourceField: "Field14", targetField: "targetName" })] })
    })));
  });
  it("rejects a loaded plan from a different backup", async () => {
    window.migration!.loadPlan = vi.fn().mockResolvedValue({ format: "MIGRACION_DATOS_PLAN_V1", plan: { version: 1, sourceSha256: "B".repeat(64), rules: [] }, resolution: null });
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.click(screen.getByRole("button", { name: "Abrir plan" }));
    expect(await screen.findByText("Este plan pertenece a otra copia. Abra la copia correspondiente.")).toBeTruthy();
  });
  it("preserves a technician party-omission profile and shows aggregate simulation counts without PII", async () => {
    const sourceOnlyParties = { cliente: [2, 5], proveedor: [3] };
    window.migration!.loadPlan = vi.fn().mockResolvedValue({ format: "MIGRACION_DATOS_PLAN_V1",
      plan: { version: 1, sourceSha256: hash, rules: [], sourceOnlyParties }, resolution: null });
    window.migration!.command = vi.fn(async (name: string) => name === "SIMULATE" ? {
      ...await command(name), sourceOnlyParties: { status: "SOLO_ORIGEN", customers: 2, suppliers: 1, productSupplierLinks: 4 },
    } : command(name)) as MigrationBridge["command"];
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.click(screen.getByRole("button", { name: "Abrir plan" }));
    await waitFor(() => expect(window.migration!.command).toHaveBeenCalledWith("RESOLUTIONS", { plan: expect.objectContaining({ sourceOnlyParties }) }));
    fireEvent.click(screen.getByText(/Cobertura de la copia/));
    expect(await screen.findByText(/Omisiones de terceros del perfil técnico/)).toBeTruthy();
    expect(screen.getByText(/esta pantalla no la modifica/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Guardar plan como…" }));
    await waitFor(() => expect(window.migration!.savePlan).toHaveBeenCalledWith(expect.objectContaining({ plan: expect.objectContaining({ sourceOnlyParties }) })));
    fireEvent.click(screen.getByRole("button", { name: "Simulación" }));
    fireEvent.click(screen.getByRole("button", { name: "Simular migración" }));
    expect(await screen.findByText(/Omisiones de terceros validadas/)).toBeTruthy();
    expect(screen.getByText("Vínculos producto-proveedor omitidos")).toBeTruthy();
    expect(screen.queryByText(/PRIVATE_PERSON/)).toBeNull();
  });
  it("passes the active loaded plan when retrying missing resolutions manually", async () => {
    const loadedPlan = { version: 1 as const, sourceSha256: hash, rules: [], sourceOnlyParties: { cliente: [7], proveedor: [4] } };
    window.migration!.loadPlan = vi.fn().mockResolvedValue({ format: "MIGRACION_DATOS_PLAN_V1", plan: loadedPlan, resolution: null });
    const focusedCommand = vi.fn(async (name: string) => name === "RESOLUTIONS" ? null : command(name));
    window.migration!.command = focusedCommand as MigrationBridge["command"];
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.click(screen.getByRole("button", { name: "Abrir plan" }));
    await waitFor(() => expect(focusedCommand).toHaveBeenCalledWith("RESOLUTIONS", { plan: loadedPlan }));
    fireEvent.click(screen.getAllByRole("button", { name: "Incidencias" })[0]);
    const retry = await screen.findAllByRole("button", { name: "Incidencias" });
    fireEvent.click(retry[retry.length - 1]);
    await waitFor(() => expect(focusedCommand.mock.calls.filter(([name]) => name === "RESOLUTIONS").at(-1)).toEqual(["RESOLUTIONS", { plan: loadedPlan }]));
  });
  it("authorizes source-only tables per backup with visible counts, preserves loaded choices and omits them from templates", async () => {
    const extraTables = [
      { name: "country", category: "OTHER", destination: "REVIEW", status: "AVAILABLE", rowCount: 4, columns: [] },
      { name: "documentono", category: "OTHER", destination: "REVIEW", status: "AVAILABLE", rowCount: 2, columns: [] },
      { name: "hanzipinyin", category: "OTHER", destination: "REVIEW", status: "AVAILABLE", rowCount: 0, columns: [] },
      { name: "informeespecial", category: "OTHER", destination: "REVIEW", status: "AVAILABLE", rowCount: 3, columns: [] },
      { name: "inventariodocstock", category: "OTHER", destination: "REVIEW", status: "AVAILABLE", rowCount: 7, columns: [] },
      { name: "tablapropiedad", category: "OTHER", destination: "REVIEW", status: "AVAILABLE", rowCount: 1, columns: [] },
    ] as MigrationSource["tables"];
    window.migration!.openSource = vi.fn().mockResolvedValue({ ...source, tableCount: 7, tables: [...source.tables, ...extraTables] });
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.click(screen.getByText(/Cobertura de la copia/));
    const country = await screen.findByRole("checkbox", { name: /Autorizo conservar solo en esta copia country · 4 Registros/ }) as HTMLInputElement;
    expect(country.checked).toBe(false);
    expect(screen.getByRole("checkbox", { name: /tablapropiedad · 1 Registros/ })).toBeTruthy();
    expect(screen.getByText(/la autorización se guarda en este plan, nunca en la plantilla reutilizable/)).toBeTruthy();
    fireEvent.click(country);
    expect(country.checked).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "Guardar plan como…" }));
    await waitFor(() => expect(window.migration!.savePlan).toHaveBeenCalledWith(expect.objectContaining({
      plan: expect.objectContaining({ sourceOnlyTables: ["country"] })
    })));
    window.migration!.loadPlan = vi.fn().mockResolvedValue({ format: "MIGRACION_DATOS_PLAN_V1",
      plan: { version: 1, sourceSha256: hash, rules: [], sourceOnlyTables: ["documentono"] }, resolution: null });
    fireEvent.click(screen.getByRole("button", { name: "Abrir plan" }));
    await waitFor(() => expect(country.checked).toBe(false));
    expect((screen.getByRole("checkbox", { name: /documentono · 2 Registros/ }) as HTMLInputElement).checked).toBe(true);
    fireEvent.change(screen.getByLabelText("Idioma"), { target: { value: "en" } });
    expect(screen.getByText(/Select each table only after reviewing this backup/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Language"), { target: { value: "zh" } });
    expect(screen.getByText(/授权仅保存在当前方案中/)).toBeTruthy();
    window.migration!.command = vi.fn(async name => name === "SIMULATE" ? {
      accepted: true, ready: true, validationBlocking: 0, pendingResolutions: 0, sourceSha256: hash, planSha256: hash,
      counts: { rows: 7, changed: 0, blocked: 0, warnings: 2 }, loyaltyTotal: "0.00",
      issues: [{ code: "SOLO_ORIGEN_DOCUMENTONO", count: 2, severity: "WARNING" }],
    } : command(name)) as MigrationBridge["command"];
    fireEvent.click(screen.getByRole("button", { name: "模拟验证" }));
    fireEvent.click(screen.getByRole("button", { name: "模拟迁移" }));
    expect(await screen.findByText(/这些记录仅保留在源备份中/)).toBeTruthy();
  });
  it("previews portable columns before applying and invalidates the previous simulation",async()=>{
    const c={name:"NombreES",masked:false,mappingAllowed:true};
    window.migration!.openSource=vi.fn().mockResolvedValue({...source, sourceSchemaVersion:"3.30",tables:[{...source.tables[0],columns:[c],
      mappingTargets:[{field:"targetName",label:"targetName",valueType:"TEXT",defaultSourceFields:[],required:true}]}]});
    window.migration!.loadTemplate=vi.fn().mockResolvedValue({format:"MIGRACION_DATOS_COLUMNAS_V1",schemaVersion:"3.30",columns:[
      {table:"articulo",sourceField:"NombreES",targetField:"targetName"},{table:"desconocida",sourceField:"Nombre",targetField:"targetName"}]});
    render(<MigrationApp/>);fireEvent.click(screen.getAllByRole("button",{name:"Abrir copia"})[0]);
    await screen.findByRole("combobox",{name:"Atributo en el ERP: NombreES"});
    fireEvent.click(screen.getByRole("button",{name:"Simulación"}));fireEvent.click(screen.getByRole("button",{name:"Simular migración"}));
    await screen.findByText("Simulación sin bloqueos");
    fireEvent.click(screen.getByRole("button",{name:/^Conversiones/}));fireEvent.click(screen.getByText("Plantilla de columnas"));
    fireEvent.click(screen.getByRole("button",{name:"Revisar plantilla…"}));await screen.findByText("No compatible");
    expect(window.migration!.setDirty).not.toHaveBeenCalledWith(true);
    fireEvent.click(screen.getByRole("button",{name:"Aplicar equivalencias nuevas (1)"}));
    await waitFor(()=>expect(window.migration!.setDirty).toHaveBeenCalledWith(true));
    fireEvent.click(screen.getByRole("button",{name:"Simulación"}));
    expect(screen.queryByText("Simulación sin bloqueos")).toBeNull();
  });
  it("opens the exact row from a simulation finding and preserves the list when returning",async()=>{
    const sim={accepted:false,ready:false,validationBlocking:1,pendingResolutions:0,counts:{rows:1,changed:0,blocked:1,warnings:0},
      issues:[{code:"PRODUCT_TAX_INCLUDED_REQUIRED",count:1,locations:[{table:"articulo",field:"PrecioDetalle",sourceRowId:"articulo:1"}]}],loyaltyTotal:"0.00"};
    const fn=vi.fn(async(name:string)=>name==="SIMULATE"?sim:command(name));
    window.migration!.command=fn as MigrationBridge["command"];
    render(<MigrationApp/>);fireEvent.click(screen.getAllByRole("button",{name:"Abrir copia"})[0]);await screen.findByText("000111");
    fireEvent.click(screen.getByRole("button",{name:"Simulación"}));fireEvent.click(screen.getByRole("button",{name:"Simular migración"}));
    const marker=await screen.findByText("Filas de origen (1)");fireEvent.click(marker);
    fireEvent.click(screen.getByRole("button",{name:"articulo:1 · PrecioDetalle"}));
    await waitFor(()=>expect(fn).toHaveBeenCalledWith("ROWS",expect.objectContaining({sourceRowId:"articulo:1"})));
    fireEvent.click(screen.getByRole("button",{name:"Volver a simulación"}));
    expect(screen.getByRole("button",{name:"articulo:1 · PrecioDetalle"})).toBeTruthy();
  });
  it("shows a rejected simulation when validation blocks even if no individual row is blocked", async () => {
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    command.mockResolvedValueOnce({ accepted: false, ready: false, validationBlocking: 1, pendingResolutions: 0,
      sourceSha256: hash, planSha256: hash, counts: { rows: 1, changed: 0, blocked: 0, warnings: 0 },
      issues: [{ code: "SOURCE_SCHEMA_INCOMPLETE", count: 1 }], loyaltyTotal: "0.00" } as never);
    fireEvent.click(screen.getByRole("button", { name: "Simulación" }));
    fireEvent.click(screen.getByRole("button", { name: "Simular migración" }));
    expect(await screen.findByText("Resuelva los bloqueos antes de importar")).toBeTruthy();
    expect(screen.queryByText("Simulación sin bloqueos")).toBeNull();
    expect(screen.getByText("Validaciones bloqueantes").nextElementSibling?.textContent).toBe("1");
  });
  it("explains a destination identifier collision without displaying the original error details", async () => {
    window.migration!.openSource = vi.fn().mockRejectedValue(new Error("PRODUCT_IDENTIFIER_ALREADY_EXISTS_IN_TARGET private-record-identifier"));
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    expect(await screen.findByText(/Un código o código de barras ya existe en el destino/)).toBeTruthy();
    expect(screen.queryByText(/private-record-identifier/)).toBeNull();
    fireEvent.change(screen.getByLabelText("Idioma"), { target: { value: "en" } });
    expect(screen.getByText(/A product code or barcode already exists/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Language"), { target: { value: "zh" } });
    expect(screen.getByText(/目标中已存在相同的商品编码或条码/)).toBeTruthy();
  });
  it("opens an issue's exact source row and returns to the same issue category", async () => {
    const customerTable = { name: "cliente", category: "MASTER", destination: "MASTER", status: "AVAILABLE", rowCount: 1,
      columns: [{ name: "EmpresaID", masked: false }, { name: "NombreES", masked: false }] };
    window.migration!.openSource = vi.fn().mockResolvedValue({ ...source, tableCount: 2, tables: [...source.tables, customerTable] });
    const issueCommand = vi.fn(async (name: string, args?: Record<string, unknown>) => {
      if (name === "RESOLUTIONS") return { format: "MIGRACION_DATOS_RESOLUCION_V1", sourceSha256: hash, generatedAt: "2026-01-01T00:00:00Z",
        sensitive: true, parties: [{ token: "c1", kind: "CUSTOMER", sourceId: "C-01", displayName: "Cliente uno",
          currentDocumentNumber: null, resolvedDocumentType: null, resolvedDocumentNumber: null }], productIdentifiers: [], vouchers: [] };
      if (name === "ROWS" && args?.table === "cliente") return { table: "cliente", page: 0, size: 50, total: 1, columns: customerTable.columns,
        rows: [{ sourceRowId: "cliente:12", source: { EmpresaID: "C-01", NombreES: "Cliente uno" },
          result: { EmpresaID: "C-01", NombreES: "Cliente uno" }, changes: [], issues: [] }] };
      return command(name);
    });
    window.migration!.command = issueCommand as MigrationBridge["command"];
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByText("000111");
    fireEvent.click(screen.getByRole("button", { name: "Incidencias" }));
    fireEvent.click(screen.getByRole("button", { name: "Ver en datos de origen C-01" }));
    await waitFor(() => expect(issueCommand).toHaveBeenCalledWith("ROWS", expect.objectContaining({
      table: "cliente", filters: { EmpresaID: "C-01" }, page: 0
    })));
    expect(await screen.findByText("Detalle del registro · cliente:12")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Volver a incidencias" }));
    expect(screen.getByRole("tab", { name: /Clientes/ }).getAttribute("aria-selected")).toBe("true");
  });
  it("marks the copy-bound open-price decision dirty and invalidates a prior simulation", async () => {
    window.migration!.command = vi.fn(async (name: string) => {
      if (name === "ROWS") return { table: "articulo", page: 0, size: 1, total: 1, columns: source.tables[0].columns,
        rows: [{ sourceRowId: "articulo:1", source: { ArticuloID: "0", NombreES: "ARTICULO TEMPORAL", PrecioDetalle: "0.00" },
          result: { targetCode: "0" }, changes: [], issues: [] }] };
      return command(name);
    }) as MigrationBridge["command"];
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await waitFor(() => expect(window.migration!.command).toHaveBeenCalledWith("ROWS", expect.objectContaining({ table: "articulo" })));
    fireEvent.click((await screen.findByRole("checkbox", { name: "Seleccionar registro articulo:1" })).closest("tr")!);
    fireEvent.click(screen.getAllByRole("button", { name: "Simulación" })[0]);
    fireEvent.click(screen.getByRole("button", { name: "Simular migración" }));
    await screen.findByText("Simulación sin bloqueos");
    fireEvent.click(screen.getByRole("button", { name: /^Conversiones/ }));
    await screen.findByRole("button", { name: "Adoptar artículo de precio abierto" });
    fireEvent.change(screen.getByLabelText("Impuesto de destino (%)"), { target: { value: "7.00" } });
    fireEvent.click(screen.getByRole("button", { name: "Adoptar artículo de precio abierto" }));
    await waitFor(() => expect(window.migration!.setDirty).toHaveBeenCalledWith(true));
    fireEvent.click(screen.getAllByRole("button", { name: "Simulación" })[0]);
    expect(screen.queryByText("Simulación sin bloqueos")).toBeNull();
    expect(screen.getByText("Ejecute la simulación para comprobar el plan actual.")).toBeTruthy();
  });
});
