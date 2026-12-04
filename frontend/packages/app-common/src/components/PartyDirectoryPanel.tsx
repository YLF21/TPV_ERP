import { OpeningDebtsPanel, canReadOpeningDebts } from "./OpeningDebtsPanel";
import { ErpConfirmDialog } from "./ErpConfirmDialog";
import { useTableArrowRepeat } from "./useTableArrowRepeat";
import { useTableInitialFocus } from "./useTableInitialFocus";
import { ensureTableRowVisible } from "./ensureTableRowVisible";
import { useEffect, useId, useMemo, useRef, useState, type ReactNode } from "react";
import { apiProblemCode, apiRequest } from "../api/client";
import type { AppKind, LocaleCode, Permission, TerminalContext, UserSession } from "../types";
import { createTranslator } from "../i18n/LocalizedMessages";
import { ErpListSelect } from "./ErpListSelect";
import { compactListFilter, listFilterChips, listFilterValues, matchesListFilter } from "./listFilterValues";
import { ErpSelect } from "./ErpSelect";
import { ErpFilterChips, type ErpFilterChip } from "./ErpFilterChips";
import { MemberLoyaltyPanel } from "./MemberLoyaltyPanel";
import { PartyFormFields, type CommercialChannelOption } from "./PartyFormFields";
import { TableLayoutHeaderCell } from "./TableLayoutHeaderCell";
import { clampTableColumnWidth, visibleTableColumns } from "./tableLayoutPreferences";
import type { TableColumnDefinition, TableLayout } from "./tableLayoutPreferences";
import { useTableLayoutPreference } from "./useTableLayoutPreference";
import { SafeRetirementDialog, type RetirementResult } from "./SafeRetirementDialog";
import { CustomerDocumentsDialog } from "./CustomerDocumentsDialog";
import { CentralCustomerReuse } from "./CentralCustomerReuse";
import { WindowCloseButton } from "./WindowCloseButton";
import { DialogDismissButton } from "./DialogDismissButton";
import { ShortcutButtonLabel } from "./ShortcutButtonLabel";
import { GestionSearchFrame } from "./GestionSearchFrame";
import "./ErpListFilterPanel.css";
import { Archive, FilePdf, FileXls, PencilSimple, Plus } from "@phosphor-icons/react";
import { savePartyDirectoryExport } from "./partyDirectoryExport";
import { customerDocumentType, customerIdentityFailure } from "./customerDocumentIdentity";
import { CustomerDocumentValidation, ExistingCustomerNotice, type ExistingCentralCustomer } from "./CustomerDocumentValidation";
import { CustomerAddressBookHeading } from "./CustomerAddressBookHeading";
import { customerContactRequests, firstInvalidCustomerContact, formWithDefaultContact, uppercaseContactLocation } from "./customerContactAddresses";
import { customerAddressError, useCustomerAddressBookEditor } from "./useCustomerAddressBookEditor";
import stockFilterIcon from "../assets/stock/filter.png";
import "./PartyDirectoryBase.css";
import "./PartyDirectoryFilters.css";
import "./PartyDirectoryDesktop.css";
import "./PartyDirectoryVenta.css";
import "./PartyCustomerEditor.css";
import type { CustomerContactAddress, CustomerAddressSyncStatus } from "./customerContactAddresses";

export type PartyDirectoryKind = "customers" | "members" | "suppliers";
export type PartyStatusFilter = "all" | "active" | "inactive" | readonly string[];
export type PartyDirectoryColumnKey = "code" | "name" | "document" | "phone" | "email" | "location" | "balance" | "status" | "debt" | "creditEnabled" | "creditLimit" | "creditBlocked" | "paymentTermDays" | "discount" | "isMember" | "category" | "points" | "memberSince" | "tradeName" | "address" | "postalCode" | "country" | "notes" | "commercialConsent";
export type PartyDirectorySort = { column: PartyDirectoryColumnKey; direction: "asc" | "desc" };
type AddressFilter = "location" | "country";
type PartyDirectoryFilterField = AddressFilter | "category" | "creditEnabled" | "creditBlocked" | "isMember" | "commercialConsent" | "debt";
export type PartyDirectoryFieldFilters = Partial<Record<PartyDirectoryFilterField, string | readonly string[]>>;

function partyDirectoryFilterFields(kind: PartyDirectoryKind): PartyDirectoryFilterField[] {
  const fields: PartyDirectoryFilterField[] = ["location", "country"];
  if (kind === "members") fields.push("category");
  if (kind !== "suppliers") fields.push("debt", "creditEnabled", "creditBlocked");
  if (kind === "customers") fields.push("isMember", "commercialConsent");
  return fields;
}

type DirectoryAddressOption = { location?: string | null; country?: string | null };

type PartyDirectoryPreferences = {
  query: string;
  statusFilter: PartyStatusFilter;
  sort: PartyDirectorySort;
  fieldFilters: PartyDirectoryFieldFilters;
};

export type PartyDirectoryPanelProps = {
  app?: AppKind;
  kind: PartyDirectoryKind;
  locale: LocaleCode;
  session: UserSession;
  terminalContext?: TerminalContext;
  onOpenCustomerReceivables?: (customerId: string) => void;
  allowSafeRetirement?: boolean;
  headerExtra?: ReactNode;
};

const sharedPartyColumnDefinitions = [
  { key: "code", defaultWidth: 105 },
  { key: "name", defaultWidth: 250 },
  { key: "document", defaultWidth: 160 },
  { key: "phone", defaultWidth: 130 },
  { key: "email", defaultWidth: 240 }
] as const satisfies readonly TableColumnDefinition<PartyDirectoryColumnKey>[];

export function partyDirectoryColumnDefinitions(
  kind: PartyDirectoryKind, extended = false
): readonly TableColumnDefinition<PartyDirectoryColumnKey>[] {
  return [
    ...sharedPartyColumnDefinitions,
    { key: kind === "members" ? "balance" : "location", defaultWidth: kind === "members" ? 150 : 260 },
    ...(extended ? [
      ...(kind === "suppliers" ? [{ key: "tradeName", defaultWidth: 180, defaultVisible: false }] : [
        { key: "debt", defaultWidth: 135 }, { key: "creditEnabled", defaultWidth: 155 },
        { key: "creditLimit", defaultWidth: 135, defaultVisible: false },
        { key: "creditBlocked", defaultWidth: 135, defaultVisible: false },
        { key: "paymentTermDays", defaultWidth: 115, defaultVisible: false },
        { key: "discount", defaultWidth: 110, defaultVisible: false },
        ...(kind === "customers" ? [{ key: "commercialConsent", defaultWidth: 210 }, { key: "isMember", defaultWidth: 100 }] : [
          { key: "category", defaultWidth: 150 }, { key: "points", defaultWidth: 100 },
          { key: "memberSince", defaultWidth: 125, defaultVisible: false }
        ])
      ]),
      { key: "address", defaultWidth: 260, defaultVisible: kind !== "members" },
      { key: "postalCode", defaultWidth: 110, defaultVisible: kind === "customers" },
      { key: "country", defaultWidth: 85, defaultVisible: false },
      { key: "notes", defaultWidth: 230, defaultVisible: false }
    ] as TableColumnDefinition<PartyDirectoryColumnKey>[] : []),
    { key: "status", defaultWidth: extended ? 110 : 88 }
  ];
}

export function partyDirectoryGridTemplate(layout: TableLayout<PartyDirectoryColumnKey>): string {
  return visibleTableColumns(layout)
    .map((column) => {
      const minimumWidth = `${clampTableColumnWidth(column.width)}px`;
      if (column.key === "location") return `minmax(${minimumWidth}, 1.5fr)`;
      if (column.key === "email") return `minmax(${minimumWidth}, 1.35fr)`;
      if (column.key === "name") return `minmax(${minimumWidth}, 1fr)`;
      return minimumWidth;
    })
    .join(" ");
}

type FiscalAddress = { address?: string | null; postalCode?: string | null; city?: string | null; province?: string | null; country?: string | null };

export type CustomerView = {
  id: string; clientId: string; fiscalName: string; documentType: string; documentNumber: string;
  version?: number | null;
  address?: FiscalAddress | null; phone?: string | null; email?: string | null; notes?: string | null;
  discount?: number | string | null; isMember: boolean; numMember?: string | null; memberSince?: string | null;
  memberUuid?: string | null;
  balance?: number | string | null; birthday?: string | null; gender?: string | null; commercialConsent?: boolean;
  preferredCommercialChannelId?: string | null; active: boolean; fiscalDataComplete?: boolean;
  creditEnabled?: boolean; creditLimit?: number | string | null; paymentTermDays?: number | null;
  creditBlocked?: boolean; blockOnOverdue?: boolean; outstandingDebt?: number | string | null;
  addresses?: CustomerContactAddress[];
  addressBookRevision?: number | null;
  addressSyncStatus?: CustomerAddressSyncStatus;
};

export type SupplierView = {
  id: string; supplierId: string; legalName: string; tradeName?: string | null; documentType: string;
  version?: number | null;
  documentNumber: string; address?: FiscalAddress | null; phone?: string | null; email?: string | null;
  notes?: string | null; active: boolean; addresses?: CustomerContactAddress[];
};

export type MemberDirectoryView = Partial<Pick<CustomerView, "address" | "notes" | "outstandingDebt" | "creditEnabled" | "creditLimit" | "creditBlocked" | "paymentTermDays" | "discount">> & {
  id: string; customerId: string; memberId: string; numMember?: string | null; memberSince: string;
  balance: number | string; points: number; categoryId?: string | null; categoryName?: string | null;
  active: boolean; customerActive: boolean; clientId: string; fiscalName: string; documentType: string;
  documentNumber: string; phone?: string | null; email?: string | null;
};

export type PartyDirectoryEntry = CustomerView | SupplierView | MemberDirectoryView;

type PartyManagementPage<T> = {
  items: T[];
  nextCursor?: string | null;
  hasMore?: boolean;
};

export type PartyForm = {
  name: string; tradeName: string; documentType: string; documentNumber: string; phone: string; email: string;
  address: string; postalCode: string; city: string; province: string; country: string; notes: string;
  discount: string; numMember: string; birthday: string; gender: string; commercialConsent: boolean;
  createMember: boolean;
  preferredCommercialChannelId: string;
  creditEnabled: boolean; creditLimit: string; paymentTermDays: string; creditBlocked: boolean; blockOnOverdue: boolean;
};

export const emptyPartyForm: PartyForm = {
  name: "", tradeName: "", documentType: "NIF", documentNumber: "", phone: "", email: "", address: "",
  postalCode: "", city: "", province: "", country: "ES", notes: "", discount: "0", numMember: "",
  birthday: "", gender: "", commercialConsent: false, createMember: false, preferredCommercialChannelId: "",
  creditEnabled: true, creditLimit: "", paymentTermDays: "30", creditBlocked: false, blockOnOverdue: false
};

export function customerReceivablesActionVisible(kind: PartyDirectoryKind, selected: boolean, permissions: Permission[]) {
  return kind !== "suppliers" && selected && (permissions.includes("ADMIN") || permissions.includes("CUSTOMER_RECEIVABLES_READ"));
}

export function partyFormFromView(entry: CustomerView | SupplierView, supplier: boolean): PartyForm {
  const customer = entry as CustomerView;
  const provider = entry as SupplierView;
  return {
    ...emptyPartyForm,
    name: supplier ? provider.legalName : customer.fiscalName,
    tradeName: supplier ? provider.tradeName ?? "" : "",
    documentType: supplier ? entry.documentType : customerDocumentType(entry.documentType),
    documentNumber: entry.documentNumber,
    phone: entry.phone ?? "", email: entry.email ?? "", address: entry.address?.address ?? "",
    postalCode: entry.address?.postalCode ?? "", city: entry.address?.city ?? "", province: entry.address?.province ?? "",
    country: entry.address?.country ?? "ES", notes: entry.notes ?? "",
    discount: supplier ? "0" : String(customer.discount ?? 0), numMember: supplier ? "" : customer.numMember ?? "",
    birthday: supplier ? "" : customer.birthday ?? "", gender: supplier ? "" : customer.gender ?? "",
    commercialConsent: supplier ? false : Boolean(customer.commercialConsent),
    preferredCommercialChannelId: supplier ? "" : customer.preferredCommercialChannelId ?? "",
    creditEnabled: supplier ? true : customer.creditEnabled ?? true,
    creditLimit: supplier ? "" : customer.creditLimit == null ? "" : String(customer.creditLimit),
    paymentTermDays: supplier ? "30" : String(customer.paymentTermDays ?? 30),
    creditBlocked: supplier ? false : customer.creditBlocked ?? false,
    blockOnOverdue: supplier ? false : customer.blockOnOverdue ?? false
  };
}

export function buildPartyRequest(form: PartyForm, supplier: boolean, member = false) {
  const address = {
    address: form.address.trim() || null, postalCode: form.postalCode.trim() || null, city: form.city.trim() || null,
    province: form.province.trim() || null, country: form.country.trim().toUpperCase() || null
  };
  if (supplier) return {
    legalName: form.name.trim(), tradeName: form.tradeName.trim() || null, documentType: form.documentType,
    documentNumber: form.documentNumber.trim(), address, phone: form.phone.trim() || null, email: form.email.trim() || null,
    notes: form.notes.trim() || null
  };
  return {
    fiscalName: form.name.trim(), documentType: customerDocumentType(form.documentType), documentNumber: form.documentNumber.trim(), address,
    phone: form.phone.trim() || null, email: form.email.trim() || null, notes: form.notes.trim() || null,
    discount: Number(form.discount) || 0, isMember: member,
    numMember: member ? form.numMember.trim() || null : null,
    birthday: form.birthday || null, gender: form.gender || null, commercialConsent: form.commercialConsent,
    preferredCommercialChannelId: form.commercialConsent ? form.preferredCommercialChannelId || null : null,
    creditEnabled: form.creditEnabled,
    creditLimit: form.creditLimit.trim() ? Number(form.creditLimit) : null,
    unlimitedCredit: !form.creditLimit.trim(),
    paymentTermDays: Number(form.paymentTermDays),
    creditBlocked: form.creditBlocked,
    blockOnOverdue: form.blockOnOverdue
  };
}

export function validatePartyForm(form: PartyForm, supplier: boolean): string[] {
  const errors: string[] = [];
  if (!form.name.trim()) errors.push("name");
  if (!form.documentNumber.trim()) errors.push("documentNumber");
  if (form.country.trim().length !== 2) errors.push("country");
  if (!supplier && (Number(form.discount) < 0 || Number(form.discount) > 100)) errors.push("discount");
  if (!supplier && form.commercialConsent && !form.preferredCommercialChannelId) errors.push("preferredCommercialChannelId");
  if (!supplier && form.creditLimit.trim() && (!Number.isFinite(Number(form.creditLimit)) || Number(form.creditLimit) < 0)) errors.push("creditLimit");
  const paymentTermDays = Number(form.paymentTermDays);
  if (!supplier && (!Number.isInteger(paymentTermDays) || paymentTermDays < 0 || paymentTermDays > 3650)) errors.push("paymentTermDays");
  return errors;
}

function normalizedText(value: string | null | undefined, locale: LocaleCode): string {
  return value?.toLocaleLowerCase(locale) ?? "";
}

function customerDirectoryContacts(customer: CustomerView) {
  return [{ phone: customer.phone, email: customer.email, address: customer.address }, ...(customer.addresses ?? [])];
}

function directoryAddressOptions(entry: PartyDirectoryEntry, kind: PartyDirectoryKind): DirectoryAddressOption[] {
  const addresses = kind === "suppliers" ? [entry.address]
    : customerDirectoryContacts(entry as CustomerView).map(contact => contact.address);
  return addresses.map(address => ({
    location: [address?.city?.trim(), address?.province?.trim()].filter(Boolean).join(", "),
    country: address?.country?.trim(),
  }));
}

function isDirectoryChoice(field: PartyDirectoryFilterField) {
  return field === "location" || field === "country" || field === "category";
}

function directoryChoiceOptions(values: readonly (string | null | undefined)[], locale: LocaleCode,
    labelFor = (value: string) => value) {
  const options = new Map<string, string>();
  for (const raw of values) {
    const text = raw?.trim();
    if (!text) continue;
    const value = normalizedText(text, locale);
    if (!options.has(value)) options.set(value, labelFor(text));
  }
  return Array.from(options, ([value, label]) => ({ value, label }))
    .sort((a, b) => a.label.localeCompare(b.label, locale));
}

export function partyDirectorySearchValues(entry: PartyDirectoryEntry, kind: PartyDirectoryKind): Array<string | null | undefined> {
  if (kind === "members") {
    const member = entry as MemberDirectoryView;
    return [member.memberId, member.numMember, member.clientId, member.fiscalName, member.documentNumber,
      member.phone, member.email, member.categoryName];
  }
  if (kind === "suppliers") {
    const supplier = entry as SupplierView;
    return [supplier.supplierId, supplier.legalName, supplier.tradeName, supplier.documentNumber,
      supplier.phone, supplier.email, supplier.address?.city, supplier.address?.province];
  }
  const customer = entry as CustomerView;
  return [customer.clientId, customer.fiscalName, customer.documentNumber,
    ...customerDirectoryContacts(customer).flatMap(contact => [contact.phone, contact.email, contact.address?.address,
      contact.address?.city, contact.address?.province, contact.address?.postalCode, contact.address?.country])];
}

export function filterPartyDirectoryEntries(
  entries: PartyDirectoryEntry[],
  kind: PartyDirectoryKind,
  query: string,
  statusFilter: PartyStatusFilter,
  locale: LocaleCode,
  fieldFilters: PartyDirectoryFieldFilters = {}
): PartyDirectoryEntry[] {
  const normalized = normalizedText(query.trim(), locale);
  return entries.filter((entry) => {
    const matchesQuery = !normalized || partyDirectorySearchValues(entry, kind)
      .some((value) => normalizedText(value, locale).includes(normalized));
    const matchesStatus = statusFilter === "all" || matchesListFilter(listFilterValues(statusFilter), entry.active ? "active" : "inactive");
    const matchesFields = partyDirectoryFilterFields(kind).every((field) => {
      const selected = listFilterValues(fieldFilters[field]).map(value => value.trim()).filter(Boolean);
      if (!selected.length) return true;
      const customer = entry as CustomerView;
      if (field === "debt") return customer.outstandingDebt != null && selected.includes(Number(customer.outstandingDebt) > 0 ? "with" : "without");
      if (field === "location" || field === "country" || field === "category") {
        const values = field === "category" ? [(entry as MemberDirectoryView).categoryName]
          : directoryAddressOptions(entry, kind).map(address => address[field]);
        const normalized = selected.map(value => normalizedText(value, locale));
        return values.some(value => normalized.includes(normalizedText(value?.trim(), locale)));
      }
      return customer[field] != null && selected.includes(String(customer[field]));
    });
    return matchesQuery && matchesStatus && matchesFields;
  });
}

export function partyDirectoryPreferenceStorageKey(app: AppKind, username: string, kind: PartyDirectoryKind) {
  return `tpv.party.directory.${app}.${username}.${kind}`;
}

function readPartyDirectoryPreferences(app: AppKind, username: string, kind: PartyDirectoryKind): PartyDirectoryPreferences {
  const fallback: PartyDirectoryPreferences = { query: "", statusFilter: "all", sort: { column: app === "venta" ? "code" : "name", direction: "asc" }, fieldFilters: {} };
  if (typeof localStorage === "undefined") return fallback;
  try {
    const saved = JSON.parse(localStorage.getItem(partyDirectoryPreferenceStorageKey(app, username, kind)) ?? "null") as
      (Partial<PartyDirectoryPreferences> & { choiceFilters?: boolean }) | null;
    const validColumns = new Set(partyDirectoryColumnDefinitions(kind, app !== "pda").map((column) => column.key));
    return {
      query: typeof saved?.query === "string" ? saved.query : "",
      statusFilter: Array.isArray(saved?.statusFilter) && app !== "pda"
        ? saved.statusFilter.filter(value => value === "active" || value === "inactive")
        : saved?.statusFilter === "active" || saved?.statusFilter === "inactive" ? saved.statusFilter : "all",
      fieldFilters: app !== "pda" ? Object.fromEntries(partyDirectoryFilterFields(kind).flatMap<[PartyDirectoryFilterField, string | readonly string[]]>(field => {
        const value = saved?.fieldFilters?.[field];
        if (isDirectoryChoice(field) && saved?.choiceFilters !== true) return [];
        const candidates = typeof value === "string" ? [value] : Array.isArray(value) ? value : [];
        const allowed = field === "debt" ? ["with", "without"] : ["true", "false"];
        const values = candidates.filter(item => typeof item === "string" && item.trim() && (isDirectoryChoice(field) || allowed.includes(item)));
        return values.length ? [[field, compactListFilter(values)]] : [];
      })) : {},
      sort: saved?.sort && validColumns.has(saved.sort.column as PartyDirectoryColumnKey)
        ? { column: saved.sort.column as PartyDirectoryColumnKey, direction: saved.sort.direction === "desc" ? "desc" : "asc" }
        : fallback.sort
    };
  } catch {
    return fallback;
  }
}

function partyDirectorySortValue(entry: PartyDirectoryEntry, kind: PartyDirectoryKind, column: PartyDirectoryColumnKey): string | number {
  const customer = entry as CustomerView;
  const supplier = entry as SupplierView;
  const member = entry as MemberDirectoryView;
  if (column === "debt") return Number(customer.outstandingDebt ?? 0);
  if (column === "category") return member.categoryName ?? "";
  if (column === "points") return member.points ?? 0;
  if (column === "memberSince") return member.memberSince ?? "";
  if (column === "tradeName") return supplier.tradeName ?? "";
  if (column === "address" || column === "postalCode" || column === "country") return customer.address?.[column] ?? "";
  if (column === "notes") return customer.notes ?? "";
  if (column === "creditEnabled" || column === "creditBlocked" || column === "isMember" || column === "commercialConsent") return customer[column] ? 1 : 0;
  if (column === "creditLimit" || column === "discount" || column === "paymentTermDays") return Number(customer[column] ?? 0);
  if (column === "code") return kind === "suppliers" ? supplier.supplierId : kind === "members" ? member.numMember || member.memberId : customer.clientId;
  if (column === "name") return kind === "suppliers" ? supplier.legalName : kind === "members" ? member.fiscalName : customer.fiscalName;
  if (column === "document") return entry.documentNumber;
  if (column === "phone") return entry.phone ?? "";
  if (column === "email") return entry.email ?? "";
  if (column === "balance") return Number(member.balance || 0);
  if (column === "location") return `${customer.address?.city ?? supplier.address?.city ?? ""} ${customer.address?.province ?? supplier.address?.province ?? ""}`;
  return entry.active ? 1 : 0;
}

export function sortPartyDirectoryEntries(entries: PartyDirectoryEntry[], kind: PartyDirectoryKind, sort: PartyDirectorySort, locale: LocaleCode) {
  const multiplier = sort.direction === "asc" ? 1 : -1;
  return [...entries].sort((left, right) => {
    const leftValue = partyDirectorySortValue(left, kind, sort.column);
    const rightValue = partyDirectorySortValue(right, kind, sort.column);
    if (typeof leftValue === "number" && typeof rightValue === "number") return (leftValue - rightValue) * multiplier;
    return String(leftValue).localeCompare(String(rightValue), locale, { numeric: true, sensitivity: "base" }) * multiplier;
  });
}

export function availableMemberCustomers(customers: CustomerView[], query: string, locale: LocaleCode): CustomerView[] {
  const normalized = normalizedText(query.trim(), locale);
  return customers.filter((customer) => customer.active && !customer.isMember)
    .filter((customer) => !normalized || [customer.clientId, customer.fiscalName, customer.documentNumber,
      customer.phone, customer.email].some((value) => normalizedText(value, locale).includes(normalized)));
}

export function memberActivationPath(customerId: string, action: "activate" | "deactivate" = "activate"): string {
  return `/customers/${customerId}/member/${action}`;
}

export function partyManagementPagePath(
  entityPath: "customers" | "suppliers",
  query: string,
  statusFilter: PartyStatusFilter,
  cursor: string | null = null,
  sort: PartyDirectorySort = { column: "name", direction: "asc" },
  fieldFilters: PartyDirectoryFieldFilters = {}
): string {
  const parameters = new URLSearchParams({ size: "50" });
  if (cursor) parameters.set("cursor", cursor);
  if (query.trim()) parameters.set("search", query.trim());
  const statuses = statusFilter === "all" ? [] : listFilterValues(statusFilter);
  if (statuses.length === 1) parameters.set("active", String(statuses[0] === "active"));
  parameters.set("sort", sort.column);
  parameters.set("direction", sort.direction);
  for (const [key, value] of Object.entries(fieldFilters)) {
    const selections = listFilterValues(value).map(item => item.trim()).filter(Boolean);
    if (key === "location" || key === "country") {
      for (const selection of selections) parameters.append(`field.${key}Choice`, selection);
    } else if (selections.length) parameters.set("field." + key, selections.join(","));
  }
  return `/${entityPath}/management/page?${parameters.toString()}`;
}

export function PartyDirectoryPanel({
  app = "venta",
  kind,
  locale,
  session,
  terminalContext,
  onOpenCustomerReceivables,
  allowSafeRetirement = false,
  headerExtra
}: PartyDirectoryPanelProps) {
  const t = createTranslator(locale);
  const initialPreferences = readPartyDirectoryPreferences(app, session.username, kind);
  const [customers, setCustomers] = useState<CustomerView[]>([]);
  const [members, setMembers] = useState<MemberDirectoryView[]>([]);
  const [suppliers, setSuppliers] = useState<SupplierView[]>([]);
  const [channels, setChannels] = useState<CommercialChannelOption[]>([]);
  const [query, setQuery] = useState(initialPreferences.query);
  const [statusFilter, setStatusFilter] = useState<PartyStatusFilter>(initialPreferences.statusFilter);
  const [fieldFilters, setFieldFilters] = useState<PartyDirectoryFieldFilters>(initialPreferences.fieldFilters);
  const [fieldFiltersOpen, setFieldFiltersOpen] = useState(false);
  const [managementAddressOptions, setManagementAddressOptions] = useState<DirectoryAddressOption[]>([]);
  const [memberCategoryNames, setMemberCategoryNames] = useState<string[]>([]);
  const fieldFiltersId = useId();
  const filterButtonRef = useRef<HTMLButtonElement>(null);
  const [sort, setSort] = useState<PartyDirectorySort>(initialPreferences.sort);
  const [memberCandidateQuery, setMemberCandidateQuery] = useState("");
  const [memberCandidateId, setMemberCandidateId] = useState<string | null>(null);
  const searchRef = useRef<HTMLInputElement>(null);
  const loadRequestRef = useRef(0);
  const memberSearchRef = useRef<HTMLInputElement>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState(false);
  const [status, setStatus] = useState("");
  const [debtTab, setDebtTab] = useState(false);
  const [debtsOpened, setDebtsOpened] = useState(false);
  const [debtPaymentBusy, setDebtPaymentBusy] = useState(false);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [memberTab, setMemberTab] = useState<"customer" | "loyalty">("customer");
  const memberTabId = useId();
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [selectedRowId, setSelectedRowId] = useState<string | null>(null);
  const [historyCustomer, setHistoryCustomer] = useState<CustomerView | null>(null);
  const selectedRowRef = useRef<HTMLButtonElement>(null);
  const directoryTableRef = useRef<HTMLDivElement>(null);
  const [form, setForm] = useState<PartyForm>(emptyPartyForm);
  const [initialForm, setInitialForm] = useState<PartyForm>(emptyPartyForm);
  const [formErrors, setFormErrors] = useState<string[]>([]);
  const [documentError, setDocumentError] = useState("");
  const [saving, setSaving] = useState(false);
  const [centralBusy, setCentralBusy] = useState(false);
  const [existingCentralCustomer, setExistingCentralCustomer] = useState<ExistingCentralCustomer | null>(null);
  const [addressReloadConfirmation, setAddressReloadConfirmation] = useState(false);
  const partyFormRef = useRef<HTMLFormElement>(null);
  const focusPartyEditor = useRef(false);
  const [retirementOpen, setRetirementOpen] = useState(false);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [hasMore, setHasMore] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [exporting, setExporting] = useState(false);
  const exportBusyRef = useRef(false);

  const endpoint = kind === "suppliers" ? "/suppliers" : kind === "members" ? "/members" : "/customers";
  const isSupplier = kind === "suppliers";
  const isMember = kind === "members";
  const managementMode = allowSafeRetirement && !isMember;
  const classicWindow = app !== "pda";
  const ventaEditor = app === "venta";
  const customerEditor = ventaEditor && !isSupplier;
  const supplierBook = isSupplier && classicWindow;
  const bookEditor = customerEditor || supplierBook;
  const addressBook = useCustomerAddressBookEditor(session, (customer, resetForm) => {
    if (resetForm) {
      const next = partyFormFromView(customer, false);
      setForm(next); setInitialForm(next);
    }
    setCustomers(current => current.map(entry => entry.id === customer.id ? customer : entry));
  });
  useEffect(() => {
    if (!ventaEditor || !dialogOpen || customerEditor && addressBook.busy || !focusPartyEditor.current) return;
    partyFormRef.current?.querySelector<HTMLInputElement>(`[data-party-field="${selectedId ? "name" : "documentNumber"}"]`)?.focus();
    focusPartyEditor.current = false;
  }, [ventaEditor, customerEditor, dialogOpen, addressBook.busy, selectedId]);
  const [confirmation, setConfirmation] = useState<"discard" | "active" | null>(null);
  const supportsFieldFilters = app !== "pda";
  const directoryFilterFields = partyDirectoryFilterFields(kind);
  const title = t(`party.${kind}.title`);
  const canWrite = session.permissions.includes("ADMIN")
    || session.permissions.includes("GESTION_CLIENTE_PROVEEDOR")
    || session.permissions.includes(isSupplier ? "SUPPLIERS_WRITE" : "CUSTOMERS_WRITE")
    || (isSupplier && session.permissions.includes("GESTION_ALMACEN"));
  const enrichedMembers = useMemo(() => {
    const byId = new Map(customers.map(customer => [customer.id, customer]));
    return members.map(member => {
      const customer = byId.get(member.customerId);
      return { ...customer, ...member, id: member.id };
    });
  }, [customers, members]);
  const entries: PartyDirectoryEntry[] = isSupplier ? suppliers : isMember && app !== "pda" ? enrichedMembers : isMember ? members : customers;
  const addressChoices = useMemo(() => {
    const addresses = managementMode ? managementAddressOptions : entries.flatMap(entry => directoryAddressOptions(entry, kind));
    const countries = new Intl.DisplayNames([locale], { type: "region" });
    return {
      location: directoryChoiceOptions(addresses.map(address => address.location), locale),
      country: directoryChoiceOptions(addresses.map(address => address.country), locale, value => {
        const code = value.toUpperCase();
        return /^[A-Z]{2}$/.test(code) ? countries.of(code) ?? code : value;
      }),
    };
  }, [entries, kind, locale, managementAddressOptions, managementMode]);
  const categoryChoices = useMemo(() => directoryChoiceOptions(
    [...memberCategoryNames, ...members.map(member => member.categoryName)], locale),
    [locale, memberCategoryNames, members]);
  const selected = entries.find((entry) => entry.id === selectedId) ?? null;
  const memberCandidate = customers.find((customer) => customer.id === memberCandidateId) ?? null;
  const columnDefinitions = useMemo(() => partyDirectoryColumnDefinitions(kind, app !== "pda"), [kind, app]);
  const tableLayout = useTableLayoutPreference({
    app,
    username: session.username,
    accessToken: session.accessToken,
    tableKey: `party.${kind}`,
    definitions: columnDefinitions
  });
  const migratedLayouts = useRef(new Set<string>());
  useEffect(() => {
    if (app === "pda" || isMember || !tableLayout.ready) return;
    const migrations: Array<{ key: string; columns: PartyDirectoryColumnKey[] }> = [
      { key: "contact-consent.v1", columns: isSupplier
        ? ["address"] : ["address", "postalCode", "commercialConsent", "creditEnabled"] },
      ...(!isSupplier ? [{ key: "member.v1", columns: ["isMember"] as PartyDirectoryColumnKey[] }] : [])
    ];
    const pendingMigrations = migrations.filter(migration => {
      const key = `tpv.party.columns.${app === "venta" ? "venta." : ""}${migration.key}.${session.username}.${kind}`;
      if (migratedLayouts.current.has(key)) return false;
      migratedLayouts.current.add(key);
      try { return !localStorage.getItem(key); }
      catch { return true; } // Apply once in this session when storage is unavailable.
    });
    if (!pendingMigrations.length) return;
    // Expose only newly requested fields, retaining previous choices, widths and order.
    const requestedColumns = new Set(pendingMigrations.flatMap(migration => migration.columns));
    const nextLayout = tableLayout.layout.map(column => requestedColumns.has(column.key)
      ? { ...column, visible: true } : column);
    if (nextLayout.some((column, index) => column.visible !== tableLayout.layout[index].visible)) {
      tableLayout.replaceLayout(nextLayout);
    }
    for (const migration of pendingMigrations) {
      try { localStorage.setItem(`tpv.party.columns.${app === "venta" ? "venta." : ""}${migration.key}.${session.username}.${kind}`, "1"); }
      catch { /* Optional local marker. */ }
    }
  }, [app, isMember, isSupplier, kind, session.username, tableLayout.ready, tableLayout.layout, tableLayout.replaceLayout]);
  const visibleColumns = visibleTableColumns(tableLayout.layout);
  const gridStyle = { gridTemplateColumns: partyDirectoryGridTemplate(tableLayout.layout), ...(app !== "pda" ? { minWidth: visibleColumns.reduce((width, column) => width + clampTableColumnWidth(column.width), 0) } : {}) };

  function columnLabel(column: PartyDirectoryColumnKey): string {
    if (column === "code") return t("party.column.code");
    if (column === "name") return t("party.column.name");
    if (column === "document") return t("party.column.document");
    if (column === "phone") return t("party.column.phone");
    if (column === "email") return t("party.column.email");
    if (column === "balance") return t("party.column.balance");
    if (column === "location") return t("party.column.location");
    if (column === "status") return t("party.column.status");
    return t(`party.gestion.column.${column}`);
  }

  function cellText(column: PartyDirectoryColumnKey, entry: PartyDirectoryEntry): string {
    const customer = entry as CustomerView;
    const member = entry as MemberDirectoryView;
    if (column === "document") return `${entry.documentType} · ${entry.documentNumber}`;
    if (column === "location") return [customer.address?.city, customer.address?.province].filter(Boolean).join(", ") || "-";
    if (column === "balance") return Number(member.balance || 0).toLocaleString(locale, { style: "currency", currency: "EUR" });
    if (column === "status") return t(entry.active ? "party.active" : "party.inactive") + (isMember && !member.customerActive ? ` · ${t("party.members.customerInactive")}` : "");
    const value = partyDirectorySortValue(entry, kind, column);
    if (column === "debt" || column === "creditLimit") return column === "creditLimit" && customer.creditLimit == null ? t("party.credit.unlimited") : customer[column === "debt" ? "outstandingDebt" : "creditLimit"] == null ? "—" : Number(value).toLocaleString(locale, { style: "currency", currency: "EUR" });
    if (["creditEnabled", "creditBlocked", "isMember", "commercialConsent"].includes(column)) return customer[column as "creditEnabled"] == null ? "—" : t(value ? "common.yes" : "common.no");
    if (["points", "discount", "paymentTermDays"].includes(column)) return Number(value).toLocaleString(locale) + (column === "discount" ? " %" : "");
    if (column === "memberSince" && value) return new Date(`${value}T12:00:00`).toLocaleDateString(locale);
    return String(value || (["phone", "email"].includes(column) ? "-" : "—"));
  }

  function renderCell(column: PartyDirectoryColumnKey, entry: PartyDirectoryEntry) {
    const customer = entry as CustomerView;
    const supplier = entry as SupplierView;
    const member = entry as MemberDirectoryView;
    const cellClassName = `party-directory-cell party-directory-cell-${column}`;
    if (column === "code") {
      const code = isSupplier ? supplier.supplierId : isMember ? member.numMember || member.memberId : customer.clientId;
      return <strong className={cellClassName} data-column-key={column} key={column} title={code}>{code}</strong>;
    }
    if (column === "name") {
      const name = isSupplier ? supplier.legalName : isMember ? member.fiscalName : customer.fiscalName;
      return <span className={cellClassName} data-column-key={column} key={column} title={name}>{name}{isSupplier && supplier.tradeName ? <small>{supplier.tradeName}</small> : null}</span>;
    }
    if (column === "document") {
      const document = `${entry.documentType} · ${entry.documentNumber}`;
      return <span className={cellClassName} data-column-key={column} key={column} title={document}>{document}</span>;
    }
    if (column === "phone") {
      const phone = entry.phone || "-";
      return <span className={cellClassName} data-column-key={column} key={column} title={phone}>{phone}</span>;
    }
    if (column === "email") {
      const email = entry.email || "-";
      return <span className={cellClassName} data-column-key={column} key={column} title={email}>{email}</span>;
    }
    if (column === "balance") {
      const balance = Number(member.balance || 0).toLocaleString(locale, { style: "currency", currency: "EUR" });
      return <span className={cellClassName} data-column-key={column} key={column} title={balance}>{balance}</span>;
    }
    if (column === "location") {
      const locatedEntry = entry as CustomerView | SupplierView;
      const location = [locatedEntry.address?.city, locatedEntry.address?.province].filter(Boolean).join(", ") || "-";
      return <span className={cellClassName} data-column-key={column} key={column} title={location}>{location}</span>;
    }
    if (column !== "status") {
      const text = cellText(column, entry);
      return <span data-column-key={column} key={column} className={`${cellClassName}${column === "debt" && Number(customer.outstandingDebt) > 0 ? " has-debt" : ""}`} title={text}>{text}</span>;
    }
    if (app !== "pda") {
      return <span data-column-key={column} key={column} className={cellClassName}>
        <span className={`party-desktop-status ${entry.active ? "is-active" : "is-inactive"}`}>{t(entry.active ? "party.active" : "party.inactive")}</span>
        {isMember && !member.customerActive && <small>{t("party.members.customerInactive")}</small>}
      </span>;
    }
    return <span data-column-key={column} key={column} className={`${cellClassName} ${entry.active ? "party-status active" : "party-status"}`}>
      {t(entry.active ? "party.active" : "party.inactive")}
      {isMember && !member.customerActive ? <small>{t("party.members.customerInactive")}</small> : null}
    </span>;
  }

  function managementPagePath(cursor: string | null = null) {
    return partyManagementPagePath(isSupplier ? "suppliers" : "customers", query, statusFilter, cursor, sort, fieldFilters);
  }

  async function load(clearStatus = true, append = false, propagateError = false) {
    const requestId = ++loadRequestRef.current;
    if (append) setLoadingMore(true);
    else setLoading(true);
    setLoadError(false); if (clearStatus) setStatus("");
    try {
      if (managementMode && isSupplier) {
        const page = await apiRequest<PartyManagementPage<SupplierView>>(managementPagePath(append ? nextCursor : null), { token: session.accessToken });
        if (requestId !== loadRequestRef.current) return;
        setSuppliers((current) => append ? [...current, ...page.items] : page.items);
        setNextCursor(page.nextCursor ?? null);
        setHasMore(Boolean(page.hasMore));
      }
      else if (managementMode) {
        const [page, channelRows] = await Promise.all([
          apiRequest<PartyManagementPage<CustomerView>>(managementPagePath(append ? nextCursor : null), { token: session.accessToken }),
          apiRequest<CommercialChannelOption[]>("/commercial-contact-channels", { token: session.accessToken })
        ]);
        if (requestId !== loadRequestRef.current) return;
        setCustomers((current) => append ? [...current, ...page.items] : page.items);
        setChannels(channelRows.filter((channel) => channel.active));
        setNextCursor(page.nextCursor ?? null);
        setHasMore(Boolean(page.hasMore));
      }
      else if (isSupplier) {
        const rows = await apiRequest<SupplierView[]>(endpoint, { token: session.accessToken });
        if (requestId !== loadRequestRef.current) return;
        setSuppliers(rows);
      }
      else if (isMember) {
        const [memberRows, customerRows, channelRows] = await Promise.all([
          apiRequest<MemberDirectoryView[]>(endpoint, { token: session.accessToken }),
          apiRequest<CustomerView[]>("/customers", { token: session.accessToken }),
          app !== "pda" ? apiRequest<CommercialChannelOption[]>("/commercial-contact-channels", { token: session.accessToken }) : Promise.resolve([])
        ]);
        if (requestId !== loadRequestRef.current) return;
        setMembers(memberRows);
        setCustomers(customerRows);
        setChannels(channelRows.filter(channel => channel.active));
      }
      else {
        const [customerRows, channelRows] = await Promise.all([
          apiRequest<CustomerView[]>(endpoint, { token: session.accessToken }),
          apiRequest<CommercialChannelOption[]>("/commercial-contact-channels", { token: session.accessToken })
        ]);
        if (requestId !== loadRequestRef.current) return;
        setCustomers(customerRows); setChannels(channelRows.filter((channel) => channel.active));
      }
    } catch (error) {
      if (requestId !== loadRequestRef.current) return;
      setLoadError(true);
      setStatus(error instanceof Error ? error.message : t("party.loadError"));
      if (propagateError) throw error;
    }
    finally {
      if (requestId === loadRequestRef.current) {
        setLoadingMore(false);
        setLoading(false);
      }
    }
  }

  useEffect(() => {
    if (managementMode) return;
    void load();
    return () => { loadRequestRef.current++; };
  }, [kind, managementMode, session.accessToken]);

  useEffect(() => {
    if (!managementMode) return;
    setNextCursor(null);
    setHasMore(false);
    const timeoutId = window.setTimeout(() => void load(), 250);
    return () => { window.clearTimeout(timeoutId); loadRequestRef.current++; };
  }, [kind, managementMode, query, session.accessToken, sort.column, sort.direction, statusFilter, fieldFilters]);

  const showDirectoryChoices = fieldFiltersOpen || Boolean(fieldFilters.location || fieldFilters.country || fieldFilters.category);
  useEffect(() => {
    if (!supportsFieldFilters || !showDirectoryChoices) return;
    const controller = new AbortController();
    const options = { token: session.accessToken, signal: controller.signal };
    if (managementMode) {
      void apiRequest<DirectoryAddressOption[]>(`${endpoint}/management/address-options`, options)
        .then(values => { if (!controller.signal.aborted && Array.isArray(values)) setManagementAddressOptions(values); })
        .catch(() => { /* The directory remains available if the choices fail to load. */ });
    } else if (isMember) {
      void apiRequest<{ name: string }[]>("/member-categories", options)
        .then(values => { if (!controller.signal.aborted && Array.isArray(values)) setMemberCategoryNames(values.map(category => category.name)); })
        .catch(() => { /* Assigned categories remain available from the member list. */ });
    }
    return () => controller.abort();
  }, [endpoint, isMember, managementMode, session.accessToken, showDirectoryChoices, supportsFieldFilters]);

  useEffect(() => {
    if (typeof localStorage === "undefined") return;
    try {
      localStorage.setItem(
        partyDirectoryPreferenceStorageKey(app, session.username, kind),
        JSON.stringify({ query, statusFilter, sort, ...(supportsFieldFilters ? { fieldFilters, choiceFilters: true } : {}) })
      );
    } catch {
      // The directory remains usable when browser storage is unavailable.
    }
  }, [app, kind, query, session.username, sort, statusFilter, supportsFieldFilters, fieldFilters]);

  const rows = useMemo(() => {
    if (managementMode) return entries;
    const filtered = filterPartyDirectoryEntries(entries, kind, query, statusFilter, locale, supportsFieldFilters ? fieldFilters : {});
    return sortPartyDirectoryEntries(filtered, kind, sort, locale);
  }, [entries, query, statusFilter, kind, locale, managementMode, sort, supportsFieldFilters, fieldFilters]);
  const memberCandidates = useMemo(
    () => availableMemberCustomers(customers, memberCandidateQuery, locale),
    [customers, memberCandidateQuery, locale]
  );

  function update<K extends keyof PartyForm>(field: K, value: PartyForm[K]) {
    setForm((current) => ({ ...current, [field]: value }));
    const identityChanged = field === "documentType" || field === "documentNumber";
    if (identityChanged) setDocumentError("");
    setFormErrors((current) => current.filter((candidate) => candidate !== field && !(identityChanged && candidate === "documentNumber")));
  }
  function openNew() {
    setDebtTab(false); setDebtsOpened(false);
    focusPartyEditor.current = ventaEditor;
    const nextForm = customerEditor ? { ...emptyPartyForm, creditEnabled: false } : emptyPartyForm;
    setSelectedId(null); setForm(nextForm); setInitialForm(nextForm); setFormErrors([]); setDocumentError(""); setStatus("");
    setExistingCentralCustomer(null); setAddressReloadConfirmation(false);
    if (bookEditor) addressBook.openNew(nextForm);
    setMemberCandidateQuery(""); setMemberCandidateId(null); setDialogOpen(true);
  }
  function openEntry(entry: PartyDirectoryEntry, debts = false) {
    setDebtTab(debts); setDebtsOpened(debts);
    focusPartyEditor.current = ventaEditor;
    setSelectedId(entry.id);
    setMemberTab("customer");
    const editableEntry = isMember ? customers.find(customer => customer.id === (entry as MemberDirectoryView).customerId) : entry;
    if (editableEntry && (!isMember || app !== "pda")) {
      const nextForm = partyFormFromView(editableEntry as CustomerView | SupplierView, isSupplier);
      setForm(nextForm); setInitialForm(nextForm); setFormErrors([]); setDocumentError("");
      if (customerEditor) addressBook.openExisting(editableEntry as CustomerView, nextForm);
      else if (supplierBook) void addressBook.openSupplier(editableEntry as SupplierView,nextForm,managementMode, detail => {
        const fresh=partyFormFromView(detail,true);setForm(fresh);setInitialForm(fresh);return fresh;
      });
    }
    setExistingCentralCustomer(null); setAddressReloadConfirmation(false);
    setStatus(""); setDialogOpen(true);
  }
  const repeatDirectoryArrow = useTableArrowRepeat((direction) => {
    const table = directoryTableRef.current;
    if (!table || document.querySelector('[aria-modal="true"], dialog[open]')) return false;
    const elements = Array.from(table.querySelectorAll<HTMLButtonElement>("button.party-directory-selectable-row"));
    const index = elements.findIndex((row) => row === document.activeElement);
    if (index < 0) return false;
    const next = Math.max(0, Math.min(elements.length - 1, index + (direction === "ArrowDown" ? 1 : -1)));
    if (next === index || !rows[next]) return false;
    setSelectedRowId(rows[next].id);
    elements[next].focus({ preventScroll: true });
    ensureTableRowVisible(table, elements[next]);
    return true;
  }, app !== "pda" && !loading && !loadError && !dialogOpen && !retirementOpen && !historyCustomer);
  useTableInitialFocus(directoryTableRef, "button.party-directory-selectable-row", {
    enabled: app !== "pda" && !dialogOpen && !retirementOpen && !historyCustomer,
    ready: !loading && !loadError,
    scopeKey: kind,
    onSelect: (row) => setSelectedRowId(row.dataset.entryId ?? null),
  });

  const toolbarEntry = rows.find(entry => entry.id === selectedRowId) ?? null;
  async function exportDirectory(format: "xlsx" | "pdf") {
    if (app !== "gestion" || exportBusyRef.current || loading || loadError) return;
    const exportedAt = new Date();
    const datePart = `${String(exportedAt.getDate()).padStart(2, "0")}${String(exportedAt.getMonth() + 1).padStart(2, "0")}${String(exportedAt.getFullYear()).slice(-2)}`;
    const fileName = `${({ customers: "Clientes", suppliers: "Proveedores", members: "Socios" })[kind]}_${datePart}.${format}`;
    exportBusyRef.current = true;
    setExporting(true); setStatus("");
    try {
      let exportRows = rows;
      if (managementMode) {
        // Read every page with the same filters/order; do not alter the visible list or selection.
        exportRows = [];
        let cursor: string | null = null;
        const visited = new Set<string>();
        do {
          const page: PartyManagementPage<PartyDirectoryEntry> = await apiRequest(managementPagePath(cursor), { token: session.accessToken });
          exportRows.push(...page.items);
          if (!page.hasMore) break;
          if (!page.nextCursor || visited.has(page.nextCursor)) throw new Error("Invalid directory cursor");
          cursor = page.nextCursor; visited.add(cursor);
        } while (true);
      }
      const filters = filterChips.map(chip => ({ label: chip.label, value: chip.value }));
      await savePartyDirectoryExport(format, {
        title,
        companyName: terminalContext?.companyName,
        storeName: terminalContext?.storeName,
        printedAt: new Intl.DateTimeFormat(locale === "zh" ? "zh-CN" : locale === "en" ? "en-GB" : "es-ES", {
          day: "2-digit", month: "2-digit", year: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23"
        }).format(exportedAt),
        columns: visibleColumns.map(column => ({ key: column.key, label: columnLabel(column.key) })),
        rows: exportRows.map(entry => visibleColumns.map(column => column.key === "name" && isSupplier && (entry as SupplierView).tradeName
          ? `${cellText(column.key, entry)} · ${(entry as SupplierView).tradeName}` : cellText(column.key, entry))),
        filters,
        totals: [{ label: t("party.results").replace("{count}", String(exportRows.length)), value: "" }]
      }, fileName, locale);
    } catch {
      setStatus(t("salesReport.exportFailed"));
    } finally {
      exportBusyRef.current = false; setExporting(false);
    }
  }
  function retireToolbarEntry() {
    if (!toolbarEntry || !classicWindow || !allowSafeRetirement || isMember || !session.permissions.includes("ADMIN")) return;
    setSelectedId(toolbarEntry.id); setRetirementOpen(true);
  }
  useEffect(() => {
    if (!classicWindow) return;
    const handler = (event: KeyboardEvent) => {
      if (event.defaultPrevented || event.repeat || event.ctrlKey || event.altKey || event.metaKey || event.shiftKey || !(app === "gestion" ? ["F5", "F6", "F7", "F9"] : ["F8", "F9", "F7"]).includes(event.key)) return;
      if (document.querySelector('[aria-modal="true"]') || dialogOpen || retirementOpen || historyCustomer) return;
      if (event.key === "F9" && (!allowSafeRetirement || isMember || !session.permissions.includes("ADMIN"))) return;
      event.preventDefault();
      if (app === "gestion") {
        if (event.key === "F5" && canWrite) openNew();
        if (event.key === "F6") void exportDirectory("xlsx");
        if (event.key === "F7") void exportDirectory("pdf");
        if (event.key === "F9") retireToolbarEntry();
        return;
      }
      if (event.key === "F8" && canWrite) openNew();
      if (event.key === "F9") retireToolbarEntry();
      if (event.key === "F7" && canWrite && toolbarEntry) openEntry(toolbarEntry);
    };
    window.addEventListener("keydown", handler);
    return () => window.removeEventListener("keydown", handler);
  });

  function closeDialog(confirmed = false) {
    if (!saving && !centralBusy && !debtPaymentBusy) {
      if (!confirmed && (!isMember || (app !== "pda" && selectedId)) && (JSON.stringify(form) !== JSON.stringify(initialForm) || bookEditor && addressBook.dirty)) {
        if (classicWindow) { setConfirmation("discard"); return; }
        if (!window.confirm(t("party.confirm.discard"))) return;
      }
      setDialogOpen(false); setSelectedId(null); setMemberCandidateId(null); setMemberCandidateQuery("");
      if (bookEditor) addressBook.cancel();
      setExistingCentralCustomer(null); setAddressReloadConfirmation(false);
    }
  }

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    if ((isMember && (app === "pda" || !selectedMemberCustomer)) || saving || centralBusy || bookEditor && addressBook.busy || supplierBook && addressBook.supplierLoadFailed || existingCentralCustomer || !canWrite) return;
    setDocumentError("");
    if (customerEditor && addressBook.dirty && (addressBook.status === "PENDING" || addressBook.status === "CONFLICT")) {
      setStatus(t(addressBook.status === "PENDING" ? "party.customerEditor.address.pending" : "party.customerEditor.address.conflict")); return;
    }
    // Pending/conflicting books must retain their exact payload until reconciled.
    const addressDrafts = (supplierBook && ventaEditor) || (customerEditor && addressBook.status !== "PENDING" && addressBook.status !== "CONFLICT")
      ? addressBook.drafts.map(uppercaseContactLocation) : addressBook.drafts;
    const requestForm = bookEditor ? formWithDefaultContact(form, addressDrafts) : ventaEditor ? uppercaseContactLocation(form) : form;
    const invalidContact = bookEditor ? firstInvalidCustomerContact(addressBook.drafts) : null;
    if (invalidContact) {
      addressBook.select(addressBook.drafts[invalidContact.index].id);
      if (isMember) setMemberTab("customer");
      setFormErrors([invalidContact.field]); setStatus(t("party.customerEditor.address.invalid")); return;
    }
    const nextErrors = validatePartyForm(requestForm, isSupplier).filter(field => !(customerEditor && field === "country" && !requestForm.country.trim()));
    if (nextErrors.length) { if (isMember) setMemberTab("customer"); setFormErrors(nextErrors); setStatus(t("party.form.invalid")); return; }
    setSaving(true); setStatus(""); setFormErrors([]);
    try {
      const editId = isMember ? selectedMemberCustomer?.id : selectedId;
      const editEndpoint = isMember ? "/customers" : endpoint;
      const customer = isMember ? selectedMemberCustomer : selected as CustomerView | null;
      const member = !isSupplier && (editId ? Boolean(customer?.isMember) : requestForm.createMember);
      const saved = await apiRequest<CustomerView | SupplierView>(editId ? `${editEndpoint}/${editId}` : editEndpoint, {
        method: editId ? "PUT" : "POST", token: session.accessToken,
        body: { ...buildPartyRequest(requestForm, isSupplier, member),
          ...(bookEditor ? { addresses: customerContactRequests(addressDrafts), ...(editId ? { expectedVersion: supplierBook ? addressBook.supplierVersion : addressBook.source?.version ?? customer?.version } : {}) } : {}) }
      });
      setDialogOpen(false); if (bookEditor) addressBook.cancel();
      await load(false); setStatus(t(customerEditor && (saved as CustomerView)?.addressSyncStatus === "PENDING" ? "party.customerEditor.address.savedPending" : "party.saveSuccess"));
    } catch (error) {
      const addressFailure = customerEditor && apiProblemCode(error)?.startsWith("CUSTOMER_ADDRESSES_");
      const identityFailure = !isSupplier ? customerIdentityFailure(error) : undefined;
      if (supplierBook && apiProblemCode(error)==="SUPPLIER_ADDRESSES_VERSION_CONFLICT") setStatus(t("party.customerEditor.address.stale"));
      else if (supplierBook && apiProblemCode(error)==="SUPPLIER_ADDRESSES_INVALID") setStatus(t("party.customerEditor.address.invalid"));
      else if (addressFailure) setStatus(t(customerAddressError(error)));
      else if (identityFailure) {
        const message = t(identityFailure.messageKey);
        if (identityFailure.documentField) { setFormErrors(["documentNumber"]); setDocumentError(message); }
        setStatus(message);
      } else setStatus(error instanceof Error ? error.message : t("party.saveError"));
    }
    finally { setSaving(false); }
  }

  async function toggleActive(confirmed = false) {
    if (!selected || !canWrite || saving) return;
    const action = selected.active ? "deactivate" : "activate";
    if (isMember && !(selected as MemberDirectoryView).customerActive && action === "activate") {
      setStatus(t("party.members.customerInactiveHint"));
      return;
    }
    if (!confirmed) {
      if (classicWindow) { setConfirmation("active"); return; }
      if (!window.confirm(t(`party.confirm.${action}`))) return;
    }
    setSaving(true); setStatus("");
    try {
      const path = isMember
        ? memberActivationPath((selected as MemberDirectoryView).customerId, action)
        : `${endpoint}/${selected.id}/${action}`;
      await apiRequest(path, { method: isMember ? "POST" : "PATCH", token: session.accessToken });
      setDialogOpen(false); await load(false); setStatus(t("party.saveSuccess"));
    } catch (error) { setStatus(error instanceof Error ? error.message : t("party.saveError")); }
    finally { setSaving(false); }
  }

  async function activateSelectedCustomer() {
    if (!memberCandidate || !canWrite || saving) return;
    setSaving(true); setStatus("");
    try {
      await apiRequest(memberActivationPath(memberCandidate.id), {
        method: "POST", token: session.accessToken
      });
      setDialogOpen(false); setMemberCandidateId(null); await load(false); setStatus(t("party.saveSuccess"));
    } catch (error) { setStatus(error instanceof Error ? error.message : t("party.saveError")); }
    finally { setSaving(false); }
  }

  function openSafeRetirement() {
    if (!selected || isMember || !allowSafeRetirement || !session.permissions.includes("ADMIN")) return;
    setDialogOpen(false);
    setRetirementOpen(true);
  }

  async function completeSafeRetirement(result: RetirementResult) {
    await load(false, false, true);
    setRetirementOpen(false);
    setDialogOpen(false);
    setSelectedId(null);
    setHistoryCustomer(null);
    setStatus(t(`safeManagement.result.${result.outcome}`));
  }

  const selectedMember = isMember ? selected as MemberDirectoryView | null : null;
  const selectedMemberCustomer = selectedMember ? customers.find(customer => customer.id === selectedMember.customerId) : undefined;
  const selectedCode = selected
    ? isSupplier ? (selected as SupplierView).supplierId
      : isMember ? selectedMember?.memberId
        : (selected as CustomerView).clientId
    : null;
  function fieldFilterLabel(field: PartyDirectoryFilterField) {
    return field === "category" ? t("party.members.category") : columnLabel(field);
  }
  function filterOptions(field: PartyDirectoryFilterField) {
    if (field === "location" || field === "country") return addressChoices[field];
    if (field === "category") return categoryChoices;
    if (field === "debt") return [
      { value: "with", label: t("party.gestion.debt.with") }, { value: "without", label: t("party.gestion.debt.without") }
    ];
    return [
      { value: "true", label: t("common.yes") }, { value: "false", label: t("common.no") }
    ];
  }
  function changeFieldFilter(field: PartyDirectoryFilterField, values: string[]) {
    setFieldFilters(current => ({ ...current, [field]: compactListFilter(values) }));
  }
  function clearDirectoryFilters() {
    setQuery(""); setStatusFilter("all"); setFieldFilters({});
  }
  function changeStatusFilter(values: string[]) {
    setStatusFilter((compactListFilter(values) || "all") as PartyStatusFilter);
  }
  const statuses = statusFilter === "all" ? [] : listFilterValues(statusFilter);
  const activeFieldFilterCount = statuses.length + directoryFilterFields.filter(field => listFilterValues(fieldFilters[field]).some(value => value.trim())).length;
  const statusOptions = ["", "active", "inactive"].map(value => ({
    value, label: t("party.filter.status." + (value || "all")),
  }));
  const filterChips: ErpFilterChip[] = [
    { key: "query", label: t("party.searchLabel"), value: query.trim(), onRemove: () => setQuery("") },
    ...listFilterChips("status", t("party.column.status"), statuses, changeStatusFilter, value => t("party.filter.status." + value)),
    ...(supportsFieldFilters ? directoryFilterFields.flatMap(field => listFilterChips(
      field, fieldFilterLabel(field), listFilterValues(fieldFilters[field]), values => changeFieldFilter(field, values),
      value => filterOptions(field).find(option => option.value === value)?.label ?? value,
    )) : []),
  ];
  const statusFilterControl = <label className={supportsFieldFilters ? undefined : "party-directory-status-filter"}
    data-filter-active={classicWindow && statuses.length > 0}>
    <span>{t("party.column.status")}</span>
    {app === "pda" ? <ErpSelect className="erp-select--compact" value={statuses[0] ?? ""}
      aria-label={t("party.column.status")} options={statusOptions}
      onChange={value => setStatusFilter((value || "all") as PartyStatusFilter)} />
      : <ErpListSelect className="erp-select--compact" values={statuses}
        aria-label={t("party.column.status")} options={statusOptions} onChange={changeStatusFilter} />}
  </label>;
  function creditOverview(customer: CustomerView | MemberDirectoryView) {
    return <section className="party-desktop-credit-overview" aria-label={t("party.gestion.section.account")}>
      <h3>{t("party.gestion.section.account")}</h3>
      <dl>
        <div><dt>{t("party.gestion.column.debt")}</dt><dd className={Number(customer.outstandingDebt) > 0 ? "has-debt" : ""}>{customer.outstandingDebt == null ? "—" : Number(customer.outstandingDebt).toLocaleString(locale, { style: "currency", currency: "EUR" })}</dd></div>
        <div><dt>{t("party.gestion.column.creditEnabled")}</dt><dd>{customer.creditEnabled == null ? "—" : t(customer.creditEnabled ? "common.yes" : "common.no")}</dd></div>
        <div><dt>{t("party.gestion.column.creditLimit")}</dt><dd>{customer.creditLimit == null ? t("party.credit.unlimited") : Number(customer.creditLimit).toLocaleString(locale, { style: "currency", currency: "EUR" })}</dd></div>
        <div><dt>{t("party.gestion.column.creditBlocked")}</dt><dd>{customer.creditBlocked == null ? "—" : t(customer.creditBlocked ? "common.yes" : "common.no")}</dd></div>
      </dl>
    </section>;
  }
  const partyEditForm = <form ref={partyFormRef} className="product-create-form party-create-form" onSubmit={submit}>
          {app !== "pda" && !isSupplier && selected && creditOverview(isMember && selectedMemberCustomer ? selectedMemberCustomer : selected as CustomerView)}
          <fieldset disabled={!canWrite || saving || centralBusy || bookEditor && addressBook.busy}>
            <PartyFormFields
              form={form}
              errors={formErrors}
              documentError={documentError}
              customerEditor={customerEditor}
              documentFirst={ventaEditor}
              uppercaseAddress={ventaEditor}
              addressSuggestions={ventaEditor && canWrite ? {
                session,
                scopeKey: bookEditor ? addressBook.selectedId : `supplier:${selectedId ?? "new"}`,
                disabled: saving || centralBusy || customerEditor && addressBook.busy || confirmation !== null || existingCentralCustomer !== null || addressReloadConfirmation,
                onSelect: address => {
                  const selectedAddress = uppercaseContactLocation(address);
                  if (bookEditor) addressBook.applyAddress(selectedAddress);
                  else setForm(current => ({ ...current, ...selectedAddress }));
                  setFormErrors(current => current.filter(field => !["address", "postalCode", "city", "province", "country"].includes(field)));
                },
              } : undefined}
              documentAction={customerEditor && !selectedId && canWrite ? <CustomerDocumentValidation
                documentType={form.documentType} documentNumber={form.documentNumber} session={session} locale={locale} disabled={saving}
                onBusyChange={setCentralBusy} onAvailable={() => setStatus("")} onExisting={setExistingCentralCustomer}
              /> : undefined}
              identityAction={<>
              {customerEditor && kind === "customers" && !selectedId && <label className="party-commercial-consent">
                <input type="checkbox" checked={form.createMember} onChange={event => update("createMember", event.target.checked)} />
                <span>{t("party.customerEditor.createMember")}</span>
              </label>}
              {!customerEditor && kind === "customers" && !selectedId && canWrite && <CentralCustomerReuse
                documentType={form.documentType} documentNumber={form.documentNumber}
                session={session} locale={locale} disabled={saving}
                onBusyChange={setCentralBusy}
                onAdopted={(customer) => {
                  setDialogOpen(false); setSelectedRowId(customer.id);
                  void load(false); setStatus(t("party.saveSuccess"));
                }}
              />}
              </>}
              contactEditor={bookEditor && addressBook.selected ? {
                value: addressBook.selected,
                onChange: (field, value) => { addressBook.change(field, value); setFormErrors(current => current.filter(error => error !== field)); },
                heading: <CustomerAddressBookHeading addresses={addressBook.drafts} selectedId={addressBook.selectedId} disabled={addressBook.busy || saving || centralBusy}
                  onSelect={addressBook.select} onAdd={addressBook.add} t={t} />,
                footer: <div className="party-address-book-footer">
                  {addressBook.selectedId !== addressBook.drafts[0]?.id && <>
                    <button type="button" onClick={addressBook.makeDefault}>{t("party.customerEditor.address.makeDefault")}</button>
                    <button type="button" onClick={() => { addressBook.removeSelected(); setFormErrors(current => current.filter(field => !["phone", "email", "address", "postalCode", "city", "province", "country", "notes"].includes(field))); }}>{t("party.customerEditor.address.remove")}</button>
                  </>}
                  {addressBook.busy && <p role="status">{t("party.customerEditor.address.loading")}</p>}
                  {!addressBook.busy && addressBook.status && addressBook.status !== "SYNCED" && <p role="status">{t(`party.customerEditor.address.${addressBook.status.toLowerCase()}`)}</p>}
                  {addressBook.error && <p role="alert">{t(addressBook.error)}</p>}
                </div>,
              } : undefined}
              channels={channels}
              supplier={isSupplier}
              autoFocusName
              autoFocusDocument={ventaEditor && !selectedId}
              grouped={app !== "pda"}
              locale={locale}
              t={t}
              onChange={update}
            />
          </fieldset>
          {supplierBook && !canWrite && addressBook.drafts.length > 1 && <details>
            <summary>{t("party.gestion.section.contact")} ({addressBook.drafts.length})</summary>
            <ol>{addressBook.drafts.map(entry=><li key={entry.id}>{[entry.address,entry.postalCode,entry.city,entry.province,entry.country,entry.phone,entry.email,entry.notes].filter(Boolean).join(" · ")}</li>)}</ol>
          </details>}
          {status && <p className="product-create-status" role="status">{status}</p>}
          <footer className="filter-actions erp-dialog-actions-row">
            <DialogDismissButton type="button" className="erp-dialog-action-cancel erp-dialog-dismiss" disabled={saving || centralBusy} onClick={() => closeDialog()}>{t("common.cancel")}</DialogDismissButton>
            <div className="erp-dialog-actions-group">
              {selected && !isMember && allowSafeRetirement && session.permissions.includes("ADMIN") && <button type="button" className="safe-retirement-open" onClick={openSafeRetirement} disabled={saving || centralBusy}>{t("safeManagement.action.retire")}</button>}
              {selected && customerReceivablesActionVisible(kind, true, session.permissions) && onOpenCustomerReceivables && <button type="button" onClick={() => onOpenCustomerReceivables(isMember ? (selected as MemberDirectoryView).customerId : selected.id)}>{t("party.action.viewReceivables")}</button>}
              {selected && canWrite && (!isMember || selected.active || selectedMember?.customerActive) && <button type="button" className={selected.active ? "party-deactivate-button" : "party-activate-button"} onClick={() => void toggleActive()} disabled={saving || centralBusy}>{t(selected.active ? "party.action.deactivate" : "party.action.activate")}</button>}
              {canWrite && <button type="submit" className="erp-dialog-action-confirm" disabled={saving || centralBusy || bookEditor && addressBook.busy || supplierBook && addressBook.supplierLoadFailed}>{saving ? t("party.saving") : t("common.save")}</button>}
            </div>
          </footer>
        </form>;
  const memberLoyaltyContent = selectedMember ? <>
    <div className="party-member-directory-detail">
      <section className="party-member-customer-summary" aria-label={t("party.members.customerIdentity")}>
        <strong>{selectedMember.fiscalName}</strong>
        <span>{selectedMember.clientId} · {selectedMember.documentType} {selectedMember.documentNumber}</span>
        {app !== "pda" ? <dl className="party-member-profile">
          <div><dt>{t("party.column.phone")}</dt><dd>{selectedMember.phone || "—"}</dd></div>
          <div><dt>{t("party.column.email")}</dt><dd>{selectedMember.email || "—"}</dd></div>
          <div><dt>{t("party.gestion.column.category")}</dt><dd>{selectedMember.categoryName || "—"}</dd></div>
          <div><dt>{t("party.gestion.column.memberSince")}</dt><dd>{new Date(`${selectedMember.memberSince}T12:00:00`).toLocaleDateString(locale)}</dd></div>
          <div><dt>{t("party.gestion.column.address")}</dt><dd>{[selectedMemberCustomer?.address?.address, selectedMemberCustomer?.address?.postalCode, selectedMemberCustomer?.address?.city].filter(Boolean).join(", ") || "—"}</dd></div>
        </dl> : <span>{selectedMember.phone || "-"} · {selectedMember.email || "-"}</span>}
        {!selectedMember.customerActive && <span className="party-member-customer-warning">{t("party.members.customerInactiveHint")}</span>}
      </section>
      {app !== "pda" && selectedMemberCustomer && creditOverview(selectedMemberCustomer)}
      <MemberLoyaltyPanel app={app} memberId={selectedMember.id} session={session} t={t}
        memberNumberEditor={app !== "pda" && selectedMemberCustomer && canWrite ? <section className="member-loyalty-card member-loyalty-card--number">
          <h4>{t("party.numMember")}</h4>
          <form onSubmit={submit}>
            <fieldset disabled={saving || centralBusy || customerEditor && addressBook.busy}>
              <label><span>{t("party.numMember")}</span><input value={form.numMember} onChange={event => update("numMember", event.target.value)} /></label>
              <button type="submit" disabled={saving || centralBusy || customerEditor && addressBook.busy}>{saving ? t("party.saving") : t("common.save")}</button>
              <p className="member-loyalty-number-hint">{t("party.members.numberSaveHint")}</p>
            </fieldset>
          </form>
        </section> : undefined} />
    </div>
    {status && <p className="product-create-status" role="status">{status}</p>}
    <footer className="filter-actions erp-dialog-actions-row">
      <DialogDismissButton type="button" className="erp-dialog-action-cancel erp-dialog-dismiss" onClick={() => closeDialog()}>{t("common.cancel")}</DialogDismissButton>
      {canWrite && (selectedMember.active || selectedMember.customerActive) && <button type="button" className={selectedMember.active ? "party-deactivate-button" : "party-activate-button"} onClick={() => void toggleActive()} disabled={saving}>{t(selectedMember.active ? "party.action.deactivate" : "party.action.activate")}</button>}
    </footer>
  </> : null;
  const memberDialogContent = selectedMember ? app !== "pda" && selectedMemberCustomer ? <>
    <div className="party-member-tabs" role="tablist" aria-label={t("party.members.customerIdentity")}>
      {(["customer", "loyalty"] as const).map(tab => <button key={tab} type="button" role="tab"
        id={`${memberTabId}-${tab}-tab`} aria-controls={`${memberTabId}-${tab}-panel`}
        aria-selected={memberTab === tab} tabIndex={memberTab === tab ? 0 : -1}
        onClick={() => setMemberTab(tab)}
        onKeyDown={event => {
          if (!["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key)) return;
          event.preventDefault();
          const next = event.key === "Home" ? "customer" : event.key === "End" ? "loyalty" : tab === "customer" ? "loyalty" : "customer";
          setMemberTab(next);
          document.getElementById(`${memberTabId}-${next}-tab`)?.focus();
        }}>{t(`party.gestion.tab.${tab}`)}</button>)}
    </div>
    <div className="party-member-tab-panel" role="tabpanel" id={`${memberTabId}-customer-panel`}
      aria-labelledby={`${memberTabId}-customer-tab`} hidden={memberTab !== "customer"}>{partyEditForm}</div>
    <div className="party-member-tab-panel" role="tabpanel" id={`${memberTabId}-loyalty-panel`}
      aria-labelledby={`${memberTabId}-loyalty-tab`} hidden={memberTab !== "loyalty"}>{memberLoyaltyContent}</div>
  </> : memberLoyaltyContent : <>
    <div className="party-member-customer-picker" style={app !== "pda" ? { alignContent: "start" } : undefined}>
      <input ref={memberSearchRef} autoFocus aria-label={t("party.members.customerSearch")} type="search" value={memberCandidateQuery} onChange={(event) => { setMemberCandidateQuery(event.target.value); setMemberCandidateId(null); }} placeholder={t("party.members.customerSearch")} />
      {app !== "pda" && <ErpFilterChips locale={locale} focusRef={memberSearchRef} chips={memberCandidateQuery.trim() ? [{
        key: "search", label: t("party.searchLabel"), value: memberCandidateQuery.trim(),
        onRemove: () => { setMemberCandidateQuery(""); setMemberCandidateId(null); }
      }] : []} onClear={() => { setMemberCandidateQuery(""); setMemberCandidateId(null); }} />}
      <div className="party-member-candidate-list" role="listbox" aria-label={t("party.members.selectCustomerTitle")}>
        {memberCandidates.map((customer) => <button
          type="button"
          role="option"
          aria-selected={memberCandidateId === customer.id}
          className={memberCandidateId === customer.id ? "is-selected" : ""}
          key={customer.id}
          onClick={() => setMemberCandidateId(customer.id)}
        >
          <strong>{customer.clientId} · {customer.fiscalName}</strong>
          <span>{customer.documentType} {customer.documentNumber} · {customer.phone || customer.email || "-"}</span>
          <small>{t(customer.memberUuid ? "party.members.reactivate" : "party.members.convert")}</small>
        </button>)}
        {memberCandidates.length === 0 && <div className="stock-empty-state">{t("party.members.noCandidates")}</div>}
      </div>
    </div>
    {status && <p className="product-create-status" role="status">{status}</p>}
    <footer className="filter-actions erp-dialog-actions-row">
      <DialogDismissButton type="button" className="erp-dialog-action-cancel erp-dialog-dismiss" onClick={() => closeDialog()}>{t("common.cancel")}</DialogDismissButton>
      {canWrite && <button type="button" className="erp-dialog-action-confirm" onClick={() => void activateSelectedCustomer()} disabled={!memberCandidate || saving}>{saving ? t("party.saving") : t(memberCandidate?.memberUuid ? "party.members.reactivate" : "party.members.convert")}</button>}
    </footer>
  </>;

  return <>
    {dialogOpen && existingCentralCustomer && <ExistingCustomerNotice customer={existingCentralCustomer} locale={locale} onAccept={() => closeDialog(true)} />}
    {dialogOpen && addressReloadConfirmation && <ErpConfirmDialog
      title={t("party.customerEditor.address.replaceTitle")} message={t("party.customerEditor.address.replaceMessage")}
      confirmLabel={t("common.accept")} cancelLabel={t("common.cancel")}
      onCancel={() => setAddressReloadConfirmation(false)}
      onConfirm={() => { setAddressReloadConfirmation(false); void addressBook.reload(form, addressBook.status === "CONFLICT"); }} />}
    {confirmation && <ErpConfirmDialog
      title={confirmation === "discard" ? t("common.close") : t(selected?.active ? "party.action.deactivate" : "party.action.activate")}
      message={t(confirmation === "discard" ? "party.confirm.discard" : selected?.active ? "party.confirm.deactivate" : "party.confirm.activate")}
      confirmLabel={t("common.confirm")} cancelLabel={t("common.cancel")}
      onCancel={() => setConfirmation(null)}
      onConfirm={() => { const action = confirmation; setConfirmation(null); if (action === "discard") closeDialog(true); else void toggleActive(true); }}
    />}
    <header className={`work-panel-heading stock-panel-heading party-directory-heading${app === "gestion" ? " gestion-party-directory-heading" : ""}`}>
      <div><h2>{title}</h2><span>{t(`party.${kind}.subtitle`)}</span></div>
      {classicWindow ? <div className={`management-record-actions${app === "gestion" ? " gestion-toolbar-actions" : ""}`}>
        {canWrite && (app === "gestion" ? <button type="button" className="gestion-party-add" aria-keyshortcuts="F5" onClick={openNew}><span><Plus size={16} aria-hidden="true" />{t(`party.${kind}.new`).replace(/\s+\(?F8\)?$/, "")}</span>{" "}<kbd>F5</kbd></button>
          : <button type="button" className="party-directory-add" aria-keyshortcuts="F8" onClick={openNew}><Plus size={16} aria-hidden="true" /><ShortcutButtonLabel label={t(`party.${kind}.new`)} shortcut="F8" /></button>)}
      </div> : canWrite && <button type="button" className="stock-add-product-button" onClick={openNew}>{t(`party.${kind}.new`)}</button>}
    </header>
    {headerExtra}
    <div className={`party-directory-toolbar${classicWindow ? " party-directory-toolbar--classic" : ""}${supportsFieldFilters ? " party-directory-toolbar--field-filters erp-list-filter-panel" : ""}${app === "gestion" ? " gestion-filter-toolbar gestion-toolbar-layout" : ""}`}>
      {supportsFieldFilters ? <div className="erp-list-filter-search"><label><span>{t("party.searchLabel")}</span>
        <GestionSearchFrame><input id="party-management-search" className="erp-search-input" ref={searchRef} aria-label={t("party.search")} type="search" value={query} onChange={(event) => setQuery(event.target.value)} placeholder={t("party.search")} /></GestionSearchFrame>
      </label></div> : <input ref={searchRef} aria-label={t("party.search")} type="search" value={query} onChange={(event) => setQuery(event.target.value)} placeholder={t("party.search")} />}
      {!supportsFieldFilters && statusFilterControl}
      {supportsFieldFilters && <button ref={filterButtonRef} type="button" className="stock-filter-button party-directory-filter-button erp-list-filter-toggle"
        aria-label={t("salesReport.filter")} aria-expanded={fieldFiltersOpen} aria-controls={fieldFiltersId}
        onClick={() => setFieldFiltersOpen(current => !current)}>
        <img alt="" className="report-action-icon" src={stockFilterIcon} />
        {t("salesReport.filter")}{activeFieldFilterCount > 0 ? ` (${activeFieldFilterCount})` : ""}
      </button>}
      {app === "pda" && (query || statusFilter !== "all") && (
        <button
          type="button"
          className="party-directory-clear-filters"
          onClick={() => {
            setQuery("");
            setStatusFilter("all");
          }}
        >
          {t("party.filter.clear")}
        </button>
      )}
      {app === "pda" && <span className="party-directory-result-count">
        {t("party.results").replace("{count}", String(rows.length))}
      </span>}
      {app !== "pda" && <div className="gestion-party-output-actions gestion-toolbar-actions erp-list-filter-actions">
        {app === "venta" && classicWindow && canWrite && <button type="button" aria-keyshortcuts="F7" disabled={!toolbarEntry} onClick={() => toolbarEntry && openEntry(toolbarEntry)}><PencilSimple size={16} aria-hidden="true" /><ShortcutButtonLabel label={t(`party.${kind}.edit`)} shortcut="F7" /></button>}
        {allowSafeRetirement && !isMember && session.permissions.includes("ADMIN") && <button type="button" className="safe-retirement-open" aria-keyshortcuts="F9" disabled={!toolbarEntry} onClick={retireToolbarEntry}><Archive size={16} aria-hidden="true" /><ShortcutButtonLabel label={t("safeManagement.action.retire")} shortcut="F9" /></button>}
        {app === "gestion" && <><button type="button" aria-keyshortcuts="F6" disabled={loading || loadError || exporting} onClick={() => void exportDirectory("xlsx")}><span><FileXls size={16} aria-hidden="true" />{t("salesReport.excel")}</span>{" "}<kbd>F6</kbd></button>
        <button type="button" aria-keyshortcuts="F7" disabled={loading || loadError || exporting} onClick={() => void exportDirectory("pdf")}><span><FilePdf size={16} aria-hidden="true" />{t("salesReport.pdf")}</span>{" "}<kbd>F7</kbd></button></>}
      </div>}
      {supportsFieldFilters && fieldFiltersOpen && <div id={fieldFiltersId} className="party-directory-filter-fields erp-list-filter-fields"
        role="group" aria-label={t("party.filter.fields")}
        onKeyDown={event => {
          if (!event.defaultPrevented && event.key === "Escape") {
            event.preventDefault(); event.stopPropagation(); setFieldFiltersOpen(false); filterButtonRef.current?.focus();
          }
        }}>
        {statusFilterControl}
        {directoryFilterFields.map(field => <label key={field}>
          <span>{fieldFilterLabel(field)}</span>
          <ErpListSelect aria-label={fieldFilterLabel(field)} values={listFilterValues(fieldFilters[field])}
            options={filterOptions(field)} placeholder={t("filters.none")} emptyLabel={t("filters.noOptions")}
            onChange={values => changeFieldFilter(field, values)} />
        </label>)}
      </div>}
      {app === "pda" && (query || statusFilter !== "all") && <div className="party-directory-active-filters" aria-label={t("party.filter.active")}>
        {query && <button type="button" onClick={() => setQuery("")}>{t("party.searchLabel")}: {query}<span aria-hidden="true"> ×</span></button>}
        {statusFilter !== "all" && <button type="button" onClick={() => setStatusFilter("all")}>{t("party.column.status")}: {t(`party.filter.status.${statusFilter}`)}<span aria-hidden="true"> ×</span></button>}
      </div>}
      {app !== "pda" && <ErpFilterChips locale={locale} chips={filterChips} focusRef={searchRef}
        className="party-directory-active-filters" onClear={clearDirectoryFilters} />}
    </div>
    <div ref={directoryTableRef} className={`party-directory-table${app !== "pda" ? " party-desktop-table erp-list-filter-table" : ""}`} role="table" aria-label={title}>
      <div className="party-directory-row header" role="row" style={gridStyle}>
        {visibleColumns.map((column) => (
          <TableLayoutHeaderCell
            as="span"
            column={column}
            key={column.key}
            sortDirection={sort.column === column.key ? sort.direction : null}
            sortLabel={`${t("party.sortBy")} ${columnLabel(column.key)}`}
            onSort={managementMode && column.key === "notes" ? undefined : (columnKey) => setSort((current) => ({
              column: columnKey,
              direction: current.column === columnKey && current.direction === "asc" ? "desc" : "asc"
            }))}
            resizeLabel={`${t("stock.columns.resize")} ${columnLabel(column.key)}`}
            onReorder={tableLayout.reorderColumns}
            onMove={tableLayout.moveColumn}
            onResize={tableLayout.resizeColumn}
            onToggleVisibility={app !== "pda" ? tableLayout.toggleColumnVisibility : undefined}
            columnVisibilityOptions={tableLayout.layout.map(candidate => ({ key: candidate.key, label: columnLabel(candidate.key), visible: candidate.visible, disabled: candidate.visible && visibleColumns.length <= 1 }))}
          >
            {columnLabel(column.key)}
          </TableLayoutHeaderCell>
        ))}
      </div>
      {loading && <div className="stock-empty-state">{t("common.loading")}</div>}
      {!loading && loadError && <div className="party-directory-state error" role="alert"><span>{status || t("party.loadError")}</span><button type="button" onClick={() => void load()}>{t("party.retry")}</button></div>}
      {!loading && !loadError && rows.map((entry) => {
        return <button type="button" className={`party-directory-row party-directory-selectable-row${selectedRowId === entry.id ? " selected" : ""}`} role="row" style={gridStyle} key={entry.id}
          data-entry-id={entry.id}
          ref={selectedRowId === entry.id ? selectedRowRef : undefined}
          onFocus={() => { if (app !== "pda") setSelectedRowId(entry.id); }}
          onKeyDown={(event) => {
            if (app === "pda" || (event.key !== "ArrowUp" && event.key !== "ArrowDown")) return;
            event.preventDefault();
            repeatDirectoryArrow(event);
          }}
          onClick={(event) => {
            if (classicWindow) setSelectedRowId(entry.id);
            if (app === "gestion" && classicWindow && kind === "suppliers") { setSelectedRowId(entry.id); if (event.detail === 0) openEntry(entry); return; }
            if (kind !== "customers") { openEntry(entry); return; }
            setSelectedRowId(entry.id);
            // Keyboard activation (Enter/Space) has no pointer click count.
            if (event.detail === 0) setHistoryCustomer(entry as CustomerView);
          }}
          onDoubleClick={() => { if (app === "gestion" && classicWindow && kind === "suppliers") openEntry(entry); if (kind === "customers") { setSelectedRowId(entry.id); setHistoryCustomer(entry as CustomerView); } }}>
          {visibleColumns.map((column) => renderCell(column.key, entry))}
        </button>;
      })}
      {!loading && !loadError && rows.length === 0 && <div className="party-directory-state"><span>{t("party.empty")}</span>{canWrite && <button type="button" onClick={openNew}>{t(`party.${kind}.new`)}</button>}</div>}
    </div>
    {!loading && !loadError && managementMode && hasMore && <div className="party-directory-pagination">
      <button type="button" onClick={() => void load(false, true)} disabled={loadingMore || !nextCursor}>
        {t(loadingMore ? "safeManagement.pagination.loading" : "safeManagement.pagination.more")}
      </button>
    </div>}
    {status && !dialogOpen && !loadError && <p className="product-create-status party-directory-toast" role="status">{status}</p>}

    {historyCustomer && <CustomerDocumentsDialog
      key={historyCustomer.id}
      customer={customers.find((customer) => customer.id === historyCustomer.id) ?? historyCustomer}
      app={app} locale={locale} session={session} canEdit={canWrite} active={!dialogOpen && !retirementOpen}
      onClose={() => { setHistoryCustomer(null); selectedRowRef.current?.focus({ preventScroll: true }); }}
      onOpenDebts={app === "gestion" && canReadOpeningDebts(session) ? () => openEntry(customers.find((customer) => customer.id === historyCustomer.id) ?? historyCustomer, true) : undefined}
      onEdit={() => { if (canWrite) openEntry(customers.find((customer) => customer.id === historyCustomer.id) ?? historyCustomer); }}
    />}
    {dialogOpen && <div className={`filter-overlay${classicWindow ? " erp-classic-overlay" : ""}`} role="dialog" aria-modal="true" aria-labelledby="party-form-title">
      <section className={`filter-dialog party-create-dialog${app !== "pda" ? ` party-desktop-dialog party-desktop-dialog--${kind}` : " product-create-dialog"}${classicWindow ? " erp-classic-window" : ""}${ventaEditor ? ` party-editor--venta party-${isSupplier ? "supplier" : "customer"}-editor--venta` : ""}`} inert={confirmation !== null || existingCentralCustomer !== null || addressReloadConfirmation || undefined}>
        <header className="filter-header">
          <div><h2 id="party-form-title">{selectedId ? t(`party.${kind}.detail`) : t(`party.${kind}.new`)}</h2><span>{selected && app !== "pda" ? <>{selectedCode} <span className={`party-desktop-status ${selected.active ? "is-active" : "is-inactive"}`}>{t(selected.active ? "party.active" : "party.inactive")}</span></> : selected ? `${selectedCode} · ${selected.active ? t("party.active") : t("party.inactive")}` : isMember ? t("party.members.selectCustomerSubtitle") : t("party.form.subtitle")}</span></div>
          {customerEditor && selectedId && addressBook.source && <button type="button" className="party-customer-refresh"
            disabled={!canWrite || saving || centralBusy || addressBook.busy} onClick={() => {
              if (addressBook.dirty || addressBook.status === "CONFLICT") setAddressReloadConfirmation(true);
              else void addressBook.reload(form);
            }}>{t("party.customerEditor.address.reload")}</button>}
          {app === "pda" ? <button type="button" className="erp-dialog-action-cancel" onClick={() => closeDialog()}>{t("common.close")}</button> : <WindowCloseButton aria-label={t("common.close")} disabled={debtPaymentBusy} onClick={() => closeDialog()} >{t("common.close")}</WindowCloseButton>}
        </header>
        {app === "gestion" && !isMember && selectedId && canReadOpeningDebts(session, isSupplier ? "suppliers" : "customers") ? <>
          <div className="party-member-tabs" role="tablist" aria-label={t("openingDebts.details")}>
            <button type="button" role="tab" aria-selected={!debtTab} disabled={debtPaymentBusy} onClick={() => setDebtTab(false)}>{t("openingDebts.details")}</button>
            <button type="button" role="tab" aria-selected={debtTab} autoFocus={debtTab} disabled={debtPaymentBusy} onClick={() => { setDebtsOpened(true); setDebtTab(true); }}>{t("openingDebts.openingDebts")}</button>
          </div>
          {!debtTab && partyEditForm}
          <div className="party-opening-debts-content" hidden={!debtTab}>
            {debtsOpened && <OpeningDebtsPanel party={isSupplier ? "suppliers" : "customers"} partyId={selectedId} partyName={form.name}
              locale={locale} session={session} terminalContext={terminalContext} t={t}
              onBusyChange={setDebtPaymentBusy} onPayment={() => void load(false)} />}
          </div>
        </> : isMember ? memberDialogContent : partyEditForm}
      </section>
    </div>}
    {retirementOpen && selected && !isMember && <SafeRetirementDialog
      classicWindow={classicWindow}
      open
      entityPath={isSupplier ? "suppliers" : "customers"}
      entityId={selected.id}
      entityLabel={isSupplier ? (selected as SupplierView).legalName : (selected as CustomerView).fiscalName}
      locale={locale}
      token={session.accessToken}
      onClose={() => {
        setRetirementOpen(false);
        setDialogOpen(true);
      }}
      onRetired={completeSafeRetirement}
    />}
  </>;
}
