import { useEffect, useLayoutEffect, useMemo, useRef, useState, type FormEvent } from "react";
import { apiRequest } from "../api/client";
import { createTranslator } from "../i18n/LocalizedMessages";
import type { LocaleCode, UserSession } from "../types";
import {
  buildPartyRequest,
  emptyPartyForm,
  partyFormFromView,
  validatePartyForm,
  type PartyForm,
  type SupplierView
} from "./PartyDirectoryPanel";
import { PartyFormFields } from "./PartyFormFields";
import { activateModalFocusTrap, type ModalFocusRoot } from "./modalFocusTrap";
import { ErpFilterChips } from "./ErpFilterChips";
import { ErpListFilterPanel } from "./ErpListFilterPanel";
import { WarehouseSearchFrame } from "./WarehouseSearchFrame";
import { WindowCloseButton } from "./WindowCloseButton";
import { DialogDismissButton } from "./DialogDismissButton";
import { useTableArrowRepeat } from "./useTableArrowRepeat";
import { useTableInitialFocus } from "./useTableInitialFocus";
import { ensureTableRowVisible } from "./ensureTableRowVisible";
import "./WarehouseDocumentClassicTables.css";
import "./WarehouseSupplierDialog.css";

type Props = {
  open: boolean;
  locale: LocaleCode;
  session?: UserSession;
  suppliers: SupplierView[];
  selectedId?: string;
  editSelectedOnOpen?: boolean;
  tableTheme?: "erp-blue-classic";
  onClose: () => void;
  onSelected: (supplier: SupplierView) => void;
  onChanged: (supplier: SupplierView) => void;
};

function canWriteSuppliers(session?: UserSession) {
  return Boolean(session?.permissions.some((permission) => [
    "ADMIN", "SUPPLIERS_WRITE", "GESTION_CLIENTE_PROVEEDOR", "GESTION_ALMACEN"
  ].includes(permission)));
}

export function WarehouseSupplierDialog({
  open,
  locale,
  session,
  suppliers,
  selectedId = "",
  editSelectedOnOpen = false,
  tableTheme,
  onClose,
  onSelected,
  onChanged
}: Props) {
  const t = createTranslator(locale);
  const dialogRef = useRef<HTMLElement>(null);
  const searchRef = useRef<HTMLInputElement>(null);
  const tableRef = useRef<HTMLDivElement>(null);
  const arrowOriginRef = useRef<"search" | "table" | null>(null);
  const [query, setQuery] = useState("");
  const [activeId, setActiveId] = useState(selectedId);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<PartyForm>({ ...emptyPartyForm });
  const [errors, setErrors] = useState<string[]>([]);
  const [status, setStatus] = useState("");
  const [saving, setSaving] = useState(false);
  const [loading, setLoading] = useState(false);
  const canWrite = canWriteSuppliers(session);
  const repeatArrow = useTableArrowRepeat((direction) => {
    if (!open || editingId !== null || loading || saving || !dialogRef.current?.contains(document.activeElement)
      || !(document.activeElement instanceof HTMLElement)) return false;
    if (arrowOriginRef.current === "search" && document.activeElement !== searchRef.current) return false;
    if (arrowOriginRef.current === "table" && !document.activeElement.closest(".warehouse-supplier-table-row")) return false;
    if (!arrowOriginRef.current) return false;
    const focusedRow = document.activeElement.closest<HTMLElement>(".warehouse-supplier-table-row");
    const index = filteredSuppliers.findIndex((supplier) => supplier.id === (focusedRow?.dataset.supplierId ?? activeId));
    const nextIndex = index < 0 ? direction === "ArrowDown" ? 0 : filteredSuppliers.length - 1
      : Math.max(0, Math.min(filteredSuppliers.length - 1, index + (direction === "ArrowDown" ? 1 : -1)));
    if (nextIndex === index || nextIndex < 0) return false;
    setActiveId(filteredSuppliers[nextIndex].id);
    return true;
  }, open && editingId === null && !loading && !saving);

  const filteredSuppliers = useMemo(() => {
    const normalized = query.trim().toLocaleLowerCase();
    return suppliers
      .filter((supplier) => !normalized || [
        supplier.supplierId,
        supplier.legalName,
        supplier.tradeName,
        supplier.documentNumber,
        supplier.phone,
        supplier.email
      ].some((value) => value?.toLocaleLowerCase().includes(normalized)));
  }, [query, suppliers]);
  const selectedSupplier = suppliers.find((supplier) => supplier.id === activeId);
  const canSelectSupplier = Boolean(selectedSupplier?.active);
  useTableInitialFocus(tableRef, ".warehouse-supplier-table-row", {
    enabled: open && editingId === null,
    ready: filteredSuppliers.length > 0,
    scopeKey: open,
    onSelect: (row) => setActiveId(row.dataset.supplierId ?? ""),
    focusTarget: tableTheme ? () => searchRef.current : "row",
  });

  useLayoutEffect(() => {
    const container = tableRef.current;
    const row = container?.querySelector<HTMLElement>('.warehouse-supplier-table-row[aria-selected="true"]');
    if (container && row) {
      const focused = document.activeElement;
      if (focused instanceof HTMLElement && container.contains(focused)
        && focused.closest(".warehouse-supplier-table-row") && focused !== row) row.focus({ preventScroll: true });
      ensureTableRowVisible(container, row);
    }
  }, [activeId, open]);

  useEffect(() => {
    if (!open) return;
    setActiveId(selectedId || suppliers[0]?.id || "");
    setEditingId(null);
    setQuery("");
    setStatus("");
  }, [open, selectedId]);

  useEffect(() => {
    if (open && editSelectedOnOpen && selectedId) void openEdit(selectedId);
  }, [open, editSelectedOnOpen, selectedId]);

  useEffect(() => {
    if (!open || !dialogRef.current) return;
    return activateModalFocusTrap(dialogRef.current as unknown as ModalFocusRoot, document);
  }, [open, editingId]);

  function update<K extends keyof PartyForm>(field: K, value: PartyForm[K]) {
    setForm((current) => ({ ...current, [field]: value }));
    setErrors((current) => current.filter((candidate) => candidate !== field));
  }

  function closeForm() {
    setEditingId(null);
    setErrors([]);
    setStatus("");
    setForm({ ...emptyPartyForm });
  }

  function openNew() {
    if (!canWrite) return;
    setEditingId("");
    setForm({ ...emptyPartyForm });
    setErrors([]);
    setStatus("");
  }

  async function openEdit(id = activeId) {
    if (!canWrite || !id || !session?.accessToken) return;
    setEditingId(id);
    setLoading(true);
    setStatus("");
    try {
      const supplier = await apiRequest<SupplierView>("/suppliers/" + id, { token: session.accessToken });
      setForm(partyFormFromView(supplier, true));
    } catch (error) {
      setStatus(error instanceof Error ? error.message : t("party.loadError"));
      setEditingId(null);
    } finally {
      setLoading(false);
    }
  }

  async function save(event: FormEvent) {
    event.preventDefault();
    const nextErrors = validatePartyForm(form, true);
    if (nextErrors.length > 0) {
      setErrors(nextErrors);
      setStatus(t("party.form.invalid"));
      return;
    }
    if (!session?.accessToken) return;
    setSaving(true);
    setStatus("");
    try {
      const supplier = await apiRequest<SupplierView>(editingId
        ? "/suppliers/" + editingId
        : "/suppliers", {
        token: session.accessToken,
        method: editingId ? "PUT" : "POST",
        body: buildPartyRequest(form, true)
      });
      onChanged(supplier);
      onSelected(supplier);
      onClose();
    } catch (error) {
      setStatus(error instanceof Error ? error.message : t("party.saveError"));
    } finally {
      setSaving(false);
    }
  }

  function selectActive() {
    const supplier = suppliers.find((candidate) => candidate.id === activeId);
    if (!supplier?.active) return;
    onSelected(supplier);
    onClose();
  }

  if (!open) return null;

  return (
    <div className={`filter-overlay warehouse-supplier-overlay${tableTheme ? " erp-classic-tables warehouse-picker-classic" : ""}`} role="dialog" aria-modal="true" aria-labelledby="warehouse-supplier-title">
      <section
        ref={dialogRef}
        className="filter-dialog party-create-dialog warehouse-supplier-dialog"
        onKeyDown={(event) => {
          event.stopPropagation();
          if (event.key === "Escape") {
            event.preventDefault();
            if (editingId !== null) closeForm(); else onClose();
          }
        }}
      >
        <header className="filter-header">
          <div>
            <h2 id="warehouse-supplier-title">{editingId !== null ? (editingId ? t("warehouseDocument.supplierEdit") : t("party.suppliers.new")) : t("warehouseDocument.supplierSelectHint")}</h2>
            {editingId !== null && <span>{t("party.form.subtitle")}</span>}
          </div>
          <WindowCloseButton aria-label={t("common.close")} disabled={saving} onClick={editingId !== null ? closeForm : onClose} >{t("common.close")}</WindowCloseButton>
        </header>
        {editingId === null ? (
          <div
            className="warehouse-supplier-picker"
            onKeyDown={(event) => {
              if (event.key === "Escape") { event.preventDefault(); event.stopPropagation(); onClose(); return; }
              if (event.key === "F5") { event.preventDefault(); event.stopPropagation(); openNew(); return; }
              if (event.ctrlKey && event.key.toLocaleLowerCase() === "f7") { event.preventDefault(); event.stopPropagation(); void openEdit(); return; }
              if (event.key === "ArrowUp" || event.key === "ArrowDown") {
                if (event.ctrlKey || event.altKey || event.metaKey || event.shiftKey) return;
                if (event.target === searchRef.current) {
                  event.preventDefault(); event.stopPropagation();
                  if (!event.repeat) arrowOriginRef.current = "search";
                  repeatArrow(event);
                  return;
                }
                if (!(event.target instanceof HTMLElement) || !event.target.closest(".warehouse-supplier-table-row")) return;
                if (!event.repeat) arrowOriginRef.current = "table";
                event.preventDefault(); event.stopPropagation(); repeatArrow(event); return;
              }
              if (event.key === "Enter" || event.key === "Insert") { event.preventDefault(); event.stopPropagation(); selectActive(); }
            }}
          >
            {!tableTheme && <div className="warehouse-supplier-action-bar sale-customer-action-bar" aria-label={t("warehouseDocument.supplierListTitle")}>
              {canWrite && <button type="button" onClick={openNew}><span>{t("party.suppliers.new")}</span><kbd>F5</kbd></button>}
              {canWrite && <button type="button" disabled={!activeId} onClick={() => void openEdit()}><span>{t("warehouseDocument.supplierEdit")}</span><kbd>Ctrl+F7</kbd></button>}
            </div>}
            {tableTheme ? <ErpListFilterPanel className="warehouse-supplier-list-filter" translate={t} filters={null}
              search={<label className="warehouse-supplier-search"><span>{t("warehouseDocument.supplierSearch")}</span>
                <WarehouseSearchFrame><input className="erp-search-input" ref={searchRef} autoFocus value={query} placeholder={t("sale.customer.placeholder")} onChange={(event) => setQuery(event.target.value)} /></WarehouseSearchFrame>
              </label>}
              actions={canWrite ? <><button type="button" onClick={openNew}><span>{t("party.suppliers.new")}</span><kbd>F5</kbd></button>
                <button type="button" disabled={!activeId} onClick={() => void openEdit()}><span>{t("warehouseDocument.supplierEdit")}</span><kbd>Ctrl+F7</kbd></button></> : null} /> : <div className="warehouse-supplier-toolbar">
              <label className="warehouse-supplier-search">
                <span>{t("warehouseDocument.supplierSearch")}</span>
                <input ref={searchRef} autoFocus value={query} placeholder={t("sale.customer.placeholder")} onChange={(event) => setQuery(event.target.value)} />
              </label>
            </div>}
            {tableTheme && <div className="warehouse-supplier-applied-filters"><ErpFilterChips locale={locale} focusRef={searchRef} chips={query.trim() ? [{
                key: "search", label: t("warehouseDocument.supplierSearch"), value: query.trim(), onRemove: () => setQuery("")
              }] : []} onClear={() => setQuery("")} /></div>}
            <div ref={tableRef} className={`warehouse-supplier-table${tableTheme ? " erp-list-filter-table" : ""}`} role="table" aria-label={t("warehouseDocument.supplierListTitle")}>
              <div className="warehouse-supplier-table-header" role="row">
                <span role="columnheader">{t("warehouseDocument.supplierColumn.code")}</span>
                <span role="columnheader">{t("warehouseDocument.supplierColumn.legalName")}</span>
                <span role="columnheader">{t("warehouseDocument.supplierColumn.tradeName")}</span>
                <span role="columnheader">{t("warehouseDocument.supplierColumn.document")}</span>
                <span role="columnheader">{t("warehouseDocument.supplierColumn.phone")}</span>
                <span role="columnheader">{t("warehouseDocument.supplierColumn.email")}</span>
                <span role="columnheader">{t("warehouseDocument.supplierColumn.status")}</span>
              </div>
              <div className="warehouse-supplier-table-body">
                {filteredSuppliers.map((supplier) => (
                  <button
                    type="button"
                    role="row"
                    data-supplier-id={supplier.id}
                    aria-selected={supplier.id === activeId}
                    aria-disabled={!supplier.active}
                    className={`warehouse-supplier-table-row${supplier.id === activeId ? " selected" : ""}${supplier.active ? "" : " inactive"}`}
                    key={supplier.id}
                    onFocus={() => setActiveId(supplier.id)}
                    onClick={() => setActiveId(supplier.id)}
                    onDoubleClick={selectActive}
                  >
                    <strong>{supplier.supplierId || "-"}</strong>
                    <span>{supplier.legalName}</span>
                    <span>{supplier.tradeName || "-"}</span>
                    <span>{[supplier.documentType, supplier.documentNumber].filter(Boolean).join(" · ") || "-"}</span>
                    <span>{supplier.phone || "-"}</span>
                    <span>{supplier.email || "-"}</span>
                    <span>
                      <em className={`warehouse-supplier-status ${supplier.active ? "active" : "inactive"}`}>
                        {t(supplier.active ? "warehouseDocument.supplierStatus.active" : "warehouseDocument.supplierStatus.inactive")}
                      </em>
                    </span>
                  </button>
                ))}
                {filteredSuppliers.length === 0 && <p className="warehouse-supplier-empty">{t("warehouseDocument.supplierListEmpty")}</p>}
              </div>
            </div>
            {status && <p className="product-create-status" role="alert">{status}</p>}
            <footer className="warehouse-supplier-selection-footer sale-customer-selection-footer erp-dialog-actions-row">
              <DialogDismissButton type="button" className="erp-dialog-action-cancel erp-dialog-dismiss" onClick={onClose}>{t("common.cancel")}</DialogDismissButton>
              <p className="sale-dialog-hint erp-dialog-actions-group"><kbd>Insert</kbd> {t("warehouseDocument.supplierInsertHint")}</p>
              <div className="sale-action-buttons erp-dialog-actions-group">
                <button type="button" disabled={!canSelectSupplier} className="erp-dialog-action-confirm" onClick={selectActive}>{t("warehouseDocument.supplierSelectHint")}</button>
              </div>
            </footer>
          </div>
        ) : (
          <form className="product-create-form party-create-form" onSubmit={save}>
            <fieldset disabled={saving || loading}>
              <PartyFormFields form={form} errors={errors} channels={[]} supplier autoFocusName t={t} onChange={update} />
            </fieldset>
            {status && <p className="product-create-status" role="alert">{status}</p>}
            <footer className="filter-actions erp-dialog-actions-row">
              <DialogDismissButton type="button" className="erp-dialog-action-cancel erp-dialog-dismiss" disabled={saving} onClick={closeForm}>{t("common.cancel")}</DialogDismissButton>
              <button type="submit" className="erp-dialog-action-confirm" disabled={saving || loading}>{saving ? t("party.saving") : t("common.save")}</button>
            </footer>
          </form>
        )}
      </section>
    </div>
  );
}
