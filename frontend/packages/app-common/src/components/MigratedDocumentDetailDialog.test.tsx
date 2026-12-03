// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { formatMigratedValue, MigratedDocumentDetailDialog } from "./MigratedDocumentDetailDialog";

afterEach(cleanup);

describe("migrated document read-only detail", () => {
  it("keeps missing values distinct from zero and uses only the historical endpoint", async () => {
    const request = vi.fn().mockResolvedValue({
      document: { id: "history-1", number: "ORIG-7", date: "2024-01-03", partyName: "Cliente antiguo", total: "21.50" },
      lines: [{ position: 1, code: "P1", name: "Artículo", quantity: null, unitPrice: null, total: "21.50" }]
    });
    const onClose = vi.fn();
    render(<MigratedDocumentDetailDialog documentId="history-1" locale="es" token="token" request={request} onClose={onClose} />);
    expect(await screen.findByText("ORIG-7")).toBeInTheDocument();
    expect(request).toHaveBeenCalledWith("/document-reports/migrated/history-1", { token: "token" });
    const line = screen.getByText("Artículo").closest("tr")!;
    expect(line).toHaveTextContent("—");
    expect(line).not.toHaveTextContent("0,00");
    expect(screen.getAllByText("21,50 €")).toHaveLength(2);
    expect(screen.queryByRole("button", { name: /imprimir|cobrar|devolver|facturar/i })).not.toBeInTheDocument();
    fireEvent.keyDown(window, { key: "Escape" });
    expect(onClose).toHaveBeenCalledOnce();
  });

  it("translates the badge and preserves decimal precision", () => {
    expect(formatMigratedValue(null, "es", true)).toBe("—");
    expect(formatMigratedValue("12.345", "es", true)).toBe("12,345 €");
    expect(formatMigratedValue("12.345", "zh", true)).toBe("12.345 €");
  });
});
