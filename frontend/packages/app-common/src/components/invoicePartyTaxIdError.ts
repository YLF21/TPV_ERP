import { apiProblemCode } from "../api/client";

/** Invoice validation belongs to the backend; this only turns its rejection into UI guidance. */
export function invoicePartyTaxIdErrorKey(failure: unknown, prefix = "party.invoiceTaxId"): string | null {
  switch (apiProblemCode(failure)) {
    case "INVOICE_PARTY_TAX_ID_REQUIRED": return `${prefix}.required`;
    case "INVOICE_PARTY_TAX_ID_INVALID": return `${prefix}.invalid`;
    default: return null;
  }
}
