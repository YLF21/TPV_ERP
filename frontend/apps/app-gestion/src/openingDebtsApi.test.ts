import { describe, expect, it, vi } from "vitest";
import type { apiRequest } from "@tpverp/app-common";
import { loadOpeningDebtPaymentMethods, loadOpeningDebts, payOpeningDebt } from "./openingDebtsApi";

describe("opening debts API", () => {
  it("reads a bounded page and payment methods through the debt permission boundary", async () => {
    const request = vi.fn().mockResolvedValue([]);
    await loadOpeningDebts("customers", 50, "token", request as unknown as typeof apiRequest);
    await loadOpeningDebtPaymentMethods("customers", "token", request as unknown as typeof apiRequest);
    expect(request).toHaveBeenNthCalledWith(1, "/opening-debts/customers?offset=50&limit=50", { token: "token" });
    expect(request).toHaveBeenNthCalledWith(2, "/opening-debts/customers/payment-methods", { token: "token" });
  });

  it("sends an exact decimal amount and stable idempotency identifier", async () => {
    const request = vi.fn().mockResolvedValue({});
    const payment = { requestId: "00000000-0000-4000-8000-000000000001", methodId: "method-id", amount: "12.34",
      reference: "TR-1", transferDate: "2026-09-26" };
    await payOpeningDebt("suppliers", "debt/id", payment, "token", request as unknown as typeof apiRequest);
    expect(request).toHaveBeenCalledWith("/opening-debts/suppliers/debt%2Fid/payments", {
      token: "token", method: "POST", body: payment,
    });
  });
});
