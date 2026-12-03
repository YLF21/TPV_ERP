// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MigrationApp } from "./MigrationApp";
import type { MigrationBridge, MigrationSource, SavedMigrationPlan } from "./types";

const sourceSha256 = "C".repeat(64);
const source: MigrationSource = { sessionId: "country-test", sourceSha256, sourceBytes: 100, tableCount: 1, totalRows: 1,
  tables: [{ name: "cliente", category: "MASTER", destination: "MASTER", status: "AVAILABLE", rowCount: 1,
    columns: [{ name: "EmpresaID", masked: false }, { name: "Pais", masked: false }] }] };
const resolution = { format: "MIGRACION_DATOS_RESOLUCION_V1", sourceSha256, generatedAt: "2026-01-01T00:00:00Z",
  sensitive: true, parties: [], productIdentifiers: [], vouchers: [] };
const simulation = { accepted: true, ready: true, validationBlocking: 0, pendingResolutions: 0, sourceSha256,
  planSha256: "D".repeat(64), counts: { rows: 1, changed: 0, blocked: 0, warnings: 0 }, issues: [], loyaltyTotal: "0.00",
  conversionImpacts: { customerDefaultCountry: { country: "ES", customers: 2 } } };

let command: ReturnType<typeof vi.fn>;
let savePlan: ReturnType<typeof vi.fn>;
let loadPlan: ReturnType<typeof vi.fn>;
beforeEach(() => {
  command = vi.fn(async (name: string) => name === "RESOLUTIONS" ? resolution : name === "ROWS"
    ? { table: "cliente", page: 0, size: 50, total: 1, columns: source.tables[0].columns,
      rows: [{ sourceRowId: "cliente:1", source: { EmpresaID: "1", Pais: null }, result: { targetCountry: null }, changes: [], issues: [] }] }
    : simulation);
  savePlan = vi.fn().mockResolvedValue(true);
  loadPlan = vi.fn().mockResolvedValue(null);
  window.migration = { openSource: vi.fn().mockResolvedValue(source), command: command as MigrationBridge["command"],
    loadPlan: loadPlan as MigrationBridge["loadPlan"], savePlan: savePlan as MigrationBridge["savePlan"],
    confirmDiscard: vi.fn().mockResolvedValue(true), setDirty: vi.fn(), setLocale: vi.fn(),
    checkTarget: vi.fn().mockResolvedValue({ accepted: false }), prepareTarget: vi.fn(), importPrepared: vi.fn(),
    cancelPrepared: vi.fn(), recoverReceipt: vi.fn(), recoveryContext: vi.fn().mockResolvedValue(null), saveReceipt: vi.fn() };
});
afterEach(() => { cleanup(); delete window.migration; });

describe("optional customer fiscal country", () => {
  it("starts unset, offers Spain and other countries, then saves and simulates the plan choice", async () => {
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByRole("checkbox", { name: "Seleccionar registro cliente:1" });
    fireEvent.click(screen.getAllByRole("button", { name: /^Conversiones/ })[0]);
    const select = screen.getByLabelText("Asignar país (opcional)") as HTMLSelectElement;
    expect(select.value).toBe("");
    expect(screen.getByRole("option", { name: /España \(ES\)/ })).toBeTruthy();
    expect(screen.getByRole("option", { name: /Francia \(FR\)/ })).toBeTruthy();
    fireEvent.change(select, { target: { value: "ES" } });
    fireEvent.click(screen.getByRole("button", { name: "Guardar plan como…" }));
    await waitFor(() => expect(savePlan).toHaveBeenCalledWith(expect.objectContaining({
      plan: expect.objectContaining({ conversions: { customerDefaultCountry: "ES" } }),
    })));
    fireEvent.click(screen.getAllByRole("button", { name: "Simulación" })[0]);
    fireEvent.click(screen.getByRole("button", { name: "Simular migración" }));
    await waitFor(() => expect(command).toHaveBeenCalledWith("SIMULATE", expect.objectContaining({
      plan: expect.objectContaining({ conversions: { customerDefaultCountry: "ES" } }),
    })));
    await screen.findByText("Simulación sin bloqueos");
    expect(screen.getByText("Clientes a los que se asignará país fiscal").nextElementSibling?.textContent).toBe("2");
    fireEvent.click(screen.getByRole("button", { name: "Destino e importación" }));
    fireEvent.change(screen.getByLabelText("Identificador de empresa"), { target: { value: "11111111-1111-1111-1111-111111111111" } });
    fireEvent.change(screen.getByLabelText("Identificador de tienda"), { target: { value: "22222222-2222-2222-2222-222222222222" } });
    fireEvent.click(screen.getByRole("button", { name: "Comprobar destino" }));
    await waitFor(() => expect(window.migration!.checkTarget).toHaveBeenCalledWith(expect.objectContaining({
      plan: expect.objectContaining({ conversions: { customerDefaultCountry: "ES" } }),
    })));
    fireEvent.click(screen.getAllByRole("button", { name: /^Conversiones/ })[0]);
    fireEvent.change(screen.getByLabelText("Asignar país (opcional)"), { target: { value: "FR" } });
    fireEvent.click(screen.getAllByRole("button", { name: "Simulación" })[0]);
    expect(screen.getByText("Ejecute la simulación para comprobar el plan actual.")).toBeTruthy();
  });

  it("restores a saved choice and removes it when returning to no assignment", async () => {
    loadPlan.mockResolvedValue({ format: "MIGRACION_DATOS_PLAN_V1", plan: { version: 1, sourceSha256, rules: [],
      conversions: { customerDefaultCountry: "FR" } }, resolution } satisfies SavedMigrationPlan);
    render(<MigrationApp />);
    fireEvent.click(screen.getAllByRole("button", { name: "Abrir copia" })[0]);
    await screen.findByRole("checkbox", { name: "Seleccionar registro cliente:1" });
    fireEvent.click(screen.getByRole("button", { name: "Abrir plan" }));
    fireEvent.click(screen.getAllByRole("button", { name: /^Conversiones/ })[0]);
    const select = screen.getByLabelText("Asignar país (opcional)") as HTMLSelectElement;
    await waitFor(() => expect(select.value).toBe("FR"));
    fireEvent.change(select, { target: { value: "" } });
    fireEvent.click(screen.getByRole("button", { name: "Guardar plan como…" }));
    await waitFor(() => expect(savePlan).toHaveBeenCalledWith(expect.objectContaining({
      plan: expect.not.objectContaining({ conversions: expect.anything() }),
    })));
  });
});
