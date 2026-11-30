import { useState } from "react";
import type { ImportResult, Locale } from "./types";

const labels = {
  es: {
    title: "Resultado de la conciliación", area: "Apartado", source: "Origen", imported: "Importados", omitted: "Omitidos",
    originalTotal: "Total / cantidad de origen", importedTotal: "Total / cantidad importada", reason: "Motivo de omisión",
    unavailable: "El detalle de la conciliación no está disponible. Compruebe el comprobante de la tienda; no repita la importación.",
    cleanup: "Los datos están confirmados, pero hubo un problema al liberar los recursos. Cierre la herramienta y compruebe la conexión antes de abrir el ERP. No repita la importación.",
    next: "Comprobaciones antes de entregar la tienda",
    notice: "La confirmación acredita la carga de datos, no que la puesta en marcha esté terminada.",
    restart: "Conserve el plan y el backup técnico. Cierre esta herramienta y reinicie el backend mediante el procedimiento habitual.",
    check: "Compruebe en el ERP productos, existencias, clientes, proveedores, histórico, vales y deudas. No genere cobros reales para probar.",
    loyalty: "Se han cargado cuentas de fidelización: complete su bootstrap y sincronización oficial antes de descontar compras. No vuelva a añadir el saldo como ajuste.",
    save: "Descargar informe agregado y checklist", saved: "Informe guardado sin datos de filas ni credenciales.", saveFailed: "No se ha guardado el informe. Elija un archivo nuevo; no se sobrescriben archivos.",
    sourceHash: "SHA-256 de la copia", planHash: "SHA-256 del plan importado",
  },
  en: {
    title: "Reconciliation result", area: "Area", source: "Source", imported: "Imported", omitted: "Omitted",
    originalTotal: "Source total / quantity", importedTotal: "Imported total / quantity", reason: "Omission reason",
    unavailable: "Reconciliation details are unavailable. Check the store receipt; do not repeat the import.",
    cleanup: "The data is committed, but releasing resources failed. Close this tool and check the connection before opening the ERP. Do not repeat the import.",
    next: "Checks before handing over the store",
    notice: "This confirmation verifies the data load, not completion of store setup.",
    restart: "Keep the plan and technician backup. Close this tool and restart the backend using the normal procedure.",
    check: "Check products, stock, customers, suppliers, history, vouchers and debts in the ERP. Do not create real payments for testing.",
    loyalty: "Loyalty accounts were loaded: complete their bootstrap and official synchronization before applying balance to purchases. Do not add the balance again as an adjustment.",
    save: "Download aggregate report and checklist", saved: "Report saved without row data or credentials.", saveFailed: "Report not saved. Choose a new file; existing files are never overwritten.",
    sourceHash: "Source SHA-256", planHash: "Imported plan SHA-256",
  },
  zh: {
    title: "核对结果", area: "项目", source: "源记录", imported: "已导入", omitted: "已忽略",
    originalTotal: "源金额 / 数量", importedTotal: "导入金额 / 数量", reason: "忽略原因",
    unavailable: "无法显示核对明细。请检查门店迁移凭证，不要重复导入。",
    cleanup: "数据已提交，但释放资源时发生问题。请关闭工具并检查连接后再打开 ERP。不要重复导入。",
    next: "交付门店前的检查",
    notice: "此确认仅表示数据已载入，不表示门店启用流程已完成。",
    restart: "保留迁移方案和技术备份。关闭此工具，并按正常流程重启后端。",
    check: "在 ERP 中核对商品、库存、客户、供应商、历史单据、代金券和欠款。不要为测试生成真实收付款。",
    loyalty: "已载入会员余额账户：抵扣购物前须完成初始化和官方同步。不要再次以调整方式添加余额。",
    save: "下载汇总报告和检查清单", saved: "报告已保存，不包含行数据或凭证。", saveFailed: "报告未保存。请选择新文件；不会覆盖现有文件。",
    sourceHash: "源文件 SHA-256", planHash: "已导入方案 SHA-256",
  },
} satisfies Record<Locale, Record<string, string>>;

const scopeNames: Record<string, [string, string, string]> = {
  IMPUESTOS: ["Impuestos", "Taxes", "税种"], ALMACENES: ["Almacenes", "Warehouses", "仓库"],
  FAMILIAS: ["Familias", "Families", "商品大类"], SUBFAMILIAS: ["Subfamilias", "Subfamilies", "商品子类"],
  CLIENTES: ["Clientes", "Customers", "客户"], PROVEEDORES: ["Proveedores", "Suppliers", "供应商"],
  CONTACTOS_PROVEEDOR: ["Contactos de proveedor", "Supplier contacts", "供应商联系人"], PRODUCTOS: ["Productos", "Products", "商品"],
  IDENTIFICADORES_PRODUCTO: ["Códigos de producto", "Product identifiers", "商品编码"], PRECIOS_PRODUCTO: ["Precios", "Prices", "价格"],
  PRODUCTOS_PROVEEDORES: ["Productos y proveedores", "Product suppliers", "商品供应商"],
  ESTADO_EXISTENCIAS: ["Existencias", "Stock", "库存"], ESTADO_VALES: ["Vales", "Vouchers", "代金券"],
  ESTADO_FIDELIZACION: ["Fidelización", "Loyalty", "会员积分余额"],
  ESTADO_DEUDAS_CLIENTES: ["Deudas de clientes", "Customer debts", "客户欠款"],
  ESTADO_DEUDAS_PROVEEDORES: ["Deudas a proveedores", "Supplier debts", "供应商欠款"],
  HISTORICO_VENTAS: ["Histórico de ventas", "Sales history", "销售历史"], HISTORICO_COMPRAS: ["Histórico de compras", "Purchase history", "采购历史"],
  HISTORICO_LINEAS: ["Líneas históricas", "Historical lines", "历史明细"], HISTORICO_RELACIONES: ["Relaciones de documentos", "Document relations", "单据关联"],
};

const omissionNames: Record<string, [string, string, string]> = {
  OMISION_IDENTIFICADOR_CONFLICTIVO_APROBADA: ["Identificador compartido: se conserva en el producto elegido", "Shared identifier retained on the selected product", "共用编码已保留在所选商品上"],
  OMISION_EXISTENCIA_SIN_PRODUCTO: ["Existencia sin producto del catálogo a migrar", "Stock without a product in the imported catalog", "库存没有对应的导入商品"],
  DEUDA_SALDADA: ["Deuda ya saldada en origen", "Debt already settled in the source", "源欠款已结清"],
};

export function ImportReceipt({ locale, result }: { locale: Locale; result: ImportResult }) {
  const t = labels[locale];
  const [saving,setSaving] = useState(false);
  const [saved,setSaved] = useState<boolean | null>(null);
  async function save() {
    setSaving(true);
    try { setSaved(await window.migration!.saveReceipt()); } catch { setSaved(false); }
    finally { setSaving(false); }
  }
  const rows = result.reconciliation?.reconciliaciones;
  const language = locale === "es" ? 0 : locale === "en" ? 1 : 2;
  const hasLoyalty = rows?.some((row) => row.ambito === "ESTADO_FIDELIZACION" && row.registrosImportados > 0);
  return <section className="receipt-summary" aria-label={t.title}>
    {result.cleanupWarning && <p role="alert" className="state-warning">{t.cleanup}</p>}
    <h3>{t.title}</h3>
    <p>{t.sourceHash}: <code>{result.sourceSha256}</code></p><p>{t.planHash}: <code>{result.planSha256}</code></p>
    {rows?.length ? <div className="table-scroll"><table className="data-table"><thead><tr>
      <th scope="col">{t.area}</th><th scope="col">{t.source}</th><th scope="col">{t.imported}</th><th scope="col">{t.omitted}</th>
      <th scope="col">{t.originalTotal}</th><th scope="col">{t.importedTotal}</th><th scope="col">{t.reason}</th>
    </tr></thead><tbody>{rows.map((row) => <tr key={row.ambito}>
      <th scope="row">{scopeNames[row.ambito]?.[language] ?? row.ambito}</th>
      <td>{row.registrosOrigen.toLocaleString(locale)}</td><td>{row.registrosImportados.toLocaleString(locale)}</td><td>{row.registrosOmitidos.toLocaleString(locale)}</td>
      <td>{row.totalOrigen ?? "—"}</td><td>{row.totalImportado ?? "—"}</td><td>{row.registrosOmitidos > 0 && row.resultadoCodigo
        ? omissionNames[row.resultadoCodigo]?.[language] ?? row.resultadoCodigo : "—"}</td>
    </tr>)}</tbody></table></div> : <p role="alert" className="state-warning">{t.unavailable}</p>}
    <h3>{t.next}</h3><p>{t.notice}</p><ol><li>{t.restart}</li><li>{t.check}</li>{hasLoyalty && <li>{t.loyalty}</li>}</ol>
    {rows?.length && window.migration?.saveReceipt && <button type="button" disabled={saving} onClick={() => void save()}>{t.save}</button>}
    {saved !== null && <p role="status">{saved ? t.saved : t.saveFailed}</p>}
  </section>;
}
