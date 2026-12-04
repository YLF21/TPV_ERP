import { openingDebtMessages } from "./OpeningDebtMessages";
import { migratedReportExportMessages } from "./MigratedReportExportMessages";
import { mailMessages } from "./MailMessages";
import { partyGestionMessages } from "./PartyGestionMessages";
import type { LocaleCode } from "../types";
import { MessagesEn } from "./MessagesEn";
import { MessagesEs } from "./MessagesEs";
import { MessagesZh } from "./MessagesZh";
import { controlMessages } from "./ControlMessages";
import { securityMessages } from "./SecurityMessages";
import { backupMessages } from "./BackupMessages";
import { serverTransferMessages } from "./ServerTransferMessages";
import { disasterRecoveryMessages } from "./DisasterRecoveryMessages";
import { warehouseManagementMessages } from "./WarehouseMessages";
import { replenishmentMessages } from "./ReplenishmentMessages";
import { verifactuManagementMessages } from "./VerifactuMessages";
import { rectificationMessages } from "./RectificationMessages";
import { sharedManagementMessages } from "./SharedManagementMessages";
import { salesOperationSecurityMessages } from "./SalesOperationSecurityMessages";
import { cashClosureMessages } from "./CashClosureMessages";
import { cashCurrentBalanceMessages } from "./CashCurrentBalanceMessages";
import { licenseMessages } from "./LicenseMessages";
import { safeManagementMessages } from "./SafeManagementMessages";
import { gestionNavigationMessages } from "./GestionNavigationMessages";
import { dashboardMessages } from "./DashboardMessages";
import { saleControlDeliveryMessages } from "./SaleControlDeliveryMessages";
import { serverTerminalSetupMessages } from "./ServerTerminalSetupMessages";
import { terminalLinkingMessages } from "./TerminalLinkingMessages";
import type { AppKind } from "../types";

declare const __TPV_APP_KIND__: AppKind | "test";

// These catalogs belong to APP GESTIÓN. Keep them available to tests and the
// management/PDA applications, but let Vite remove them from APP VENTA's
// initial graph where they can never be displayed.
const buildAppKind = typeof __TPV_APP_KIND__ === "undefined" ? "test" : __TPV_APP_KIND__;
const managementMessages = buildAppKind === "venta"
  ? { es: {}, en: {}, zh: {} }
  : {
      es: { ...verifactuManagementMessages("es"), ...licenseMessages("es"), ...safeManagementMessages("es"), ...gestionNavigationMessages("es"), ...dashboardMessages("es"), ...serverTerminalSetupMessages("es"), ...openingDebtMessages.es, ...migratedReportExportMessages.es, ...mailMessages("es") },
      en: { ...verifactuManagementMessages("en"), ...licenseMessages("en"), ...safeManagementMessages("en"), ...gestionNavigationMessages("en"), ...dashboardMessages("en"), ...serverTerminalSetupMessages("en"), ...openingDebtMessages.en, ...migratedReportExportMessages.en, ...mailMessages("en") },
      zh: { ...verifactuManagementMessages("zh"), ...licenseMessages("zh"), ...safeManagementMessages("zh"), ...gestionNavigationMessages("zh"), ...dashboardMessages("zh"), ...serverTerminalSetupMessages("zh"), ...openingDebtMessages.zh, ...migratedReportExportMessages.zh, ...mailMessages("zh") }
    };

export const messages: Record<LocaleCode, Record<string, string>> = {
  es: { ...MessagesEs.values, ...partyGestionMessages("es"), ...controlMessages("es"), ...securityMessages("es"), ...backupMessages("es"), ...serverTransferMessages("es"), ...disasterRecoveryMessages("es"), ...warehouseManagementMessages("es"), ...replenishmentMessages("es"), ...managementMessages.es, ...rectificationMessages("es"), ...sharedManagementMessages("es"), ...salesOperationSecurityMessages("es"), ...cashClosureMessages("es"), ...cashCurrentBalanceMessages("es"), ...saleControlDeliveryMessages("es"), ...terminalLinkingMessages("es") },
  en: { ...MessagesEn.values, ...partyGestionMessages("en"), ...controlMessages("en"), ...securityMessages("en"), ...backupMessages("en"), ...serverTransferMessages("en"), ...disasterRecoveryMessages("en"), ...warehouseManagementMessages("en"), ...replenishmentMessages("en"), ...managementMessages.en, ...rectificationMessages("en"), ...sharedManagementMessages("en"), ...salesOperationSecurityMessages("en"), ...cashClosureMessages("en"), ...cashCurrentBalanceMessages("en"), ...saleControlDeliveryMessages("en"), ...terminalLinkingMessages("en") },
  zh: { ...MessagesZh.values, ...partyGestionMessages("zh"), ...controlMessages("zh"), ...securityMessages("zh"), ...backupMessages("zh"), ...serverTransferMessages("zh"), ...disasterRecoveryMessages("zh"), ...warehouseManagementMessages("zh"), ...replenishmentMessages("zh"), ...managementMessages.zh, ...rectificationMessages("zh"), ...sharedManagementMessages("zh"), ...salesOperationSecurityMessages("zh"), ...cashClosureMessages("zh"), ...cashCurrentBalanceMessages("zh"), ...saleControlDeliveryMessages("zh"), ...terminalLinkingMessages("zh") }
};

export class LocalizedMessages {
  static readonly values = messages;

  static createTranslator(locale: LocaleCode) {
    return (key: string) => LocalizedMessages.values[locale][key] ?? key;
  }
}

export function createTranslator(locale: LocaleCode) {
  return LocalizedMessages.createTranslator(locale);
}
