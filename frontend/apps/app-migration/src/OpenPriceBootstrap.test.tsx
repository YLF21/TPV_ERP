// @vitest-environment jsdom
import { afterEach, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { OpenPriceBootstrap } from "./OpenPriceBootstrap";
import type { MigrationPlan, MigrationRow } from "./types";

afterEach(cleanup);
const plan: MigrationPlan = { version: 1, sourceSha256: "A".repeat(64), rules: [] };
const row = (code = "0", rowId = "articulo:42"): MigrationRow => ({ sourceRowId: rowId,
  source: { ArticuloID: code, NombreES: "ARTICULO TEMPORAL", PrecioDetalle: "0.00" }, result: {}, changes: [], issues: [] });

it("requires an explicit rate, adopts the selected zero-code row and can revoke it", () => {
  const onChange = vi.fn();
  const { rerender } = render(<OpenPriceBootstrap locale="es" row={row()} plan={plan} disabled={false} onChange={onChange} />);
  expect(screen.getByText(/ARTICULO TEMPORAL/)).toBeTruthy();
  fireEvent.click(screen.getByRole("button", { name: "Adoptar artículo de precio abierto" }));
  expect(onChange).not.toHaveBeenCalled();
  expect(screen.getByRole("alert").textContent).toMatch(/0 a 100/);
  fireEvent.change(screen.getByLabelText("Impuesto de destino (%)"), { target: { value: "7" } });
  fireEvent.click(screen.getByRole("button", { name: "Adoptar artículo de precio abierto" }));
  const adopted = { ...plan, openPriceBootstrap: { rowId: "articulo:42", sourceCode: "0" as const,
    sourceName: "ARTICULO TEMPORAL", targetTaxPercent: "7.00" } };
  expect(onChange).toHaveBeenCalledWith(adopted);
  rerender(<OpenPriceBootstrap locale="es" row={null} plan={adopted} disabled={false} onChange={onChange} />);
  expect(screen.getByRole("button", { name: "Retirar decisión del plan" })).toBeTruthy();
  fireEvent.click(screen.getByRole("button", { name: "Retirar decisión del plan" }));
  expect(onChange).toHaveBeenLastCalledWith(plan);
});

it("does not offer adoption for another original code", () => {
  const onChange = vi.fn();
  render(<OpenPriceBootstrap locale="en" row={row("1")} plan={plan} disabled={false} onChange={onChange} />);
  expect(screen.getByText(/Select an original product row/)).toBeTruthy();
  expect(screen.queryByRole("button", { name: "Adopt open-price product" })).toBeNull();
});
