import type {
  AdminNotification,
  AdminLicenseResponse,
  AdminSession,
  AdminUser,
  AdvancedReport,
  AuditLog,
  BillingInvoice,
  BillingPayment,
  BillingSummary,
  CompanyOperations,
  CommercialProfile,
  CompanySummary,
  CompanyProfileRequest,
  CreateCompanyRequest,
  CreateCompanyResponse,
  Credentials,
  DemoRequest,
  DemoRequestPage,
  DemoRequestStatus,
  DemoRequestAssignee,
  DemoRequestFollowUp,
  UpdateDemoRequestFollowUp,
  LoginCredentials,
  CustomerHealth,
  DashboardData,
  ErpCustomer,
  ErpProduct,
  ErpSupplier,
  ErpWarehouse,
  IntegrationEndpoint,
  InvoiceFiscalDetail,
  UpdateInvoiceFiscalRequest,
  InventoryMovement,
  InventoryStock,
  InstallationSummary,
  LicenseSummary,
  OperationalIncident,
  OperationalIncidentCancellation,
  PairingCodeResponse,
  SaasStatus,
  SalesDocument,
  SalesSummary,
  StockSnapshot,
  SupportTicket,
  SupportTicketComment,
  SyncEventView,
  SyncProjectionStatus,
  TenantDashboard,
  TenantSession,
  TenantStore,
  TenantUser,
  TaxRegime,
  TechnicalStatus,
  TaxpayerType,
  VerifactuActivationPolicy,
  FiscalStatusAdmin,
  FiscalCompanyStatusAdmin,
  LoginResponse,
  MasterImportResult,
  PaymentReconciliation,
  PlanUsage,
  OutboxFailurePage
} from "./types";
import { extractApiErrorMessage } from "./problem-detail.mjs";
import { demoRequestPagePath } from "../features/marketing/demo-request-query.mjs";
import { RequestDeadlineError, withinRequestDeadline } from "./request-deadline.mjs";
import type { AdminSummary } from "../features/dashboard/types";

const API_BASE = import.meta.env.VITE_SAAS_API_BASE_URL ?? "";
const REQUEST_TIMEOUT_MS = 20_000;
let unauthorizedHandler: ((credentials: Credentials) => void) | null = null;

export function setUnauthorizedHandler(handler: ((credentials: Credentials) => void) | null) {
  unauthorizedHandler = handler;
}

export type RequestOptions = {
  method?: "GET" | "POST" | "PUT" | "DELETE";
  body?: unknown;
  headers?: Record<string, string>;
};

export class ApiError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

export { extractApiErrorMessage };

async function fetchWithTimeout<T = Response>(input: RequestInfo | URL, init: RequestInit = {}, timeoutMs = REQUEST_TIMEOUT_MS, consume?: (response: Response) => Promise<T>): Promise<T> {
  try {
    return await withinRequestDeadline(async signal => {
      const response = await fetch(input, { ...init, signal });
      return consume ? await consume(response) : response as T;
    }, timeoutMs, init.signal);
  } catch (error) {
    if (error instanceof RequestDeadlineError) {
      throw new ApiError(408, "La solicitud ha superado el tiempo de espera");
    }
    throw error;
  }
}

function authHeader(credentials: Credentials) {
  if (!credentials.accessToken) {
    throw new ApiError(401, "La sesion no contiene un token de acceso");
  }
  return `Bearer ${credentials.accessToken}`;
}

async function publicPost<T>(path: string, body: unknown): Promise<T> {
  const response = await fetchWithTimeout(`${API_BASE}${path}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body)
  });
  if (!response.ok) {
    const text = await response.text();
    throw new ApiError(response.status, text || response.statusText || "Error de comunicacion");
  }
  if (response.status === 204) return undefined as T;
  const text = await response.text();
  return text ? (JSON.parse(text) as T) : (undefined as T);
}

async function requestText(credentials: Credentials, path: string, options: { method?: "GET" | "POST"; body?: string } = {}) {
  const response = await fetchWithTimeout(`${API_BASE}${path}`, {
    method: options.method ?? "GET",
    headers: {
      Authorization: authHeader(credentials),
      ...(credentials.companyId ? { "X-TPV-Company-Id": credentials.companyId } : {}),
      ...(options.body !== undefined ? { "Content-Type": "text/csv;charset=UTF-8" } : {})
    },
    body: options.body
  });
  if (!response.ok) {
    const text = await response.text();
    if (response.status === 401) unauthorizedHandler?.(credentials);
    throw new ApiError(response.status, text || response.statusText || "Error de comunicacion");
  }
  return response.text();
}

export async function request<T>(credentials: Credentials, path: string, options: RequestOptions = {}): Promise<T> {
  const response = await fetchWithTimeout(`${API_BASE}${path}`, {
    method: options.method ?? "GET",
    headers: {
      Authorization: authHeader(credentials),
      ...(credentials.companyId ? { "X-TPV-Company-Id": credentials.companyId } : {}),
      ...(options.body ? { "Content-Type": "application/json" } : {}),
      ...options.headers
    },
    body: options.body ? JSON.stringify(options.body) : undefined
  });

  if (!response.ok) {
    const text = await response.text();
    if (response.status === 401) unauthorizedHandler?.(credentials);
    throw new ApiError(response.status, text || response.statusText || "Error de comunicacion");
  }

  if (response.status === 204) {
    return undefined as T;
  }

  const text = await response.text();
  return text ? (JSON.parse(text) as T) : (undefined as T);
}

export async function requestBinary(credentials: Credentials, path: string, options: {
  method?: "GET" | "POST"; body?: unknown; signal?: AbortSignal;
} = {}): Promise<Blob> {
  return fetchWithTimeout(`${API_BASE}${path}`, {
    method: options.method ?? "GET",
    cache: "no-store",
    signal: options.signal,
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
    headers: { Authorization: authHeader(credentials),
      ...(credentials.companyId ? { "X-TPV-Company-Id": credentials.companyId } : {}),
      ...(options.body !== undefined ? { "Content-Type": "application/json" } : {}) }
  }, 60_000, async response => {
    if (!response.ok) {
      if (response.status === 401) unauthorizedHandler?.(credentials);
      const text = await response.text();
      throw new ApiError(response.status, extractApiErrorMessage(text) || response.statusText || "No se pudo descargar el archivo autorizado");
    }
    return response.blob();
  });
}

// The inbox keeps its deadline active through JSON/error body consumption.
export async function inboxRequest<T>(credentials: Credentials, path: string, options: RequestOptions = {}): Promise<T> {
  return fetchWithTimeout(`${API_BASE}${path}`, {
    method: options.method ?? "GET",
    cache: "no-store",
    headers: { Authorization: authHeader(credentials), Accept: "application/json", ...(options.body ? { "Content-Type": "application/json" } : {}) },
    body: options.body ? JSON.stringify(options.body) : undefined
  }, REQUEST_TIMEOUT_MS, async response => {
    if (response.status === 401) unauthorizedHandler?.(credentials);
    const text = await response.text();
    if (!response.ok) throw new ApiError(response.status, text || response.statusText || "Error de comunicacion");
    if (response.status === 204) return undefined as T;
    if (!/\bapplication\/(?:[\w.+-]+\+)?json\b/i.test(response.headers.get("Content-Type") ?? "")) throw new ApiError(502, "Respuesta no valida");
    return JSON.parse(text) as T;
  });
}

export const api = {
  demoRequests(credentials: Credentials, filters: { page: number; size: number; status?: DemoRequestStatus; query?: string }) {
    return inboxRequest<DemoRequestPage>(credentials, demoRequestPagePath(filters));
  },
  updateDemoRequestStatus(credentials: Credentials, id: string, status: DemoRequestStatus, expectedStatus: DemoRequestStatus) {
    return inboxRequest<DemoRequest>(credentials, `/api/v1/admin/demo-requests/${encodeURIComponent(id)}/status`, { method: "PUT", body: { status, expectedStatus } });
  },
  demoRequestAssignees(credentials: Credentials) {
    return inboxRequest<DemoRequestAssignee[]>(credentials, "/api/v1/admin/demo-requests/assignees");
  },
  demoRequestFollowUp(credentials: Credentials, id: string) {
    return inboxRequest<DemoRequestFollowUp>(credentials, `/api/v1/admin/demo-requests/${encodeURIComponent(id)}/follow-up`);
  },
  updateDemoRequestFollowUp(credentials: Credentials, id: string, body: UpdateDemoRequestFollowUp) {
    return inboxRequest<DemoRequestFollowUp>(credentials, `/api/v1/admin/demo-requests/${encodeURIComponent(id)}/follow-up`, { method: "PUT", body });
  },
  tenantLogin(credentials: LoginCredentials) {
    return publicPost<LoginResponse>("/api/v1/auth/tenant/login", credentials);
  },
  login(credentials: LoginCredentials) {
    return publicPost<LoginResponse>("/api/v1/auth/admin/login", credentials);
  },

  changeOwnPassword(credentials: Credentials, payload: { currentPassword: string; newPassword: string }) {
    return request<void>(credentials, "/api/v1/auth/password/change", { method: "POST", body: payload });
  },

  requestPasswordRecovery(username: string) {
    return publicPost<void>("/api/v1/auth/password/recovery/request", { username });
  },

  confirmPasswordRecovery(payload: { token: string; newPassword: string }) {
    return publicPost<void>("/api/v1/auth/password/recovery/confirm", payload);
  },

  async logout(credentials: Credentials) {
    if (!credentials.accessToken) return;
    await fetchWithTimeout(`${API_BASE}/api/v1/auth/logout`, {
      method: "POST",
      headers: { Authorization: authHeader(credentials) }
    });
  },

  summary(credentials: Credentials, query = "") {
    return request<AdminSummary>(credentials, "/api/v1/admin/summary" + (query ? `?${query}` : ""));
  },

  dashboard(credentials: Credentials): Promise<DashboardData> {
    return Promise.all([
      this.licenses(credentials),
      this.installations(credentials),
      this.users(credentials),
      this.audit(credentials),
      this.salesSummary(credentials),
      this.events(credentials),
      this.advancedReports(credentials).catch(() => null),
    ]).then(([licenses, installations, users, audit, salesSummary, events, advancedReport]) => ({
      licenses,
      installations,
      users,
      audit,
      salesSummary,
      events,
      advancedReport,
    }));
  },

  licenses(credentials: Credentials) {
    return request<LicenseSummary[]>(credentials, "/api/v1/admin/licenses");
  },

  verifactuActivationPolicies(credentials: Credentials) {
    return request<VerifactuActivationPolicy[]>(credentials, "/api/v1/admin/verifactu-activation-policies");
  },

  updateVerifactuActivationPolicy(
    credentials: Credentials,
    taxpayerType: TaxpayerType,
    payload: { activationDate: string; reason: string }
  ) {
    return request<VerifactuActivationPolicy>(
      credentials,
      `/api/v1/admin/verifactu-activation-policies/${encodeURIComponent(taxpayerType)}`,
      { method: "PUT", body: payload }
    );
  },

  installations(credentials: Credentials) {
    return request<InstallationSummary[]>(credentials, "/api/v1/admin/installations");
  },

  revokeInstallation(credentials: Credentials, installationId: string, reason: string) {
    return request<InstallationSummary>(
      credentials,
      `/api/v1/admin/installations/${encodeURIComponent(installationId)}/revoke`,
      { method: "POST", body: { reason } }
    );
  },

  users(credentials: Credentials) {
    return request<AdminUser[]>(credentials, "/api/v1/admin/users");
  },

  audit(credentials: Credentials) {
    return request<AuditLog[]>(credentials, "/api/v1/admin/audit");
  },

  session(credentials: Credentials) {
    return request<AdminSession>(credentials, "/api/v1/admin/me");
  },

  companies(credentials: Credentials) {
    return request<CompanySummary[]>(credentials, "/api/v1/admin/companies");
  },

  companyProfile(credentials: Credentials, companyId: string) {
    return request<CompanySummary>(credentials, `/api/v1/admin/companies/${companyId}/profile`);
  },

  saveCompanyProfile(credentials: Credentials, companyId: string, payload: CompanyProfileRequest) {
    return request<CompanySummary>(credentials, `/api/v1/admin/companies/${companyId}/profile`, {
      method: "PUT", body: payload,
    });
  },

  createCompany(credentials: Credentials, payload: CreateCompanyRequest) {
    return request<CreateCompanyResponse>(credentials, "/api/v1/admin/companies", {
      method: "POST",
      body: payload
    });
  },

  editCompany(
    credentials: Credentials,
    companyId: string,
    payload: {
      name: string;
      taxpayerType: TaxpayerType;
      commercialProfile: CommercialProfile;
      companyAddress: import("./types").FiscalAddress;
    }
  ) {
    return request<CompanySummary>(credentials, `/api/v1/admin/companies/${companyId}`, {
      method: "PUT",
      body: payload
    });
  },

  companyOperations(credentials: Credentials, companyId: string) {
    return request<CompanyOperations>(credentials, `/api/v1/admin/companies/${companyId}/operations`);
  },

  updateCompanyOperations(credentials: Credentials, companyId: string, payload: Partial<Omit<CompanyOperations, "companyId">>) {
    return request<CompanyOperations>(credentials, `/api/v1/admin/companies/${companyId}/operations`, {
      method: "PUT",
      body: payload
    });
  },

  notifications(credentials: Credentials) {
    return request<AdminNotification[]>(credentials, "/api/v1/admin/notifications");
  },

  markNotificationRead(credentials: Credentials, notificationId: string) {
    return request<void>(credentials, `/api/v1/admin/notifications/${encodeURIComponent(notificationId)}/read`, {
      method: "PUT"
    });
  },

  technicalStatus(credentials: Credentials) {
    return request<TechnicalStatus>(credentials, "/api/v1/admin/technical-status");
  },

  saasStatus(credentials: Credentials) {
    return request<SaasStatus>(credentials, "/api/v1/admin/status");
  },

  billingSummary(credentials: Credentials) {
    return request<BillingSummary>(credentials, "/api/v1/admin/billing-summary");
  },

  billingInvoices(credentials: Credentials, companyId: string) {
    return request<BillingInvoice[]>(credentials, `/api/v1/admin/companies/${companyId}/invoices`);
  },

  createBillingInvoice(
    credentials: Credentials,
    companyId: string,
    payload: { number: string; concept: string; amount: string; currency: string; issuedAt: string; dueAt: string }
  ) {
    return request<BillingInvoice>(credentials, `/api/v1/admin/companies/${companyId}/invoices`, {
      method: "POST",
      body: payload
    });
  },

  invoiceFiscalDetail(credentials: Credentials, invoiceId: string) {
    return request<InvoiceFiscalDetail>(credentials, `/api/v1/admin/invoices/${encodeURIComponent(invoiceId)}/fiscal`);
  },

  updateInvoiceFiscal(credentials: Credentials, invoiceId: string, payload: UpdateInvoiceFiscalRequest) {
    return request<InvoiceFiscalDetail>(credentials, `/api/v1/admin/invoices/${encodeURIComponent(invoiceId)}/fiscal`, {
      method: "PUT",
      body: payload
    });
  },

  planUsage(credentials: Credentials, companyId: string) {
    return request<PlanUsage>(credentials, `/api/v1/admin/companies/${encodeURIComponent(companyId)}/plan-usage`);
  },

  paymentReconciliations(credentials: Credentials, companyId: string) {
    return request<PaymentReconciliation[]>(credentials, `/api/v1/admin/companies/${encodeURIComponent(companyId)}/reconciliations`);
  },

  createPaymentReconciliation(credentials: Credentials, companyId: string, payload: {
    paymentId: string | null;
    provider: string;
    externalReference: string;
    amount: string;
    currency: string;
    bookedAt: string;
    notes: string;
  }) {
    return request<PaymentReconciliation>(credentials, `/api/v1/admin/companies/${encodeURIComponent(companyId)}/reconciliations`, {
      method: "POST",
      body: payload
    });
  },

  createBillingPayment(
    credentials: Credentials,
    invoiceId: string,
    payload: { amount: string; method: string; paidAt: string; reference: string }
  ) {
    return request<BillingPayment>(credentials, `/api/v1/admin/invoices/${invoiceId}/payments`, {
      method: "POST",
      body: payload
    });
  },

  outboxFailures(credentials: Credentials, options: { channel?: "SECURITY" | "INTEGRATION"; limit?: number; cursor?: string } = {}) {
    const params = new URLSearchParams();
    if (options.channel) params.set("channel", options.channel);
    params.set("limit", String(options.limit ?? 50));
    if (options.cursor) params.set("cursor", options.cursor);
    return request<OutboxFailurePage>(credentials, `/api/v1/admin/outbox/failures?${params.toString()}`);
  },

  resolveOutboxFailure(
    credentials: Credentials,
    channel: "SECURITY" | "INTEGRATION",
    id: string,
    action: "requeue" | "acknowledge",
    reason: string
  ) {
    const resource = channel === "SECURITY" ? "security" : "integrations";
    return request<void>(credentials, `/api/v1/admin/outbox/${resource}/${encodeURIComponent(id)}/${action}`, {
      method: "POST",
      body: { reason }
    });
  },

  salesDocuments(credentials: Credentials, companyId: string) {
    return request<SalesDocument[]>(credentials, `/api/v1/admin/companies/${companyId}/sales-documents`);
  },

  createSalesDocument(
    credentials: Credentials,
    companyId: string,
    payload: { storeId: string | null; documentNumber: string; customerCode: string; total: string; currency: string; status: string; issuedAt: string }
  ) {
    return request<SalesDocument>(credentials, `/api/v1/admin/companies/${companyId}/sales-documents`, {
      method: "POST",
      body: payload
    });
  },

  inventoryMovements(credentials: Credentials, companyId: string) {
    return request<InventoryMovement[]>(credentials, `/api/v1/admin/companies/${companyId}/inventory-movements`);
  },

  createInventoryMovement(
    credentials: Credentials,
    companyId: string,
    payload: { warehouseCode: string; productSku: string; movementType: string; quantity: string; reason: string; movedAt: string }
  ) {
    return request<InventoryMovement>(credentials, `/api/v1/admin/companies/${companyId}/inventory-movements`, {
      method: "POST",
      body: payload
    });
  },

  inventoryStock(credentials: Credentials, companyId: string) {
    return request<InventoryStock[]>(credentials, `/api/v1/admin/companies/${companyId}/inventory-stock`);
  },

  integrations(credentials: Credentials) {
    return request<IntegrationEndpoint[]>(credentials, "/api/v1/admin/integrations");
  },

  createIntegration(
    credentials: Credentials,
    payload: { companyId: string | null; name: string; integrationType: string; status: string; targetUrl: string; apiKey: string }
  ) {
    return request<IntegrationEndpoint>(credentials, "/api/v1/admin/integrations", {
      method: "POST",
      body: payload
    });
  },

  markIntegrationSynced(credentials: Credentials, integrationId: string, idempotencyKey: string) {
    return request<IntegrationEndpoint>(credentials, `/api/v1/admin/integrations/${integrationId}/sync`, {
      method: "POST", headers: { "Idempotency-Key": idempotencyKey }
    });
  },

  advancedReports(credentials: Credentials) {
    return request<AdvancedReport>(credentials, "/api/v1/admin/reports/advanced");
  },

  tenantUsers(credentials: Credentials, companyId: string) {
    return request<TenantUser[]>(credentials, `/api/v1/admin/companies/${companyId}/tenant-users`);
  },

  createTenantUser(credentials: Credentials, companyId: string, payload: { username: string; password: string; roleName: string }) {
    return request<TenantUser>(credentials, `/api/v1/admin/companies/${companyId}/tenant-users`, {
      method: "POST",
      body: payload
    });
  },

  changeTenantPassword(credentials: Credentials, username: string, password: string) {
    return request<void>(credentials, `/api/v1/admin/tenant-users/${encodeURIComponent(username)}/password`, {
      method: "PUT",
      body: { password }
    });
  },

  deactivateTenantUser(credentials: Credentials, username: string) {
    return request<void>(credentials, `/api/v1/admin/tenant-users/${encodeURIComponent(username)}`, {
      method: "DELETE"
    });
  },

  erpCustomers(credentials: Credentials, companyId: string) {
    return request<ErpCustomer[]>(credentials, `/api/v1/admin/companies/${companyId}/erp/customers`);
  },

  createErpCustomer(
    credentials: Credentials,
    companyId: string,
    payload: { code?: string; name: string; taxId: string; documentType?: string; email: string; phone: string }
  ) {
    return request<ErpCustomer>(credentials, `/api/v1/admin/companies/${companyId}/erp/customers`, {
      method: "POST",
      body: payload
    });
  },

  deactivateErpCustomer(credentials: Credentials, companyId: string, id: string) {
    return request<ErpCustomer>(credentials, `/api/v1/admin/companies/${companyId}/erp/customers/${id}`, {
      method: "DELETE"
    });
  },

  erpProducts(credentials: Credentials, companyId: string) {
    return request<ErpProduct[]>(credentials, `/api/v1/admin/companies/${companyId}/erp/products`);
  },

  createErpProduct(
    credentials: Credentials,
    companyId: string,
    payload: { sku: string; name: string; category: string; price: string; taxRate: string; minStock: string }
  ) {
    return request<ErpProduct>(credentials, `/api/v1/admin/companies/${companyId}/erp/products`, {
      method: "POST",
      body: payload
    });
  },

  deactivateErpProduct(credentials: Credentials, companyId: string, id: string) {
    return request<ErpProduct>(credentials, `/api/v1/admin/companies/${companyId}/erp/products/${id}`, {
      method: "DELETE"
    });
  },

  erpSuppliers(credentials: Credentials, companyId: string) {
    return request<ErpSupplier[]>(credentials, `/api/v1/admin/companies/${companyId}/erp/suppliers`);
  },

  createErpSupplier(
    credentials: Credentials,
    companyId: string,
    payload: { code: string; name: string; taxId: string; documentType?: string; email: string; phone: string }
  ) {
    return request<ErpSupplier>(credentials, `/api/v1/admin/companies/${companyId}/erp/suppliers`, {
      method: "POST",
      body: payload
    });
  },

  deactivateErpSupplier(credentials: Credentials, companyId: string, id: string) {
    return request<ErpSupplier>(credentials, `/api/v1/admin/companies/${companyId}/erp/suppliers/${id}`, {
      method: "DELETE"
    });
  },

  erpWarehouses(credentials: Credentials, companyId: string) {
    return request<ErpWarehouse[]>(credentials, `/api/v1/admin/companies/${companyId}/erp/warehouses`);
  },

  createErpWarehouse(credentials: Credentials, companyId: string, payload: { code: string; name: string; address: string }) {
    return request<ErpWarehouse>(credentials, `/api/v1/admin/companies/${companyId}/erp/warehouses`, {
      method: "POST",
      body: payload
    });
  },

  deactivateErpWarehouse(credentials: Credentials, companyId: string, id: string) {
    return request<ErpWarehouse>(credentials, `/api/v1/admin/companies/${companyId}/erp/warehouses/${id}`, {
      method: "DELETE"
    });
  },

  customerHealth(credentials: Credentials) {
    return request<CustomerHealth[]>(credentials, "/api/v1/admin/health");
  },

  companyHealth(credentials: Credentials, companyId: string) {
    return request<CustomerHealth>(credentials, `/api/v1/admin/companies/${companyId}/health`);
  },

  supportTickets(credentials: Credentials, companyId: string) {
    return request<SupportTicket[]>(credentials, `/api/v1/admin/companies/${companyId}/tickets`);
  },

  createSupportTicket(credentials: Credentials, companyId: string, payload: { title: string; description: string; priority: string }) {
    return request<SupportTicket>(credentials, `/api/v1/admin/companies/${companyId}/tickets`, {
      method: "POST",
      body: payload
    });
  },

  updateSupportTicket(credentials: Credentials, ticketId: string, payload: { status: string; priority?: string; expectedInterventionVersion?: number | null; expectedTicketStatus?: string }) {
    return request<SupportTicket>(credentials, `/api/v1/admin/tickets/${ticketId}`, {
      method: "PUT",
      body: payload
    });
  },

  supportTicketComments(credentials: Credentials, ticketId: string) {
    return request<SupportTicketComment[]>(credentials, `/api/v1/admin/tickets/${ticketId}/comments`);
  },

  createSupportTicketComment(credentials: Credentials, ticketId: string, message: string, requestId?: string) {
    return request<SupportTicketComment>(credentials, `/api/v1/admin/tickets/${ticketId}/comments`, {
      method: "POST",
      body: { message, ...(requestId ? { requestId } : {}) }
    });
  },

  renewLicense(credentials: Credentials, reference: string, payload: { validUntil: string; maxWindows: number; maxPda: number }) {
    return request<AdminLicenseResponse>(credentials, `/api/v1/admin/licenses/${encodeURIComponent(reference)}/renew`, {
      method: "POST",
      body: payload
    });
  },

  blockLicense(credentials: Credentials, reference: string) {
    return request<AdminLicenseResponse>(credentials, `/api/v1/admin/licenses/${encodeURIComponent(reference)}/block`, {
      method: "POST"
    });
  },

  unblockLicense(credentials: Credentials, reference: string) {
    return request<AdminLicenseResponse>(credentials, `/api/v1/admin/licenses/${encodeURIComponent(reference)}/unblock`, {
      method: "POST"
    });
  },

  regeneratePairingCode(credentials: Credentials, reference: string) {
    return request<PairingCodeResponse>(credentials, `/api/v1/admin/licenses/${encodeURIComponent(reference)}/pairing-codes`, {
      method: "POST"
    });
  },

  createUser(credentials: Credentials, payload: { username: string; password: string }) {
    return request<AdminUser>(credentials, "/api/v1/admin/users", {
      method: "POST",
      body: payload
    });
  },

  changePassword(credentials: Credentials, username: string, password: string) {
    return request<void>(credentials, `/api/v1/admin/users/${encodeURIComponent(username)}/password`, {
      method: "PUT",
      body: { password }
    });
  },

  activateUser(credentials: Credentials, username: string, password: string) {
    return request<void>(credentials, `/api/v1/admin/users/${encodeURIComponent(username)}/activation`, {
      method: "PUT",
      body: { password }
    });
  },

  deactivateUser(credentials: Credentials, username: string) {
    return request<void>(credentials, `/api/v1/admin/users/${encodeURIComponent(username)}`, {
      method: "DELETE"
    });
  },

  events(credentials: Credentials, companyId?: string, storeId?: string) {
    return request<SyncEventView[]>(credentials, syncPath("/api/v1/admin/sync/events", companyId, storeId));
  },

  fiscalProvisioning(credentials: Credentials, companyId: string) {
    return request<import("./types").FiscalProvisioning>(
      credentials, `/api/v1/admin/companies/${companyId}/fiscal-provisioning`
    );
  },

  updateFiscalProvisioning(
    credentials: Credentials,
    companyId: string,
    payload: {
      companyAddress: import("./types").FiscalAddress;
      stores: Array<{
        storeId: string;
        storeAddress: import("./types").FiscalAddress;
        timeZoneId: string;
      }>;
    }
  ) {
    return request<import("./types").FiscalProvisioning>(
      credentials,
      `/api/v1/admin/companies/${companyId}/fiscal-provisioning`,
      { method: "PUT", body: payload }
    );
  },

  syncProjectionStatus(credentials: Credentials, companyId?: string, storeId?: string) {
    return request<SyncProjectionStatus>(credentials, syncPath("/api/v1/admin/sync/projection-status", companyId, storeId));
  },

  sales(credentials: Credentials, companyId?: string, storeId?: string) {
    return request<SyncEventView[]>(credentials, syncPath("/api/v1/admin/sync/sales", companyId, storeId));
  },

  salesSummary(credentials: Credentials, companyId?: string, storeId?: string) {
    return request<SalesSummary>(credentials, syncPath("/api/v1/admin/sync/sales-summary", companyId, storeId));
  },

  stockMovements(credentials: Credentials, companyId?: string, storeId?: string) {
    return request<SyncEventView[]>(credentials, syncPath("/api/v1/admin/sync/stock-movements", companyId, storeId));
  },

  stockCurrent(credentials: Credentials, companyId?: string, storeId?: string) {
    return request<StockSnapshot[]>(credentials, syncPath("/api/v1/admin/sync/stock-current", companyId, storeId));
  },

  cashClosures(credentials: Credentials, companyId?: string, storeId?: string) {
    return request<SyncEventView[]>(credentials, syncPath("/api/v1/admin/sync/cash-closures", companyId, storeId));
  },

  operationalIncidents(credentials: Credentials, companyId?: string) {
    return request<OperationalIncident[]>(
      credentials,
      syncPath("/api/v1/admin/operational-incidents", companyId)
    );
  },

  cancelMemberCategoryBootstrapIncident(
    credentials: Credentials,
    companyId: string,
    bootstrapId: string,
    payload: { commandId: string; expectedStatus: string; reason: string }
  ) {
    return request<OperationalIncidentCancellation>(
      credentials,
      `/api/v1/admin/operational-incidents/companies/${encodeURIComponent(companyId)}/member-category-bootstraps/${encodeURIComponent(bootstrapId)}/cancel`,
      { method: "POST", body: payload }
    );
  },

  fiscalStatus(credentials: Credentials, companyId?: string) {
    const path = companyId
      ? `/api/v1/admin/fiscal-status/companies/${encodeURIComponent(companyId)}`
      : "/api/v1/admin/fiscal-status";
    return request<FiscalStatusAdmin[]>(credentials, path);
  },

  fiscalCompanyStatus(credentials: Credentials) {
    return request<FiscalCompanyStatusAdmin[]>(credentials, "/api/v1/admin/fiscal-status/companies");
  },

  tenantSession(credentials: Credentials) {
    return request<TenantSession>(credentials, "/api/v1/tenant/me");
  },

  tenantDashboard(credentials: Credentials) {
    return request<TenantDashboard>(credentials, "/api/v1/tenant/dashboard");
  },

  tenantLicenses(credentials: Credentials) {
    return request<LicenseSummary[]>(credentials, "/api/v1/tenant/licenses");
  },

  tenantStores(credentials: Credentials) {
    return request<TenantStore[]>(credentials, "/api/v1/tenant/stores");
  },

  tenantTickets(credentials: Credentials) {
    return request<SupportTicket[]>(credentials, "/api/v1/tenant/tickets");
  },

  tenantInvoices(credentials: Credentials) {
    return request<BillingInvoice[]>(credentials, "/api/v1/tenant/invoices");
  },

  tenantErpCustomers(credentials: Credentials) {
    return request<ErpCustomer[]>(credentials, "/api/v1/tenant/erp/customers");
  },

  async exportTenantMasterCsv(credentials: Credentials, resource: string) {
    const text = await requestText(credentials, `/api/v1/tenant/erp/${encodeURIComponent(resource)}/csv`);
    if (!text.trim()) throw new ApiError(502, "El servidor devolvio una respuesta CSV vacia");
    return text;
  },

  async importTenantMasterCsv(credentials: Credentials, resource: string, csv: string) {
    const text = await requestText(credentials, `/api/v1/tenant/erp/${encodeURIComponent(resource)}/csv`, { method: "POST", body: csv });
    if (!text.trim()) throw new ApiError(502, "El servidor devolvio una respuesta vacia al importar CSV");
    try {
      return JSON.parse(text) as MasterImportResult;
    } catch {
      throw new ApiError(502, "El servidor devolvio un resultado de importacion CSV invalido");
    }
  },

  createTenantErpCustomer(credentials: Credentials, payload: { code?: string; name: string; taxId: string; documentType?: string; email: string; phone: string }) {
    return request<ErpCustomer>(credentials, "/api/v1/tenant/erp/customers", {
      method: "POST",
      body: payload
    });
  },

  tenantErpProducts(credentials: Credentials) {
    return request<ErpProduct[]>(credentials, "/api/v1/tenant/erp/products");
  },

  createTenantErpProduct(
    credentials: Credentials,
    payload: { sku: string; name: string; category: string; price: string; taxRate: string; minStock: string }
  ) {
    return request<ErpProduct>(credentials, "/api/v1/tenant/erp/products", {
      method: "POST",
      body: payload
    });
  },

  tenantErpSuppliers(credentials: Credentials) {
    return request<ErpSupplier[]>(credentials, "/api/v1/tenant/erp/suppliers");
  },

  createTenantErpSupplier(credentials: Credentials, payload: { code: string; name: string; taxId: string; documentType?: string; email: string; phone: string }) {
    return request<ErpSupplier>(credentials, "/api/v1/tenant/erp/suppliers", {
      method: "POST",
      body: payload
    });
  },

  tenantErpWarehouses(credentials: Credentials) {
    return request<ErpWarehouse[]>(credentials, "/api/v1/tenant/erp/warehouses");
  },

  createTenantErpWarehouse(credentials: Credentials, payload: { code: string; name: string; address: string }) {
    return request<ErpWarehouse>(credentials, "/api/v1/tenant/erp/warehouses", {
      method: "POST",
      body: payload
    });
  },

  createTenantTicket(credentials: Credentials, payload: { title: string; description: string; priority: string }) {
    return request<SupportTicket>(credentials, "/api/v1/tenant/tickets", {
      method: "POST",
      body: payload
    });
  }
};

function syncPath(path: string, companyId?: string, storeId?: string) {
  const params = new URLSearchParams();
  if (companyId) params.set("companyId", companyId);
  if (storeId) params.set("storeId", storeId);
  const query = params.toString();
  return query ? `${path}?${query}` : path;
}
