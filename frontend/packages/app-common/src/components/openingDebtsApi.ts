import { apiRequest } from "../api/client";
import type { PaymentMethodView } from "../sale/paymentMethods";

export type OpeningDebtParty = "customers" | "suppliers";
export type OpeningDebt = {
  id: string;
  partyId: string;
  partyName: string;
  sourceReference: string;
  supplier: boolean;
  date: string;
  status: string;
  opening: string;
  paid: string;
  outstanding: string;
  version: number;
};
export type OpeningDebtPayment = {
  requestId: string;
  methodId: string;
  amount: string;
  reference: string | null;
  transferDate: string | null;
  denominations?: { denomination: number; quantity: number }[];
  authorizerUsername?: string;
  authorizerPassword?: string;
};
export type OpeningDebtPaymentResult = { paymentId: string; debt: OpeningDebt };

export function loadOpeningDebts(
  party: OpeningDebtParty,
  partyId: string,
  offset: number,
  token?: string,
  request: typeof apiRequest = apiRequest,
) {
  return request<OpeningDebt[]>(`/opening-debts/${party}?partyId=${encodeURIComponent(partyId)}&offset=${offset}&limit=50`, { token });
}

export function loadOpeningDebtPaymentMethods(
  party: OpeningDebtParty,
  token?: string,
  request: typeof apiRequest = apiRequest,
) {
  return request<PaymentMethodView[]>(`/opening-debts/${party}/payment-methods`, { token });
}

export function payOpeningDebt(
  party: OpeningDebtParty,
  partyId: string,
  debtId: string,
  payment: OpeningDebtPayment,
  token?: string,
  request: typeof apiRequest = apiRequest,
) {
  return request<OpeningDebtPaymentResult>(`/opening-debts/${party}/${encodeURIComponent(debtId)}/payments?partyId=${encodeURIComponent(partyId)}`, {
    token,
    method: "POST",
    body: payment,
  });
}
