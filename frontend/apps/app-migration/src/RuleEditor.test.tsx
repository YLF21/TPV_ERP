// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { RuleEditor } from "./RuleEditor";
import type { SourceTable } from "./types";

afterEach(cleanup);
const table = (name: string, columns: string[]): SourceTable => ({ name, category: "MASTER", destination: "MASTER", status: "AVAILABLE", rowCount: 0, columns: columns.map((name) => ({ name, masked: false })) });

describe("technician conversion editor", () => {
  it("starts point conversion without a predefined ratio and sends the technician rate", () => {
    const onAdd = vi.fn();
    render(<RuleEditor locale="es" table={table("punto", ["Saldo", "EmpresaID"])} selected={[]} query="" filters={{}} rules={[]} onAdd={onAdd} onRemove={vi.fn()} disabled={false} />);
    expect((screen.getByLabelText("Puntos") as HTMLInputElement).value).toBe("");
    fireEvent.change(screen.getByLabelText("Campo de puntos"), { target: { value: "Saldo" } });
    fireEvent.change(screen.getByLabelText("Campo de cliente"), { target: { value: "EmpresaID" } });
    fireEvent.change(screen.getByLabelText("Puntos"), { target: { value: "25" } });
    fireEvent.change(screen.getByLabelText("Equivalen a euros"), { target: { value: "2.5" } });
    fireEvent.click(screen.getByRole("button", { name: "Añadir conversión" }));
    expect(onAdd).toHaveBeenCalledWith(expect.objectContaining({ pointsPerUnit: "25", eurosPerUnit: "2.5", destination: "LOYALTY", rounding: "EXACT" }));
  });
  it("does not offer an unsupported historical transformation", () => {
    render(<RuleEditor locale="es" table={table("ticket", ["Total"])} selected={[]} query="" filters={{}} rules={[]} onAdd={vi.fn()} onRemove={vi.fn()} disabled={false} />);
    expect(screen.queryByRole("button", { name: "Añadir conversión" })).toBeNull();
    expect(screen.getByText(/No tiene conversiones operativas/)).toBeTruthy();
  });
  it("does not infer the fiscal document type and excludes DNI for suppliers", () => {
    const onAdd = vi.fn();
    render(<RuleEditor locale="es" table={table("proveedor", ["CIF"])} selected={[]} query="" filters={{}} rules={[]} onAdd={onAdd} onRemove={vi.fn()} disabled={false} />);
    fireEvent.change(screen.getByLabelText("Origen del valor"), { target: { value: "constant" } });
    fireEvent.change(screen.getByLabelText("Campo de destino"), { target: { value: "targetDocumentType" } });
    expect((screen.getByLabelText("Asignar valor") as HTMLSelectElement).value).toBe("");
    expect(screen.queryByRole("option", { name: "DNI" })).toBeNull();
    fireEvent.change(screen.getByLabelText("Asignar valor"), { target: { value: "CIF" } });
    fireEvent.click(screen.getByRole("button", { name: "Añadir conversión" }));
    expect(onAdd).toHaveBeenCalledWith(expect.objectContaining({ targetField: "targetDocumentType", constantValue: "CIF" }));
  });
  it("requires an explicit offer mode and date without inventing a start date", () => {
    const onAdd = vi.fn();
    render(<RuleEditor locale="es" table={table("articulo", ["ArticuloID", "Oferta", "PrecioOferta"])} selected={[]} query="" filters={{}} rules={[]} onAdd={onAdd} onRemove={vi.fn()} disabled={false} />);
    fireEvent.change(screen.getByLabelText("Conversión"), { target: { value: "FIELD_MAPPING" } });
    fireEvent.change(screen.getByLabelText("Origen del valor"), { target: { value: "constant" } });
    fireEvent.change(screen.getByLabelText("Campo de destino"), { target: { value: "targetPriceUseMode" } });
    expect((screen.getByLabelText("Asignar valor") as HTMLSelectElement).value).toBe("");
    fireEvent.click(screen.getByRole("button", { name: "Añadir conversión" }));
    expect(onAdd).not.toHaveBeenCalled();
    fireEvent.change(screen.getByLabelText("Asignar valor"), { target: { value: "OFFER_PRICE" } });
    fireEvent.click(screen.getByRole("button", { name: "Añadir conversión" }));
    expect(onAdd).toHaveBeenLastCalledWith(expect.objectContaining({ targetField: "targetPriceUseMode", constantValue: "OFFER_PRICE" }));
    fireEvent.change(screen.getByLabelText("Campo de destino"), { target: { value: "targetOfferStartsOn" } });
    const date = screen.getByLabelText("Asignar valor") as HTMLInputElement;
    expect(date.type).toBe("date"); expect(date.value).toBe("");
    fireEvent.change(date, { target: { value: "2027-01-15" } });
    fireEvent.click(screen.getByRole("button", { name: "Añadir conversión" }));
    expect(onAdd).toHaveBeenLastCalledWith(expect.objectContaining({ targetField: "targetOfferStartsOn", constantValue: "2027-01-15" }));
  });
  it("rejects an offer below one cent and explains the minimum", () => {
    const onAdd = vi.fn();
    render(<RuleEditor locale="es" table={table("articulo", ["ArticuloID", "PrecioOferta"])} selected={[]} query="" filters={{}} rules={[]} onAdd={onAdd} onRemove={vi.fn()} disabled={false} />);
    fireEvent.change(screen.getByLabelText("Conversión"), { target: { value: "FIELD_MAPPING" } });
    fireEvent.change(screen.getByLabelText("Origen del valor"), { target: { value: "constant" } });
    fireEvent.change(screen.getByLabelText("Campo de destino"), { target: { value: "targetOfferPrice" } });
    const price = screen.getByLabelText("Asignar valor") as HTMLInputElement;
    expect(price.min).toBe("0.01"); expect(price.step).toBe("0.001"); expect(price.value).toBe("");
    fireEvent.change(price, { target: { value: "0.009" } });
    fireEvent.click(screen.getByRole("button", { name: "Añadir conversión" }));
    expect(onAdd).not.toHaveBeenCalled(); expect(screen.getByRole("alert").textContent).toContain("0,01 €");
    fireEvent.change(price, { target: { value: "0.01" } });
    fireEvent.click(screen.getByRole("button", { name: "Añadir conversión" }));
    expect(onAdd).toHaveBeenCalledWith(expect.objectContaining({ targetField: "targetOfferPrice", constantValue: "0.01" }));
  });
});
