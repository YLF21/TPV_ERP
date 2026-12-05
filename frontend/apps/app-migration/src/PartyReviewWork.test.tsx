// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { PartyReviewWork } from "./PartyReviewWork";
import type { MigrationBridge, MigrationPlan, PartyReviewCase, PartyReviewResult } from "./types";

const plan: MigrationPlan = { version: 1, sourceSha256: "A".repeat(64), rules: [], sourceOnlyParties: { cliente: [7] } };
const caseOne: PartyReviewCase = { id: "case-a", role: "cliente", reasons: ["DUPLICATE_IDENTITY"], resolved: false, members: [
  { rowId: "cliente:01", sourceId: "1", legalName: "Test A", documentType: "CIF", documentNumber: "X001", addresses: ["Street A"], documentCount: 2 },
  { rowId: "cliente:02", sourceId: "2", legalName: "Test B", documentType: "CIF", documentNumber: "X002", addresses: ["Street B"], documentCount: 3 },
] };
const caseTwo: PartyReviewCase = { id: "case-b", role: "proveedor", reasons: ["MISSING_DOCUMENT"], resolved: false, members: [
  { rowId: "proveedor:01", sourceId: "3", legalName: "Test C", documentType: "CIF", documentNumber: "X003", addresses: [], documentCount: 0 },
] };
function bridge(cases: PartyReviewCase[] = [caseOne, caseTwo]): MigrationBridge {
  return { command: vi.fn(async (name, args) => {
    if (name !== "PARTY_REVIEW") throw Error(`Unexpected ${name}`);
    const page = Number(args?.page ?? 0), size = Number(args?.size ?? 50);
    const candidate = args?.plan as MigrationPlan;
    const result: PartyReviewResult = { cases: cases.slice(page * size, (page + 1) * size).map(item => ({ ...item,
      resolved: (candidate.partyReviews ?? []).some(review => review.members.includes(item.members[0].rowId)) })),
      total: cases.length, page, size, hasMore: (page + 1) * size < cases.length };
    return result;
  }) as MigrationBridge["command"] } as MigrationBridge;
}
afterEach(cleanup);

describe("party review workbench", () => {
  it("keeps independent records when their pending fiscal fields are cleared explicitly", async () => {
    const api = bridge(); const apply = vi.fn();
    render(<PartyReviewWork locale="es" bridge={api} plan={plan} onApply={apply} disabled={false} dirty={false} onSave={vi.fn()} />);
    await screen.findByText("case-a · Cliente");
    const typeFields = screen.getAllByLabelText("Tipo de documento");
    const numberFields = screen.getAllByLabelText("CIF / documento");
    typeFields.forEach(field => fireEvent.change(field, { target: { value: "" } }));
    numberFields.forEach(field => fireEvent.change(field, { target: { value: "" } }));
    fireEvent.click(screen.getByRole("button", { name: "Revisar cambios" }));
    fireEvent.click(screen.getByRole("button", { name: "Validar y confirmar caso" }));
    await waitFor(() => expect(apply).toHaveBeenCalled());
    expect(apply.mock.calls[0][0].partyReviews).toEqual([
      expect.objectContaining({ primary: "cliente:01", members: ["cliente:01"], documentType: "", documentNumber: "" }),
      expect.objectContaining({ primary: "cliente:02", members: ["cliente:02"], documentType: "", documentNumber: "" }),
    ]);
    expect(apply.mock.calls[0][0].sourceOnlyParties).toEqual(plan.sourceOnlyParties);
  });

  const authority = "Entidad Pública Ficticia de Pruebas";
  const sharedCif = "B00000000";
  const shared = { ...caseOne, sharedCustomerCif: sharedCif, members: Array.from({ length: 6 }, (_, i) => ({
    ...caseOne.members[0], rowId: `cliente:${i + 1}`, sourceId: String(i + 1), legalName: `Oficina ${i + 1}`, documentType: "",
    documentNumber: sharedCif, addresses: [`Calle ${i % 2 + 1}`], documentCount: 2,
  })) };
  it("groups six customers explicitly and accepts a legal name absent from every source", async () => {
    const apply = vi.fn();
    render(<PartyReviewWork locale="es" plan={plan} bridge={bridge([shared])} disabled={false} dirty onApply={apply} onSave={vi.fn()} />);
    const merge = await screen.findByRole("button", { name: "Unificar clientes con este CIF" });
    expect(screen.getAllByRole("textbox", { name: "Razón social" })).toHaveLength(6);
    fireEvent.click(merge);
    const input = screen.getByRole("textbox", { name: "Razón social" }) as HTMLInputElement;
    expect(document.activeElement).toBe(input);
    fireEvent.click(screen.getByRole("button", { name: "Escribir razón social · cliente:6" }));
    expect(document.activeElement).toBe(input);
    fireEvent.change(input, { target: { value: authority } });
    const select = screen.getByRole("combobox", { name: "Titular final · cliente:6" }) as HTMLSelectElement;
    expect(select.selectedOptions[0].textContent).toContain(authority);
    expect(screen.getByRole("rowheader", { name: /Oficina 6/ })).toBeTruthy();
    expect(apply).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Revisar cambios" }));
    expect(screen.getByText(`${authority} · CIF ${sharedCif}`)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Validar y confirmar caso" }));
    await waitFor(() => expect(apply).toHaveBeenCalledWith({ ...plan, partyReviews: [{ members: shared.members.map(m => m.rowId),
      primary: "cliente:1", legalName: authority, documentType: "CIF", documentNumber: sharedCif }] }));
  });

  it("does not replace a secondary customer's manual edits when grouping by CIF", async () => {
    render(<PartyReviewWork locale="es" plan={plan} bridge={bridge([shared, caseTwo])} disabled={false} dirty onApply={vi.fn()} onSave={vi.fn()} />);
    const merge = await screen.findByRole("button", { name: "Unificar clientes con este CIF" }) as HTMLButtonElement;
    fireEvent.click(screen.getByRole("button", { name: "Escribir razón social · cliente:2" }));
    const input = screen.getAllByRole("textbox", { name: "Razón social" })[1] as HTMLInputElement;
    expect(document.activeElement).toBe(input);
    fireEvent.change(input, { target: { value: authority } });
    expect(merge.disabled).toBe(true);
    expect(screen.getAllByRole("textbox", { name: "Razón social" })).toHaveLength(6);
    fireEvent.click(screen.getByRole("button", { name: /Proveedor · case-b/ }));
    expect(screen.queryByRole("button", { name: "Unificar clientes con este CIF" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: /Cliente · case-a/ }));
    expect((screen.getAllByRole("textbox", { name: "Razón social" })[1] as HTMLInputElement).value).toBe(authority);
  });

  it("validates a case, groups explicitly, and preserves other plan profiles", async () => {
    const api = bridge();
    const apply = vi.fn();
    render(<PartyReviewWork locale="es" plan={plan} bridge={api} disabled={false} dirty onApply={apply} onSave={vi.fn().mockResolvedValue(true)} />);
    await screen.findByText("Street A");
    expect(api.command).toHaveBeenCalledWith("PARTY_REVIEW", { plan, page: 0, size: 50 });
    expect(screen.getByText("Street B")).toBeTruthy();
    expect(screen.getByText("X001")).toBeTruthy();
    expect(screen.getByText("3")).toBeTruthy();
    fireEvent.change(screen.getByRole("combobox", { name: "Titular final · cliente:02" }), { target: { value: "cliente:01" } });
    fireEvent.change(screen.getByLabelText("Razón social"), { target: { value: "Unified Test" } });
    fireEvent.click(screen.getByRole("button", { name: "Revisar cambios" }));
    expect(screen.getByText(/Unified Test · CIF X001/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Validar y confirmar caso" }));
    await waitFor(() => expect(apply).toHaveBeenCalledWith(expect.objectContaining({
      sourceOnlyParties: { cliente: [7] }, partyReviews: [{ members: ["cliente:01", "cliente:02"], primary: "cliente:01",
        legalName: "Unified Test", documentType: "CIF", documentNumber: "X001" }],
    })));
    expect(api.command).toHaveBeenCalledWith("PARTY_REVIEW", expect.objectContaining({ page: 0, size: 50,
      plan: expect.objectContaining({ partyReviews: [expect.objectContaining({ members: ["cliente:01", "cliente:02"] })] }),
      validateMembers: ["cliente:01", "cliente:02"] }));
  });

  it("keeps edited drafts across server pages and does not mistake page totals for global totals", async () => {
    const many = Array.from({ length: 26 }, (_, index) => ({ ...caseTwo, id: `case-${index}`, members: [{ ...caseTwo.members[0], rowId: `proveedor:${String(index).padStart(2, "0")}` }] }));
    const api = bridge(many);
    render(<PartyReviewWork locale="en" plan={plan} bridge={api} disabled={false} dirty onApply={vi.fn()} onSave={vi.fn().mockResolvedValue(true)} />);
    await screen.findByText("case-0 · Supplier");
    fireEvent.change(screen.getByLabelText("Legal name"), { target: { value: "Edited draft" } });
    fireEvent.change(screen.getByRole("combobox", { name: "Page" }), { target: { value: "25" } });
    await waitFor(() => expect(api.command).toHaveBeenCalledWith("PARTY_REVIEW", expect.objectContaining({ page: 0, size: 25 })));
    fireEvent.click(screen.getByRole("button", { name: "Next" }));
    await screen.findByText("case-25 · Supplier");
    expect(screen.getByText(/Page 2 · 26 cases/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Previous" }));
    await screen.findByText("case-0 · Supplier");
    expect((screen.getByLabelText("Legal name") as HTMLInputElement).value).toBe("Edited draft");
    expect(api.command).toHaveBeenCalledWith("PARTY_REVIEW", expect.objectContaining({ page: 1, size: 25 }));
  });

  it("shows field errors and retains edits after backend validation failure", async () => {
    const api = bridge([caseOne]);
    const original = api.command;
    api.command = vi.fn(async (name, args) => {
      if ((args?.plan as MigrationPlan).partyReviews?.length) throw Error("PARTY_DOCUMENT_COLLISION");
      return original(name, args);
    }) as MigrationBridge["command"];
    const apply = vi.fn();
    render(<PartyReviewWork locale="zh" plan={plan} bridge={api} disabled={false} dirty onApply={apply} onSave={vi.fn().mockResolvedValue(true)} />);
    await screen.findByText("Street A");
    const groups = document.querySelectorAll(".party-review-group");
    fireEvent.change(within(groups[0] as HTMLElement).getByLabelText("法定名称"), { target: { value: "" } });
    fireEvent.click(screen.getByRole("button", { name: "审核更改" }));
    expect(within(groups[0] as HTMLElement).getByText("此项为必填。")).toBeTruthy();
    fireEvent.change(within(groups[0] as HTMLElement).getByRole("textbox", { name: /法定名称/ }), { target: { value: "Edited Test" } });
    fireEvent.click(screen.getByRole("button", { name: "审核更改" }));
    fireEvent.click(screen.getByRole("button", { name: "验证并确认案例" }));
    expect(await screen.findByText(/PARTY_DOCUMENT_COLLISION/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "返回编辑" }));
    expect((within(groups[0] as HTMLElement).getByRole("textbox", { name: /法定名称/ }) as HTMLInputElement).value).toBe("Edited Test");
    expect(apply).not.toHaveBeenCalled();
  });

  it("reopens a grouped decision and can separate sources without dropping another case", async () => {
    const saved: MigrationPlan = { ...plan, partyReviews: [
      { members: ["cliente:01", "cliente:02"], primary: "cliente:01", legalName: "Unified Test", documentType: "CIF", documentNumber: "X001" },
      { members: ["proveedor:01"], primary: "proveedor:01", legalName: "Test C", documentType: "CIF", documentNumber: "X003" },
    ] };
    const apply = vi.fn();
    render(<PartyReviewWork locale="es" plan={saved} bridge={bridge()} disabled={false} dirty onApply={apply} onSave={vi.fn().mockResolvedValue(true)} />);
    await screen.findByText("Street B");
    expect((screen.getByLabelText("Razón social") as HTMLInputElement).value).toBe("Unified Test");
    fireEvent.change(screen.getByRole("combobox", { name: "Titular final · cliente:02" }), { target: { value: "cliente:02" } });
    const names = screen.getAllByLabelText("Razón social") as HTMLInputElement[];
    expect(names.map(input => input.value)).toEqual(["Unified Test", "Test B"]);
    fireEvent.click(screen.getByRole("button", { name: "Revisar cambios" }));
    fireEvent.click(screen.getByRole("button", { name: "Validar y confirmar caso" }));
    await waitFor(() => expect(apply).toHaveBeenCalledWith(expect.objectContaining({ partyReviews: expect.arrayContaining([
      expect.objectContaining({ members: ["cliente:01"] }),
      expect.objectContaining({ members: ["cliente:02"] }),
      expect.objectContaining({ members: ["proveedor:01"] }),
    ]) })));
  });

  it("shows original identity beside the effective edited values after reopening", async () => {
    const effective = { ...caseTwo, resolved: true, members: [{ ...caseTwo.members[0], originalLegalName: "Original Test",
      originalDocumentNumber: "ORIGINAL-1", legalName: "Corrected Test", documentNumber: "CORRECTED-1" }] };
    const reopened = { ...plan, partyReviews: [{ members: ["proveedor:01"], primary: "proveedor:01",
      legalName: "Corrected Test", documentType: "CIF", documentNumber: "CORRECTED-1" }] };
    render(<PartyReviewWork locale="en" plan={reopened} bridge={bridge([effective])} disabled={false} dirty={false}
      onApply={vi.fn()} onSave={vi.fn().mockResolvedValue(true)} />);
    await screen.findByText("Original Test");
    expect(screen.getByText("ORIGINAL-1")).toBeTruthy();
    expect((screen.getByLabelText("Legal name") as HTMLInputElement).value).toBe("Corrected Test");
    expect((screen.getByLabelText("Tax / document number") as HTMLInputElement).value).toBe("CORRECTED-1");
  });

  it("excludes only explicitly selected zero-document customers after a separate confirmation", async () => {
    const typoCase: PartyReviewCase = { ...caseOne, id: "F-01", members: [
      { ...caseOne.members[0], documentCount: 0 },
      { ...caseOne.members[1], documentCount: 0 },
      { ...caseOne.members[1], rowId: "cliente:03", sourceId: "3", documentCount: 1 },
      { ...caseOne.members[1], rowId: "cliente:04", sourceId: "4", documentCount: 0 },
    ] };
    const reviewedPlan: MigrationPlan = { ...plan, partyReviews: [
      { members: ["cliente:04"], primary: "cliente:04", legalName: "Reviewed", documentType: "CIF", documentNumber: "X004" },
    ] };
    const api = bridge([typoCase]);
    const apply = vi.fn();
    render(<PartyReviewWork locale="es" plan={reviewedPlan} bridge={api} disabled={false} dirty onApply={apply} onSave={vi.fn()} />);
    await screen.findByText("F-01 · Cliente");
    const first = screen.getByRole("checkbox", { name: "Excluir esta fuente · cliente:01" }) as HTMLInputElement;
    const second = screen.getByRole("checkbox", { name: "Excluir esta fuente · cliente:02" }) as HTMLInputElement;
    expect((screen.getByRole("checkbox", { name: "Excluir esta fuente · cliente:03" }) as HTMLInputElement).disabled).toBe(true);
    expect((screen.getByRole("checkbox", { name: "Excluir esta fuente · cliente:04" }) as HTMLInputElement).disabled).toBe(true);
    fireEvent.click(first); fireEvent.click(second);
    expect(apply).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Revisar exclusión" }));
    expect(screen.getByText(/No se elimina ninguna fila de la copia original/)).toBeTruthy();
    await waitFor(() => expect(document.activeElement).toBe(screen.getByRole("button", { name: "Confirmar exclusión del plan" })));
    expect(apply).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Confirmar exclusión del plan" }));
    await waitFor(() => expect(apply).toHaveBeenCalledWith(expect.objectContaining({ sourceOnlyTypoCustomers: [1, 2],
      partyReviews: reviewedPlan.partyReviews, sourceOnlyParties: reviewedPlan.sourceOnlyParties })));
    expect(api.command).toHaveBeenCalledWith("PARTY_REVIEW", { plan: expect.objectContaining({ sourceOnlyTypoCustomers: [1, 2] }), page: 0, size: 50 });
  });

  it("keeps the plan save action when exclusion removes the entire case and can undo it", async () => {
    const alone: PartyReviewCase = { ...caseOne, members: [{ ...caseOne.members[0], documentCount: 0 }] };
    const api = bridge([alone]);
    const original = api.command;
    api.command = vi.fn(async (name, args) => {
      if ((args?.plan as MigrationPlan).sourceOnlyTypoCustomers?.includes(1)) return { cases: [], total: 0, page: 0, size: 50, hasMore: false };
      return original(name, args);
    }) as MigrationBridge["command"];
    const apply = vi.fn();
    const save = vi.fn().mockResolvedValue(true);
    const { rerender } = render(<PartyReviewWork locale="en" plan={plan} bridge={api} disabled={false} dirty onApply={apply} onSave={save} />);
    await screen.findByText("case-a · Customer");
    fireEvent.click(screen.getByRole("checkbox", { name: "Exclude this source · cliente:01" }));
    fireEvent.click(screen.getByRole("button", { name: "Review exclusion" }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm plan exclusion" }));
    await waitFor(() => expect(apply).toHaveBeenCalledWith(expect.objectContaining({ sourceOnlyTypoCustomers: [1] })));
    expect(screen.getByRole("button", { name: "Save plan" })).toBeTruthy();
    rerender(<PartyReviewWork locale="en" plan={{ ...plan, sourceOnlyTypoCustomers: [1] }} bridge={api} disabled={false} dirty onApply={apply} onSave={save} />);
    await screen.findByText("Customers excluded in the plan");
    fireEvent.click(screen.getByRole("button", { name: "Save plan" }));
    await waitFor(() => expect(save).toHaveBeenCalledOnce());
    fireEvent.click(screen.getByRole("button", { name: "Undo exclusion · cliente:1" }));
    await waitFor(() => expect(apply).toHaveBeenCalledWith(expect.objectContaining({ sourceOnlyTypoCustomers: [] })));
  });

  it("does not apply a financially linked customer when candidate validation rejects it", async () => {
    const candidateCase: PartyReviewCase = { ...caseOne, members: [{ ...caseOne.members[0], documentCount: 0 }] };
    const api = bridge([candidateCase]);
    const original = api.command;
    api.command = vi.fn(async (name, args) => {
      if ((args?.plan as MigrationPlan).sourceOnlyTypoCustomers?.length) throw Error("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK");
      return original(name, args);
    }) as MigrationBridge["command"];
    const apply = vi.fn();
    render(<PartyReviewWork locale="es" plan={plan} bridge={api} disabled={false} dirty={false} onApply={apply} onSave={vi.fn()} />);
    await screen.findByText("case-a · Cliente");
    fireEvent.click(screen.getByRole("checkbox", { name: "Excluir esta fuente · cliente:01" }));
    fireEvent.click(screen.getByRole("button", { name: "Revisar exclusión" }));
    fireEvent.click(screen.getByRole("button", { name: "Confirmar exclusión del plan" }));
    expect(await screen.findByText(/PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK/)).toBeTruthy();
    expect(apply).not.toHaveBeenCalled();
    expect((screen.getByRole("checkbox", { name: "Excluir esta fuente · cliente:01" }) as HTMLInputElement).checked).toBe(true);
  });

  it("keeps an unrelated party draft when the excluded customer case disappears", async () => {
    const alone: PartyReviewCase = { ...caseOne, members: [{ ...caseOne.members[0], documentCount: 0 }] };
    const api = bridge([alone, caseTwo]);
    const original = api.command;
    api.command = vi.fn(async (name, args) => {
      if ((args?.plan as MigrationPlan).sourceOnlyTypoCustomers?.includes(1)) return { cases: [caseTwo], total: 1, page: 0, size: 50, hasMore: false };
      return original(name, args);
    }) as MigrationBridge["command"];
    render(<PartyReviewWork locale="en" plan={plan} bridge={api} disabled={false} dirty onApply={vi.fn()} onSave={vi.fn()} />);
    await screen.findByText("case-a · Customer");
    fireEvent.click(screen.getByRole("button", { name: /Supplier · case-b/ }));
    fireEvent.change(screen.getByRole("textbox", { name: "Legal name" }), { target: { value: "Supplier draft retained" } });
    fireEvent.click(screen.getByRole("button", { name: /Customer · case-a/ }));
    fireEvent.click(screen.getByRole("checkbox", { name: "Exclude this source · cliente:01" }));
    fireEvent.click(screen.getByRole("button", { name: "Review exclusion" }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm plan exclusion" }));
    await screen.findByText("case-b · Supplier");
    expect((screen.getByRole("textbox", { name: "Legal name" }) as HTMLInputElement).value).toBe("Supplier draft retained");
  });

  it("does not apply an old draft to a different member set after case numbering changes", async () => {
    let current = [{ ...caseOne, id: "F-01" }];
    const api: MigrationBridge = { command: vi.fn(async (_name, args) => ({ cases: current, total: current.length,
      page: Number(args?.page ?? 0), size: Number(args?.size ?? 50), hasMore: false })) as MigrationBridge["command"] } as MigrationBridge;
    const { rerender } = render(<PartyReviewWork locale="en" plan={plan} bridge={api} disabled={false} dirty={false} onApply={vi.fn()} onSave={vi.fn()} />);
    await screen.findByText("F-01 · Customer");
    fireEvent.change(screen.getAllByRole("textbox", { name: "Legal name" })[0], { target: { value: "Kept draft" } });
    current = [{ ...caseOne, id: "F-02" }];
    rerender(<PartyReviewWork locale="en" plan={{ ...plan }} bridge={api} disabled={false} dirty={false} onApply={vi.fn()} onSave={vi.fn()} />);
    await screen.findByText("F-02 · Customer");
    expect((screen.getAllByRole("textbox", { name: "Legal name" })[0] as HTMLInputElement).value).toBe("Kept draft");
    current = [{ ...caseOne, id: "F-02", members: [caseOne.members[1]] }];
    rerender(<PartyReviewWork locale="en" plan={{ ...plan }} bridge={api} disabled={false} dirty={false} onApply={vi.fn()} onSave={vi.fn()} />);
    await waitFor(() => expect(screen.getAllByRole("textbox", { name: "Legal name" })).toHaveLength(1));
    expect((screen.getByRole("textbox", { name: "Legal name" }) as HTMLInputElement).value).toBe("Test B");
  });

  it("keeps selected customers as history only after confirming their documents, even when the case disappears", async () => {
    const saved: MigrationPlan = { ...plan, partyReviews: [
      { members: ["cliente:01", "cliente:02"], primary: "cliente:01", legalName: "Combined", documentType: "CIF", documentNumber: "X001" },
      { members: ["proveedor:01"], primary: "proveedor:01", legalName: "Other", documentType: "CIF", documentNumber: "X003" },
    ] };
    const api = bridge([caseOne]);
    const original = api.command;
    api.command = vi.fn(async (name, args) => {
      if ((args?.plan as MigrationPlan).historyOnlyCustomers?.includes(1)) return { cases: [], total: 0, page: 0, size: 50, hasMore: false };
      return original(name, args);
    }) as MigrationBridge["command"];
    const apply = vi.fn();
    render(<PartyReviewWork locale="es" plan={saved} bridge={api} disabled={false} dirty onApply={apply} onSave={vi.fn()} />);
    await screen.findByText("Street A");
    fireEvent.click(screen.getByRole("checkbox", { name: "Seleccionar para histórico o unión · cliente:01" }));
    fireEvent.click(screen.getByRole("button", { name: "Revisar solo histórico" }));
    expect(screen.getByText(/Confirme que estas fuentes no crearán ficha de cliente/)).toBeTruthy();
    expect(screen.getByText(/cliente:01 · 1 · Test A · Documentos: 2/)).toBeTruthy();
    await waitFor(() => expect(document.activeElement).toBe(screen.getByRole("button", { name: "Confirmar solo histórico" })));
    expect(apply).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Confirmar solo histórico" }));
    await waitFor(() => expect(apply).toHaveBeenCalledWith(expect.objectContaining({
      historyOnlyCustomers: [1], partyReviews: expect.arrayContaining([
        expect.objectContaining({ members: ["cliente:02"], primary: "cliente:02" }),
        saved.partyReviews![1],
      ]),
    })));
    const proposed = (api.command as ReturnType<typeof vi.fn>).mock.calls.find(([, args]) => (args?.plan as MigrationPlan).historyOnlyCustomers?.includes(1));
    expect(proposed?.[1]).not.toHaveProperty("validateMembers");
    expect(screen.getByRole("button", { name: "Guardar plan" })).toBeTruthy();
  });

  it("searches by document, explicitly selects an anchored existing target, and expands its prior decision", async () => {
    const saved: MigrationPlan = { ...plan, partyReviews: [
      { members: ["cliente:9", "cliente:10"], primary: "cliente:9", legalName: "Existing", documentType: "NIF", documentNumber: "B00000000", mergeIntoExisting: true },
      { members: ["proveedor:01"], primary: "proveedor:01", legalName: "Other", documentType: "CIF", documentNumber: "X003" },
    ] };
    const target = { primary: "cliente:9", members: ["cliente:9", "cliente:10"], legalName: "Existing", documentType: "NIF", documentNumber: "B00000000" };
    const api = bridge([caseOne]);
    const original = api.command;
    api.command = vi.fn(async (name, args) => args?.targetDocumentNumber
      ? { targets: [target] } : original(name, args)) as MigrationBridge["command"];
    const apply = vi.fn();
    render(<PartyReviewWork locale="en" plan={saved} bridge={api} disabled={false} dirty onApply={apply} onSave={vi.fn()} />);
    await screen.findByText("Street A");
    fireEvent.click(screen.getByRole("checkbox", { name: "Select for history or merge · cliente:01" }));
    fireEvent.change(screen.getByRole("textbox", { name: "Correct tax document" }), { target: { value: "B00000000" } });
    fireEvent.click(screen.getByRole("button", { name: "Search customers" }));
    await screen.findByRole("radio", { name: /Existing · NIF B00000000/ });
    expect(api.command).toHaveBeenCalledWith("PARTY_REVIEW", { plan: saved, targetDocumentNumber: "B00000000" });
    expect(apply).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("radio", { name: /Existing · NIF B00000000/ }));
    fireEvent.click(screen.getByRole("button", { name: "Review merge" }));
    expect(screen.getByText(/tax identity will not change/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Confirm merge" }));
    await waitFor(() => expect(apply).toHaveBeenCalledWith(expect.objectContaining({ partyReviews: [
      saved.partyReviews![1], { members: ["cliente:9", "cliente:10", "cliente:01"], primary: "cliente:9", legalName: "Existing",
        documentType: "NIF", documentNumber: "B00000000", mergeIntoExisting: true },
    ] })));
    expect(api.command).toHaveBeenCalledWith("PARTY_REVIEW", expect.objectContaining({
      validateMembers: ["cliente:9", "cliente:10", "cliente:01"],
    }));
  });

  it("keeps the selection and shows an actionable financial veto for history only", async () => {
    const api = bridge([caseOne]);
    const original = api.command;
    api.command = vi.fn(async (name, args) => {
      if ((args?.plan as MigrationPlan).historyOnlyCustomers?.length) throw Error("PLAN_HISTORY_ONLY_CUSTOMER_ECONOMIC_LINK");
      return original(name, args);
    }) as MigrationBridge["command"];
    const apply = vi.fn();
    render(<PartyReviewWork locale="es" plan={plan} bridge={api} disabled={false} dirty={false} onApply={apply} onSave={vi.fn()} />);
    await screen.findByText("Street A");
    const source = screen.getByRole("checkbox", { name: "Seleccionar para histórico o unión · cliente:01" }) as HTMLInputElement;
    fireEvent.click(source);
    fireEvent.click(screen.getByRole("button", { name: "Revisar solo histórico" }));
    fireEvent.click(screen.getByRole("button", { name: "Confirmar solo histórico" }));
    expect((await screen.findByRole("alert")).textContent).toContain("Revise sus importes antes de cambiar su destino");
    expect(source.checked).toBe(true);
    expect(apply).not.toHaveBeenCalled();
  });
});
