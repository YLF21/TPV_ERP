import { apiProblemCode } from "../api/client";

/** Invoice validation belongs to the backend; this only turns its rejection into UI guidance. */
export function invoicePartyTaxIdErrorKey(failure: unknown): string | null {
  switch (apiProblemCode(failure)) {
    case "INVOICE_PARTY_TAX_ID_REQUIRED": return "party.invoiceTaxId.required";
    case "INVOICE_PARTY_TAX_ID_INVALID": return "party.invoiceTaxId.invalid";
    default: return null;
  }
}
