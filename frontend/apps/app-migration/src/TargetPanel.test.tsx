// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { TargetPanel } from "./TargetPanel";
import { emptyPlan } from "./plan";
import type { MigrationBridge, RecoveryArguments } from "./types";

afterEach(() => { cleanup(); delete window.migration; });
function setup(context: RecoveryArguments | null = null) {
  const checkTarget = vi.fn().mockResolvedValue({ accepted: true, target: { companyId: "company", storeId: "store", companyName: "Verified Company", storeName: "Verified Store", database: "synthetic_db", schema: "public" }, preflight: { checks: [], actualSchemaVersion: 308, expectedSchemaVersion: 308 } });
  const prepareTarget = vi.fn().mockResolvedValue({ accepted: true, expiresAt: "2027-01-01T00:00:00Z", manifest: { backupToken: "safe-reference", backupSha256: "B".repeat(64), backupBytes: 100 } });
  const importPrepared = vi.fn().mockResolvedValue(null);
  const recoverReceipt = vi.fn().mockResolvedValue({ status: "NOT_FOUND", retryAllowed: false });
  const cancelPrepared = vi.fn().mockResolvedValue(undefined);
  const recoveryContext = vi.fn().mockResolvedValue(context);
  window.migration = { checkTarget, prepareTarget, importPrepared, recoverReceipt, cancelPrepared, recoveryContext } as unknown as MigrationBridge;
  const onPrepared = vi.fn();
  const props = { locale: "es" as const, plan: emptyPlan("A".repeat(64)), resolution: { format: "MIGRACION_DATOS_RESOLUCION_V1",
    sourceSha256: "A".repeat(64), generatedAt: "2026-01-01T00:00:00Z", sensitive: true, parties: [], productIdentifiers: [], vouchers: [] }, busy: false, prepared: false,
    onPrepared, onRun: async (action: () => Promise<void>) => action(), onCompleted: vi.fn() };
  const view = render(<TargetPanel {...props} />);
  return { checkTarget, prepareTarget, importPrepared, onPrepared, props, view, recoverReceipt, cancelPrepared };
}
describe("destination workflow", () => {
  it("never prepares with a missing resolution even after an accepted destination check", async () => {
    const { props, view, prepareTarget } = setup();
    view.rerender(<TargetPanel {...props} resolution={null} />);
    fireEvent.change(screen.getByLabelText("Identificador de empresa"), { target: { value: "11111111-1111-1111-1111-111111111111" } });
    fireEvent.change(screen.getByLabelText("Identificador de tienda"), { target: { value: "22222222-2222-2222-2222-222222222222" } });
    fireEvent.click(screen.getByRole("button", { name: "Comprobar destino" }));
    await screen.findByText("Destino no apto");
    expect((screen.getByRole("button", { name: "Preparar copia de seguridad" }) as HTMLButtonElement).disabled).toBe(true);
    expect(prepareTarget).not.toHaveBeenCalled();
  });
  it("loads a pending host receipt scope after reopening and keeps imports blocked", async () => {
    const scope = { companyId: "11111111-1111-1111-1111-111111111111", storeId: "22222222-2222-2222-2222-222222222222", sourceSha256: "C".repeat(64) };
    const { recoverReceipt, checkTarget } = setup(scope);
    await screen.findByText(/Resultado no confirmado/);
    expect((screen.getByLabelText("Identificador de empresa") as HTMLInputElement).value).toBe(scope.companyId);
    expect(screen.getByText(scope.sourceSha256)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Consultar comprobante (solo lectura)" }));
    await waitFor(() => expect(recoverReceipt).toHaveBeenCalledWith(scope));
    expect(checkTarget).not.toHaveBeenCalled();
  });
  it.each(["NOT_FOUND", "UNVERIFIABLE"])("receipt %s cannot enable a retry", async (status) => {
    const { recoverReceipt, prepareTarget, props } = setup();
    recoverReceipt.mockResolvedValue({ status, retryAllowed: false });
    fireEvent.change(screen.getByLabelText("Identificador de empresa"), { target: { value: "11111111-1111-1111-1111-111111111111" } });
    fireEvent.change(screen.getByLabelText("Identificador de tienda"), { target: { value: "22222222-2222-2222-2222-222222222222" } });
    fireEvent.click(screen.getByRole("button", { name: "Consultar comprobante (solo lectura)" }));
    await screen.findByRole("status");
    expect(recoverReceipt).toHaveBeenCalledWith({ companyId: "11111111-1111-1111-1111-111111111111", storeId: "22222222-2222-2222-2222-222222222222", sourceSha256: props.plan.sourceSha256 });
    expect((screen.getByRole("button", { name: "Preparar copia de seguridad" }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole("button", { name: "Comprobar destino" }) as HTMLButtonElement).disabled).toBe(true);
    expect(prepareTarget).not.toHaveBeenCalled(); expect(props.onCompleted).not.toHaveBeenCalled();
  });
  it("recovers completion without preparing or importing", async () => {
    const { recoverReceipt, importPrepared, prepareTarget, props } = setup();
    recoverReceipt.mockResolvedValue({ status: "CONFIRMED", retryAllowed: false, receipt: { completed: true, recovered: true, migrationId: "recovered-id", sourceSha256: props.plan.sourceSha256, planSha256: "B".repeat(64) } });
    fireEvent.change(screen.getByLabelText("Identificador de empresa"), { target: { value: "11111111-1111-1111-1111-111111111111" } });
    fireEvent.change(screen.getByLabelText("Identificador de tienda"), { target: { value: "22222222-2222-2222-2222-222222222222" } });
    fireEvent.click(screen.getByRole("button", { name: "Consultar comprobante (solo lectura)" }));
    await screen.findByText("recovered-id");
    expect(props.onCompleted).toHaveBeenCalledOnce(); expect(importPrepared).not.toHaveBeenCalled(); expect(prepareTarget).not.toHaveBeenCalled();
  });
  it("shows verified names and automatically disables an expired preparation", async () => {
    const { prepareTarget, props, view, onPrepared, cancelPrepared, importPrepared } = setup();
    prepareTarget.mockResolvedValue({ accepted: true, expiresAt: "2000-01-01T00:00:00Z" });
    fireEvent.change(screen.getByLabelText("Identificador de empresa"), { target: { value: "11111111-1111-1111-1111-111111111111" } });
    fireEvent.change(screen.getByLabelText("Identificador de tienda"), { target: { value: "22222222-2222-2222-2222-222222222222" } });
    fireEvent.click(screen.getByRole("button", { name: "Comprobar destino" }));
    await screen.findByText("synthetic_db"); expect(screen.getByText(/Verified Company/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Preparar copia de seguridad" }));
    await waitFor(() => expect(onPrepared).toHaveBeenCalledWith(true));
    view.rerender(<TargetPanel {...props} prepared />);
    await screen.findByText(/La preparación ha caducado/);
    expect(onPrepared).toHaveBeenCalledWith(false); expect(cancelPrepared).toHaveBeenCalledOnce();
    expect((screen.getByRole("button", { name: "Importar datos…" }) as HTMLButtonElement).disabled).toBe(true);
    expect(importPrepared).not.toHaveBeenCalled();
  });
  it.each([true, false])("only confirms an explicit completed=true response (%s)", async (confirmed) => {
    const { props, view, importPrepared, onPrepared } = setup();
    const errors: unknown[] = [];
    props.onRun = async (action) => { try { await action(); } catch (error) { errors.push(error); } };
    importPrepared.mockResolvedValue({ completed: confirmed, migrationId: "migration-receipt", backupToken: "backup-receipt" });
    view.rerender(<TargetPanel {...props} />);
    fireEvent.change(screen.getByLabelText("Identificador de empresa"), { target: { value: "11111111-1111-1111-1111-111111111111" } });
    fireEvent.change(screen.getByLabelText("Identificador de tienda"), { target: { value: "22222222-2222-2222-2222-222222222222" } });
    fireEvent.click(screen.getByRole("button", { name: "Comprobar destino" }));
    await screen.findByText("Destino apto");
    fireEvent.click(screen.getByRole("button", { name: "Preparar copia de seguridad" }));
    await waitFor(() => expect(onPrepared).toHaveBeenCalledWith(true));
    view.rerender(<TargetPanel {...props} prepared />);
    fireEvent.click(screen.getByRole("button", { name: "Importar datos…" }));
    await waitFor(() => expect(onPrepared).toHaveBeenCalledWith(false));
    if (confirmed) {
      expect(props.onCompleted).toHaveBeenCalledOnce();
      expect(screen.getByText("migration-receipt")).toBeTruthy();
    } else {
      expect(props.onCompleted).not.toHaveBeenCalled();
      expect(screen.queryByText("migration-receipt")).toBeNull();
      expect(errors).toHaveLength(1);
      expect((errors[0] as Error).message).toBe("IMPORT_OUTCOME_UNKNOWN");
    }
  });

  it("requires explicit destination scope before performing checks", () => {
    const { checkTarget } = setup();
    fireEvent.click(screen.getByRole("button", { name: "Comprobar destino" }));
    expect(screen.getByRole("alert").textContent).toMatch(/UUID/);
    expect(checkTarget).not.toHaveBeenCalled();
  });
  it("enables preparation after accepted checks and leaves import confirmation to the native host", async () => {
    const { props, view, checkTarget, prepareTarget, importPrepared, onPrepared } = setup();
    expect((screen.getByRole("button", { name: "Preparar copia de seguridad" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("Identificador de empresa"), { target: { value: "11111111-1111-1111-1111-111111111111" } });
    fireEvent.change(screen.getByLabelText("Identificador de tienda"), { target: { value: "22222222-2222-2222-2222-222222222222" } });
    fireEvent.click(screen.getByRole("button", { name: "Comprobar destino" }));
    await screen.findByText("Destino apto");
    expect(checkTarget).toHaveBeenCalledWith(expect.objectContaining({ plan: props.plan, resolution: props.resolution }));
    fireEvent.click(screen.getByRole("button", { name: "Preparar copia de seguridad" }));
    await waitFor(() => expect(prepareTarget).toHaveBeenCalledOnce());
    await waitFor(() => expect(onPrepared).toHaveBeenCalledWith(true));
    view.rerender(<TargetPanel {...props} prepared />);
    fireEvent.click(screen.getByRole("button", { name: "Importar datos…" }));
    await waitFor(() => expect(importPrepared).toHaveBeenCalledWith());
    expect(props.onCompleted).not.toHaveBeenCalled();
  });
});
