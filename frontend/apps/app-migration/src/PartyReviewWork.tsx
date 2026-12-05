import { useEffect, useId, useRef, useState } from "react";
import type { Locale, MigrationBridge, MigrationPlan, PartyReviewCase, PartyReviewDecision, PartyReviewResult, PartyReviewTarget } from "./types";

const copy = {
  es: { title: "Revisión de titulares", help: "Los titulares se importan como fichas operativas, también sin NIF o con datos pendientes de comprobar al facturar. Solo agrupe fuentes del mismo titular; histórico y exclusión requieren una decisión explícita.",
    count: "casos", pending: "Pendiente", resolved: "Resuelto", customer: "Cliente", supplier: "Proveedor", reasons: "Motivos",
    sources: "Fuentes del caso", source: "Fuente de origen", sourceDocument: "Número original", name: "Razón social", type: "Tipo de documento", number: "CIF / documento", group: "Titular final",
    addresses: "Direcciones que se conservarán", documents: "Documentos", primary: "Fuente principal", review: "Revisar cambios",
    writeName: "Escribir razón social", nameHelp: "Puede escribir un nombre que no figure en la copia. Se aplicará a todas las fichas asignadas a ese titular.",
    mergeCif: "Unificar clientes con este CIF", sharedCif: "CIF compartido", mergeBlocked: "Ya hay datos editados en los titulares. Revise la asignación ficha por ficha para conservar sus decisiones.",
    confirm: "Validar y confirmar caso", edit: "Volver a editar", noCases: "No hay casos de titulares en esta página.",
    loadError: "No se pudieron cargar los casos. Reintente sin perder las ediciones.", retry: "Reintentar", noPlan: "Abra una copia y un plan para revisar titulares.",
    required: "Este campo es obligatorio.", primaryError: "Seleccione una fuente principal del grupo.", validationError: "La validación del caso ha fallado. Corrija los datos y vuelva a intentarlo.",
    notResolved: "El motor sigue marcando este caso como pendiente. Revise las decisiones.", preserved: "Las direcciones y documentos se conservarán; esta decisión solo determina la identidad final.",
    preview: "Revisión antes de guardar", groupHint: "Cambiar el titular final agrupa fuentes. Cada fuente puede volver a su propio grupo.",
    saved: "Caso guardado en el archivo del plan.", pendingSave: "Caso aplicado al plan, pendiente de guardar en archivo.", savePlan: "Guardar plan", draftPending: "borradores sin confirmar (no se guardan)", emptyGroup: "Cada titular debe tener al menos una fuente.", invalidGroup: "No se puede cambiar este grupo sin revisar sus fuentes.",
    page: "Página", previous: "Anterior", next: "Siguiente", loading: "Cargando…", validating: "Validando…",
    typoTitle: "Excluir clientes por errata de origen", typoHelp: "Solo puede excluir fichas de cliente sin documentos ni movimientos económicos y que no tengan decisiones de titular. La copia original no se borra.",
    typoSelect: "Excluir esta fuente", typoReview: "Revisar exclusión", typoConfirm: "Confirmar exclusión del plan", typoCancel: "Volver a la selección",
    typoPreview: "Confirme las fuentes que quedarán fuera de la importación. Solo se admiten fichas sin documentos ni movimientos o saldos económicos; el motor lo comprobará. No se elimina ninguna fila de la copia original.",
    typoUnavailable: "No disponible: tiene documentos o una decisión de titular, o no es una fuente de cliente válida.",
    typoApplied: "Clientes excluidos del plan", typoUndo: "Deshacer exclusión", typoDone: "Exclusión aplicada al plan. Guarde el plan para conservarla.",
    typoInvalid: "La exclusión no se ha podido validar. Revise los documentos, saldos y decisiones de titular antes de reintentar.",
    typoDraftBlocked: "Este caso tiene cambios de titular sin confirmar. Confírmelos o vuelva a abrir el caso antes de excluir fuentes.",
    typoCount: "fuentes seleccionadas",
    actionSelect: "Seleccionar para histórico o unión", actionDraftBlocked: "Este caso tiene cambios de titular sin confirmar. Confírmelos antes de cambiar el destino de estas fuentes.",
    historyTitle: "Conservar solo el histórico", historyHelp: "No se creará ficha de cliente para las fuentes seleccionadas. Sus documentos e histórico se conservarán vinculados a la migración.",
    historyReview: "Revisar solo histórico", historyPreview: "Confirme que estas fuentes no crearán ficha de cliente. Sus documentos e histórico se conservarán; la copia original no cambia.",
    historyConfirm: "Confirmar solo histórico", historyApplied: "Clientes conservados solo como histórico", historyUndo: "Deshacer solo histórico",
    mergeTitle: "Unir a un cliente existente", mergeHelp: "Busque por el documento fiscal correcto y elija explícitamente el cliente de destino. Se conservarán las demás fichas, direcciones y documentos.",
    mergeDocument: "Documento fiscal correcto", mergeSearch: "Buscar clientes", mergeSearching: "Buscando…", mergeNoTargets: "No se encontraron clientes para ese documento.",
    mergeTarget: "Cliente de destino", mergeReview: "Revisar unión", mergeConfirm: "Confirmar unión", mergePreview: "La identidad fiscal del cliente elegido no se modificará. Las fuentes seleccionadas se unirán a ese destino; las demás decisiones se conservarán.",
    actionSelectRequired: "Seleccione al menos una fuente de cliente.", targetRequired: "Seleccione explícitamente un cliente de destino.", targetInvalid: "La respuesta de búsqueda no es válida. Reintente.", actionDone: "Destino aplicado al plan. Guarde el plan para conservarlo." },
  en: { title: "Party review", help: "Parties are imported as operational records, including missing tax IDs or details pending verification when invoicing. Only group sources belonging to the same party; history only and exclusion require an explicit decision.",
    count: "cases", pending: "Pending", resolved: "Resolved", customer: "Customer", supplier: "Supplier", reasons: "Reasons",
    sources: "Case sources", source: "Original source", sourceDocument: "Original number", name: "Legal name", type: "Document type", number: "Tax / document number", group: "Final party",
    addresses: "Addresses to be retained", documents: "Documents", primary: "Primary source", review: "Review changes",
    writeName: "Enter legal name", nameHelp: "You can enter a name that is not in the backup. It applies to every source assigned to that party.",
    mergeCif: "Combine customers with this tax ID", sharedCif: "Shared tax ID", mergeBlocked: "Some party details have been edited. Review the assignments individually to preserve those changes.",
    confirm: "Validate and confirm case", edit: "Back to editing", noCases: "No party cases on this page.",
    loadError: "Could not load cases. Retry without losing your edits.", retry: "Retry", noPlan: "Open a backup and plan to review parties.",
    required: "This field is required.", primaryError: "Select a primary source in the group.", validationError: "Case validation failed. Correct the data and try again.",
    notResolved: "The engine still marks this case as pending. Review your decisions.", preserved: "Addresses and documents are retained; this decision only determines final identity.",
    preview: "Review before saving", groupHint: "Changing the final party groups sources. Each source can return to its own group.",
    saved: "Case saved in the plan file.", pendingSave: "Case applied to the plan; file save pending.", savePlan: "Save plan", draftPending: "unconfirmed drafts (not saved)", emptyGroup: "Each party needs at least one source.", invalidGroup: "Cannot change this group without reviewing its sources.",
    page: "Page", previous: "Previous", next: "Next", loading: "Loading…", validating: "Validating…",
    typoTitle: "Exclude customers with source typos", typoHelp: "Only customer records without documents or financial activity and without party decisions can be excluded. The original backup is not deleted.",
    typoSelect: "Exclude this source", typoReview: "Review exclusion", typoConfirm: "Confirm plan exclusion", typoCancel: "Back to selection",
    typoPreview: "Confirm the sources to leave out of the import. Only records without documents, financial activity or balances are allowed; the engine will verify this. No rows are deleted from the original backup.",
    typoUnavailable: "Unavailable: it has documents or a party decision, or is not a valid customer source.",
    typoApplied: "Customers excluded in the plan", typoUndo: "Undo exclusion", typoDone: "Exclusion applied to the plan. Save the plan to retain it.",
    typoInvalid: "Exclusion validation failed. Review documents, balances and party decisions before retrying.",
    typoDraftBlocked: "This case has unconfirmed party edits. Confirm them or reopen the case before excluding sources.",
    typoCount: "selected sources",
    actionSelect: "Select for history or merge", actionDraftBlocked: "This case has unconfirmed party edits. Confirm them before changing these sources' destination.",
    historyTitle: "Keep history only", historyHelp: "No customer record will be created for the selected sources. Their documents and history will remain linked to the migration.",
    historyReview: "Review history only", historyPreview: "Confirm that these sources will not create customer records. Their documents and history remain; the original backup is unchanged.",
    historyConfirm: "Confirm history only", historyApplied: "Customers retained as history only", historyUndo: "Undo history only",
    mergeTitle: "Merge into an existing customer", mergeHelp: "Search by the correct tax document and explicitly choose the destination customer. Other records, addresses and documents are retained.",
    mergeDocument: "Correct tax document", mergeSearch: "Search customers", mergeSearching: "Searching…", mergeNoTargets: "No customers found for that document.",
    mergeTarget: "Destination customer", mergeReview: "Review merge", mergeConfirm: "Confirm merge", mergePreview: "The selected customer's tax identity will not change. Selected sources will join that destination; other decisions remain.",
    actionSelectRequired: "Select at least one customer source.", targetRequired: "Explicitly select a destination customer.", targetInvalid: "The search response is invalid. Retry.", actionDone: "Destination applied to the plan. Save the plan to retain it." },
  zh: { title: "主体审核", help: "主体默认导入为业务档案，包括缺少税号或待开票时核实的资料。仅合并属于同一主体的来源；仅保留历史或排除须明确选择。",
    count: "个案例", pending: "待处理", resolved: "已解决", customer: "客户", supplier: "供应商", reasons: "原因",
    sources: "案例来源", source: "原始来源", sourceDocument: "原始号码", name: "法定名称", type: "证件类型", number: "税号／证件号码", group: "最终主体",
    addresses: "将保留的地址", documents: "单据", primary: "主要来源", review: "审核更改",
    writeName: "手动输入法定名称", nameHelp: "您可以输入备份中不存在的名称。该名称将用于分配给此主体的所有来源档案。",
    mergeCif: "合并使用此税号的客户", sharedCif: "共用税号", mergeBlocked: "部分主体资料已修改。请逐一审核档案的归属，以保留已做的修改。",
    confirm: "验证并确认案例", edit: "返回编辑", noCases: "此页没有主体案例。",
    loadError: "无法加载案例。可重试，已编辑内容不会丢失。", retry: "重试", noPlan: "请先打开备份和方案。",
    required: "此项为必填。", primaryError: "请选择该组中的主要来源。", validationError: "案例验证失败。请修改后重试。",
    notResolved: "引擎仍将此案例标记为待处理，请检查决定。", preserved: "地址和单据将保留；此决定仅确定最终身份。",
    preview: "保存前审核", groupHint: "更改最终主体可合并来源。每个来源也可重新独立。",
    saved: "案例已保存到方案文件。", pendingSave: "案例已应用到方案，尚未保存到文件。", savePlan: "保存方案", draftPending: "个未确认草稿（不会保存）", emptyGroup: "每个主体至少需要一个来源。", invalidGroup: "请先检查此组的来源。",
    page: "页", previous: "上一页", next: "下一页", loading: "加载中…", validating: "验证中…",
    typoTitle: "排除来源笔误客户", typoHelp: "仅可排除无单据、无经济往来且未有主体决定的客户档案。原始备份不会被删除。",
    typoSelect: "排除此来源", typoReview: "审核排除", typoConfirm: "确认在方案中排除", typoCancel: "返回选择",
    typoPreview: "确认不导入以下来源。仅允许无单据、无经济往来或余额的档案；引擎将核实。原始备份中的任何记录都不会删除。",
    typoUnavailable: "不可排除：存在单据或主体决定，或不是有效的客户来源。",
    typoApplied: "方案中已排除的客户", typoUndo: "撤销排除", typoDone: "排除已应用到方案。请保存方案以保留更改。",
    typoInvalid: "排除验证失败。请检查单据、余额及主体决定后重试。",
    typoDraftBlocked: "此案例有未确认的主体修改。请先确认，或重新打开案例后再排除来源。",
    typoCount: "个已选来源",
    actionSelect: "选择用于历史或合并", actionDraftBlocked: "此案例有未确认的主体修改。请先确认，再更改这些来源的去向。",
    historyTitle: "仅保留历史", historyHelp: "所选来源不会创建客户档案。其单据和历史仍与迁移记录关联。",
    historyReview: "审核仅保留历史", historyPreview: "请确认这些来源不会创建客户档案。单据和历史将保留；原始备份不变。",
    historyConfirm: "确认仅保留历史", historyApplied: "仅保留历史的客户", historyUndo: "撤销仅保留历史",
    mergeTitle: "合并到现有客户", mergeHelp: "按正确的税务证件查找并明确选择目标客户。其他档案、地址和单据均保留。",
    mergeDocument: "正确的税务证件", mergeSearch: "查找客户", mergeSearching: "查找中…", mergeNoTargets: "未找到使用该证件的客户。",
    mergeTarget: "目标客户", mergeReview: "审核合并", mergeConfirm: "确认合并", mergePreview: "所选客户的税务身份不会改变。所选来源将并入该目标；其他决定将保留。",
    actionSelectRequired: "请至少选择一个客户来源。", targetRequired: "请明确选择目标客户。", targetInvalid: "查找结果无效。请重试。", actionDone: "目标已应用到方案。请保存方案以保留更改。" },
} as const;

const reasonText: Record<Locale, Record<string, string>> = {
  es: { DUPLICATE_DOCUMENT: "Varias fuentes comparten el documento de origen", DOCUMENT_TYPE_REQUIRED: "Tipo pendiente de completar al facturar",
    DOCUMENT_TYPE_INVALID: "Tipo de documento no válido", DOCUMENT_NUMBER_REQUIRED: "Sin documento; ficha operativa",
    DOCUMENT_NUMBER_INVALID: "Número de documento no válido", DUPLICATE_EFFECTIVE_DOCUMENT: "El documento final coincide con otro titular" },
  en: { DUPLICATE_DOCUMENT: "Multiple sources share the source document", DOCUMENT_TYPE_REQUIRED: "Document type pending completion when invoicing",
    DOCUMENT_TYPE_INVALID: "Invalid document type", DOCUMENT_NUMBER_REQUIRED: "No document; operational record",
    DOCUMENT_NUMBER_INVALID: "Invalid document number", DUPLICATE_EFFECTIVE_DOCUMENT: "Final document matches another party" },
  zh: { DUPLICATE_DOCUMENT: "多个来源共用原始证件", DOCUMENT_TYPE_REQUIRED: "证件类型待开票时补全",
    DOCUMENT_TYPE_INVALID: "证件类型无效", DOCUMENT_NUMBER_REQUIRED: "无证件号码；业务档案",
    DOCUMENT_NUMBER_INVALID: "证件号码无效", DUPLICATE_EFFECTIVE_DOCUMENT: "最终证件与另一主体重复" },
};
const validationText: Record<Locale, Record<string, string>> = {
  es: { PLAN_PARTY_REVIEW_EFFECTIVE_DOCUMENT_COLLISION: "El documento final coincide con otro titular. Asigne documentos distintos o agrupe solo las fuentes del mismo titular.",
    PLAN_PARTY_REVIEW_VALUE_INVALID: "Revise la razón social y el documento: contienen un valor no permitido.",
    PLAN_PARTY_REVIEW_ORIGINAL_GROUP_MISMATCH: "Las fuentes seleccionadas no pertenecen al mismo caso de origen.",
    PARTY_REVIEW_ECONOMIC_STATE_CONFLICT: "Las fuentes tienen saldos económicos incompatibles para unificarse.",
    PARTY_REVIEW_MEMBERSHIP_CONFLICT: "Las fuentes tienen tarjetas de socio incompatibles.",
    PARTY_REVIEW_LOYALTY_BALANCE_CONFLICT: "Hay más de un saldo de fidelización no nulo en el titular final.",
    PARTY_ADDRESS_BOOK_LIMIT_EXCEEDED: "El titular final superaría el límite de direcciones.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_DOCUMENT_LINK: "Esta ficha está vinculada a documentos y no puede excluirse.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK: "Esta ficha tiene movimientos o saldos económicos y no puede excluirse.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_UNVERIFIABLE: "No se puede comprobar con seguridad que esta ficha carezca de vínculos.",
    PLAN_SOURCE_ONLY_PARTY_SELECTION_CONFLICT: "La ficha ya está afectada por otra selección o decisión de titular.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMERS_INVALID: "La lista de clientes por errata no tiene un formato válido.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ROW_INVALID: "La fila de cliente seleccionada no es válida.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ROW_DUPLICATE: "La misma fila de cliente figura dos veces en la exclusión.",
    PLAN_SOURCE_ONLY_PARTY_ROW_MISSING: "La fuente seleccionada ya no existe en la copia.",
    PLAN_SOURCE_ONLY_PARTY_IDENTITY_INVALID: "La identidad de la fuente seleccionada no es válida.",
    PLAN_SOURCE_ONLY_PARTY_IDENTITY_AMBIGUOUS: "La identidad de la fuente seleccionada es ambigua.",
    PLAN_HISTORY_ONLY_CUSTOMER_DOCUMENT_REQUIRED: "Solo puede conservarse como histórico un cliente con documentos. Revise la fuente seleccionada.",
    PLAN_HISTORY_ONLY_CUSTOMER_ECONOMIC_LINK: "Este cliente tiene saldos o movimientos económicos activos. Revise sus importes antes de cambiar su destino.",
    PLAN_HISTORY_ONLY_CUSTOMER_UNVERIFIABLE: "No se puede comprobar de forma segura el histórico de este cliente. Revise la copia antes de reintentar.",
    PLAN_PARTY_REVIEW_MERGE_TARGET_UNANCHORED: "El cliente de destino ya no coincide con la identidad fiscal consultada. Repita la búsqueda y elija el destino de nuevo.",
    PARTY_REVIEW_TARGET_DOCUMENT_INVALID: "Introduzca un documento fiscal válido y vuelva a buscar." },
  en: { PLAN_PARTY_REVIEW_EFFECTIVE_DOCUMENT_COLLISION: "The final document matches another party. Use distinct documents or group only the same party's sources.",
    PLAN_PARTY_REVIEW_VALUE_INVALID: "Review the legal name and document; a value is not allowed.",
    PLAN_PARTY_REVIEW_ORIGINAL_GROUP_MISMATCH: "The selected sources do not belong to the same source case.",
    PARTY_REVIEW_ECONOMIC_STATE_CONFLICT: "The sources have incompatible financial balances for grouping.",
    PARTY_REVIEW_MEMBERSHIP_CONFLICT: "The sources have incompatible membership cards.",
    PARTY_REVIEW_LOYALTY_BALANCE_CONFLICT: "The final party has more than one non-zero loyalty balance.",
    PARTY_ADDRESS_BOOK_LIMIT_EXCEEDED: "The final party would exceed the address limit.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_DOCUMENT_LINK: "This record has linked documents and cannot be excluded.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK: "This record has financial activity or balances and cannot be excluded.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_UNVERIFIABLE: "The absence of links for this record cannot be verified safely.",
    PLAN_SOURCE_ONLY_PARTY_SELECTION_CONFLICT: "This record is already affected by another selection or party decision.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMERS_INVALID: "The typo-customer list has an invalid format.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ROW_INVALID: "The selected customer row is invalid.",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ROW_DUPLICATE: "The same customer row appears twice in the exclusion.",
    PLAN_SOURCE_ONLY_PARTY_ROW_MISSING: "The selected source no longer exists in the backup.",
    PLAN_SOURCE_ONLY_PARTY_IDENTITY_INVALID: "The selected source identity is invalid.",
    PLAN_SOURCE_ONLY_PARTY_IDENTITY_AMBIGUOUS: "The selected source identity is ambiguous.",
    PLAN_HISTORY_ONLY_CUSTOMER_DOCUMENT_REQUIRED: "Only a customer with documents can be kept as history. Check the selected source.",
    PLAN_HISTORY_ONLY_CUSTOMER_ECONOMIC_LINK: "This customer has active financial balances or transactions. Review the amounts before changing its destination.",
    PLAN_HISTORY_ONLY_CUSTOMER_UNVERIFIABLE: "This customer's history cannot be verified safely. Review the backup before retrying.",
    PLAN_PARTY_REVIEW_MERGE_TARGET_UNANCHORED: "The destination customer no longer matches the searched tax identity. Search again and reselect the destination.",
    PARTY_REVIEW_TARGET_DOCUMENT_INVALID: "Enter a valid tax document and search again." },
  zh: { PLAN_PARTY_REVIEW_EFFECTIVE_DOCUMENT_COLLISION: "最终证件与另一主体重复。请使用不同证件，或只合并同一主体的来源。",
    PLAN_PARTY_REVIEW_VALUE_INVALID: "请检查法定名称和证件，其中含有不允许的值。",
    PLAN_PARTY_REVIEW_ORIGINAL_GROUP_MISMATCH: "所选来源不属于同一原始案例。",
    PARTY_REVIEW_ECONOMIC_STATE_CONFLICT: "来源的经济余额不兼容，无法合并。",
    PARTY_REVIEW_MEMBERSHIP_CONFLICT: "来源的会员卡不兼容。",
    PARTY_REVIEW_LOYALTY_BALANCE_CONFLICT: "最终主体有多个非零积分余额。",
    PARTY_ADDRESS_BOOK_LIMIT_EXCEEDED: "最终主体将超过地址数量限制。",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_DOCUMENT_LINK: "此档案关联单据，不能排除。",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK: "此档案有经济往来或余额，不能排除。",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_UNVERIFIABLE: "无法安全确认此档案没有关联数据。",
    PLAN_SOURCE_ONLY_PARTY_SELECTION_CONFLICT: "此档案已受其他选择或主体决定影响。",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMERS_INVALID: "笔误客户列表格式无效。",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ROW_INVALID: "所选客户行无效。",
    PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ROW_DUPLICATE: "同一客户行在排除列表中重复。",
    PLAN_SOURCE_ONLY_PARTY_ROW_MISSING: "所选来源在备份中已不存在。",
    PLAN_SOURCE_ONLY_PARTY_IDENTITY_INVALID: "所选来源身份无效。",
    PLAN_SOURCE_ONLY_PARTY_IDENTITY_AMBIGUOUS: "所选来源身份不明确。",
    PLAN_HISTORY_ONLY_CUSTOMER_DOCUMENT_REQUIRED: "仅有单据的客户可只保留历史。请检查所选来源。",
    PLAN_HISTORY_ONLY_CUSTOMER_ECONOMIC_LINK: "此客户仍有有效余额或经济往来。请先核对金额，再更改去向。",
    PLAN_HISTORY_ONLY_CUSTOMER_UNVERIFIABLE: "无法安全核实此客户的历史。请检查备份后重试。",
    PLAN_PARTY_REVIEW_MERGE_TARGET_UNANCHORED: "目标客户已不再与查询的税务身份一致。请重新查找并选择目标。",
    PARTY_REVIEW_TARGET_DOCUMENT_INVALID: "请输入有效的税务证件后重新查找。" },
};

type Draft = { assignments: Record<string, string>; values: Record<string, PartyReviewDecision>; preview: boolean;
  error: string; fields: Record<string, string> };
const rowLabel = (rowId: string, sourceId: string, legalName: string) => `${rowId} · ${sourceId} · ${legalName}`;
const caseIdentity = (item: PartyReviewCase) => `${item.role}:${item.members.map(member => member.rowId).sort().join("|")}`;
const customerOrdinal = (rowId: string) => {
  const match = /^cliente:(\d+)$/.exec(rowId);
  const ordinal = match ? Number(match[1]) : NaN;
  return Number.isSafeInteger(ordinal) && ordinal > 0 ? ordinal : null;
};
type DestinationAction = "history" | "merge" | null;
type TargetSearch = { targets: PartyReviewTarget[] };
const targetIsValid = (target: PartyReviewTarget) => /^cliente:[1-9]\d*$/.test(target.primary)
  && Array.isArray(target.members) && target.members.includes(target.primary)
  && target.members.every(id => /^cliente:[1-9]\d*$/.test(id))
  && !!target.legalName?.trim() && !!target.documentType?.trim() && !!target.documentNumber?.trim();
function decisionsWithoutSelected(plan: MigrationPlan, selected: Set<string>): PartyReviewDecision[] {
  return (plan.partyReviews ?? []).flatMap(decision => {
    const members = decision.members.filter(id => !selected.has(id));
    if (!members.length) return [];
    if (members.length === decision.members.length) return [decision];
    return [{ ...decision, members, primary: members.includes(decision.primary) ? decision.primary : members[0] }];
  });
}
function draftFor(item: PartyReviewCase, plan: MigrationPlan): Draft {
  const assignments: Record<string, string> = {};
  const values: Record<string, PartyReviewDecision> = {};
  const byId = new Map(item.members.map(member => [member.rowId, member]));
  for (const member of item.members) {
    assignments[member.rowId] = member.rowId;
    values[member.rowId] = { members: [member.rowId], primary: member.rowId, legalName: member.legalName,
      documentType: member.documentType, documentNumber: member.documentNumber };
  }
  for (const decision of plan.partyReviews ?? []) {
    const members = decision.members.filter(id => byId.has(id));
    if (!members.length || members.length !== decision.members.length || !members.includes(decision.primary)) continue;
    for (const id of members) assignments[id] = decision.primary;
    values[decision.primary] = { ...decision, members };
  }
  return { assignments, values, preview: false, error: "", fields: {} };
}
function decisions(item: PartyReviewCase, draft: Draft): PartyReviewDecision[] {
  return item.members.filter(member => draft.assignments[member.rowId] === member.rowId).map(member => {
    const id = member.rowId;
    return { ...draft.values[id], members: item.members.filter(row => draft.assignments[row.rowId] === id).map(row => row.rowId) };
  });
}
export function PartyReviewWork({ locale, plan, bridge, disabled, dirty, onApply, onSave, onDraftChange }: { locale: Locale; plan: MigrationPlan;
  bridge: MigrationBridge; disabled: boolean; dirty: boolean; onApply(plan: MigrationPlan): Promise<void>; onSave(): Promise<boolean>;
  onDraftChange?(hasDrafts: boolean): void }) {
  const t = copy[locale];
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(50);
  const [result, setResult] = useState<PartyReviewResult | null>(null);
  const [selectedKey, setSelectedKey] = useState<string | null>(null);
  const [drafts, setDrafts] = useState<Record<string, Draft>>({});
  const [typoSelections, setTypoSelections] = useState<Record<string, string[]>>({});
  const [typoPreviewKey, setTypoPreviewKey] = useState<string | null>(null);
  const [typoError, setTypoError] = useState("");
  const [destinationSelections, setDestinationSelections] = useState<Record<string, string[]>>({});
  const [destinationAction, setDestinationAction] = useState<DestinationAction>(null);
  const [destinationPreview, setDestinationPreview] = useState(false);
  const [destinationPreviewKey, setDestinationPreviewKey] = useState<string | null>(null);
  const [destinationError, setDestinationError] = useState("");
  const [targetDocument, setTargetDocument] = useState("");
  const [targets, setTargets] = useState<PartyReviewTarget[]>([]);
  const [selectedTarget, setSelectedTarget] = useState<string | null>(null);
  const [searching, setSearching] = useState(false);
  const [searched, setSearched] = useState(false);
  useEffect(() => { onDraftChange?.(Object.keys(drafts).length > 0 || Object.values(typoSelections).some(rows => rows.length > 0)
    || Object.values(destinationSelections).some(rows => rows.length > 0)); }, [drafts, typoSelections, destinationSelections, onDraftChange]);
  const [loading, setLoading] = useState(false);
  const [validating, setValidating] = useState(false);
  const [loadError, setLoadError] = useState("");
  const [success, setSuccess] = useState("");
  const [committedId, setCommittedId] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [refresh, setRefresh] = useState(0);
  const requestId = useRef(0);
  const detailRef = useRef<HTMLDivElement | null>(null);
  const typoConfirmRef = useRef<HTMLButtonElement | null>(null);
  const typoReviewRef = useRef<HTMLButtonElement | null>(null);
  const destinationConfirmRef = useRef<HTMLButtonElement | null>(null);
  const destinationDocumentRef = useRef<HTMLInputElement | null>(null);
  const saveRef = useRef<HTMLButtonElement | null>(null);
  useEffect(() => {
    const request = ++requestId.current;
    setLoading(true); setLoadError("");
    bridge.command<PartyReviewResult>("PARTY_REVIEW", { plan, page, size }).then(value => {
      if (request !== requestId.current) return;
      if (!value || !Array.isArray(value.cases)) throw new Error("PARTY_REVIEW_INVALID_RESULT");
      setResult(value);
      setSelectedKey(current => value.cases.some(item => caseIdentity(item) === current) ? current : value.cases[0] ? caseIdentity(value.cases[0]) : null);
    }).catch(() => { if (request === requestId.current) setLoadError(t.loadError); })
      .finally(() => { if (request === requestId.current) setLoading(false); });
    return () => { if (request === requestId.current) requestId.current++; };
  }, [bridge, plan, page, size, refresh, t.loadError]);
  const item = result?.cases.find(entry => caseIdentity(entry) === selectedKey);
  const itemKey = item ? caseIdentity(item) : null;
  const draft = item && (drafts[caseIdentity(item)] ?? draftFor(item, plan));
  const selectedTypoRows = itemKey ? typoSelections[itemKey] ?? [] : [];
  const selectedDestinationRows = itemKey ? destinationSelections[itemKey] ?? [] : [];
  const chosenTarget = targets.find(target => target.primary === selectedTarget);
  const reviewMemberIds = new Set((plan.partyReviews ?? []).flatMap(decision => decision.members));
  const typoEligible = (member: PartyReviewCase["members"][number]) => item?.role === "cliente"
    && member.documentCount === 0 && customerOrdinal(member.rowId) !== null && !reviewMemberIds.has(member.rowId)
    && !(plan.sourceOnlyTypoCustomers ?? []).includes(customerOrdinal(member.rowId)!)
    && !(plan.sourceOnlyParties?.cliente ?? []).includes(customerOrdinal(member.rowId)!);
  const formId = useId();
  const nameInputId = (id: string) => `${formId}-legal-name-${id}`;
  function focusName(id: string) {
    const input = detailRef.current?.ownerDocument.getElementById(nameInputId(id)) as HTMLInputElement | null;
    input?.focus(); input?.select();
  }
  // Only offer bulk grouping for an exact common CIF verified by the engine; never replace a secondary draft silently.
  const anchor = item?.members.length && draft ? draft.assignments[item.members[0].rowId] : undefined;
  const commonCif = item?.role === "cliente" && !item.resolved && anchor && draft && new Set(Object.values(draft.assignments)).size > 1
    ? item.sharedCustomerCif : undefined;
  const mergeBlocked = !!(commonCif && item && draft && item.members.some(member => {
    if (draft.assignments[member.rowId] !== member.rowId) return false;
    const value = draft.values[member.rowId];
    return value.documentNumber.trim().toUpperCase() !== commonCif || !["", "CIF", "NIF"].includes(value.documentType)
      || (member.rowId !== anchor && (value.legalName !== member.legalName || value.primary !== member.rowId || value.documentType !== member.documentType));
  }));
  function mergeSharedCif() {
    if (!item || !draft || !anchor || !commonCif || mergeBlocked) return;
    const current = draft.values[anchor];
    update(caseIdentity(item), { ...draft, assignments: Object.fromEntries(item.members.map(member => [member.rowId, anchor])),
      values: { ...draft.values, [anchor]: { ...current, documentType: current.documentType || "CIF", documentNumber: commonCif } } });
    focusName(anchor);
  }
  const committed = committedId === itemKey;
  function update(itemId: string, value: Draft) { setDrafts(before => ({ ...before, [itemId]: { ...value, preview: false, error: "", fields: {} } })); setSuccess(""); setCommittedId(null); }
  function moveMember(item: PartyReviewCase, draft: Draft, rowId: string, groupId: string) {
    if (rowId === groupId) {
      update(caseIdentity(item), { ...draft, assignments: { ...draft.assignments, [rowId]: rowId } }); return;
    }
    const assignments = { ...draft.assignments };
    const sourceGroup = assignments[rowId];
    if (sourceGroup === rowId) {
      for (const member of item.members) if (assignments[member.rowId] === rowId) assignments[member.rowId] = groupId;
    } else assignments[rowId] = groupId;
    const values = { ...draft.values };
    const nextMembers = item.members.filter(member => assignments[member.rowId] === groupId);
    if (!nextMembers.some(member => member.rowId === values[groupId]?.primary)) values[groupId] = { ...values[groupId], primary: groupId };
    update(caseIdentity(item), { ...draft, assignments, values });
  }
  function validate(item: PartyReviewCase, draft: Draft) {
    const fields: Record<string, string> = {};
    const groups = decisions(item, draft);
    for (const group of groups) {
      if (!group.members.length) fields[`${group.primary}:members`] = t.emptyGroup;
      if (!group.members.includes(group.primary)) fields[`${group.primary}:primary`] = t.primaryError;
      if (!group.legalName.trim()) fields[`${group.primary}:legalName`] = t.required;
    }
    if (Object.keys(fields).length) {
      setDrafts(before => ({ ...before, [caseIdentity(item)]: { ...draft, preview: false, fields, error: "" } }));
      requestAnimationFrame(() => detailRef.current?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus()); return;
    }
    setDrafts(before => ({ ...before, [caseIdentity(item)]: { ...draft, preview: true, fields: {}, error: "" } }));
  }
  async function confirm(item: PartyReviewCase, draft: Draft) {
    const caseMembers = new Set(item.members.map(member => member.rowId));
    if ((plan.partyReviews ?? []).some(decision => decision.members.some(id => caseMembers.has(id))
      && decision.members.some(id => !caseMembers.has(id)))) {
      setDrafts(before => ({ ...before, [caseIdentity(item)]: { ...draft, error: t.invalidGroup } })); return;
    }
    const candidate: MigrationPlan = { ...plan, partyReviews: [
      ...(plan.partyReviews ?? []).filter(decision => !decision.members.some(id => caseMembers.has(id))),
      ...decisions(item, draft),
    ] };
    setValidating(true); setSuccess("");
    try {
      const checked = await bridge.command<PartyReviewResult>("PARTY_REVIEW", { plan: candidate, page, size,
        validateMembers: item.members.map(member => member.rowId) });
      const checkedCase = checked.cases.find(entry => caseIdentity(entry) === caseIdentity(item));
      if (!checkedCase?.resolved) {
        const fields: Record<string, string> = {};
        for (const group of decisions(item, draft)) {
          if (checkedCase?.reasons.some(reason => reason.startsWith("DOCUMENT_TYPE_"))) fields[`${group.primary}:documentType`] = t.notResolved;
          if (checkedCase?.reasons.some(reason => reason.startsWith("DOCUMENT_NUMBER_") || reason === "DUPLICATE_EFFECTIVE_DOCUMENT"))
            fields[`${group.primary}:documentNumber`] = t.notResolved;
        }
        setDrafts(before => ({ ...before, [caseIdentity(item)]: { ...draft, preview: false, fields, error: t.notResolved } }));
        requestAnimationFrame(() => detailRef.current?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus());
        return;
      }
      await onApply(candidate);
      setDrafts(before => { const next = { ...before }; delete next[caseIdentity(item)]; return next; });
      setSuccess(t.pendingSave); setCommittedId(caseIdentity(item));
      setResult(checked);
    } catch (cause) {
      const code = cause instanceof Error ? cause.message.match(/\b(?:PLAN_PARTY|PARTY)_[A-Z0-9_]+\b/)?.[0] : undefined;
      const explanation = code && validationText[locale][code];
      setDrafts(before => ({ ...before, [caseIdentity(item)]: { ...draft, error: code === "PARTY_REVIEW_STILL_PENDING" ? t.notResolved : explanation
        ? `${explanation} (${code})` : code ? `${t.validationError} (${code})` : t.validationError } }));
    } finally { setValidating(false); }
  }
  function toggleTypo(rowId: string) {
    if (!itemKey) return;
    setTypoSelections(before => {
      const selected = before[itemKey] ?? [];
      return { ...before, [itemKey]: selected.includes(rowId) ? selected.filter(id => id !== rowId) : [...selected, rowId] };
    });
    setTypoPreviewKey(null); setTypoError(""); setSuccess("");
  }
  function reviewTypo() {
    if (!item || !itemKey || selectedTypoRows.length === 0) return;
    if (drafts[itemKey]) { setTypoError(t.typoDraftBlocked); return; }
    if (selectedTypoRows.some(id => !item.members.some(member => member.rowId === id && typoEligible(member)))) {
      setTypoError(t.typoUnavailable); return;
    }
    setTypoError(""); setTypoPreviewKey(itemKey);
    requestAnimationFrame(() => typoConfirmRef.current?.focus());
  }
  function typoFailure(cause: unknown) {
    const code = cause instanceof Error ? cause.message.match(/\b(?:PLAN_SOURCE_ONLY_[A-Z0-9_]+|PARTY_[A-Z0-9_]+)\b/)?.[0] : undefined;
    const explanation = code && validationText[locale][code];
    setTypoError(explanation ? `${explanation} (${code})` : code ? `${t.typoInvalid} (${code})` : t.typoInvalid);
  }
  async function applyTypo(ordinals: number[], remove: boolean) {
    const selected = new Set(ordinals);
    const current = plan.sourceOnlyTypoCustomers ?? [];
    const next = remove ? current.filter(ordinal => !selected.has(ordinal)) : [...new Set([...current, ...ordinals])].sort((a, b) => a - b);
    const candidate: MigrationPlan = { ...plan, sourceOnlyTypoCustomers: next };
    setValidating(true); setTypoError(""); setSuccess("");
    try {
      // The backend must validate the candidate's links before the plan or resolution is changed.
      const checked = await bridge.command<PartyReviewResult>("PARTY_REVIEW", { plan: candidate, page, size });
      await onApply(candidate);
      setResult(checked);
      setSelectedKey(currentKey => checked.cases.some(entry => caseIdentity(entry) === currentKey) ? currentKey
        : checked.cases[0] ? caseIdentity(checked.cases[0]) : null);
      if (!remove && itemKey) setTypoSelections(before => { const nextSelections = { ...before }; delete nextSelections[itemKey]; return nextSelections; });
      setTypoPreviewKey(null); setSuccess(t.typoDone); setCommittedId(null);
      requestAnimationFrame(() => saveRef.current?.focus());
    } catch (cause) { typoFailure(cause); }
    finally { setValidating(false); }
  }
  function toggleDestination(rowId: string) {
    if (!itemKey) return;
    setDestinationSelections(before => {
      const rows = before[itemKey] ?? [];
      return { ...before, [itemKey]: rows.includes(rowId) ? rows.filter(id => id !== rowId) : [...rows, rowId] };
    });
    setDestinationPreview(false); setDestinationError(""); setSelectedTarget(null);
  }
  function reviewDestination(action: Exclude<DestinationAction, null>) {
    if (!item || !itemKey || selectedDestinationRows.length === 0) { setDestinationError(t.actionSelectRequired); return; }
    if (drafts[itemKey]) { setDestinationError(t.actionDraftBlocked); return; }
    if (selectedDestinationRows.some(id => !item.members.some(member => member.rowId === id && customerOrdinal(id) !== null))) {
      setDestinationError(t.actionSelectRequired); return;
    }
    if (action === "merge" && (!chosenTarget || !targetIsValid(chosenTarget)
      || chosenTarget.members.some(id => selectedDestinationRows.includes(id)))) {
      setDestinationError(t.targetRequired); return;
    }
    setDestinationAction(action); setDestinationPreview(true); setDestinationPreviewKey(itemKey); setDestinationError("");
    requestAnimationFrame(() => destinationConfirmRef.current?.focus());
  }
  async function searchTarget() {
    const documentNumber = targetDocument.trim();
    if (!documentNumber) { setDestinationError(t.required); destinationDocumentRef.current?.focus(); return; }
    setSearching(true); setSearched(false); setDestinationError(""); setTargets([]); setSelectedTarget(null); setDestinationPreview(false);
    try {
      const found = await bridge.command<TargetSearch>("PARTY_REVIEW", { plan, targetDocumentNumber: documentNumber });
      if (!found || !Array.isArray(found.targets) || found.targets.some(target => !targetIsValid(target))) throw Error("PARTY_REVIEW_TARGET_INVALID");
      setTargets(found.targets); setSearched(true);
    } catch (cause) {
      const code = cause instanceof Error ? cause.message.match(/\b(?:PLAN_PARTY|PARTY)_[A-Z0-9_]+\b/)?.[0] : undefined;
      const explanation = code && validationText[locale][code];
      setDestinationError(explanation ? `${explanation} (${code})` : code ? `${t.targetInvalid} (${code})` : t.targetInvalid);
    } finally { setSearching(false); }
  }
  async function applyDestination() {
    if (!itemKey || !item) return;
    const selected = new Set(selectedDestinationRows);
    if (!destinationPreview || destinationPreviewKey !== itemKey || !destinationAction || selected.size === 0 || drafts[itemKey]) return;
    let candidate: MigrationPlan;
    let validateMembers: string[] | undefined;
    if (destinationAction === "history") {
      const ordinals = selectedDestinationRows.map(customerOrdinal);
      if (ordinals.some(ordinal => ordinal === null)) { setDestinationError(t.actionSelectRequired); return; }
      candidate = { ...plan, historyOnlyCustomers: [...new Set([...(plan.historyOnlyCustomers ?? []), ...(ordinals as number[])])].sort((a, b) => a - b),
        partyReviews: decisionsWithoutSelected(plan, selected) };
    } else {
      const target = chosenTarget;
      if (!target || !targetIsValid(target) || target.members.some(id => selected.has(id))) { setDestinationError(t.targetRequired); return; }
      const destinationMembers = new Set(target.members);
      for (const decision of plan.partyReviews ?? []) {
        if (decision.members.some(id => target.members.includes(id))) decision.members.forEach(id => destinationMembers.add(id));
      }
      selected.forEach(id => destinationMembers.add(id));
      const otherDecisions = decisionsWithoutSelected(plan, selected).filter(decision => !decision.members.some(id => destinationMembers.has(id)));
      const merged: PartyReviewDecision = { members: [...destinationMembers], primary: target.primary, legalName: target.legalName,
        documentType: target.documentType, documentNumber: target.documentNumber, mergeIntoExisting: true };
      candidate = { ...plan, partyReviews: [...otherDecisions, merged] };
      validateMembers = merged.members;
    }
    setValidating(true); setDestinationError(""); setSuccess("");
    try {
      const args = validateMembers ? { plan: candidate, page, size, validateMembers } : { plan: candidate, page, size };
      const checked = await bridge.command<PartyReviewResult>("PARTY_REVIEW", args);
      if (!checked || !Array.isArray(checked.cases)) throw Error("PARTY_REVIEW_INVALID_RESULT");
      await onApply(candidate);
      setResult(checked);
      setSelectedKey(current => checked.cases.some(entry => caseIdentity(entry) === current) ? current
        : checked.cases[0] ? caseIdentity(checked.cases[0]) : null);
      setDestinationSelections(before => { const next = { ...before }; delete next[itemKey]; return next; });
      setDestinationPreview(false); setDestinationPreviewKey(null); setDestinationAction(null); setTargets([]); setSearched(false); setSelectedTarget(null);
      setSuccess(t.actionDone); setCommittedId(null);
      requestAnimationFrame(() => saveRef.current?.focus());
    } catch (cause) {
      const code = cause instanceof Error ? cause.message.match(/\b(?:PLAN_PARTY|PARTY|PLAN_SOURCE_ONLY|PLAN_HISTORY_ONLY)_[A-Z0-9_]+\b/)?.[0] : undefined;
      const explanation = code && validationText[locale][code];
      setDestinationError(explanation ? `${explanation} (${code})` : code ? `${t.validationError} (${code})` : t.validationError);
    } finally { setValidating(false); }
  }
  async function undoHistory(ordinal: number) {
    const candidate: MigrationPlan = { ...plan, historyOnlyCustomers: (plan.historyOnlyCustomers ?? []).filter(value => value !== ordinal) };
    setValidating(true); setDestinationError("");
    try {
      const checked = await bridge.command<PartyReviewResult>("PARTY_REVIEW", { plan: candidate, page, size });
      if (!checked || !Array.isArray(checked.cases)) throw Error("PARTY_REVIEW_INVALID_RESULT");
      await onApply(candidate); setResult(checked); setSuccess(t.actionDone);
    } catch (cause) {
      const code = cause instanceof Error ? cause.message.match(/\b(?:PLAN_PARTY|PARTY|PLAN_SOURCE_ONLY|PLAN_HISTORY_ONLY)_[A-Z0-9_]+\b/)?.[0] : undefined;
      const explanation = code && validationText[locale][code];
      setDestinationError(explanation ? `${explanation} (${code})` : code ? `${t.validationError} (${code})` : t.validationError);
    } finally { setValidating(false); }
  }
  async function persist() {
    setSaving(true);
    try { if (await onSave()) setSuccess(t.saved); else setSuccess(t.pendingSave); }
    finally { setSaving(false); }
  }
  const total = result?.total ?? 0;
  const currentPage = result?.page ?? page;
  const currentSize = result?.size ?? size;
  return <section className="panel party-review" aria-labelledby="party-review-title">
    <div className="section-heading"><div><h2 id="party-review-title">{t.title}</h2><p>{t.help}</p></div>
      <div className="party-review-summary"><strong>{total.toLocaleString(locale)} {t.count}{result?.unresolved !== undefined ? ` · ${(total - result.unresolved).toLocaleString(locale)} ${t.resolved} · ${result.unresolved.toLocaleString(locale)} ${t.pending}` : ""}
        {Object.keys(drafts).length > 0 ? ` · ${Object.keys(drafts).length} ${t.draftPending}` : ""}</strong>
        {dirty && <button ref={saveRef} type="button" disabled={disabled || saving || validating} onClick={() => void persist()}>{saving ? t.loading : t.savePlan}</button>}</div></div>
    {(plan.sourceOnlyTypoCustomers?.length ?? 0) > 0 && <div className="party-review-typo-applied"><strong>{t.typoApplied}</strong>
      <ul>{plan.sourceOnlyTypoCustomers?.map(ordinal => <li key={ordinal}><span>cliente:{ordinal}</span>
        <button type="button" disabled={disabled || validating} aria-label={`${t.typoUndo} · cliente:${ordinal}`}
          onClick={() => void applyTypo([ordinal], true)}>{t.typoUndo}</button></li>)}</ul></div>}
    {(plan.historyOnlyCustomers?.length ?? 0) > 0 && <div className="party-review-typo-applied"><strong>{t.historyApplied}</strong>
      <ul>{plan.historyOnlyCustomers?.map(ordinal => <li key={ordinal}><span>cliente:{ordinal}</span>
        <button type="button" disabled={disabled || validating} aria-label={`${t.historyUndo} · cliente:${ordinal}`}
          onClick={() => void undoHistory(ordinal)}>{t.historyUndo}</button></li>)}</ul></div>}
    {success && !committed && <p role="status" className="party-review-success">{success}</p>}
    {typoError && <p role="alert" className="party-review-error">{typoError}</p>}
    {destinationError && !item && <p role="alert" className="party-review-error">{destinationError}</p>}
    <div className="party-review-body">
      <div className="party-review-list">
        <div className="party-review-list-head"><span>{t.page} {currentPage + 1} · {total.toLocaleString(locale)} {t.count}</span>
          <label><span className="sr-only">{t.page}</span><select value={size} onChange={event => { setPage(0); setSize(Number(event.target.value)); }}>
            {[25, 50, 100, 200].map(value => <option key={value} value={value}>{value}</option>)}</select></label></div>
        {loading && <p role="status" className="empty-small">{t.loading}</p>}
        {loadError && <div role="alert" className="party-review-load-error">{loadError} <button type="button" onClick={() => setRefresh(value => value + 1)}>{t.retry}</button></div>}
        {!loading && !loadError && result?.cases.length === 0 && <p className="empty-small">{t.noCases}</p>}
        {!loading && result?.cases.map(entry => <button type="button" key={caseIdentity(entry)} className={caseIdentity(entry) === selectedKey ? "active" : ""}
          aria-current={caseIdentity(entry) === selectedKey ? "true" : undefined} onClick={() => { setSelectedKey(caseIdentity(entry)); setSuccess(""); setTypoError("");
            setDestinationError(""); setDestinationPreview(false); setDestinationPreviewKey(null); setDestinationAction(null); setTargets([]); setSearched(false); setSelectedTarget(null); }}>
          <span><strong>{entry.role === "cliente" ? t.customer : t.supplier} · {entry.id}</strong><small>{entry.members.length} {t.sources.toLowerCase()}</small></span>
          <span className={entry.resolved ? "state-changed" : "state-warning"}>{entry.resolved ? t.resolved : t.pending}</span></button>)}
        <div className="pagination"><button type="button" disabled={loading || page === 0} onClick={() => setPage(value => value - 1)}>{t.previous}</button>
          <span>{t.page} {currentPage + 1} / {Math.max(1, Math.ceil(total / currentSize))}</span>
          <button type="button" disabled={loading || !result?.hasMore} onClick={() => setPage(value => value + 1)}>{t.next}</button></div>
      </div>
      <div className="party-review-detail" ref={detailRef}>
        {item && draft ? <><div className="party-review-detail-head"><h3>{item.id} · {item.role === "cliente" ? t.customer : t.supplier}</h3>
          <span>{item.resolved ? t.resolved : t.pending}</span></div>
          <p className="party-review-reasons"><strong>{t.reasons}:</strong> {item.reasons.length ? item.reasons.map(code => `${reasonText[locale][code] ?? code} (${code})`).join(" · ") : "—"}</p>
          <p className="help-text">{t.groupHint} <span id={`${formId}-name-help`}>{t.nameHelp}</span></p>
          {commonCif && <div className="party-review-cif">
            <strong>{t.sharedCif}: {commonCif}</strong>
            <button type="button" disabled={disabled || validating || draft.preview || mergeBlocked} onClick={mergeSharedCif}>{t.mergeCif}</button>
            {mergeBlocked && <small>{t.mergeBlocked}</small>}
          </div>}
          {item.role === "cliente" && <div className="party-review-typo" aria-labelledby={`${formId}-typo-title`}>
            <h4 id={`${formId}-typo-title`}>{t.typoTitle}</h4><p>{t.typoHelp}</p>
            {selectedTypoRows.length > 0 && <p role="status">{selectedTypoRows.length} {t.typoCount}</p>}
            {typoPreviewKey === itemKey ? <div className="party-review-typo-preview" role="region" aria-label={t.typoReview}>
              <p>{t.typoPreview}</p><ul>{item.members.filter(member => selectedTypoRows.includes(member.rowId)).map(member =>
                <li key={member.rowId}>{rowLabel(member.rowId, member.sourceId, member.originalLegalName ?? member.legalName)}</li>)}</ul>
              <div className="party-review-actions"><button type="button" disabled={validating} onClick={() => { setTypoPreviewKey(null); requestAnimationFrame(() => typoReviewRef.current?.focus()); }}>{t.typoCancel}</button>
                <button ref={typoConfirmRef} type="button" className="primary" disabled={disabled || validating}
                  onClick={() => void applyTypo(selectedTypoRows.map(id => customerOrdinal(id)!), false)}>{validating ? t.validating : t.typoConfirm}</button></div>
            </div> : <button ref={typoReviewRef} type="button" disabled={disabled || validating || selectedTypoRows.length === 0}
              onClick={reviewTypo}>{t.typoReview}</button>}</div>}
          {item.role === "cliente" && <div className="party-review-destination" aria-label={t.historyTitle}>
            <div className="party-review-destination-actions"><div><h4>{t.historyTitle}</h4><p>{t.historyHelp}</p></div>
              <button type="button" disabled={disabled || validating || selectedDestinationRows.length === 0 || (destinationPreview && destinationPreviewKey === itemKey)}
                onClick={() => reviewDestination("history")}>{t.historyReview}</button></div>
            <div className="party-review-destination-actions"><div><h4>{t.mergeTitle}</h4><p>{t.mergeHelp}</p></div>
              <div className="party-review-target-search"><label>{t.mergeDocument}<input ref={destinationDocumentRef} value={targetDocument}
                maxLength={64} disabled={disabled || validating || searching || (destinationPreview && destinationPreviewKey === itemKey)}
                onChange={event => { setTargetDocument(event.target.value); setTargets([]); setSearched(false); setSelectedTarget(null); setDestinationError(""); }}
                onKeyDown={event => { if (event.key === "Enter") { event.preventDefault(); void searchTarget(); } }} /></label>
                <button type="button" disabled={disabled || validating || searching || (destinationPreview && destinationPreviewKey === itemKey)} onClick={() => void searchTarget()}>
                  {searching ? t.mergeSearching : t.mergeSearch}</button></div></div>
            {targets.length > 0 && <fieldset className="party-review-targets" disabled={disabled || validating || (destinationPreview && destinationPreviewKey === itemKey)}>
              <legend>{t.mergeTarget}</legend>{targets.map(target => <label key={target.primary}><input type="radio" name={`${formId}-target`} value={target.primary}
                checked={selectedTarget === target.primary} onChange={() => { setSelectedTarget(target.primary); setDestinationError(""); }} />
                <span>{target.legalName} · {target.documentType} {target.documentNumber}<small>{t.primary}: {target.primary} · {t.sources}: {target.members.join(", ")}</small></span></label>)}
            </fieldset>}
            {searched && !searching && targets.length === 0 && !destinationError && <p className="help-text">{t.mergeNoTargets}</p>}
            <button type="button" disabled={disabled || validating || !chosenTarget || selectedDestinationRows.length === 0 || (destinationPreview && destinationPreviewKey === itemKey)}
              onClick={() => reviewDestination("merge")}>{t.mergeReview}</button>
            {destinationError && <p role="alert" className="party-review-error">{destinationError}</p>}
            {destinationPreview && destinationPreviewKey === itemKey && <div className="party-review-typo-preview" role="region" aria-label={destinationAction === "history" ? t.historyReview : t.mergeReview}>
              <p>{destinationAction === "history" ? t.historyPreview : t.mergePreview}</p>
              <ul>{item.members.filter(member => selectedDestinationRows.includes(member.rowId)).map(member =>
                <li key={member.rowId}>{rowLabel(member.rowId, member.sourceId, member.originalLegalName ?? member.legalName)} · {t.documents}: {member.documentCount.toLocaleString(locale)}</li>)}</ul>
              {destinationAction === "merge" && chosenTarget && <p><strong>{t.mergeTarget}:</strong> {chosenTarget.legalName} · {chosenTarget.documentType} {chosenTarget.documentNumber}
                <small>{t.primary}: {chosenTarget.primary} · {t.sources}: {chosenTarget.members.join(", ")}</small></p>}
              <div className="party-review-actions"><button type="button" disabled={validating} onClick={() => { setDestinationPreview(false); setDestinationError(""); }}>{t.typoCancel}</button>
                <button ref={destinationConfirmRef} type="button" className="primary" disabled={disabled || validating}
                  onClick={() => void applyDestination()}>{validating ? t.validating : destinationAction === "history" ? t.historyConfirm : t.mergeConfirm}</button></div>
            </div>}</div>}
          <div className="table-scroll"><table className="data-table"><thead><tr><th>{t.source}</th><th>{t.sourceDocument}</th><th>{t.group}</th><th>{t.addresses}</th><th>{t.documents}</th>{item.role === "cliente" && <><th>{t.typoSelect}</th><th>{t.actionSelect}</th></>}</tr></thead><tbody>
            {item.members.map(member => <tr key={member.rowId}><th scope="row">{member.originalLegalName ?? member.legalName}<small>{member.rowId} · {member.sourceId}</small></th>
              <td>{(member.originalDocumentNumber ?? member.documentNumber) || "—"}</td>
              <td><label><span className="sr-only">{t.group} · {member.rowId}</span><select aria-label={`${t.group} · ${member.rowId}`} value={draft.assignments[member.rowId]}
                disabled={disabled || validating || draft.preview || !!draft.values[draft.assignments[member.rowId]]?.mergeIntoExisting}
                onChange={event => moveMember(item, draft, member.rowId, event.target.value)}>
                {item.members.filter(row => draft.assignments[row.rowId] === row.rowId || row.rowId === member.rowId).map(row =>
                  <option key={row.rowId} value={row.rowId}>{rowLabel(row.rowId, row.sourceId, draft.values[row.rowId].legalName)}</option>)}</select></label>
                <button type="button" className="party-review-write-name" aria-controls={nameInputId(draft.assignments[member.rowId])}
                  aria-label={`${t.writeName} · ${member.rowId}`} disabled={disabled || validating || draft.preview || !!draft.values[draft.assignments[member.rowId]]?.mergeIntoExisting}
                  onClick={() => focusName(draft.assignments[member.rowId])}>{t.writeName}</button></td>
              <td>{member.addresses.length ? <ul>{member.addresses.map((address, index) => <li key={index}>{address}</li>)}</ul> : "—"}</td>
              <td>{member.documentCount.toLocaleString(locale)}</td>
              {item.role === "cliente" && <td><label className="party-review-typo-check"><input type="checkbox" checked={selectedTypoRows.includes(member.rowId)}
                disabled={disabled || validating || typoPreviewKey === itemKey || !typoEligible(member)}
                onChange={() => toggleTypo(member.rowId)} />{t.typoSelect} · {member.rowId}</label>
                {!typoEligible(member) && <small>{t.typoUnavailable}</small>}</td>}
              {item.role === "cliente" && <td><label className="party-review-typo-check"><input type="checkbox" checked={selectedDestinationRows.includes(member.rowId)}
                disabled={disabled || validating || (destinationPreview && destinationPreviewKey === itemKey) || customerOrdinal(member.rowId) === null || (plan.historyOnlyCustomers ?? []).includes(customerOrdinal(member.rowId)!)}
                onChange={() => toggleDestination(member.rowId)} />{t.actionSelect} · {member.rowId}</label></td>}</tr>)}</tbody></table></div>
          <p className="party-review-preserved">{t.preserved}</p>
          {decisions(item, draft).map((group, index) => {
            const groupId = item.members.filter(member => draft.assignments[member.rowId] === member.rowId)[index]?.rowId ?? group.primary;
            const members = item.members.filter(member => draft.assignments[member.rowId] === groupId);
            const error = (field: string) => draft.fields[`${group.primary}:${field}`];
            const setField = (field: keyof PartyReviewDecision, value: string) => update(caseIdentity(item), { ...draft, values: { ...draft.values,
              [groupId]: { ...draft.values[groupId], [field]: value } } });
            return <fieldset className="party-review-group" key={groupId} disabled={disabled || validating || draft.preview || !!group.mergeIntoExisting}>
              <legend>{t.group} {index + 1} · {members.length} {t.sources.toLowerCase()}{group.mergeIntoExisting ? ` · ${t.mergeTitle}` : ""}</legend>
              <div className="party-review-form-grid">
                <label>{t.primary}<select value={group.primary} aria-invalid={!!error("primary")} onChange={event => setField("primary", event.target.value)}>
                  {members.map(member => <option key={member.rowId} value={member.rowId}>{rowLabel(member.rowId, member.sourceId, member.legalName)}</option>)}</select>
                  {error("primary") && <small role="alert" className="field-error">{error("primary")}</small>}</label>
                <label>{t.name}<input id={nameInputId(groupId)} aria-describedby={`${formId}-name-help`} maxLength={255} value={group.legalName} aria-invalid={!!error("legalName")}
                  onChange={event => setField("legalName", event.target.value)} />{error("legalName") && <small role="alert" className="field-error">{error("legalName")}</small>}</label>
                <label>{t.type}<select value={group.documentType} aria-invalid={!!error("documentType")}
                  onChange={event => setField("documentType", event.target.value)}><option value="">—</option>
                  {[...(item.role === "cliente" ? ["DNI"] : []), "NIF", "CIF", "NIE", "PASAPORTE", "OTRO"].map(type => <option key={type} value={type}>{type}</option>)}</select>
                  {error("documentType") && <small role="alert" className="field-error">{error("documentType")}</small>}</label>
                <label>{t.number}<input maxLength={64} value={group.documentNumber} aria-invalid={!!error("documentNumber")}
                  onChange={event => setField("documentNumber", event.target.value)} />{error("documentNumber") && <small role="alert" className="field-error">{error("documentNumber")}</small>}</label>
              </div>
            </fieldset>;
          })}
          {draft.preview && <div className="party-review-preview"><h3>{t.preview}</h3>{decisions(item, draft).map((group, index) =>
            <p key={index}><strong>{group.legalName} · {group.documentType} {group.documentNumber}</strong><small>{t.primary}: {group.primary} · {t.sources}: {group.members.join(", ")}</small></p>)}</div>}
          {draft.error && <p role="alert" className="party-review-error">{draft.error}</p>}
          {committed && <p role="status" className="party-review-success">{dirty ? t.pendingSave : success || t.saved}</p>}
          <div className="party-review-actions">{draft.preview ? <><button type="button" disabled={validating} onClick={() => update(caseIdentity(item), draft)}>{t.edit}</button>
            <button type="button" className="primary" disabled={disabled || validating} onClick={() => void confirm(item, draft)}>{validating ? t.validating : t.confirm}</button></>
            : <button type="button" className="primary" disabled={disabled || validating} onClick={() => validate(item, draft)}>{t.review}</button>}</div>
        </> : <p className="empty-small">{loading ? t.loading : t.noCases}</p>}
      </div>
    </div>
  </section>;
}
