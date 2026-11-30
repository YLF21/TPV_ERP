import type { Locale, SourceTable } from "./types";

const labels = {
  empty: ["Sin copia abierta · No se ha escrito en la base", "No backup open · Nothing has been written", "未打开备份 · 未写入数据库"],
  review: ["En revisión", "Under review", "审核中"], blocked: ["Simulación bloqueada", "Simulation blocked", "模拟受阻"],
  indexed:["filas indexadas", "indexed rows", "已索引行"], countedOnly:["movimientos históricos solo contados", "historical movements counted only", "仅计数的历史流水"],
  approved: ["Simulación aprobada", "Simulation passed", "模拟通过"], checked: ["Destino comprobado", "Destination verified", "目标已验证"],
  prepared: ["Backup preparado", "Safety backup ready", "安全备份已就绪"], confirmed: ["Importación confirmada", "Import confirmed", "导入已确认"],
  unknown: ["Resultado sin verificar · No repetir", "Outcome unverified · Do not retry", "结果未经核实 · 请勿重试"],
  products: ["Productos", "Products", "商品"], stock: ["Existencias", "Stock", "库存"], customers: ["Clientes", "Customers", "客户"],
  suppliers: ["Proveedores", "Suppliers", "供应商"], history: ["Histórico", "History", "历史单据"], vouchers: ["Vales", "Vouchers", "代金券"],
  balances: ["Saldos y deudas", "Balances and debts", "余额与欠款"], setup: ["Datos auxiliares", "Supporting data", "辅助数据"],
  reviewTables: ["Revisión técnica", "Technical review", "技术审核"], excluded: ["Exclusiones acordadas", "Agreed exclusions", "约定排除项"],
  coverage: ["Cobertura de la copia", "Backup coverage", "备份覆盖范围"], disposition: ["Tratamiento", "Disposition", "处理方式"],
  coverageHelp:["Matriz base del formato, sin datos personales ni valores de las filas. Las decisiones de esta instalación se consultan en Conversiones y Simulación.",
    "Base schema coverage; no personal or row values. Review this installation’s decisions in Rules and Simulation.", "源格式的基础覆盖表，不含个人信息或行值。当前安装的决定请参阅转换和模拟。"],
  sourceOnlyAuthorization: ["Autorización por copia: conservar solo en origen", "Per-backup authorization: keep in source only", "按备份授权：仅保留在源备份"],
  sourceOnlyPartiesTitle: ["Omisiones de terceros del perfil técnico", "Party omissions from technician profile", "技术方案中的往来单位排除项"],
  sourceOnlyPartiesHelp: ["Estos ordinales de clientes y proveedores se conservarán solo en la copia de origen. La selección procede del plan técnico cargado; esta pantalla no la modifica. Revise el alcance antes de simular.",
    "These customer and supplier ordinals remain only in the source backup. The selection comes from the loaded technician plan; this screen cannot edit it. Review the scope before simulating.",
    "这些客户和供应商序号仅保留在源备份中。选择来自已加载的技术方案；此页面不能修改。模拟前请核对范围。"],
  sourceOnlyPartiesSimulated: ["Omisiones de terceros validadas en la simulación", "Party omissions validated in simulation", "模拟中已验证的往来单位排除项"],
  productSupplierLinks: ["Vínculos producto-proveedor omitidos", "Omitted product-supplier links", "排除的商品-供应商关联"],
  sourceOnlyHelp: ["Estas tablas no se migrarán al destino. Marque cada tabla solo tras revisar esta copia y su recuento; la autorización se guarda en este plan, nunca en la plantilla reutilizable.",
    "These tables will not be imported into the destination. Select each table only after reviewing this backup and its row count; authorization is saved in this plan, never in the reusable template.",
    "这些表不会导入目标数据库。请核对当前备份及记录数后逐项授权；授权仅保存在当前方案中，绝不写入可复用模板。"],
  authorizeSourceOnly: ["Autorizo conservar solo en esta copia", "I authorize keeping only in this backup", "我授权仅保留在此备份中"],
  sourceOnlyWarning: ["Autorizado en este plan: estos registros permanecen solo en la copia de origen y se omiten en el destino.",
    "Authorized in this plan: these records remain only in the source backup and are omitted from the destination.",
    "此方案已授权：这些记录仅保留在源备份中，不导入目标数据库。"],
  countUnavailable: ["recuento no disponible", "count unavailable", "记录数不可用"],
  MIGRATED: ["Se migra", "Imported", "导入"], EMPTY: ["Sin registros", "Empty", "无记录"],
  EXCLUDED: ["Excluido", "Excluded", "排除"], UNSUPPORTED: ["Sin destino confirmado", "No verified destination", "无已确认的目标"],
  RECONCILIATION_ONLY: ["Solo conciliación", "Reconciliation only", "仅核对"], MAPPED: ["Asignado", "Mapped", "已映射"],
  PRESERVED_ORIGINAL: ["Conservado como original", "Original preserved", "保留原始值"], IDENTITY_REFERENCE: ["Referencia protegida", "Protected reference", "受保护的引用"],
  OPERATIONAL_CONVERSION: ["Conversión operativa", "Operational conversion", "业务转换"], CHECK: ["Revisar", "Review", "审核"],
  SOURCE_ONLY: ["Solo en la copia de origen", "In the source backup only", "仅保留在源备份"], AVAILABLE_TO_MAP: ["Disponible para asignar", "Available to assign", "可分配"],
  SOURCE_TABLE_UNREVIEWED: ["Tabla desconocida: requiere revisión", "Unknown table: review required", "未知数据表：需要审核"],
  DAILY_SUMMARY_NEVER_IMPORTED: ["Se contrasta, pero no genera deuda", "Compared, never creates debt", "仅核对，不产生欠款"],
  SOURCE_TABLE_EMPTY: ["Tabla vacía en esta copia", "Table empty in this backup", "此备份中为空表"],
  DESTINATION_DEFINED_REQUIRES_VALIDATION: ["Destino definido; sujeto a la simulación", "Destination defined; subject to simulation", "目标已定义，需通过模拟"],
  NO_CONFIRMED_DESTINATION: ["Sin equivalencia verificada", "No verified equivalent", "没有已验证的对应项"],
  exportMatrix: ["Guardar matriz de cobertura…", "Save coverage matrix…", "保存覆盖范围表…"], matrixSaved: ["Matriz guardada", "Coverage matrix saved", "覆盖范围表已保存"],
  matrixFailed: ["No se ha guardado la matriz", "Coverage matrix was not saved", "覆盖范围表未保存"],
  overview: ["Ver tabla", "Open table", "查看数据表"], business: ["Apartado", "Business area", "业务类别"],
  template: ["Plantilla de columnas", "Column template", "列映射模板"], recipeHelp: ["Solo equivalencias de columnas. No incluye registros, conversiones, filtros ni resoluciones de otra tienda.",
    "Column assignments only. No records, conversions, filters or decisions from another store.", "仅包含列映射，不包含其他门店的数据记录、转换、筛选条件或处理决定。"],
  loadRecipe: ["Revisar plantilla…", "Review template…", "审核模板…"], saveRecipe: ["Guardar equivalencias…", "Save assignments…", "保存映射…"],
  savedRecipe: ["Plantilla guardada", "Template saved", "模板已保存"], apply: ["Aplicar equivalencias nuevas", "Apply new assignments", "应用新映射"],
  incompatible: ["No compatible", "Incompatible", "不兼容"], occupied: ["Ya tiene otra asignación", "Conflicting assignment", "与已有映射冲突"],
  same: ["Sin cambio", "Unchanged", "无更改"], add: ["Nueva", "New", "新增"], cancel: ["Descartar propuesta", "Discard proposal", "放弃建议"],
  diff: ["Comparación con esta copia", "Comparison with this backup", "与当前备份的比较"],
  invalidRecipe: ["Plantilla no válida: utilice únicamente un archivo de equivalencias de columnas.", "Invalid column template. Choose an assignments file.", "列映射模板无效，请选择映射文件。"],
  incompatibleVersion: ["La versión de la plantilla no coincide con la de la copia. No se ha modificado el plan.", "Template and backup versions differ. The plan has not changed.", "模板与备份的版本不一致，方案未更改。"],
  writeError: ["No se pudo guardar. Elija un nombre nuevo en una carpeta técnica con permiso de escritura.", "Could not save. Choose a new name in a writable technician folder.", "无法保存。请在可写入的技术目录中选择新文件名。"],
  resolver: ["Resolver aquí", "Resolve here", "在此处理"], origin: ["Corregir en origen", "Correct at source", "在源系统修正"],
  unsupported: ["Caso no soportado", "Unsupported case", "不支持的情况"], investigate: ["Revisar en origen", "Review at source", "检查源数据"],
  work: ["Acción del técnico", "Technician action", "技术人员操作"], locations: ["Filas de origen", "Source rows", "源记录"],
  moreLocations: ["Se muestran ejemplos; el recuento incluye todas las filas afectadas.", "Examples shown; the count includes all affected rows.", "仅显示示例，计数包含全部受影响记录。"],
  tableEvidence: ["Tabla para revisar", "Table to inspect", "需要审核的数据表"],
  toSimulation: ["Volver a simulación", "Back to simulation", "返回模拟"], sourceAction: ["Revise las referencias y los importes en la copia. No modifique el histórico aquí.",
    "Check the original references and amounts. Do not edit history here.", "请核对源记录的引用和金额。不要在此编辑历史单据。"],
  unsupportedAction: ["Requiere verificar la compatibilidad del formato. No se puede forzar la carga.", "Format support must be verified. Import cannot be forced.", "必须核实格式兼容性。不可强制导入。"],
  debtAction: ["Contraste el tercero, los documentos y la fecha de corte. Un resumen no es una deuda adicional.", "Compare the party, documents and cut-off. A summary is not an additional debt.", "请核对往来单位、单据和截止日期。汇总不代表额外欠款。"],
  effect: ["Impacto de las reglas", "Rule impact", "规则影响"], matched: ["Filas en el ámbito", "Rows in scope", "范围内记录"], changed: ["Filas modificadas", "Changed rows", "已修改记录"],
  example: ["Ejemplo origen → resultado", "Example: source → result", "示例：源 → 结果"], fields: ["Campos", "Fields", "字段"],
} as const;
export type Label = keyof typeof labels;
export function w(locale: Locale, key: Label) { return labels[key][locale === "es" ? 0 : locale === "en" ? 1 : 2]; }
export function dispositionLabel(locale: Locale, code?: string) { return w(locale, code && Object.hasOwn(labels, code) ? code as Label : "CHECK"); }
export function businessGroup(t: SourceTable): Label {
  if (t.status === "EXCLUDED") return "excluded";
  if (t.destination === "HISTORY") return "history";
  if (t.destination === "DEBT" || /^(punto|clientediariototal|proveedordiariototal)/.test(t.name)) return "balances";
  if (t.name.startsWith("cliente")) return "customers";
  if (t.name.startsWith("proveedor")) return "suppliers";
  if (t.name.startsWith("articulo")) return "products";
  if (/^(stock|inventario)/.test(t.name)) return "stock";
  if (t.name === "vale") return "vouchers";
  return t.destination === "MASTER" ? "setup" : "reviewTables";
}
