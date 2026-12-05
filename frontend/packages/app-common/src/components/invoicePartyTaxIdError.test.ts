import { describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { invoicePartyTaxIdErrorKey } from "./invoicePartyTaxIdError";

describe("invoicePartyTaxIdErrorKey", () => {
  it("maps the backend invoice gate without treating other party errors as tax ID failures", () => {
    expect(invoicePartyTaxIdErrorKey(new ApiError("", 422, { code: "INVOICE_PARTY_TAX_ID_REQUIRED" })))
      .toBe("party.invoiceTaxId.required");
    expect(invoicePartyTaxIdErrorKey(new ApiError("", 422, { code: "INVOICE_PARTY_TAX_ID_INVALID" })))
      .toBe("party.invoiceTaxId.invalid");
    expect(invoicePartyTaxIdErrorKey(new ApiError("", 422, { code: "CUSTOMER_ADDRESS_REQUIRED" })))
      .toBeNull();
  });
});
