// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { useRef, useState } from "react";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { apiRequest, ApiError } from "../api/client";
import { createTranslator } from "../i18n/LocalizedMessages";
import { MigratedReportExportDialog } from "./MigratedReportExportDialog";

vi.mock("../api/client", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api/client")>();
  return { ...actual, apiRequest: vi.fn() };
});

afterEach(() => { cleanup(); vi.clearAllMocks(); });

describe("MigratedReportExportDialog", () => {
  it("exports the full historical purchase category with explicit optional filters", async () => {
    const blob = new Blob(["xlsx"]);
    vi.mocked(apiRequest).mockResolvedValue(blob);
    const onReady = vi.fn();
    const t = createTranslator("en");
    render(<MigratedReportExportDialog category="COMPRA" locale="en" token="token" onClose={vi.fn()} onReady={onReady} />);
    expect(screen.getByText(t("migratedReportExport.scopePurchases"))).toBeInTheDocument();
    expect(screen.getByText(t("migratedReportExport.description"))).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText(t("migratedReportExport.from")), { target: { value: "2021-01-01" } });
    fireEvent.change(screen.getByLabelText(t("migratedReportExport.to")), { target: { value: "2021-12-31" } });
    fireEvent.change(screen.getByLabelText(t("migratedReportExport.product")), { target: { value: "café" } });
    fireEvent.click(screen.getByRole("button", { name: t("migratedReportExport.export") }));
    await waitFor(() => expect(onReady).toHaveBeenCalledWith(blob));
    const url = new URL(String(vi.mocked(apiRequest).mock.calls[0]?.[0]), "http://localhost");
    expect(Object.fromEntries(url.searchParams)).toEqual({ category: "COMPRA", locale: "en", dateFrom: "2021-01-01", dateTo: "2021-12-31", product: "café" });
  });

  it("rejects inverted dates, reports denied access, and does not announce a file", async () => {
    vi.mocked(apiRequest).mockRejectedValue(new ApiError("denied", 403));
    const onReady = vi.fn();
    const t = createTranslator("es");
    render(<MigratedReportExportDialog category="VENTA" locale="es" token="token" onClose={vi.fn()} onReady={onReady} />);
    fireEvent.change(screen.getByLabelText(t("migratedReportExport.from")), { target: { value: "2021-12-31" } });
    fireEvent.change(screen.getByLabelText(t("migratedReportExport.to")), { target: { value: "2021-01-01" } });
    fireEvent.click(screen.getByRole("button", { name: t("migratedReportExport.export") }));
    expect(screen.getByRole("alert")).toHaveTextContent(t("migratedReportExport.dateError"));
    expect(apiRequest).not.toHaveBeenCalled();
    fireEvent.change(screen.getByLabelText(t("migratedReportExport.to")), { target: { value: "2021-12-31" } });
    fireEvent.click(screen.getByRole("button", { name: t("migratedReportExport.export") }));
    expect(await screen.findByRole("alert")).toHaveTextContent(t("migratedReportExport.forbidden"));
    expect(onReady).not.toHaveBeenCalled();
  });

  it("aborts an in-flight export on cancellation", async () => {
    vi.mocked(apiRequest).mockReturnValue(new Promise(() => undefined));
    const onClose = vi.fn();
    const t = createTranslator("zh");
    render(<MigratedReportExportDialog category="VENTA" locale="zh" token="token" onClose={onClose} onReady={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: t("migratedReportExport.export") }));
    const signal = vi.mocked(apiRequest).mock.calls[0]?.[1]?.signal;
    fireEvent.click(screen.getByRole("button", { name: t("common.cancel") }));
    expect(signal?.aborted).toBe(true);
    expect(onClose).toHaveBeenCalledOnce();
  });

  it("returns focus to the button that opened the export", async () => {
    function Host() {
      const [open, setOpen] = useState(false);
      const triggerRef = useRef<HTMLButtonElement>(null);
      return <><button ref={triggerRef} onClick={() => setOpen(true)}>Open history</button>
        {open && <MigratedReportExportDialog category="VENTA" locale="en" token="token"
          returnFocusTo={triggerRef.current} onClose={() => setOpen(false)} onReady={vi.fn()} />}</>;
    }
    render(<Host />);
    const trigger = screen.getByRole("button", { name: "Open history" });
    trigger.focus();
    fireEvent.click(trigger);
    expect(screen.getByLabelText(createTranslator("en")("migratedReportExport.from"))).toHaveFocus();
    fireEvent.click(screen.getByRole("button", { name: createTranslator("en")("common.cancel") }));
    await waitFor(() => expect(trigger).toHaveFocus());
  });
});
