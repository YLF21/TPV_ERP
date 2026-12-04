import {
  useEffect,
  useMemo,
  useRef,
  useState,
  type KeyboardEvent as ReactKeyboardEvent
} from "react";
import { Eye, FilePdf, FileXls, PencilSimple, Plus, Trash } from "@phosphor-icons/react";
import { previewExport } from "../export/previewExport";
import { MigratedReportExportDialog } from "./MigratedReportExportDialog";
import { useTableArrowRepeat } from "./useTableArrowRepeat";
import { useTableInitialFocus } from "./useTableInitialFocus";
import { ensureTableRowVisible } from "./ensureTableRowVisible";
import { apiRequest } from "../api/client";
import type { AppKind, LocaleCode, TerminalContext, UserSession } from "../types";
import {
  WarehouseDocumentDialog,
  warehouseDocumentPath,
  type WarehouseCustomerOption,
  type WarehouseDocumentMode,
  type WarehouseDocumentView,
  type WarehouseInputDocumentType,
  type WarehouseOption,
  type WarehouseSupplierOption
} from "./WarehouseDocumentDialog";
import type { WarehouseImportProduct } from "./warehouseDocumentImport";
import { ErpListSelect } from "./ErpListSelect";
import { listFilterChips, matchesListFilter } from "./listFilterValues";
import { ErpSelect } from "./ErpSelect";
import { ErpFilterChips, type ErpFilterChip } from "./ErpFilterChips";
import { ReportDateRangeFilter, ReportDateRangeSummary, isValidReportDate, type ReportDateRange } from "./ReportDateRangeFilter";
import "./WarehouseClassicTables.css";
import "./ErpSearchField.css";
import { TableLayoutHeaderCell } from "./TableLayoutHeaderCell";
import { enterNavigationIntent } from "./keyboardNavigation";
import { visibleTableColumns } from "./tableLayoutPreferences";
import { useTableLayoutPreference } from "./useTableLayoutPreference";
import { sortTableRows, useTableSortPreference } from "./tableSorting";
import { useWarehouseListShortcuts, WAREHOUSE_LIST_SHORTCUTS } from "./useWarehouseListShortcuts";
import { useReportDateOptions } from "./useReportDateOptions";
import { WarehouseSearchFrame } from "./WarehouseSearchFrame";
import { ErpListFilterPanel } from "./ErpListFilterPanel";

export type {
  WarehouseCustomerOption,
  WarehouseDocumentMode,
  WarehouseDocumentView,
  WarehouseOption,
  WarehouseSupplierOption
} from "./WarehouseDocumentDialog";
export type { WarehouseImportProduct } from "./warehouseDocumentImport";

export type WarehouseOperationView = WarehouseDocumentView & {
  customerId?: string | null;
};

export type WarehouseOperationsPanelPermissions = {
  read?: boolean;
  create?: boolean;
  edit?: boolean;
  delete?: boolean;
  canConfirm?: boolean;
};

export type WarehouseOperationsPanelResolvedPermissions = {
  read: boolean;
  create: boolean;
  edit: boolean;
  delete: boolean;
  canConfirm: boolean;
};

export type WarehouseOperationsPanelRequest = typeof apiRequest;

export type WarehouseOperationsPage = {
  items: WarehouseOperationView[];
  nextCursor?: string | null;
  hasMore?: boolean;
};

export type WarehouseOperationsPanelProps = {
  mode: WarehouseDocumentMode;
  documentType?: WarehouseInputDocumentType;
  app?: AppKind;
  username?: string;
 accessToken?: string;
 token?: string;
  session?: UserSession;
  products: WarehouseImportProduct[];
  warehouses: WarehouseOption[];
  customers: WarehouseCustomerOption[];
  suppliers: WarehouseSupplierOption[];
  t: (key: string) => string;
  locale?: LocaleCode;
  terminalContext?: TerminalContext;
  defaultWarehouseId?: string;
  createOnMount?: boolean;
  heading?: { title: string; subtitle: string };
  permissions?: WarehouseOperationsPanelPermissions;
  confirmDelete?: (document: WarehouseOperationView) => boolean | Promise<boolean>;
  onCreateDocument?: () => void | Promise<void>;
  onOpenDocument?: (document: WarehouseOperationView) => void | Promise<void>;
  onSaved?: (document: WarehouseDocumentView) => void | Promise<void>;
  onConfirmed?: (document?: WarehouseDocumentView) => void | Promise<void>;
  onDeleted?: (document: WarehouseOperationView) => void | Promise<void>;
  onClose?: () => void | Promise<void>;
  onError?: (error: unknown) => void;
};

const warehouseOperationsColumnDefinitions = [
  { key: "number", defaultWidth: 170 },
  { key: "date", defaultWidth: 120 },
  { key: "counterparty", defaultWidth: 240 },
  { key: "warehouse", defaultWidth: 180 },
  { key: "status", defaultWidth: 130 },
  { key: "lines", defaultWidth: 90 },
  { key: "totalUnits", defaultWidth: 140 }
] as const;

type WarehouseOperationsColumnKey = typeof warehouseOperationsColumnDefinitions[number]["key"];

export type WarehouseOperationsFilterOptions = {
  mode: WarehouseDocumentMode;
  query: string;
  status?: string;
  statuses?: readonly string[];
  supplierId?: string;
  supplierIds?: readonly string[];
  destinations?: readonly string[];
  warehouseId?: string;
  warehouseIds?: readonly string[];
  warehouses: WarehouseOption[];
  customers: WarehouseCustomerOption[];
  suppliers: WarehouseSupplierOption[];
};

export type WarehouseOperationsNavigationKey =
  | "ArrowDown"
  | "ArrowLeft"
  | "ArrowRight"
  | "ArrowUp"
  | "End"
  | "Home";

export function warehouseOperationsPath(mode: WarehouseDocumentMode) {
  return warehouseDocumentPath(mode);
}

const WAREHOUSE_OPERATIONS_PAGE_LIMIT = 500;

export function warehouseOperationsPagePath(
  mode: WarehouseDocumentMode,
  cursor?: string | null,
  documentType?: WarehouseInputDocumentType
) {
  const params = new URLSearchParams({ limit: String(WAREHOUSE_OPERATIONS_PAGE_LIMIT) });
  if (cursor) {
    params.set("cursor", cursor);
  }
  if (mode === "input" && documentType) {
    params.set("type", documentType);
  }
  return `${warehouseOperationsPath(mode)}?${params.toString()}`;
}

export async function warehouseOperationsLoad(
  mode: WarehouseDocumentMode,
  token: string,
  request: WarehouseOperationsPanelRequest = apiRequest,
  documentType?: WarehouseInputDocumentType
) {
  const documents: WarehouseOperationView[] = [];
  const seenCursors = new Set<string>();
  let cursor: string | null = null;

  while (true) {
    const response: WarehouseOperationsPage | WarehouseOperationView[] = await request<WarehouseOperationsPage | WarehouseOperationView[]>(
      warehouseOperationsPagePath(mode, cursor, documentType),
      { token }
    );
    if (Array.isArray(response)) {
      return [...documents, ...response];
    }
    documents.push(...(Array.isArray(response.items) ? response.items : []));
    const nextCursor: string | null = response.nextCursor?.trim() || null;
    if (!response.hasMore || !nextCursor || seenCursors.has(nextCursor)) {
      return documents;
    }
    seenCursors.add(nextCursor);
    cursor = nextCursor;
  }
}

export async function warehouseOperationsDelete(
  mode: WarehouseDocumentMode,
  document: WarehouseOperationView,
  token: string,
  request: WarehouseOperationsPanelRequest = apiRequest
) {
  if (!warehouseOperationsIsDraft(document)) {
    throw new Error("warehouse_operation_not_draft");
  }
  await request<void>(`${warehouseOperationsPath(mode)}/${encodeURIComponent(document.id)}`, {
    token,
    method: "DELETE"
  });
}

export function warehouseOperationsResolvePermissions(
  permissions: WarehouseOperationsPanelPermissions | undefined
): WarehouseOperationsPanelResolvedPermissions {
  return {
    read: permissions?.read ?? true,
    create: permissions?.create ?? true,
    edit: permissions?.edit ?? true,
    delete: permissions?.delete ?? true,
    canConfirm: permissions?.canConfirm ?? false
  };
}

export function warehouseOperationsIsDraft(document: Pick<WarehouseOperationView, "status">) {
  return document.status.trim().toLocaleUpperCase() === "BORRADOR";
}

export function warehouseOperationsCanOpen(
  document: WarehouseOperationView,
  permissions: WarehouseOperationsPanelPermissions | undefined
) {
  const resolved = warehouseOperationsResolvePermissions(permissions);
  return resolved.read && (!warehouseOperationsIsDraft(document) || resolved.edit);
}

export function warehouseOperationsCanDelete(
  document: WarehouseOperationView,
  permissions: WarehouseOperationsPanelPermissions | undefined
) {
  const resolved = warehouseOperationsResolvePermissions(permissions);
  return resolved.read && resolved.delete && warehouseOperationsIsDraft(document);
}

export function warehouseOperationsCounterparty(
  document: WarehouseOperationView,
  mode: WarehouseDocumentMode,
  customers: WarehouseCustomerOption[],
  suppliers: WarehouseSupplierOption[]
) {
  if (mode === "input") {
    const supplier = suppliers.find((candidate) => candidate.id === document.supplierId);
    return document.origin?.trim() || (supplier ? warehouseOperationsSupplierLabel(supplier) : "");
  }
  const customer = customers.find((candidate) => candidate.id === document.customerId);
  return document.destination?.trim() || (customer ? warehouseOperationsCustomerLabel(customer) : "");
}

export function warehouseOperationsWarehouseLabel(
  document: WarehouseOperationView,
  warehouses: WarehouseOption[]
) {
  const warehouse = warehouses.find((candidate) => candidate.id === document.warehouseId);
  return warehouse?.name?.trim() || warehouse?.nombre?.trim() || document.warehouseId;
}

export function warehouseOperationsTotalUnits(document: WarehouseOperationView) {
  return document.lines.reduce((total, line) => {
    const quantity = Number(line.quantity);
    return Number.isFinite(quantity) ? total + quantity : total;
  }, 0);
}

export function warehouseOperationsFilter(
  documents: WarehouseOperationView[],
  options: WarehouseOperationsFilterOptions
) {
  const normalizedQuery = warehouseOperationsNormalize(options.query);
  return documents.filter((document) => {
    if (options.status && document.status !== options.status) {
      return false;
    }
    if (!matchesListFilter(options.statuses, document.status)
      || !matchesListFilter(options.supplierIds, document.supplierId)
      || !matchesListFilter(options.destinations, document.destination?.trim())
      || !matchesListFilter(options.warehouseIds, document.warehouseId)) return false;
    if (options.supplierId && document.supplierId !== options.supplierId) return false;
    if (options.warehouseId && document.warehouseId !== options.warehouseId) return false;
    if (!normalizedQuery) {
      return true;
    }
    const counterparty = warehouseOperationsCounterparty(
      document,
      options.mode,
      options.customers,
      options.suppliers
    );
    const warehouse = warehouseOperationsWarehouseLabel(document, options.warehouses);
    const searchable = [
      document.id,
      document.number,
      document.date,
      document.status,
      document.concept,
      counterparty,
      warehouse,
      document.lines.length,
      warehouseOperationsTotalUnits(document)
    ].join(" ");
    return warehouseOperationsNormalize(searchable).includes(normalizedQuery);
  });
}

export function warehouseOperationsNextId(
  documents: WarehouseOperationView[],
  selectedId: string,
  key: WarehouseOperationsNavigationKey
) {
  if (documents.length === 0) {
    return "";
  }
  if (key === "Home") {
    return documents[0].id;
  }
  if (key === "End") {
    return documents[documents.length - 1].id;
  }

  const backwards = key === "ArrowUp" || key === "ArrowLeft";
  const currentIndex = documents.findIndex((document) => document.id === selectedId);
  if (currentIndex < 0) {
    return backwards ? documents[documents.length - 1].id : documents[0].id;
  }
  const nextIndex = Math.max(
    0,
    Math.min(documents.length - 1, currentIndex + (backwards ? -1 : 1))
  );
  return documents[nextIndex].id;
}

export function WarehouseOperationsPanel({
  mode,
  documentType,
  app = "venta",
  username = "",
 accessToken,
  session,
 token,
  products,
  warehouses,
  customers,
  suppliers,
  t,
  locale = "es",
  terminalContext,
  defaultWarehouseId,
  createOnMount = false,
  heading,
  permissions,
  confirmDelete,
  onCreateDocument,
  onOpenDocument,
  onSaved,
  onConfirmed,
  onDeleted,
  onClose,
  onError
}: WarehouseOperationsPanelProps) {
  const resolvedPermissions = warehouseOperationsResolvePermissions(permissions);
  const [documents, setDocuments] = useState<WarehouseOperationView[]>([]);
  const [loading, setLoading] = useState(Boolean(token) && resolvedPermissions.read);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const [query, setQuery] = useState("");
  const [statusFilter, setStatusFilter] = useState<string[]>([]);
  const [partyFilter, setPartyFilter] = useState<string[]>([]);
  const [warehouseFilter, setWarehouseFilter] = useState<string[]>([]);
  const [dateFrom, setDateFrom] = useState("");
  const [dateTo, setDateTo] = useState("");
  const purchasePeriodFilter = app === "gestion" && mode === "input"
    && (documentType === "FACTURA_ENTRADA" || documentType === "ALBARAN_ENTRADA");
  const warehouseDesktopActions = app === "gestion";
  const desktopPartyFilters = app !== "pda" && mode !== "transfer";
  const [quickRange, setQuickRange] = useState<ReportDateRange>({ from: "", to: "", label: "" });
  const dateReport = mode === "output" ? "warehouseOutputs"
    : documentType === "FACTURA_ENTRADA" ? "inputInvoices"
      : documentType === "ALBARAN_ENTRADA" ? "inputDeliveryNotes" : "inputWarehouse";
  const { dateOptions, dateOptionsFailed, retryDateOptions } = useReportDateOptions(
    dateReport, token, warehouseDesktopActions && resolvedPermissions.read
  );
  const [exportBusy, setExportBusy] = useState(false);
  const [migratedExportOpen, setMigratedExportOpen] = useState(false);
  const migratedExportReturnFocus = useRef<HTMLButtonElement | null>(null);
  const [selectedId, setSelectedId] = useState("");
  const [dialogOpen, setDialogOpen] = useState(createOnMount);
  const [dialogDocument, setDialogDocument] = useState<WarehouseOperationView | null>(null);
  const [reloadKey, setReloadKey] = useState(0);
  const [deleting, setDeleting] = useState(false);
  const rowRefs = useRef(new Map<string, HTMLTableRowElement>());
  const toolbarRef = useRef<HTMLDivElement | null>(null);
  const panelRef = useRef<HTMLElement>(null);
  const tableScrollRef = useRef<HTMLDivElement>(null);
  const searchRef = useRef<HTMLInputElement | null>(null);
  const onErrorRef = useRef(onError);

  const labels = warehouseOperationsLabels(t, mode, documentType);
  const tableLayout = useTableLayoutPreference({
    app,
    username,
    accessToken,
    tableKey: mode === "input"
      ? (documentType == null || documentType === "ENTRADA_ALMACEN"
        ? "warehouse.inputs.documents"
        : `warehouse.inputs.${documentType}.documents`)
      : "warehouse.outputs.documents",
    definitions: warehouseOperationsColumnDefinitions
  });
  const visibleColumns = visibleTableColumns(tableLayout.layout);
  const columnLabels: Record<WarehouseOperationsColumnKey, string> = {
    number: labels.number,
    date: labels.date,
    counterparty: labels.counterparty,
    warehouse: labels.warehouse,
    status: labels.status,
    lines: labels.lines,
    totalUnits: labels.totalUnits
  };
  const tableSort = useTableSortPreference({
    app,
    username,
    tableKey: mode === "input" ? "warehouse.inputs.documents" : "warehouse.outputs.documents",
    columns: warehouseOperationsColumnDefinitions.map((column) => column.key),
    defaultSort: null,
    persistent: Boolean(username)
  });
  const visibleDocuments = useMemo(() => sortTableRows(
    warehouseOperationsFilter(documents, {
      mode,
      query,
      statuses: statusFilter,
      supplierIds: desktopPartyFilters && mode === "input" ? partyFilter : undefined,
      destinations: desktopPartyFilters && mode === "output" ? partyFilter : undefined,
      warehouseIds: desktopPartyFilters ? warehouseFilter : undefined,
      warehouses,
      customers,
      suppliers
    }).filter((document) => {
      const date = document.date?.slice(0, 10) ?? "";
      return (!dateFrom || date >= dateFrom) && (!dateTo || date <= dateTo);
    }),
    tableSort.sort,
    (document, column) => {
      if (column === "number") return document.number;
      if (column === "date") return new Date(document.date);
      if (column === "counterparty") return warehouseOperationsCounterparty(document, mode, customers, suppliers);
      if (column === "warehouse") return warehouseOperationsWarehouseLabel(document, warehouses);
      if (column === "status") return warehouseOperationsStatusLabel(document.status, t);
      if (column === "lines") return document.lines.length;
      return warehouseOperationsTotalUnits(document);
    },
    locale
  ), [customers, dateFrom, dateTo, desktopPartyFilters, documents, locale, mode, partyFilter, query, statusFilter, warehouseFilter, suppliers, tableSort.sort, warehouses]);
  const statuses = useMemo(
    () => Array.from(new Set(documents.map((document) => document.status).filter(Boolean))).sort(),
    [documents]
  );
  const supplierById = (id: string) => suppliers.find(item => item.id === id);
  const partyOptions = useMemo(() => mode === "input"
    ? suppliers.map(item => ({
      value: item.id,
      label: [item.supplierId, item.legalName ?? item.razonSocial ?? item.tradeName].filter(Boolean).join(" · ") || item.id,
    }))
    : Array.from(new Set(documents.flatMap(document => document.destination?.trim() || [])))
      .sort((left, right) => left.localeCompare(right, locale))
      .map(destination => ({ value: destination, label: destination })),
  [documents, locale, mode, suppliers]);
  const warehouseOptions = useMemo(() => {
    const usedIds = new Set(documents.map(document => document.warehouseId));
    return warehouses.filter(item => item.active !== false || usedIds.has(item.id))
      .map(item => ({ value: item.id, label: item.name?.trim() || item.nombre?.trim() || item.id }));
  }, [documents, warehouses]);
  const activeWarehouses = useMemo(() => warehouses.filter(warehouse => warehouse.active !== false), [warehouses]);
  const warehouseLabel = (id: string) => {
    return warehouseOptions.find(item => item.value === id)?.label ?? id;
  };
  const filterChips: ErpFilterChip[] = [];
  if (query.trim()) filterChips.push({ key: "query", label: labels.search, value: query.trim(), onRemove: () => setQuery("") });
  filterChips.push(...listFilterChips("status", labels.status, statusFilter, setStatusFilter,
    value => warehouseOperationsStatusLabel(value, t)));
  if (desktopPartyFilters) {
    filterChips.push(...listFilterChips("party", labels.counterparty, partyFilter, setPartyFilter,
      value => partyOptions.find(option => option.value === value)?.label ?? value));
    filterChips.push(...listFilterChips("warehouse", labels.warehouse, warehouseFilter, setWarehouseFilter, warehouseLabel));
  }
  if (dateFrom) filterChips.push({ key: "dateFrom", label: t("warehouse.report.from"), value: dateFrom, onRemove: () => setDateFrom("") });
  if (dateTo) filterChips.push({ key: "dateTo", label: t("warehouse.report.to"), value: dateTo, onRemove: () => setDateTo("") });

  async function exportReport(format: "pdf" | "xlsx") {
    if (!token || exportBusy) return;
    setExportBusy(true);
    setError("");
    try {
      const reportKey = purchasePeriodFilter
        ? documentType === "FACTURA_ENTRADA" ? "salesReport.inputInvoices" : "salesReport.inputDeliveryNotes"
        : mode === "input" ? "salesReport.inputWarehouse" : "salesReport.warehouseOutputs";
      const keys = purchasePeriodFilter
        ? [documentType === "FACTURA_ENTRADA" ? "invoice" : "deliveryNote", "supplier", "supplierName", "date", "status", "total"]
        : mode === "input"
        ? ["input", "date", "warehouse", "productCount", "origin", "total"]
        : ["output", "date", "warehouse", "productCount", "reason", "total"];
      const file = await apiRequest<Blob>(`/sales-reports/${format === "pdf" ? "export-pdf" : "export"}`, {
        token, method: "POST", responseType: "blob", body: {
          reportKey,
          filters: {
            dateFrom: dateFrom || null, dateTo: dateTo || null,
            status: statusFilter.length === 1 ? statusFilter[0] : null,
            ...(statusFilter.length > 1 ? { statuses: statusFilter } : {}),
            ...(mode === "input" && partyFilter.length ? { suppliers: partyFilter.map(id => {
              const supplier = supplierById(id);
              return supplier?.supplierId?.trim() || supplier?.legalName?.trim() || supplier?.razonSocial?.trim() || id;
            }) } : {}),
            ...(mode === "output" && partyFilter.length ? { customers: partyFilter } : {}),
            ...(warehouseFilter.length ? { warehouses: warehouseFilter.map(warehouseLabel) } : {})
          },
          search: query.trim(),
          columns: keys.map((key) => ({ key, label: t(`salesReport.column.${key}`) }))
        }
      });
      const stamp = (date: string) => `${date.slice(8, 10)}${date.slice(5, 7)}${date.slice(2, 4)}`;
      const period = isValidReportDate(dateFrom) && isValidReportDate(dateTo)
        ? `_${stamp(dateFrom)}-${stamp(dateTo)}` : "";
      const fileName = purchasePeriodFilter
        ? `${documentType === "FACTURA_ENTRADA" ? "Facturas_de_compra" : "Albaranes_de_compra"}${period}.${format}`
        : `${mode === "input" ? "entradas" : "salidas"}-almacen.${format}`;
      await previewExport({ blob: file, fileName, locale, formattedWorkbook: format === "xlsx" });
    } catch (cause) { setError(warehouseOperationsErrorMessage(cause, t("warehouse.report.exportError"))); }
    finally { setExportBusy(false); }
  }
  async function previewMigratedExport(blob: Blob) {
    setMigratedExportOpen(false);
    try {
      const result = await previewExport({ blob, fileName: "migracion-datos.xlsx", locale, formattedWorkbook: true });
      if (result.downloaded) setNotice(t("migratedReportExport.success"));
    } catch { setError(t("migratedReportExport.error")); }
  }
  const selectedDocument = documents.find((document) => document.id === selectedId) ?? null;
  const selectedCanOpen = Boolean(
    selectedDocument
    && warehouseOperationsCanOpen(selectedDocument, permissions)
    && (!warehouseOperationsIsDraft(selectedDocument) || token)
  );
  const selectedCanDelete = Boolean(
    selectedDocument
    && token
    && warehouseOperationsCanDelete(selectedDocument, permissions)
  );
  const numberFormatter = useMemo(() => new Intl.NumberFormat(warehouseOperationsLocale(locale), {
    maximumFractionDigits: 3
  }), [locale]);
  const dateFormatter = useMemo(() => new Intl.DateTimeFormat(warehouseOperationsLocale(locale), {
    dateStyle: "short",
    timeZone: "UTC"
  }), [locale]);

  useEffect(() => {
    onErrorRef.current = onError;
  }, [onError]);

  useEffect(() => {
    setQuery("");
    setStatusFilter([]);
    setPartyFilter([]);
    setWarehouseFilter([]);
    setDateFrom("");
    setDateTo("");
    setSelectedId("");
    setDialogOpen(false);
    setDialogDocument(null);
    setNotice("");
  }, [documentType, mode]);

  useEffect(() => {
    let cancelled = false;
    if (!resolvedPermissions.read) {
      setDocuments([]);
      setLoading(false);
      setError(labels.noAccess);
      return;
    }
    if (!token) {
      setDocuments([]);
      setLoading(false);
      setError(labels.noAccess);
      return;
    }

    setLoading(true);
    setError("");
    void warehouseOperationsLoad(mode, token, apiRequest, documentType)
      .then((result) => {
        if (!cancelled) {
          setDocuments(result);
          setSelectedId((current) => result.some((document) => document.id === current) ? current : "");
        }
      })
      .catch((requestError) => {
        if (!cancelled) {
          setDocuments([]);
          setError(warehouseOperationsErrorMessage(requestError, labels.loadError));
          warehouseOperationsReportError(requestError, onErrorRef.current);
        }
      })
      .finally(() => {
        if (!cancelled) {
          setLoading(false);
        }
      });

    return () => {
      cancelled = true;
    };
  }, [documentType, labels.loadError, labels.noAccess, mode, reloadKey, resolvedPermissions.read, token]);

  useEffect(() => {
    if (selectedId && !visibleDocuments.some((document) => document.id === selectedId)) {
      setSelectedId("");
    }
  }, [selectedId, visibleDocuments]);

  useEffect(() => {
    if (!dialogOpen) {
      return;
    }
    const mayKeepOpen = dialogDocument
      ? !warehouseOperationsIsDraft(dialogDocument) || resolvedPermissions.edit
      : resolvedPermissions.create;
    if (!mayKeepOpen) {
      setDialogOpen(false);
      setDialogDocument(null);
    }
  }, [dialogDocument, dialogOpen, resolvedPermissions.create, resolvedPermissions.edit]);

  function requestRefresh() {
    setReloadKey((current) => current + 1);
  }

  function reportCallbackError(callbackError: unknown) {
    warehouseOperationsReportError(callbackError, onErrorRef.current);
  }

  function notify(callback: (() => void | Promise<void>) | undefined) {
    try {
      const result = callback?.();
      if (result && typeof result.then === "function") {
        void result.catch(reportCallbackError);
      }
    } catch (callbackError) {
      reportCallbackError(callbackError);
    }
  }

  function notifyDocument<T>(
    callback: ((document: T) => void | Promise<void>) | undefined,
    document: T
  ) {
    try {
      const result = callback?.(document);
      if (result && typeof result.then === "function") {
        void result.catch(reportCallbackError);
      }
    } catch (callbackError) {
      reportCallbackError(callbackError);
    }
  }

  function openCreateDialog() {
    if (!resolvedPermissions.create || !token) {
      return;
    }
    setError("");
    setNotice("");
    setDialogDocument(null);
    setDialogOpen(true);
    notify(onCreateDocument);
  }

  function openDocument(document: WarehouseOperationView) {
    if (!warehouseOperationsCanOpen(document, permissions)) {
      setNotice(labels.noEditPermission);
      return;
    }
    if (warehouseOperationsIsDraft(document) && !token) {
      setNotice(labels.noAccess);
      return;
    }
    setError("");
    setNotice("");
    setSelectedId(document.id);
    setDialogDocument(document);
    setDialogOpen(true);
    notifyDocument(onOpenDocument, document);
  }

  function closeDialog() {
    setDialogOpen(false);
    setDialogDocument(null);
  }

  function handleSaved(document: WarehouseDocumentView) {
    setDialogDocument(document);
    setSelectedId(document.id);
    requestRefresh();
    notifyDocument(onSaved, document);
  }

  function handleConfirmed(document?: WarehouseDocumentView) {
    closeDialog();
    if (document) {
      setSelectedId(document.id);
    }
    requestRefresh();
    notifyDocument(onConfirmed, document);
  }

  async function deleteSelectedDocument() {
    if (!selectedDocument || !token || !selectedCanDelete || deleting) {
      return;
    }
    setError("");
    setNotice("");
    setDeleting(true);
    try {
      const approved = confirmDelete
        ? await confirmDelete(selectedDocument)
        : typeof window !== "undefined" && window.confirm(
          labels.deleteConfirm.replace("{document}", selectedDocument.number || labels.unnumbered)
        );
      if (!approved) {
        return;
      }
      await warehouseOperationsDelete(mode, selectedDocument, token);
      setDocuments((current) => current.filter((document) => document.id !== selectedDocument.id));
      setSelectedId("");
      setNotice(labels.deleted);
      requestRefresh();
      notifyDocument(onDeleted, selectedDocument);
    } catch (deleteError) {
      setError(warehouseOperationsErrorMessage(deleteError, labels.deleteError));
      warehouseOperationsReportError(deleteError, onErrorRef.current);
    } finally {
      setDeleting(false);
    }
  }

  function moveSelection(document: WarehouseOperationView, key: WarehouseOperationsNavigationKey) {
    const nextId = warehouseOperationsNextId(visibleDocuments, document.id, key);
    if (!nextId) {
      return;
    }
    setSelectedId(nextId);
    rowRefs.current.get(nextId)?.focus();
  }

  const repeatDocumentArrow = useTableArrowRepeat((direction) => {
    const focused = globalThis.document.activeElement;
    const row = focused instanceof HTMLElement ? focused.closest<HTMLElement>("tr[data-operation-id]") : null;
    if (!row || !panelRef.current?.contains(row)
      || globalThis.document.querySelector('[aria-modal="true"], dialog[open]')) return false;
    const currentId = row.dataset.operationId ?? "";
    const nextId = warehouseOperationsNextId(visibleDocuments, currentId, direction);
    if (!nextId || nextId === currentId) return false;
    setSelectedId(nextId);
    const nextRow = rowRefs.current.get(nextId);
    nextRow?.focus({ preventScroll: true });
    const container = nextRow?.closest("table")?.parentElement;
    if (container && nextRow) ensureTableRowVisible(container, nextRow);
    return true;
  }, app !== "pda" && !dialogOpen && !deleting);
  useTableInitialFocus(tableScrollRef, "tbody tr[data-operation-id]", {
    enabled: app !== "pda" && !dialogOpen && !deleting,
    ready: !loading && !Boolean(error),
    scopeKey: `${mode}:${documentType ?? ""}`,
    onSelect: (row) => setSelectedId(row.dataset.operationId ?? ""),
  });

  function handleRowKeyDown(
    event: ReactKeyboardEvent<HTMLTableRowElement>,
    document: WarehouseOperationView
  ) {
    if (event.key === "Enter") {
      event.preventDefault();
      openDocument(document);
      return;
    }
    if (warehouseOperationsIsNavigationKey(event.key)) {
      event.preventDefault();
      if (app !== "pda" && (event.key === "ArrowUp" || event.key === "ArrowDown")) repeatDocumentArrow(event);
      else moveSelection(document, event.key);
    }
  }

  useWarehouseListShortcuts(panelRef, warehouseDesktopActions, dialogOpen || migratedExportOpen);
  const headingWithCreate = warehouseDesktopActions && heading;
  const createAction = resolvedPermissions.create && <button type="button"
    className={warehouseDesktopActions ? "primary gestion-warehouse-action--create gestion-warehouse-command" : undefined}
    aria-keyshortcuts={warehouseDesktopActions ? WAREHOUSE_LIST_SHORTCUTS.create : undefined}
    disabled={!token || deleting} onClick={openCreateDialog}>
    {app !== "pda" ? <><span><Plus size={16} weight="bold" aria-hidden="true" focusable="false" />{labels.create}</span>{warehouseDesktopActions && <kbd aria-hidden="true">{WAREHOUSE_LIST_SHORTCUTS.create}</kbd>}</> : labels.create}
  </button>;
  const searchInput = <input
    ref={searchRef}
    className={app !== "pda" ? "erp-search-input" : undefined}
    type="search"
    value={query}
    placeholder={labels.searchPlaceholder}
    onChange={(event) => setQuery(event.target.value)}
    onKeyDown={(event) => {
      if (enterNavigationIntent(event.key, event) === "next") {
        event.preventDefault();
        const statusControl = toolbarRef.current?.querySelector<HTMLElement>(".erp-select__trigger:not(:disabled)");
        if (statusControl?.closest(".erp-list-filter-fields[hidden]")) {
          toolbarRef.current?.querySelector<HTMLButtonElement>(".erp-list-filter-toggle")?.click();
          requestAnimationFrame(() => statusControl.focus());
        } else statusControl?.focus();
      }
    }}
  />;
  const pdfAction = <button type="button" className="primary gestion-warehouse-action--export gestion-warehouse-action--pdf"
    aria-keyshortcuts="F7" disabled={exportBusy || !token} onClick={() => void exportReport("pdf")}>
    <span><FilePdf size={16} weight="bold" aria-hidden="true" focusable="false" />PDF</span><kbd aria-hidden="true">F7</kbd>
  </button>;
  const excelAction = <button type="button" className="primary gestion-warehouse-action--export gestion-warehouse-action--excel"
    aria-keyshortcuts="F6" disabled={exportBusy || !token} onClick={() => void exportReport("xlsx")}>
    <span><FileXls size={16} weight="bold" aria-hidden="true" focusable="false" />Excel</span><kbd aria-hidden="true">F6</kbd>
  </button>;
  const exportActions = warehouseDesktopActions && session?.permissions.some((value) =>
    ["ADMIN", "GESTION_VENTAS", "GESTION_PRODUCTO", "GESTION_ALMACEN", "GESTION_CUENTAS"].includes(value))
    && (purchasePeriodFilter || mode === "output" || !documentType || documentType === "ENTRADA_ALMACEN")
    && <>{excelAction}{pdfAction}</>;
  const migratedExportAction = purchasePeriodFilter && session?.permissions.some((value) =>
    ["ADMIN", "GESTION_PRODUCTO", "GESTION_ALMACEN", "GESTION_CUENTAS"].includes(value))
    && <button type="button" disabled={!token || exportBusy} onClick={(event) => {
      migratedExportReturnFocus.current = event.currentTarget;
      setMigratedExportOpen(true);
    }}>
      <FileXls size={16} aria-hidden="true" />{t("migratedReportExport.action")}
    </button>;
  const statusField = <div className="stock-history-filter-field gestion-warehouse-status-filter" data-filter-active={statusFilter.length > 0}>
    <span>{labels.status}</span>
    <ErpListSelect aria-label={labels.status} values={statusFilter}
      options={[{ value: "", label: labels.all }, ...statuses.map(status => ({ value: status, label: warehouseOperationsStatusLabel(status, t) }))]}
      onChange={setStatusFilter} />
  </div>;
  const periodFooter = warehouseDesktopActions ? <>
    {dateOptionsFailed && <div className="report-date-options-error" role="alert">
      <span>{t("salesReport.loadError")}</span><button type="button" onClick={retryDateOptions}>{t("salesReport.retry")}</button>
    </div>}
    <ReportDateRangeFilter collapseSingleDay={app === "gestion"} showWeekday={app === "gestion"} locale={locale} today={dateOptions?.currentDate ?? ""}
      earliestDate={dateOptions?.earliestDate ?? ""}
      value={{ from: dateFrom, to: dateTo, label: "", preset: quickRange.from === dateFrom && quickRange.to === dateTo ? quickRange.preset : undefined }}
      onChange={range => { setQuickRange(range); setDateFrom(range.from); setDateTo(range.to); }} />
  </> : <footer className="report-date-range-filter sales-activity-filter-dock" aria-label={`${t("warehouse.report.from")} / ${t("warehouse.report.to")}`}>
    <label><span>{t("warehouse.report.from")}</span><input type="date" value={dateFrom} max={dateTo || undefined} onChange={event => setDateFrom(event.target.value)} /></label>
    <label><span>{t("warehouse.report.to")}</span><input type="date" value={dateTo} min={dateFrom || undefined} onChange={event => setDateTo(event.target.value)} /></label>
    {(dateFrom || dateTo) && <ReportDateRangeSummary collapseSingleDay={false} showWeekday={false} locale={locale} value={{ from: dateFrom, to: dateTo, label: "" }} />}
  </footer>;
  const listActions = <>
    {!headingWithCreate && createAction}
    <button type="button" className="gestion-warehouse-action--open" disabled={!selectedCanOpen || deleting}
      onClick={() => selectedDocument && openDocument(selectedDocument)}>
      {selectedDocument && warehouseOperationsIsDraft(selectedDocument) ? <PencilSimple size={16} aria-hidden="true" /> : <Eye size={16} aria-hidden="true" />}
      {warehouseDesktopActions ? t("warehouseDocument.open") : selectedDocument && warehouseOperationsIsDraft(selectedDocument) ? labels.edit : labels.view}
    </button>
    {resolvedPermissions.delete && <button type="button" className="gestion-warehouse-action--delete" disabled={!selectedCanDelete || deleting}
      onClick={() => void deleteSelectedDocument()}><Trash size={16} aria-hidden="true" />{deleting ? labels.deleting : labels.delete}</button>}
    {exportActions}
    {migratedExportAction}
  </>;

  return (
    <section
      ref={panelRef}
      data-warehouse-operation={mode}
      className={`stock-sales-history-panel${app !== "pda" ? " warehouse-operations-panel--classic" : ""}${warehouseDesktopActions ? " gestion-warehouse-documents" : ""}`}
      aria-label={labels.title}
      onKeyDown={(event) => {
        if (event.defaultPrevented || event.key !== "Escape" || dialogOpen || migratedExportOpen) {
          return;
        }
        event.preventDefault();
        setQuery("");
        setStatusFilter([]);
        setPartyFilter([]);
        setWarehouseFilter([]);
        setSelectedId("");
        notify(onClose);
      }}
    >
      {headingWithCreate && <header className="work-panel-heading stock-panel-heading gestion-warehouse-titlebar">
        <div><h2>{headingWithCreate.title}</h2><span>{headingWithCreate.subtitle}</span></div>
        <div className="gestion-warehouse-title-actions gestion-warehouse-actions">{createAction}</div>
      </header>}
      {app !== "pda" ? <ErpListFilterPanel translate={t} toolbarRef={toolbarRef}
        className="stock-history-toolbar warehouse-purchase-toolbar gestion-warehouse-toolbar gestion-toolbar-layout"
        actionsClassName="warehouse-document-actions gestion-warehouse-list-actions"
        search={<label><span>{labels.search}</span><WarehouseSearchFrame>{searchInput}</WarehouseSearchFrame></label>}
        filters={<>{statusField}{desktopPartyFilters && <>
          <div className="stock-history-filter-field">
            <span>{labels.counterparty}</span>
            <ErpListSelect aria-label={labels.counterparty} values={partyFilter} onChange={setPartyFilter}
              options={partyOptions} placeholder={labels.all} emptyLabel={t("filters.noOptions")} />
          </div>
          <div className="stock-history-filter-field">
            <span>{labels.warehouse}</span>
            <ErpListSelect aria-label={labels.warehouse} values={warehouseFilter} onChange={setWarehouseFilter}
              options={warehouseOptions} placeholder={labels.all} emptyLabel={t("filters.noOptions")} />
          </div>
        </>}</>} actions={listActions} /> : <div className={`stock-history-toolbar${warehouseDesktopActions ? " warehouse-purchase-toolbar gestion-warehouse-toolbar gestion-toolbar-layout" : ""}`} ref={toolbarRef}>
        <label>
          <span>{labels.search}</span>
          {warehouseDesktopActions ? <WarehouseSearchFrame>{searchInput}</WarehouseSearchFrame> : searchInput}
        </label>
        <div className={`stock-history-filter-field${warehouseDesktopActions ? " gestion-warehouse-status-filter" : ""}`}
          data-filter-active={warehouseDesktopActions ? statusFilter.length > 0 : undefined}>
          <span>{labels.status}</span>
          <ErpSelect
            aria-label={labels.status}
            value={statusFilter[0] ?? ""}
            options={[
              { value: "", label: labels.all },
              ...statuses.map((status) => ({ value: status, label: warehouseOperationsStatusLabel(status, t) }))
            ]}
            onChange={value => setStatusFilter(value ? [value] : [])}
            onCommit={() => (panelRef.current?.querySelector<HTMLElement>(".gestion-warehouse-title-actions button:not(:disabled)")
              ?? toolbarRef.current?.querySelector<HTMLElement>(".warehouse-document-actions button:not(:disabled)"))?.focus()}
            onNavigatePrevious={() => searchRef.current?.focus()}
          />
        </div>
        {app !== "pda" && !warehouseDesktopActions && <>
          <label><span>{t("warehouse.report.from")}</span><input type="date" value={dateFrom} max={dateTo || undefined}
            onChange={(event) => setDateFrom(event.target.value)} /></label>
          <label><span>{t("warehouse.report.to")}</span><input type="date" value={dateTo} min={dateFrom || undefined}
            onChange={(event) => setDateTo(event.target.value)} /></label>
          <ReportDateRangeSummary collapseSingleDay={false} showWeekday={false} locale={locale} value={{ from: dateFrom, to: dateTo, label: "" }} />
        </>}
        <div className={`filter-actions filter-wide warehouse-document-actions${warehouseDesktopActions ? " gestion-warehouse-list-actions gestion-toolbar-end" : ""}`}>
          {!headingWithCreate && createAction}
          <button
            type="button"
            className={warehouseDesktopActions ? "gestion-warehouse-action--open" : undefined}
            disabled={!selectedCanOpen || deleting}
            onClick={() => selectedDocument && openDocument(selectedDocument)}
          >
            {warehouseDesktopActions && (selectedDocument && warehouseOperationsIsDraft(selectedDocument)
              ? <PencilSimple size={16} weight="bold" aria-hidden="true" focusable="false" />
              : <Eye size={16} weight="bold" aria-hidden="true" focusable="false" />)}
            {warehouseDesktopActions ? t("warehouseDocument.open") : selectedDocument && warehouseOperationsIsDraft(selectedDocument) ? labels.edit : labels.view}
          </button>
          {resolvedPermissions.delete && (
            <button
              type="button"
              className={warehouseDesktopActions ? "gestion-warehouse-action--delete" : undefined}
              disabled={!selectedCanDelete || deleting}
              onClick={() => void deleteSelectedDocument()}
            >
              {warehouseDesktopActions && <Trash size={16} weight="bold" aria-hidden="true" focusable="false" />}
              {deleting ? labels.deleting : labels.delete}
            </button>
          )}
          {exportActions}
          {migratedExportAction}
        </div>
      </div>}

      {app !== "pda" && <ErpFilterChips locale={locale} chips={filterChips} focusRef={searchRef}
        onClear={() => { setQuery(""); setStatusFilter([]); setPartyFilter([]); setWarehouseFilter([]); setDateFrom(""); setDateTo(""); }} />}

      {app === "pda" && <div className="stock-history-context">
        <strong>{labels.title}</strong>
        <span>{labels.resultCount.replace("{count}", String(visibleDocuments.length))}</span>
      </div>}

      {loading && <p className="stock-operation-status" aria-live="polite">{labels.loading}</p>}
      {error && <p className="stock-operation-status error" role="alert">{error}</p>}
      {notice && <p className="stock-operation-status" aria-live="polite">{notice}</p>}

      <div ref={tableScrollRef} className={`stock-history-table-scroll${app !== "pda" ? " erp-classic-tables warehouse-classic-table erp-list-filter-table" : ""}`}>
        <table className="report-table warehouse-document-table">
          <colgroup>
            {visibleColumns.map((column) => (
              <col key={column.key} style={{ width: `${column.width}px` }} />
            ))}
          </colgroup>
          <thead>
            <tr>
              {visibleColumns.map((column) => (
                <TableLayoutHeaderCell
                  column={column}
                  key={column.key}
                  sortDirection={tableSort.sort?.column === column.key ? tableSort.sort.direction : null}
                  sortLabel={`${t("party.sortBy")} ${columnLabels[column.key]}`}
                  onSort={tableSort.toggleSort}
                  resizeLabel={`${t("stock.columns.resize")} ${columnLabels[column.key]}`}
                  onReorder={tableLayout.reorderColumns}
                  onMove={tableLayout.moveColumn}
                  onResize={tableLayout.resizeColumn}
                  onToggleVisibility={tableLayout.toggleColumnVisibility}
                  columnVisibilityOptions={tableLayout.layout.map((candidate) => ({
                    key: candidate.key,
                    label: columnLabels[candidate.key],
                    visible: candidate.visible
                  }))}
                >
                  {columnLabels[column.key]}
                </TableLayoutHeaderCell>
              ))}
            </tr>
          </thead>
          <tbody>
            {visibleDocuments.map((document) => {
              const counterparty = warehouseOperationsCounterparty(document, mode, customers, suppliers);
              const selected = selectedId === document.id;
              return (
                <tr
                  className={selected ? "selected" : ""}
                  aria-selected={selected}
                  data-operation-id={document.id}
                  key={document.id}
                  ref={(element) => {
                    if (element) {
                      rowRefs.current.set(document.id, element);
                    } else {
                      rowRefs.current.delete(document.id);
                    }
                  }}
                  tabIndex={0}
                  onClick={() => setSelectedId(document.id)}
                  onFocus={() => setSelectedId(document.id)}
                  onDoubleClick={() => openDocument(document)}
                  onKeyDown={(event) => handleRowKeyDown(event, document)}
                >
                  {visibleColumns.map((column) => (
                    <td key={column.key}>
                      {column.key === "number" && (document.number || labels.unnumbered)}
                      {column.key === "date" && warehouseOperationsFormatDate(document.date, dateFormatter)}
                      {column.key === "counterparty" && (counterparty || "-")}
                      {column.key === "warehouse" && (warehouseOperationsWarehouseLabel(document, warehouses) || "-")}
                      {column.key === "status" && warehouseOperationsStatusLabel(document.status, t)}
                      {column.key === "lines" && document.lines.length}
                      {column.key === "totalUnits" && numberFormatter.format(warehouseOperationsTotalUnits(document))}
                    </td>
                  ))}
                </tr>
              );
            })}
            {!loading && !error && visibleDocuments.length === 0 && (
              <tr>
                <td colSpan={visibleColumns.length}>{labels.empty}</td>
              </tr>
            )}
            {!loading && error && visibleDocuments.length === 0 && (
              <tr>
                <td colSpan={visibleColumns.length}>{error}</td>
              </tr>
            )}
          </tbody>
        </table>
      </div>

      {app !== "pda" && periodFooter}

      <WarehouseDocumentDialog
        mode={mode}
        documentType={documentType}
        title={labels.title}
        open={dialogOpen}
        app={app}
        username={username}
       accessToken={accessToken}
        session={session}
       locale={locale}
        token={token}
        products={products}
        warehouses={activeWarehouses}
        customers={customers}
        suppliers={suppliers}
        document={dialogDocument}
        defaultWarehouseId={defaultWarehouseId}
        terminalContext={terminalContext}
        canConfirm={resolvedPermissions.canConfirm}
        onClose={closeDialog}
        onSaved={handleSaved}
        onConfirmed={handleConfirmed}
      />
      {migratedExportOpen && token && <MigratedReportExportDialog category="COMPRA" locale={locale} token={token}
        onClose={() => setMigratedExportOpen(false)} onReady={(blob) => void previewMigratedExport(blob)}
        returnFocusTo={migratedExportReturnFocus.current} />}
    </section>
  );
}

export default WarehouseOperationsPanel;

function warehouseOperationsLabels(
  t: (key: string) => string,
  mode: WarehouseDocumentMode,
  documentType?: WarehouseInputDocumentType
) {
  const inputTitleKey = documentType === "FACTURA_ENTRADA"
    ? "warehouseScreen.purchaseInvoices"
    : documentType === "ALBARAN_ENTRADA"
      ? "warehouseScreen.purchaseDeliveryNotes"
      : "stock.nav.inputWarehouse";
  return {
    title: warehouseOperationsText(
      t,
      mode === "input" ? inputTitleKey : "stock.nav.outputWarehouse",
      mode === "input"
        ? documentType === "FACTURA_ENTRADA" ? "Facturas de entrada" : documentType === "ALBARAN_ENTRADA" ? "Albaranes de entrada" : "Entrada almacén"
        : "Salida almacén"
    ),
    search: warehouseOperationsText(t, "salesReport.search", "Buscar"),
    searchPlaceholder: warehouseOperationsText(t, "warehouseOperations.searchPlaceholder", "Buscar por número, contraparte o almacén"),
    status: warehouseOperationsText(t, "salesReport.filter.status", "Estado"),
    all: warehouseOperationsText(t, "salesReport.filter.all", "Todos"),
    create: warehouseOperationsText(t, "warehouseDocument.create", "Crear documento"),
    edit: warehouseOperationsText(t, "warehouseDocument.edit", "Editar borrador"),
    view: warehouseOperationsText(t, "warehouseDocument.view", "Consultar documento"),
    delete: warehouseOperationsText(t, "common.delete", "Eliminar"),
    deleting: warehouseOperationsText(t, "warehouseOperations.deleting", "Eliminando..."),
    number: warehouseOperationsText(t, "warehouseOperations.column.number", "Número"),
    date: warehouseOperationsText(t, "salesReport.column.date", "Fecha"),
    counterparty: warehouseOperationsText(
      t,
      mode === "input" ? "warehouseDocument.supplier" : "warehouseDocument.customer",
      mode === "input" ? "Proveedor" : "Cliente"
    ),
    warehouse: warehouseOperationsText(t, "stock.column.warehouse", "Almacén"),
    lines: warehouseOperationsText(t, "warehouseOperations.column.lines", "Líneas"),
    totalUnits: warehouseOperationsText(t, "warehouseOperations.column.totalUnits", "Total unidades"),
    resultCount: warehouseOperationsText(t, "warehouseOperations.resultCount", "{count} documentos"),
    loading: warehouseOperationsText(t, "common.loading", "Cargando..."),
    empty: warehouseOperationsText(t, "warehouseOperations.empty", "Sin documentos para la búsqueda y estado seleccionados"),
    loadError: warehouseOperationsText(t, "warehouseOperations.loadError", "No se pudieron cargar los documentos de almacén"),
    deleteError: warehouseOperationsText(t, "warehouseOperations.deleteError", "No se pudo eliminar el borrador"),
    deleted: warehouseOperationsText(t, "warehouseOperations.deleted", "Borrador eliminado"),
    deleteConfirm: warehouseOperationsText(t, "warehouseOperations.deleteConfirm", "Eliminar el borrador {document}?"),
    noAccess: warehouseOperationsText(t, "warehouseOperations.noAccess", "Sin acceso a los documentos de almacén"),
    noEditPermission: warehouseOperationsText(t, "warehouseOperations.noEditPermission", "No tiene permiso para editar este borrador"),
    unnumbered: warehouseOperationsText(t, "warehouseOperations.unnumbered", "Sin número")
  };
}

function warehouseOperationsText(t: (key: string) => string, key: string, fallback: string) {
  const translated = t(key);
  return translated && translated !== key ? translated : fallback;
}

function warehouseOperationsSupplierLabel(supplier: WarehouseSupplierOption) {
  return [
    supplier.legalName ?? supplier.razonSocial,
    supplier.documentNumber ?? supplier.numeroDocumento
  ].filter(Boolean).join(" - ");
}

function warehouseOperationsCustomerLabel(customer: WarehouseCustomerOption) {
  return [
    customer.fiscalName ?? customer.nombreFiscal,
    customer.documentNumber ?? customer.numeroDocumento
  ].filter(Boolean).join(" - ");
}

function warehouseOperationsNormalize(value: unknown) {
  return String(value ?? "")
    .normalize("NFD")
    .replace(/\p{Diacritic}/gu, "")
    .trim()
    .toLocaleLowerCase();
}

function warehouseOperationsLocale(locale: LocaleCode) {
  return locale === "zh" ? "zh-CN" : locale === "en" ? "en-GB" : "es-ES";
}

function warehouseOperationsFormatDate(value: string, formatter: Intl.DateTimeFormat) {
  const date = new Date(`${value.slice(0, 10)}T00:00:00Z`);
  return Number.isNaN(date.getTime()) ? value : formatter.format(date);
}

function warehouseOperationsStatusLabel(status: string, t: (key: string) => string) {
  const key = `warehouseDocument.status.${status.trim().toLocaleUpperCase()}`;
  const translated = t(key);
  return translated === key ? status : translated;
}

export function warehouseOperationsErrorMessage(_error: unknown, fallback: string) {
  return fallback;
}

function warehouseOperationsReportError(error: unknown, callback: ((error: unknown) => void) | undefined) {
  try {
    callback?.(error);
  } catch {
    // A host callback must not replace the operational error shown by the panel.
  }
}

function warehouseOperationsIsNavigationKey(key: string): key is WarehouseOperationsNavigationKey {
  return key === "ArrowDown"
    || key === "ArrowLeft"
    || key === "ArrowRight"
    || key === "ArrowUp"
    || key === "End"
    || key === "Home";
}
