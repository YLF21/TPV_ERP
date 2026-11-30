// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { useState } from "react";
import { ConflictEditor, partyComplete } from "./ConflictEditor";
import type { MigrationResolution } from "./types";

const hash = "A".repeat(64);
const resolution: MigrationResolution = {
  format: "MIGRACION_DATOS_RESOLUCION_V1", sourceSha256: hash, generatedAt: "2026-01-01T00:00:00Z", sensitive: true,
  parties: [
    { token: "c1", kind: "CUSTOMER", sourceId: "C-01", displayName: "Cliente uno", currentDocumentNumber: null,
      resolvedDocumentType: null, resolvedDocumentNumber: null },
    { token: "s1", kind: "SUPPLIER", sourceId: "S-01", displayName: "Proveedor uno", currentDocumentNumber: "B123",
      resolvedDocumentType: "CIF", resolvedDocumentNumber: "NUEVO-123" },
  ],
  productIdentifiers: [{ token: "p1", identifier: "BAR-1", selectedOwnerSourceId: null,
    candidates: [{ sourceId: "P-01", displayName: "Producto uno" }, { sourceId: "P-02", displayName: "Producto dos" }] }],
  vouchers: [{ token: "v1", currentLocalizer: "VALE-1", retainedSourceId: null,
    candidates: [{ sourceId: "V-01", amount: "10.00", date: "2022-01-01", originType: "TICKET", originId: "T-01", replacementLocalizer: null },
      { sourceId: "V-02", amount: "20.00", date: "2023-01-01", originType: "FACTURA", originId: "F-02", replacementLocalizer: null }] }],
};
afterEach(cleanup);

function Editor({ onLocate = vi.fn(), onViewVouchers, initial = resolution }: { onViewVouchers?: () => void; onLocate?: (table: "cliente" | "proveedor" | "articulo" | "vale", sourceId: string) => void;
  initial?: MigrationResolution }) {
  const [value, setValue] = useState(initial);
  const [section, setSection] = useState<"clients" | "suppliers" | "products" | "vouchers">("clients");
  return <ConflictEditor locale="es" value={value} onChange={setValue} disabled={false}
    section={section} onSectionChange={setSection} onLocate={onLocate} onViewVouchers={onViewVouchers} />;
}

describe("manual issue resolution", () => {
  it("counts only field completeness and never makes a decision automatically", () => {
    render(<Editor />);
    expect(screen.getByRole("status").textContent).toContain("1 / 2 Rellenado · 1 Pendiente");
    expect((screen.getByRole("combobox", { name: "Tipo de documento C-01" }) as HTMLSelectElement).value).toBe("");
    fireEvent.change(screen.getByRole("combobox", { name: "Tipo de documento C-01" }), { target: { value: "NIF" } });
    expect(screen.getByRole("status").textContent).toContain("1 / 2 Rellenado · 1 Pendiente");
    fireEvent.change(screen.getByRole("textbox", { name: "Documento corregido C-01" }), { target: { value: "NUEVO-001" } });
    expect(screen.getByRole("status").textContent).toContain("2 / 2 Rellenado · 0 Pendiente");
    expect(partyComplete({ ...resolution.parties[0], resolvedDocumentType: "NIF", resolvedDocumentNumber: " " })).toBe(false);

  });

  it("filters pending issues and searches product candidates", () => {
    render(<Editor />);
    fireEvent.click(screen.getByRole("tab", { name: /Proveedores/ }));
    fireEvent.click(screen.getByRole("checkbox", { name: "Solo pendientes" }));
    expect(screen.getByText("No hay incidencias con estos filtros.")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: /Productos/ }));
    fireEvent.change(screen.getByRole("textbox", { name: "Buscar incidencia" }), { target: { value: "P-02" } });
    expect(screen.getByText("BAR-1")).toBeTruthy();
  });

  it("links to the complete voucher table even when there are no locator incidents", () => {
    const open = vi.fn();
    render(<Editor initial={{...resolution, vouchers:[]}} onViewVouchers={open} />);
    fireEvent.click(screen.getByRole("tab", {name:/Vales/}));
    expect(screen.getByText(/El localizador es solo un dato de la copia/)).toBeTruthy();
    expect(screen.queryByRole("table")).toBeNull();
    fireEvent.click(screen.getByRole("button", {name:"Ver todos los vales"}));
    expect(open).toHaveBeenCalledOnce();
  });

  it("never displays legacy locator groups as voucher incidents", () => {
    render(<Editor />);
    fireEvent.click(screen.getByRole("tab", { name: /Vales/ }));
    expect(screen.queryByText("VALE-1")).toBeNull();
    expect(screen.queryByRole("table")).toBeNull();
    expect(screen.queryByRole("combobox")).toBeNull();
  });

  it("keeps shared product identifiers informational and locates every candidate", () => {
    const onLocate = vi.fn();
    render(<Editor onLocate={onLocate} />);
    fireEvent.click(screen.getByRole("checkbox", { name: "Solo pendientes" }));
    fireEvent.click(screen.getByRole("tab", { name: /Productos/ }));
    expect(screen.getByText("BAR-1")).toBeTruthy();
    expect(screen.getByText(/se omite en todos los afectados/)).toBeTruthy();
    expect(screen.queryByRole("combobox", { name: /Producto que conserva/ })).toBeNull();
    expect(screen.getByRole("status").textContent).toContain("1 / 2 Rellenado · 1 Pendiente");
    fireEvent.click(screen.getByRole("button", { name: "Ver en datos de origen P-02" }));
    expect(onLocate).toHaveBeenCalledWith("articulo", "P-02");
  });

  it("keeps a pending party visible while its final document field is being typed", () => {
    render(<Editor />);
    fireEvent.click(screen.getByRole("checkbox", { name: "Solo pendientes" }));
    fireEvent.change(screen.getByRole("combobox", { name: "Tipo de documento C-01" }), { target: { value: "NIF" } });
    const input = screen.getByRole("textbox", { name: "Documento corregido C-01" });
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: "N" } });
    expect(screen.getByRole("textbox", { name: "Documento corregido C-01" })).toBe(input);
    fireEvent.change(input, { target: { value: "NUEVO-001" } });
    expect((input as HTMLInputElement).value).toBe("NUEVO-001");
    fireEvent.blur(input);
    expect(screen.queryByRole("textbox", { name: "Documento corregido C-01" })).toBeNull();
  });

  it("keeps access to all vouchers when switching from a pending-party filter", () => {
    render(<Editor />);
    fireEvent.click(screen.getByRole("checkbox", { name: "Solo pendientes" }));
    fireEvent.click(screen.getByRole("tab", { name: /Vales/ }));
    expect(screen.queryByRole("checkbox", { name: "Solo pendientes" })).toBeNull();
    expect(screen.queryByRole("textbox", { name: "Buscar incidencia" })).toBeNull();
    expect(screen.getByText(/Todos los vales se imprimen y canjean/)).toBeTruthy();
  });

  it("clamps pagination when filtering shrinks the last page", () => {
    const many: MigrationResolution = { ...resolution, parties: Array.from({ length: 41 }, (_, index) => ({
      ...resolution.parties[0], token: `c${index}`, sourceId: `C-${index}`, displayName: `Cliente ${index}`,
    })) };
    render(<Editor initial={many} />);
    fireEvent.click(screen.getByRole("checkbox", { name: "Solo pendientes" }));
    fireEvent.click(screen.getByRole("button", { name: "Siguiente" }));
    expect(screen.getByText("Página 2 / 2")).toBeTruthy();
    fireEvent.change(screen.getByRole("combobox", { name: "Tipo de documento C-40" }), { target: { value: "NIF" } });
    const input = screen.getByRole("textbox", { name: "Documento corregido C-40" });
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: "N-40" } });
    expect(screen.getByText("Página 2 / 2")).toBeTruthy();
    fireEvent.blur(input);
    expect(screen.getByText("Página 1 / 1")).toBeTruthy();
    expect(screen.getByText("Cliente 0")).toBeTruthy();
  });
});
