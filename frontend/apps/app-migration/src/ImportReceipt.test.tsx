// @vitest-environment jsdom
import { afterEach, describe, expect, it } from "vitest";
import { cleanup, render, screen } from "@testing-library/react";
import { ImportReceipt } from "./ImportReceipt";
import type { ImportResult, Locale } from "./types";

afterEach(cleanup);
const receipt: ImportResult = {
  completed: true, migrationId: "m", backupToken: "b", sourceSha256: "source", planSha256: "plan",
  reconciliation: { estado: "COMPLETADA", finalizadoEn: "2026-09-26T12:00:00Z", reconciliaciones: [
    { ambito: "HISTORICO_VENTAS", registrosOrigen: 3, registrosImportados: 3, registrosOmitidos: 0,
      totalOrigen: "9007199254740993.123456789", totalImportado: "9007199254740993.123456789", resultadoCodigo: null },
    { ambito: "ESTADO_FIDELIZACION", registrosOrigen: 1, registrosImportados: 1, registrosOmitidos: 0,
      totalOrigen: "1.05", totalImportado: "1.05", resultadoCodigo: null },
    { ambito: "ESTADO_DEUDAS_CLIENTES", registrosOrigen: 2, registrosImportados: 1, registrosOmitidos: 1,
      totalOrigen: "0.00", totalImportado: "0.00", resultadoCodigo: "DEUDA_SALDADA" },
  ] },
};

describe("import reconciliation and handover", () => {
  it.each<[Locale, string, string]>([
    ["es", "Resultado de la conciliación", "Histórico de ventas"],
    ["en", "Reconciliation result", "Sales history"],
    ["zh", "核对结果", "销售历史"],
  ])("shows exact original/imported decimals and localized scopes in %s", (locale, title, area) => {
    render(<ImportReceipt locale={locale} result={receipt} />);
    expect(screen.getByRole("region", { name: title })).toBeTruthy();
    expect(screen.getByRole("rowheader", { name: area })).toBeTruthy();
    expect(screen.getAllByText("9007199254740993.123456789")).toHaveLength(2);
    expect(screen.getAllByText("1.05")).toHaveLength(2);
    expect(screen.getAllByRole("row")).toHaveLength(4);
  });
  it("shows cleanup failure without claiming rollback, and explains the loyalty prerequisite", () => {
    render(<ImportReceipt locale="es" result={{ ...receipt, cleanupWarning: "MIGRATION_CLEANUP_FAILED" }} />);
    expect(screen.getByRole("alert").textContent).toContain("Los datos están confirmados");
    expect(screen.getByRole("alert").textContent).toContain("No repita la importación");
    expect(screen.getByText(/complete su bootstrap y sincronización oficial/)).toBeTruthy();
    expect(screen.getByText("Deuda ya saldada en origen")).toBeTruthy();
  });
  it("does not invent zero totals or readiness when the receipt is missing", () => {
    render(<ImportReceipt locale="es" result={{ ...receipt, reconciliation: undefined }} />);
    expect(screen.getByRole("alert").textContent).toContain("no repita la importación");
    expect(screen.queryByRole("table")).toBeNull();
    expect(screen.getByText(/no que la puesta en marcha esté terminada/)).toBeTruthy();
  });
});
