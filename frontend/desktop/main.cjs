const { app, BrowserWindow, dialog, ipcMain, Menu, nativeImage, safeStorage, screen, shell } = require("electron");
const { execFile, spawn } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");
const { renderA4DocumentHtml } = require("./a4-renderer.cjs");
const {
  isMicrosoftPrintToPdf,
  renderedPdfBuffer,
  renderedPdfDataUrl,
  renderedPdfDefaultFileName
} = require("./pdf-document.cjs");
const { renderTicketHtml } = require("./ticket-renderer.cjs");
const { renderCustomerDisplayHtml } = require("./customer-display-renderer.cjs");
const { createCustomerDisplayController } = require("./customer-display-controller.cjs");
const { sendLineDisplay } = require("./customer-line-display.cjs");
const { listSerialPorts } = require("./serial-ports.cjs");
const { renderProductLabelHtml, normalizedProfile } = require("./product-label-renderer.cjs");
const { renderTableReportHtml } = require("./table-report-renderer.cjs");
const { createExportPreviewService } = require("./export-preview.cjs");
const { restrictNavigation, trustedOrigin } = require("./navigation-security.cjs");
const { buildCashDrawerBuffer, buildRasterDocumentBuffer, buildTicketBuffer, sendEscposBuffer, shouldOpenCashDrawerForTicket } = require("./escpos.cjs");
const {
  executeEscposTicketPrint,
  executeWindowsTicketPrint,
  resolveExternalDrawerAction,
  resolveTicketPrintRoute,
  withTicketPrinterRoute
} = require("./ticket-print-route.cjs");
const {
  ticketPrinterHealthFromPrinters,
  unavailableTicketPrinterHealth
} = require("./ticket-printer-health.cjs");
const { getDesktopAppConfig, resolveDesktopDist, resolveDesktopIcon } = require("./app-config.cjs");
const { productionBackendConfigPath, readBackendConfig, resolveBackendConfig } = require("./backend-config.cjs");
const { createDesktopServer } = require("./loopback-server.cjs");
const { resolveRendererAppUrl } = require("./renderer-runtime-config.cjs");
const { createPrivilegedIpcRegistrar } = require("./electron-security.cjs");
const { isSafeBackupDirectory } = require("./backup-folder.cjs");
const { ACTIONS: SERVER_TRANSFER_MAINTENANCE_ACTIONS, validOriginRequest, installedMaintenanceScript, installedLocalEndpoint, nonLinkedFile } = require("./server-transfer-maintenance.cjs");
const { ACTIONS: DISASTER_RECOVERY_ACTIONS, installedDisasterRecoveryScript, publicStatusPath, sanitizeStatus } = require("./disaster-recovery-maintenance.cjs");
const { createSaleControlOutbox } = require("./sale-control-outbox.cjs");
const { createTerminalLinking } = require("./terminal-linking.cjs");
const { createLinkingStorage } = require("./linking-storage.cjs");
const { createWindowsProfileCrypto } = require("./windows-profile-crypto.cjs");
const { createLinkingConfig } = require("./linking-config.cjs");
const { discoverBackends } = require("./linking-discovery.cjs");
const { createBackendConnectionRecovery } = require("./backend-connection-recovery.cjs");
const { checkStartupClock, createStartupClockGate } = require("./startup-clock.cjs");
const { createWorkRecoveryStorage } = require("./work-recovery-storage.cjs");
const { createWindowDisplay, displayTerminalScope, readDisplayMode, windowedBounds } = require("./window-display.cjs");

const desktopAppConfig = getDesktopAppConfig(process.env.TPV_DESKTOP_APP_KIND);
if (process.platform === "win32") {
  app.setAppUserModelId(desktopAppConfig.appId);
}
const desktopAppIcon = resolveDesktopIcon(desktopAppConfig);
const exportPreview = createExportPreviewService({ BrowserWindow, icon: desktopAppIcon });
const customerDisplayBrandPath = path.resolve(__dirname, "..", "branding", "espos-wordmark.png");
// Temporary development preview for checking the customer layout at different sizes.
const customerDisplayWindowed = !app.isPackaged;
const customerDisplayController = createCustomerDisplayController({
  BrowserWindow, screen, renderHtml: renderCustomerDisplayHtml, sendLineDisplay,
  windowed: customerDisplayWindowed,
  getOperatorDisplayId: () => mainWindow && !mainWindow.isDestroyed()
    ? screen.getDisplayMatching(mainWindow.getBounds()).id : screen.getPrimaryDisplay().id,
  icon: desktopAppIcon,
  esposLogo: fs.existsSync(customerDisplayBrandPath)
    ? `data:image/png;base64,${fs.readFileSync(customerDisplayBrandPath).toString("base64")}` : undefined
});
const appName = process.env.TPV_DESKTOP_APP_NAME || desktopAppConfig.name;
let appUrl = process.env.TPV_DESKTOP_APP_URL || "";
const mainWindowMode = process.env.TPV_DESKTOP_WINDOW_MODE || desktopAppConfig.windowMode;
const defaultHardwareConfig = {
  scannerMode: "KEYBOARD",
  scannerSubmitKey: "ENTER",
  ticketPrinterDriver: "WINDOWS_DRIVER",
  ticketPrinterConnection: "WINDOWS_PRINTER",
  ticketPrinterName: "",
  openCashDrawerWithTicket: true,
  cashDrawerOpeningPaymentMethods: ["EFECTIVO"],
  cashDrawerConnection: "PRINTER",
  cashDrawerCommandProfile: "ESCPOS_STANDARD",
  escposDevicePath: "",
  escposSerialBaudRate: 9600,
  escposHost: "",
  escposPort: 9100,
  escposAdditionalFeedLines: 0,
  cashDrawerDevicePath: "",
  cashDrawerSerialBaudRate: 9600,
  cashDrawerHost: "",
  cashDrawerPort: 9100,
  customerDisplayEnabled: false,
  customerDisplayMode: "DIGITAL_SCREEN",
  customerDisplayIdleLine1: "BIENVENIDO",
  customerDisplayIdleLine2: "GRACIAS POR SU COMPRA",
  customerDisplayScreenId: "",
  customerDisplayConnection: "SERIAL",
  customerDisplayProtocol: "ESC_POS_DISPLAY",
  customerDisplayEncoding: "CP858",
  customerDisplayColumns: 20,
  customerDisplayDevicePath: "",
  customerDisplaySerialBaudRate: 9600,
  customerDisplayHost: "",
  customerDisplayPort: 9100,
  a4PrinterName: "",
  documentPrintRoutes: [
    {
      documentType: "TICKET",
      printerTarget: "TICKET_PRINTER",
      printerName: "",
      paperSize: "TICKET_80",
      orientation: "PORTRAIT",
      copies: 1,
      printAutomatically: true,
      showPrintDialog: false
    },
    {
      documentType: "INVOICE",
      printerTarget: "A4_PRINTER",
      printerName: "",
      paperSize: "A4",
      orientation: "PORTRAIT",
      copies: 1,
      printAutomatically: false,
      showPrintDialog: true
    },
    {
      documentType: "DELIVERY_NOTE",
      printerTarget: "A4_PRINTER",
      printerName: "",
      paperSize: "A4",
      orientation: "PORTRAIT",
      copies: 1,
      printAutomatically: false,
      showPrintDialog: true
    },
    {
      documentType: "REPORT",
      printerTarget: "A4_PRINTER",
      printerName: "",
      paperSize: "A4",
      orientation: "PORTRAIT",
      copies: 1,
      printAutomatically: false,
      showPrintDialog: true
    }
  ],
  defaultProductLabelProfileId: "ticket-58x40",
  productLabelProfiles: [{
    id: "ticket-58x40",
    name: "Ticket 58 x 40 mm",
    destination: "TICKET_PRINTER",
    printerName: "",
    widthMm: 58,
    heightMm: 40,
    orientation: "PORTRAIT",
    marginTopMm: 5,
    marginRightMm: 5,
    marginBottomMm: 5,
    marginLeftMm: 5,
    horizontalGapMm: 2,
    verticalGapMm: 2,
    copies: 1,
    showStoreName: true
  }]
};

let mainWindow;
let mainWindowDisplay;
let salesDocumentWindow;
const salesDocumentBootstraps = new Map();
let salesUtilityWindow;
let salesUtilityResult;
const salesUtilityBootstraps = new Map();
let trustedAppOrigin;
let desktopServer;
let saleControlOutbox;
let linkingStorage;
let backendConnection;
let runtimeBackendUrl;
let runtimeBindingId;
let connectionRecovery;
let workRecovery;
let startupReady = false;
const startupClockGate = createStartupClockGate({ app, dialog, appName,
  check: () => checkStartupClock({
    url: new URL('/api/v1/startup/time', runtimeBackendUrl || appUrl).toString(),
    request: (url, options) => connectionRecovery ? connectionRecovery.request(url, options) : fetch(url, options)
  })
});
const registerPrivilegedHandler = createPrivilegedIpcRegistrar({
  ipcMain,
  getTrustedOrigin: () => trustedAppOrigin
});
const registerIpc = (channel, handler, expectedWindow = () => mainWindow) =>
  registerPrivilegedHandler(channel, expectedWindow, handler);
const mainAndSalesDocument = () => [mainWindow, salesDocumentWindow];
const mainAndSalesUtility = () => [mainWindow, salesUtilityWindow];
const mainAndSalesWindows = () => [mainWindow, salesDocumentWindow, salesUtilityWindow];

function createWindow() {
  Menu.setApplicationMenu(null);

  const terminalScope = desktopAppConfig.key === "venta"
    ? displayTerminalScope(linkingStorage?.read()?.identity, runtimeBackendUrl || process.env.TPV_DESKTOP_BACKEND_URL)
    : undefined;
  const savedMode = desktopAppConfig.key === "venta"
    ? readDisplayMode(app.getPath("userData"), mainWindowMode, terminalScope)
    : mainWindowMode;
  const opensMaximized = savedMode === "MAXIMIZED" || savedMode === "WINDOWED";
  const normalBounds = desktopAppConfig.key === "venta"
    ? windowedBounds(screen.getPrimaryDisplay().workArea)
    : undefined;

  mainWindow = new BrowserWindow({
    icon: desktopAppIcon,
    title: appName,
    fullscreen: savedMode === "FULLSCREEN",
    frame: true,
    show: !opensMaximized,
    ...(normalBounds ? normalBounds : {}),
    autoHideMenuBar: true,
    backgroundColor: "#263033",
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });
  mainWindow.on("closed", () => { void customerDisplayController.close().catch(() => {}); });
  mainWindow.on("move", () => customerDisplayController.checkDisplays());

  mainWindowDisplay = desktopAppConfig.key === "venta"
    ? createWindowDisplay({ window: mainWindow, screen, userDataPath: app.getPath("userData"), fallbackMode: mainWindowMode, terminalScope })
    : undefined;

  if (opensMaximized) {
    mainWindow.once("ready-to-show", () => {
      if (!mainWindow || mainWindow.isDestroyed()) return;
      mainWindow.maximize();
      mainWindow.show();
    });
  }

  restrictNavigation(mainWindow, trustedAppOrigin);
  mainWindow.loadURL(appUrl);
}

function createSalesDocumentWindow(bootstrap) {
  if (salesDocumentWindow && !salesDocumentWindow.isDestroyed()) {
    if (salesDocumentWindow.isMinimized()) salesDocumentWindow.restore();
    salesDocumentWindow.focus();
    return { ok: true, focused: true };
  }
  if (!bootstrap?.session?.accessToken || !bootstrap?.terminalContext?.terminalCode) {
    return structuredError(
      "SALES_DOCUMENT_BOOTSTRAP_INVALID",
      "No se puede abrir la ventana documental sin una sesion y terminal validos"
    );
  }
  salesDocumentWindow = new BrowserWindow({
    icon: desktopAppIcon,
    title: `${appName} - Factura / Albaran`,
    fullscreen: false,
    frame: true,
    center: true,
    width: 1380,
    height: 860,
    minWidth: 1050,
    minHeight: 700,
    show: false,
    parent: mainWindow,
    modal: false,
    autoHideMenuBar: true,
    backgroundColor: "#e8edf3",
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });
  restrictNavigation(salesDocumentWindow, trustedAppOrigin);
  const salesDocumentWebContentsId = salesDocumentWindow.webContents.id;
  salesDocumentBootstraps.set(salesDocumentWebContentsId, structuredClone(bootstrap));
  const target = new URL(appUrl);
  target.searchParams.set("window", "sales-document");
  salesDocumentWindow.loadURL(target.toString());
  salesDocumentWindow.once("ready-to-show", () => {
    if (!salesDocumentWindow || salesDocumentWindow.isDestroyed()) return;
    salesDocumentWindow.maximize();
    salesDocumentWindow.show();
  });
  salesDocumentWindow.on("closed", () => {
    salesDocumentBootstraps.delete(salesDocumentWebContentsId);
    salesDocumentWindow = undefined;
  });
  return { ok: true, focused: false };
}

function hardwareConfigPath() {
  return path.join(app.getPath("userData"), "hardware-config.json");
}

function terminalIdentityPath() {
  return path.join(app.getPath("userData"), "server-terminal-identity.dpapi");
}

async function readTerminalIdentity() {
  if (linkingStorage) {
    try {
      const loaded = await backendConnection.load();
      return { ok: true, identity: loaded.identity || null,
        newInstallation: loaded.newInstallation === true,
        connectionUnavailable: loaded.connectionUnavailable,
        ...(loaded.displayContext ? { displayContext: loaded.displayContext } : {}) };
    }
    catch (error) { return structuredError("TERMINAL_IDENTITY_INVALID", error instanceof Error ? error.message : "No se pudo leer la identidad"); }
  }
  const target = terminalIdentityPath();
  if (!fs.existsSync(target)) {
    return { ok: true, identity: null };
  }
  if (!safeStorage.isEncryptionAvailable()) {
    return structuredError("SECURE_STORAGE_UNAVAILABLE", "El almacenamiento seguro de Windows no esta disponible");
  }
  try {
    const encrypted = fs.readFileSync(target);
    return { ok: true, identity: JSON.parse(safeStorage.decryptString(encrypted)) };
  } catch (error) {
    return structuredError("TERMINAL_IDENTITY_INVALID", error instanceof Error ? error.message : "No se pudo leer la identidad del terminal");
  }
}

function writeTerminalIdentity(identity) {
  if (!safeStorage.isEncryptionAvailable()) {
    return structuredError("SECURE_STORAGE_UNAVAILABLE", "El almacenamiento seguro de Windows no esta disponible");
  }
  if (!identity?.terminalId || !identity?.terminalCredential || !identity?.terminalCode || !identity?.storeName) {
    return structuredError("TERMINAL_IDENTITY_INVALID", "La identidad del terminal esta incompleta");
  }
  if (linkingStorage) {
    try {
      const existing = linkingStorage.read()?.identity;
      if (existing && existing.terminalId === identity.terminalId
          && existing.terminalCredential === identity.terminalCredential
          && existing.terminalCode === identity.terminalCode) return { ok: true };
      return structuredError("TERMINAL_IDENTITY_MANAGED", "La identidad del terminal se administra mediante backendConnection");
    } catch (error) {
      return structuredError("TERMINAL_IDENTITY_WRITE_FAILED", error instanceof Error ? error.message : "No se pudo guardar la identidad");
    }
  }
  const target = terminalIdentityPath();
  const temporary = `${target}.tmp`;
  try {
    fs.mkdirSync(path.dirname(target), { recursive: true });
    fs.writeFileSync(temporary, safeStorage.encryptString(JSON.stringify(identity)));
    // renameSync no reemplaza de forma fiable un destino existente en Windows.
    // copyFileSync sí permite rotar la credencial tras un nuevo aprovisionamiento.
    fs.copyFileSync(temporary, target);
    fs.rmSync(temporary, { force: true });
    return { ok: true };
  } catch (error) {
    try { fs.rmSync(temporary, { force: true }); } catch {}
    return structuredError("TERMINAL_IDENTITY_WRITE_FAILED", error instanceof Error ? error.message : "No se pudo guardar la identidad del terminal");
  }
}

async function saveBinaryFile(request) {
  if (!mainWindow) {
    return structuredError("WINDOW_UNAVAILABLE", "Ventana principal no disponible");
  }
  const result = await dialog.showSaveDialog(mainWindow, {
    defaultPath: request.defaultFileName,
    filters: request.filters || []
  });
  if (result.canceled || !result.filePath) {
    return { ok: true, canceled: true };
  }
  try {
    fs.writeFileSync(result.filePath, Buffer.from(request.bytes));
    return { ok: true, canceled: false, filePath: result.filePath };
  } catch (error) {
    return structuredError("FILE_WRITE_FAILED", error instanceof Error ? error.message : "No se pudo guardar el archivo");
  }
}

async function exportCurrentPagePdf(defaultFileName) {
  if (!mainWindow) {
    return structuredError("WINDOW_UNAVAILABLE", "Ventana principal no disponible");
  }
  const result = await dialog.showSaveDialog(mainWindow, {
    defaultPath: defaultFileName || "informe.pdf",
    filters: [{ name: "PDF", extensions: ["pdf"] }]
  });
  if (result.canceled || !result.filePath) {
    return { ok: true, canceled: true };
  }
  try {
    const contents = await mainWindow.webContents.printToPDF({
      printBackground: true,
      landscape: true,
      pageSize: "A4"
    });
    fs.writeFileSync(result.filePath, contents);
    return { ok: true, canceled: false, filePath: result.filePath };
  } catch (error) {
    return structuredError("PDF_EXPORT_FAILED", error instanceof Error ? error.message : "No se pudo generar el PDF");
  }
}

function printCurrentPage() {
  if (!mainWindow) {
    return Promise.resolve(structuredError("WINDOW_UNAVAILABLE", "Ventana principal no disponible"));
  }
  return new Promise((resolve) => {
    mainWindow.webContents.print({ silent: false, printBackground: true }, (success, reason) => {
      resolve(success ? { ok: true } : structuredError("PRINT_FAILED", reason || "No se pudo imprimir"));
    });
  });
}

function structuredError(code, message) {
  return { ok: false, code, message };
}

function normalizeHardwareConfig(config) {
  const nextConfig = { ...defaultHardwareConfig, ...config };
  nextConfig.customerDisplayMode = config?.customerDisplayMode === "LINE_DISPLAY" ? "LINE_DISPLAY" : "DIGITAL_SCREEN";
  nextConfig.customerDisplayConnection = config?.customerDisplayConnection === "NETWORK" ? "NETWORK" : "SERIAL";
  nextConfig.customerDisplayProtocol = config?.customerDisplayProtocol === "PLAIN_TEXT" ? "PLAIN_TEXT" : "ESC_POS_DISPLAY";
  nextConfig.customerDisplayEncoding = config?.customerDisplayEncoding === "ASCII" ? "ASCII" : "CP858";
  nextConfig.customerDisplayColumns = Math.min(80, Math.max(10, Math.trunc(Number(config?.customerDisplayColumns) || 20)));
  nextConfig.customerDisplayPort = Math.min(65535, Math.max(1, Math.trunc(Number(config?.customerDisplayPort) || 9100)));
  const customerDisplaySerialBaudRate = Number(config?.customerDisplaySerialBaudRate);
  nextConfig.customerDisplaySerialBaudRate = Number.isSafeInteger(customerDisplaySerialBaudRate) && customerDisplaySerialBaudRate > 0
    ? customerDisplaySerialBaudRate : 9600;
  delete nextConfig.scannerMinimumLength;
  delete nextConfig.scannerMaximumInterKeyMs;
  delete nextConfig.scannerMaximumDurationMs;
  if (config?.ticketPrinterMode === "ESCPOS") {
    nextConfig.ticketPrinterDriver = "ESCPOS_RAW";
    nextConfig.ticketPrinterConnection =
      config.escposConnectionType === "SERIAL" ? "SERIAL" : config.escposConnectionType === "NETWORK" ? "NETWORK" : "WINDOWS_PRINTER";
  } else if (config?.ticketPrinterMode === "WINDOWS_PRINTER") {
    nextConfig.ticketPrinterDriver = "WINDOWS_DRIVER";
    nextConfig.ticketPrinterConnection = "WINDOWS_PRINTER";
  }
  if (!nextConfig.cashDrawerConnection) {
    nextConfig.cashDrawerConnection = "PRINTER";
  }
  if (!Array.isArray(nextConfig.cashDrawerOpeningPaymentMethods)) {
    nextConfig.cashDrawerOpeningPaymentMethods = ["EFECTIVO"];
  }
  const configuredAdditionalFeedLines = Number(nextConfig.escposAdditionalFeedLines);
  nextConfig.escposAdditionalFeedLines = Number.isFinite(configuredAdditionalFeedLines)
    ? Math.min(12, Math.max(0, Math.trunc(configuredAdditionalFeedLines)))
    : 0;
  const configuredRoutes = Array.isArray(config?.documentPrintRoutes) ? config.documentPrintRoutes : [];
  nextConfig.documentPrintRoutes = defaultHardwareConfig.documentPrintRoutes.map((defaultRoute) => {
    const configuredRoute = configuredRoutes.find((route) => route.documentType === defaultRoute.documentType) || {};
    return {
      ...defaultRoute,
      ...configuredRoute,
      ...(defaultRoute.documentType === "TICKET" ? { printAutomatically: true } : {})
    };
  });
  const configuredLabelProfiles = Array.isArray(config?.productLabelProfiles)
    ? config.productLabelProfiles.filter((profile) => profile && typeof profile.id === "string")
    : [];
  nextConfig.productLabelProfiles = configuredLabelProfiles.length > 0
    ? configuredLabelProfiles.map((profile) => ({
        ...profile,
        ...normalizedProfile(profile),
        id: String(profile.id),
        name: String(profile.name || profile.id)
      }))
    : defaultHardwareConfig.productLabelProfiles;
  if (!nextConfig.productLabelProfiles.some((profile) => profile.id === nextConfig.defaultProductLabelProfileId)) {
    nextConfig.defaultProductLabelProfileId = nextConfig.productLabelProfiles[0].id;
  }
  return nextConfig;
}

async function exportTableReportPdf(report, defaultFileName) {
  if (!mainWindow) {
    return structuredError("WINDOW_UNAVAILABLE", "Ventana principal no disponible");
  }
  const result = await dialog.showSaveDialog(mainWindow, {
    defaultPath: defaultFileName || "informe.pdf",
    filters: [{ name: "PDF", extensions: ["pdf"] }]
  });
  if (result.canceled || !result.filePath) {
    return { ok: true, canceled: true };
  }
  const printWindow = new BrowserWindow({
    icon: desktopAppIcon,
    show: false,
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });
  try {
    await printWindow.loadURL(
      `data:text/html;charset=utf-8,${encodeURIComponent(renderTableReportHtml(report))}`
    );
    const contents = await printWindow.webContents.printToPDF({
      printBackground: true,
      landscape: false,
      pageSize: "A4",
      margins: { top: 0, right: 0, bottom: 0, left: 0 }
    });
    fs.writeFileSync(result.filePath, contents);
    return { ok: true, canceled: false, filePath: result.filePath };
  } catch (error) {
    return structuredError(
      "PDF_EXPORT_FAILED",
      error instanceof Error ? error.message : "No se pudo generar el PDF del informe"
    );
  } finally {
    printWindow.destroy();
  }
}

function createSalesUtilityWindow(bootstrap) {
  if (salesUtilityWindow && !salesUtilityWindow.isDestroyed()) {
    if (salesUtilityWindow.isMinimized()) salesUtilityWindow.restore();
    salesUtilityWindow.focus();
    return Promise.resolve(structuredError(
      "SALES_UTILITY_ALREADY_OPEN",
      "Ya existe una herramienta de venta abierta"
    ));
  }
  if (!mainWindow || mainWindow.isDestroyed()
      || !["INTERNAL_EAN", "PRODUCT_LABEL"].includes(bootstrap?.kind)
      || !bootstrap?.session?.accessToken
      || !bootstrap?.terminalContext?.terminalCode) {
    return Promise.resolve(structuredError(
      "SALES_UTILITY_BOOTSTRAP_INVALID",
      "No se puede abrir la herramienta sin una sesion y terminal validos"
    ));
  }
  const isLabel = bootstrap.kind === "PRODUCT_LABEL";
  salesUtilityResult = { ok: true, canceled: true };
  salesUtilityWindow = new BrowserWindow({
    icon: desktopAppIcon,
    title: `${appName} - ${isLabel ? "Imprimir etiqueta" : "Generador EAN"}`,
    width: isLabel ? 1280 : 1040,
    height: isLabel ? 880 : 780,
    minWidth: isLabel ? 1080 : 860,
    minHeight: isLabel ? 720 : 640,
    show: false,
    parent: mainWindow,
    modal: true,
    autoHideMenuBar: true,
    backgroundColor: "#e8edf3",
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });
  const contentsId = salesUtilityWindow.webContents.id;
  salesUtilityBootstraps.set(contentsId, {
    ...structuredClone(bootstrap),
    interfaceMode: bootstrap.interfaceMode === "TOUCH" ? "TOUCH" : "KEYBOARD",
  });
  restrictNavigation(salesUtilityWindow, trustedAppOrigin);
  const target = new URL(appUrl);
  target.searchParams.set("window", "sales-utility");
  salesUtilityWindow.loadURL(target.toString());
  salesUtilityWindow.once("ready-to-show", () => salesUtilityWindow?.show());
  return new Promise((resolve) => {
    salesUtilityWindow.on("closed", () => {
      salesUtilityBootstraps.delete(contentsId);
      const result = salesUtilityResult ?? { ok: true, canceled: true };
      salesUtilityResult = undefined;
      salesUtilityWindow = undefined;
      resolve(result);
    });
  });
}

function readHardwareConfig() {
  try {
    const raw = fs.readFileSync(hardwareConfigPath(), "utf8");
    return normalizeHardwareConfig(JSON.parse(raw));
  } catch {
    return defaultHardwareConfig;
  }
}

function writeHardwareConfig(config) {
  const nextConfig = normalizeHardwareConfig(config);
  fs.mkdirSync(path.dirname(hardwareConfigPath()), { recursive: true });
  fs.writeFileSync(hardwareConfigPath(), JSON.stringify(nextConfig, null, 2), "utf8");
  return nextConfig;
}

function escapeHtml(value) {
  return String(value)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#039;");
}

function formatMoney(value) {
  return Number(value || 0).toFixed(2);
}

function legacyRenderTicketHtml(ticket) {
  const lineRows = (ticket.lines || [])
    .map(
      (line) => `
        <tr>
          <td>${escapeHtml(line.name)}${(line.serialNumbers || []).map((serial) => `<div class="serial">S/N: ${escapeHtml(serial)}</div>`).join("")}</td>
          <td class="right">${escapeHtml(line.quantity)}</td>
          <td class="right">${formatMoney(line.price)}</td>
          <td class="right">${formatMoney(line.total)}</td>
        </tr>`
    )
    .join("");
  const paymentRows = (ticket.payments || [])
    .map(
      (payment) => `
        <div class="row">
          <span>${escapeHtml(payment.method)}</span>
          <strong>${formatMoney(payment.amount)}</strong>
        </div>`
    )
    .join("");

  return `<!doctype html>
<html>
<head>
  <meta charset="utf-8">
  <style>
    @page { margin: 4mm; size: 80mm auto; }
    body { width: 72mm; margin: 0; color: #000; font-family: Arial, sans-serif; font-size: 11px; }
    h1 { margin: 0 0 6px; text-align: center; font-size: 16px; }
    .meta { text-align: center; margin-bottom: 8px; }
    table { width: 100%; border-collapse: collapse; }
    th { border-bottom: 1px solid #000; text-align: left; }
    td { padding: 2px 0; }
    .serial { font-size: 10px; margin-top: 1px; }
    .right { text-align: right; }
    .separator { border-top: 1px dashed #000; margin: 8px 0; }
    .row { display: flex; justify-content: space-between; gap: 8px; }
    .total { font-size: 16px; font-weight: 800; }
  </style>
</head>
<body>
  <h1>${escapeHtml(ticket.storeName || "esPOS VENTA")}</h1>
  <div class="meta">
    <div>${escapeHtml(ticket.documentNumber || "")}</div>
    <div>Terminal ${escapeHtml(ticket.terminalCode || "")}</div>
    <div>${escapeHtml(ticket.issuedAt || "")}</div>
  </div>
  <table>
    <thead>
      <tr><th>Item</th><th class="right">Qty.</th><th class="right">Price</th><th class="right">Total</th></tr>
    </thead>
    <tbody>${lineRows}</tbody>
  </table>
  <div class="separator"></div>
  ${paymentRows}
  <div class="separator"></div>
  <div class="row total"><span>Total</span><strong>${formatMoney(ticket.total)}</strong></div>
</body>
</html>`;
}

async function loadCustomerDisplayState(state) {
  try {
    return await customerDisplayController.update(readHardwareConfig(), state);
  } catch (error) {
    return structuredError("CUSTOMER_DISPLAY_UNAVAILABLE", error instanceof Error ? error.message : "No se pudo actualizar el visor de cliente");
  }
}

function encodePowerShellCommand(command) {
  return Buffer.from(command, "utf16le").toString("base64");
}

function sendWindowsRawPrinterBuffer(printerName, buffer) {
  if (process.platform !== "win32") {
    return Promise.reject(new Error("Impresion RAW Windows solo disponible en Windows"));
  }

  const command = `
$printerName = $env:TPV_RAW_PRINTER_NAME
$encodedBuffer = [Console]::In.ReadToEnd()
$buffer = [Convert]::FromBase64String($encodedBuffer)
$source = @'
using System;
using System.Runtime.InteropServices;
public class TpvRawPrinter {
  [StructLayout(LayoutKind.Sequential, CharSet=CharSet.Ansi)] public class DOCINFOA { [MarshalAs(UnmanagedType.LPStr)] public string pDocName; [MarshalAs(UnmanagedType.LPStr)] public string pOutputFile; [MarshalAs(UnmanagedType.LPStr)] public string pDataType; }
  [DllImport("winspool.Drv", EntryPoint="OpenPrinterA", SetLastError=true, CharSet=CharSet.Ansi, ExactSpelling=true, CallingConvention=CallingConvention.StdCall)] public static extern bool OpenPrinter(string name, out IntPtr printer, IntPtr defaults);
  [DllImport("winspool.Drv", EntryPoint="ClosePrinter", SetLastError=true, ExactSpelling=true, CallingConvention=CallingConvention.StdCall)] public static extern bool ClosePrinter(IntPtr printer);
  [DllImport("winspool.Drv", EntryPoint="StartDocPrinterA", SetLastError=true, CharSet=CharSet.Ansi, ExactSpelling=true, CallingConvention=CallingConvention.StdCall)] public static extern bool StartDocPrinter(IntPtr printer, Int32 level, [In, MarshalAs(UnmanagedType.LPStruct)] DOCINFOA doc);
  [DllImport("winspool.Drv", EntryPoint="EndDocPrinter", SetLastError=true, ExactSpelling=true, CallingConvention=CallingConvention.StdCall)] public static extern bool EndDocPrinter(IntPtr printer);
  [DllImport("winspool.Drv", EntryPoint="StartPagePrinter", SetLastError=true, ExactSpelling=true, CallingConvention=CallingConvention.StdCall)] public static extern bool StartPagePrinter(IntPtr printer);
  [DllImport("winspool.Drv", EntryPoint="EndPagePrinter", SetLastError=true, ExactSpelling=true, CallingConvention=CallingConvention.StdCall)] public static extern bool EndPagePrinter(IntPtr printer);
  [DllImport("winspool.Drv", EntryPoint="WritePrinter", SetLastError=true, ExactSpelling=true, CallingConvention=CallingConvention.StdCall)] public static extern bool WritePrinter(IntPtr printer, byte[] bytes, Int32 count, out Int32 written);
  public static int Send(string printerName, byte[] bytes) {
    IntPtr printer;
    if (!OpenPrinter(printerName, out printer, IntPtr.Zero)) return -1;
    try {
      DOCINFOA doc = new DOCINFOA(); doc.pDocName = "TPV ERP RAW"; doc.pDataType = "RAW";
      if (!StartDocPrinter(printer, 1, doc)) return -2;
      try {
        if (!StartPagePrinter(printer)) return -3;
        try { int written; return WritePrinter(printer, bytes, bytes.Length, out written) ? written : -4; }
        finally { EndPagePrinter(printer); }
      } finally { EndDocPrinter(printer); }
    } finally { ClosePrinter(printer); }
  }
}
'@
Add-Type -TypeDefinition $source -ErrorAction Stop
$written = [TpvRawPrinter]::Send($printerName, $buffer)
if ($written -ne $buffer.Length) { throw "RAW_WRITE_FAILED:$written" }
`;

  return new Promise((resolve, reject) => {
    const child = execFile(
      "powershell.exe",
      ["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-EncodedCommand", encodePowerShellCommand(command)],
      {
        windowsHide: true,
        timeout: 8000,
        env: { ...process.env, TPV_RAW_PRINTER_NAME: printerName }
      },
      (error, stdout, stderr) => {
        if (error) {
          reject(new Error(stderr || stdout || error.message));
          return;
        }
        resolve();
      }
    );
    child.stdin.on("error", () => {});
    child.stdin.end(buffer.toString("base64"));
  });
}

async function openCashDrawerWithConfig(config) {
  const nextConfig = { ...readHardwareConfig(), ...config };
  if (nextConfig.cashDrawerConnection === "NONE") {
    throw new Error("Cajon no configurado");
  }
  if (nextConfig.cashDrawerConnection === "PRINTER") {
    await sendTicketPrinterRawBuffer(nextConfig, buildCashDrawerBuffer());
    return;
  }
  await sendDrawerRawBuffer(nextConfig, buildCashDrawerBuffer());
}

async function sendTicketPrinterRawBuffer(config, buffer) {
  if (config.ticketPrinterConnection === "WINDOWS_PRINTER") {
    if (!config.ticketPrinterName) {
      throw new Error("Impresora no configurada");
    }
    await sendWindowsRawPrinterBuffer(config.ticketPrinterName, buffer);
    return;
  }
  await sendEscposBuffer(
    {
      escposConnectionType: config.ticketPrinterConnection,
      escposDevicePath: config.escposDevicePath,
      escposSerialBaudRate: config.escposSerialBaudRate,
      escposHost: config.escposHost,
      escposPort: config.escposPort
    },
    buffer
  );
}

async function sendDrawerRawBuffer(config, buffer) {
  await sendEscposBuffer(
    {
      escposConnectionType: config.cashDrawerConnection,
      escposDevicePath: config.cashDrawerDevicePath,
      escposSerialBaudRate: config.cashDrawerSerialBaudRate,
      escposHost: config.cashDrawerHost,
      escposPort: config.cashDrawerPort
    },
    buffer
  );
}

function listCustomerDisplays() {
  const primaryDisplay = screen.getPrimaryDisplay();
  const operatorDisplay = mainWindow && !mainWindow.isDestroyed()
    ? screen.getDisplayMatching(mainWindow.getBounds()) : primaryDisplay;
  return screen.getAllDisplays().map((display, index) => ({
    id: String(display.id),
    label: `Pantalla ${index + 1} (${display.size.width}x${display.size.height})`,
    width: display.size.width,
    height: display.size.height,
    primary: display.id === primaryDisplay.id,
    operator: display.id === operatorDisplay.id
  }));
}

function openCustomerDisplay(config, state) {
  return customerDisplayController.open(normalizeHardwareConfig(config), state);
}

async function printTicket(ticket, config) {
  const nextConfig = normalizeHardwareConfig({ ...readHardwareConfig(), ...config });
  const route = resolveTicketPrintRoute(nextConfig);
  const printerName = route.printerName;
  const routedConfig = withTicketPrinterRoute(nextConfig, route);

  if (nextConfig.ticketPrinterDriver === "ESCPOS_RAW") {
    let logoRaster;
    let documentRaster;
    let qrRaster;
    if (typeof ticket?.documentRaster === "string" && ticket.documentRaster.startsWith("data:image/")) {
      const source = nativeImage.createFromDataURL(ticket.documentRaster);
      if (!source.isEmpty()) {
        const sourceSize = source.getSize();
        const scale = Math.min(1, 576 / sourceSize.width);
        const width = Math.max(1, Math.round(sourceSize.width * scale));
        const height = Math.max(1, Math.round(sourceSize.height * scale));
        const resized = scale < 1 ? source.resize({ width, height, quality: "best" }) : source;
        const size = resized.getSize();
        documentRaster = { width: size.width, height: size.height, bgra: resized.toBitmap() };
      }
    } else if (typeof ticket?.logo === "string" && ticket.logo.startsWith("data:image/")) {
      const source = nativeImage.createFromDataURL(ticket.logo);
      if (!source.isEmpty()) {
        const sourceSize = source.getSize();
        const scale = Math.min(1, 384 / sourceSize.width, 192 / sourceSize.height);
        const width = Math.max(1, Math.round(sourceSize.width * scale));
        const height = Math.max(1, Math.round(sourceSize.height * scale));
        const resized = source.resize({ width, height, quality: "best" });
        const size = resized.getSize();
        logoRaster = { width: size.width, height: size.height, bgra: resized.toBitmap() };
      }
    }
    if (typeof ticket?.qrImage === "string" && ticket.qrImage.startsWith("data:image/")) {
      const source = nativeImage.createFromDataURL(ticket.qrImage);
      if (!source.isEmpty()) {
        const sourceSize = source.getSize();
        const scale = Math.min(1, 280 / sourceSize.width, 280 / sourceSize.height);
        const width = Math.max(1, Math.round(sourceSize.width * scale));
        const height = Math.max(1, Math.round(sourceSize.height * scale));
        const resized = scale < 1 ? source.resize({ width, height, quality: "best" }) : source;
        const size = resized.getSize();
        qrRaster = { width: size.width, height: size.height, bgra: resized.toBitmap() };
      }
    }
    if (ticket?.requireRenderedDocument && !documentRaster) {
      return structuredError("PRINT_FAILED", "El raster Jasper del documento es obligatorio");
    }
    const shouldOpenDrawer = shouldOpenCashDrawerForTicket(nextConfig, ticket);
    return executeEscposTicketPrint({
      sendBuffer: (buffer) => sendTicketPrinterRawBuffer(routedConfig, buffer),
      ticketBuffer: documentRaster
        ? buildRasterDocumentBuffer(documentRaster, nextConfig.escposAdditionalFeedLines)
        : buildTicketBuffer({ ...ticket, logoRaster, qrRaster }, nextConfig.escposAdditionalFeedLines),
      drawerBuffer: shouldOpenDrawer && nextConfig.cashDrawerConnection === "PRINTER"
        ? buildCashDrawerBuffer()
        : undefined,
      copies: route.copies,
      openExternalDrawer: resolveExternalDrawerAction(
        shouldOpenDrawer,
        nextConfig.cashDrawerConnection,
        () => openCashDrawerWithConfig(routedConfig)
      ),
      structuredError
    });
  }

  if (!printerName) {
    return structuredError("PRINTER_NOT_CONFIGURED", "Impresora no configurada");
  }

  // Microsoft Print to PDF uses the interactive PORTPROMPT port and cannot
  // complete Electron's silent webContents.print flow. Reuse the ticket PDF
  // exporter so the operator can choose the destination file explicitly.
  if (isMicrosoftPrintToPdf(printerName)) {
    return exportTicketPdf(ticket, renderedPdfDefaultFileName(ticket));
  }

  let jasperPdf;
  try {
    jasperPdf = renderedPdfBuffer(ticket);
  } catch (error) {
    return structuredError(
      "PRINT_FAILED",
      error instanceof Error ? error.message : "El PDF Jasper del ticket no es valido"
    );
  }
  if (ticket?.requireRenderedDocument && !jasperPdf) {
    return structuredError("PRINT_FAILED", "El PDF Jasper del documento es obligatorio");
  }

  const printWindow = new BrowserWindow({
    icon: desktopAppIcon,
    show: false,
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });

  try {
    await printWindow.loadURL(jasperPdf
      ? renderedPdfDataUrl(ticket)
      : `data:text/html;charset=utf-8,${encodeURIComponent(renderTicketHtml(ticket))}`);
    return executeWindowsTicketPrint({
      webContents: printWindow.webContents,
      printerName,
      copies: route.copies,
      openDrawer: shouldOpenCashDrawerForTicket(nextConfig, ticket)
          && nextConfig.cashDrawerConnection !== "NONE"
        ? () => openCashDrawerWithConfig(routedConfig)
        : undefined,
      structuredError
    });
  } catch (error) {
    return structuredError("PRINT_FAILED", error instanceof Error ? error.message : "Error de impresion");
  } finally {
    printWindow.destroy();
  }
}

async function exportTicketPdf(ticket, defaultFileName) {
  if (!mainWindow) {
    return structuredError("WINDOW_UNAVAILABLE", "Ventana principal no disponible");
  }
  const result = await dialog.showSaveDialog(mainWindow, {
    defaultPath: defaultFileName || "ticket.pdf",
    filters: [{ name: "PDF", extensions: ["pdf"] }]
  });
  if (result.canceled || !result.filePath) {
    return { ok: true, canceled: true };
  }
  try {
    const jasperPdf = renderedPdfBuffer(ticket);
    if (jasperPdf) {
      fs.writeFileSync(result.filePath, jasperPdf);
      return { ok: true, canceled: false, filePath: result.filePath };
    }
    if (ticket?.requireRenderedDocument) {
      return structuredError("PDF_EXPORT_FAILED", "El PDF Jasper del documento es obligatorio");
    }
  } catch (error) {
    return structuredError(
      "PDF_EXPORT_FAILED",
      error instanceof Error ? error.message : "El PDF Jasper del ticket no es valido"
    );
  }
  const printWindow = new BrowserWindow({
    icon: desktopAppIcon,
    show: false,
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });
  try {
    await printWindow.loadURL(
      `data:text/html;charset=utf-8,${encodeURIComponent(renderTicketHtml(ticket))}`
    );
    const contents = await printWindow.webContents.printToPDF({
      printBackground: true,
      landscape: false,
      pageSize: "A4"
    });
    fs.writeFileSync(result.filePath, contents);
    return { ok: true, canceled: false, filePath: result.filePath };
  } catch (error) {
    return structuredError(
      "PDF_EXPORT_FAILED",
      error instanceof Error ? error.message : "No se pudo generar el PDF del ticket"
    );
  } finally {
    printWindow.destroy();
  }
}

async function exportA4DocumentPdf(document, defaultFileName) {
  if (!mainWindow) {
    return structuredError("WINDOW_UNAVAILABLE", "Ventana principal no disponible");
  }
  const result = await dialog.showSaveDialog(mainWindow, {
    defaultPath: defaultFileName || "documento.pdf",
    filters: [{ name: "PDF", extensions: ["pdf"] }]
  });
  if (result.canceled || !result.filePath) {
    return { ok: true, canceled: true };
  }
  let jasperPdf;
  try {
    jasperPdf = renderedPdfBuffer(document);
    if (jasperPdf) {
      fs.writeFileSync(result.filePath, jasperPdf);
      return { ok: true, canceled: false, filePath: result.filePath };
    }
    if (document?.requireRenderedDocument) {
      return structuredError("PDF_EXPORT_FAILED", "El PDF Jasper del documento es obligatorio");
    }
  } catch (error) {
    return structuredError(
      "PDF_EXPORT_FAILED",
      error instanceof Error ? error.message : "El PDF Jasper no es valido"
    );
  }
  const printWindow = new BrowserWindow({
    icon: desktopAppIcon,
    show: false,
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });
  try {
    await printWindow.loadURL(
      `data:text/html;charset=utf-8,${encodeURIComponent(renderA4DocumentHtml(document))}`
    );
    const contents = await printWindow.webContents.printToPDF({
      printBackground: true,
      landscape: false,
      pageSize: "A4"
    });
    fs.writeFileSync(result.filePath, contents);
    return { ok: true, canceled: false, filePath: result.filePath };
  } catch (error) {
    return structuredError(
      "PDF_EXPORT_FAILED",
      error instanceof Error ? error.message : "No se pudo generar el PDF del documento"
    );
  } finally {
    printWindow.destroy();
  }
}

async function printA4Document(document, config) {
  const nextConfig = normalizeHardwareConfig({ ...readHardwareConfig(), ...config });
  const route = (nextConfig.documentPrintRoutes || []).find((item) => item.documentType === document.documentType);
  const printerName =
    route?.printerName || (route?.printerTarget === "TICKET_PRINTER" ? nextConfig.ticketPrinterName : nextConfig.a4PrinterName);
  const showPrintDialog = Boolean(route?.showPrintDialog);
  if (!printerName && !showPrintDialog) {
    return structuredError("PRINTER_NOT_CONFIGURED", "Impresora A4 no configurada");
  }

  let jasperPdf;
  try {
    jasperPdf = renderedPdfBuffer(document);
  } catch (error) {
    return structuredError(
      "PRINT_FAILED",
      error instanceof Error ? error.message : "El PDF Jasper no es valido"
    );
  }
  if (document?.requireRenderedDocument && !jasperPdf) {
    return structuredError("PRINT_FAILED", "El PDF Jasper del documento es obligatorio");
  }

  if (jasperPdf && isMicrosoftPrintToPdf(printerName)) {
    if (!mainWindow) {
      return structuredError("WINDOW_UNAVAILABLE", "Ventana principal no disponible");
    }
    const result = await dialog.showSaveDialog(mainWindow, {
      defaultPath: renderedPdfDefaultFileName(document),
      filters: [{ name: "PDF", extensions: ["pdf"] }]
    });
    if (result.canceled || !result.filePath) {
      return { ok: true, canceled: true };
    }
    try {
      fs.writeFileSync(result.filePath, jasperPdf);
      return { ok: true, canceled: false, filePath: result.filePath };
    } catch (error) {
      return structuredError(
        "PDF_EXPORT_FAILED",
        error instanceof Error ? error.message : "No se pudo guardar el PDF del documento"
      );
    }
  }

  const printWindow = new BrowserWindow({
    icon: desktopAppIcon,
    show: false,
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });

  try {
    const jasperPdfUrl = jasperPdf ? renderedPdfDataUrl(document) : null;
    await printWindow.loadURL(jasperPdfUrl
      || `data:text/html;charset=utf-8,${encodeURIComponent(renderA4DocumentHtml(document))}`);
    await new Promise((resolve, reject) => {
      const printOptions = {
        silent: !showPrintDialog,
        printBackground: true,
        landscape: route?.orientation === "LANDSCAPE",
        copies: Math.max(1, Number(route?.copies) || 1)
      };
      if (printerName) {
        printOptions.deviceName = printerName;
      }
      printWindow.webContents.print(printOptions, (success, failureReason) => {
        if (success) {
          resolve();
          return;
        }
        reject(new Error(failureReason || "PRINT_FAILED"));
      });
    });
    return { ok: true };
  } catch (error) {
    return structuredError("PRINT_FAILED", error instanceof Error ? error.message : "Error de impresion A4");
  } finally {
    printWindow.destroy();
  }
}

function productLabelPrinterName(profile, config) {
  if (profile.printerName) return profile.printerName;
  if (profile.destination === "TICKET_PRINTER") return config.ticketPrinterName;
  if (profile.destination === "A4") return config.a4PrinterName;
  return "";
}

async function printProductLabel(request, config) {
  const nextConfig = normalizeHardwareConfig({ ...readHardwareConfig(), ...config });
  const profile = normalizedProfile(request?.profile);
  const printerName = productLabelPrinterName(profile, nextConfig);
  if (!printerName) {
    return structuredError("PRINTER_NOT_CONFIGURED", "Impresora de etiquetas no configurada");
  }
  const printWindow = new BrowserWindow({
    icon: desktopAppIcon,
    show: false,
    webPreferences: { contextIsolation: true, nodeIntegration: false, sandbox: true }
  });
  try {
    await printWindow.loadURL(
      `data:text/html;charset=utf-8,${encodeURIComponent(renderProductLabelHtml({ ...request, profile }))}`
    );
    await new Promise((resolve, reject) => {
      const options = {
        silent: true,
        printBackground: true,
        deviceName: printerName,
        landscape: profile.orientation === "LANDSCAPE",
        margins: { marginType: "none" },
        pageSize: profile.destination === "A4"
          ? "A4"
          : { width: Math.round(profile.widthMm * 1000), height: Math.round(profile.heightMm * 1000) }
      };
      printWindow.webContents.print(options, (success, failureReason) => {
        if (success) resolve();
        else reject(new Error(failureReason || "PRINT_FAILED"));
      });
    });
    return { ok: true };
  } catch (error) {
    const invalidRequest = error instanceof Error && error.message.startsWith("PRODUCT_LABEL_");
    return structuredError(
      invalidRequest ? "INVALID_PRINT_REQUEST" : "PRINT_FAILED",
      error instanceof Error ? error.message : "No se pudo imprimir la etiqueta"
    );
  } finally {
    printWindow.destroy();
  }
}

async function exportProductLabelPdf(request, defaultFileName) {
  if (!mainWindow) {
    return structuredError("WINDOW_UNAVAILABLE", "Ventana principal no disponible");
  }
  const result = await dialog.showSaveDialog(mainWindow, {
    defaultPath: defaultFileName || "etiqueta-producto.pdf",
    filters: [{ name: "PDF", extensions: ["pdf"] }]
  });
  if (result.canceled || !result.filePath) {
    return { ok: true, canceled: true };
  }
  const profile = normalizedProfile(request?.profile);
  const printWindow = new BrowserWindow({
    icon: desktopAppIcon,
    show: false,
    webPreferences: { contextIsolation: true, nodeIntegration: false, sandbox: true }
  });
  try {
    await printWindow.loadURL(
      `data:text/html;charset=utf-8,${encodeURIComponent(renderProductLabelHtml({ ...request, profile }))}`
    );
    const contents = await printWindow.webContents.printToPDF({
      printBackground: true,
      landscape: profile.orientation === "LANDSCAPE",
      pageSize: profile.destination === "A4"
        ? "A4"
        : { width: Math.round(profile.widthMm * 1000), height: Math.round(profile.heightMm * 1000) },
      margins: { top: 0, right: 0, bottom: 0, left: 0 }
    });
    fs.writeFileSync(result.filePath, contents);
    return { ok: true, canceled: false, filePath: result.filePath };
  } catch (error) {
    const invalidRequest = error instanceof Error && error.message.startsWith("PRODUCT_LABEL_");
    return structuredError(
      invalidRequest ? "INVALID_PRINT_REQUEST" : "PDF_EXPORT_FAILED",
      error instanceof Error ? error.message : "No se pudo generar el PDF de etiquetas"
    );
  } finally {
    printWindow.destroy();
  }
}

registerIpc("tpv:display:load", () => mainWindowDisplay?.load() ??
  structuredError("DISPLAY_UNAVAILABLE", "El modo de ventana no está disponible"));
registerIpc("tpv:display:set-mode", (_event, mode) => mainWindowDisplay?.setMode(mode) ??
  structuredError("DISPLAY_UNAVAILABLE", "El modo de ventana no está disponible"));
registerIpc("tpv:close-application", () => {
  app.quit();
});
registerIpc("tpv:connection-recovery:status", () => connectionRecovery?.status() || { ok: true, state: "CONNECTED" });
registerIpc("tpv:connection-recovery:retry", () => connectionRecovery?.retry() || { ok: true, state: "CONNECTED" });
const workRecoveryCall = (action) => {
  try {
    if (!workRecovery) throw new Error("WORK_RECOVERY_UNAVAILABLE");
    return { ok: true, ...action(workRecovery) };
  } catch {
    return structuredError("WORK_RECOVERY_FAILED", "No se pudo guardar o recuperar el trabajo de este terminal");
  }
};
registerIpc("tpv:work-recovery:load", () => workRecoveryCall(store => ({ value: store.load() })));
registerIpc("tpv:work-recovery:save", (_event, value) => workRecoveryCall(store => { store.save(value); return {}; }));
registerIpc("tpv:work-recovery:clear", () => workRecoveryCall(store => { store.clear(); return {}; }));

registerIpc("tpv:terminal-identity:load", () => readTerminalIdentity());
registerIpc("tpv:server-transfer:origin", async (_event, request) => {
  try {
    if (process.platform !== "win32" || desktopAppConfig.key !== "gestion")
      return structuredError("TRANSFER_ORIGIN_LOCAL_ONLY", "Traslado disponible solo en el servidor local");
    const identity = await readTerminalIdentity();
    if (!identity.ok || identity.identity?.terminalCode !== "001")
      return structuredError("TRANSFER_ORIGIN_SERVER_ONLY", "Solo el servidor 001 puede iniciar el traslado");
    if (!validOriginRequest(request))
      return structuredError("TRANSFER_ORIGIN_INVALID", "Solicitud de traslado no válida");
    const endpoint = installedLocalEndpoint();
    if (!endpoint) return structuredError("TRANSFER_ORIGIN_UNAVAILABLE", "Servicio local de traslado no disponible");
    const suffix = request.action === "status" ? "/status"
      : request.action === "prepare" ? "/prepare" : `/${request.transferId}/${request.action}`;
    const body = request.action === "prepare"
      ? { adminPassword: request.adminPassword, destinationPublicKey: request.destinationPublicKey,
        destinationProof: request.destinationProof }
      : request.action === "status" ? undefined : { adminPassword: request.adminPassword };
    const response = await fetch(`${endpoint}/api/v1/server-transfer${suffix}`, {
      method: body ? "POST" : "GET",
      headers: { Authorization: `Bearer ${request.token}`, ...(body ? { "Content-Type": "application/json" } : {}) },
      ...(body ? { body: JSON.stringify(body) } : {}),
      signal: AbortSignal.timeout(request.action === "seal" ? 1800000 : 30000)
    });
    if (!response.ok) return structuredError("TRANSFER_ORIGIN_REJECTED", "El servidor rechazó la operación de traslado");
    const valueText = await response.text();
    if (valueText.length > 16384) return structuredError("TRANSFER_ORIGIN_INVALID_RESPONSE", "Respuesta de traslado no válida");
    const value = JSON.parse(valueText);
    if (!value || !["NONE", "PREPARED", "FROZEN", "SEALED", "RECEIVED", "ACTIVE", "ACTIVATED", "CANCELLED"].includes(value.state)
        || (value.transferId !== null && (typeof value.transferId !== "string" || value.transferId.length > 128)))
      return structuredError("TRANSFER_ORIGIN_INVALID_RESPONSE", "Respuesta de traslado no válida");
    return { ok: true, status: {
      transferId: value.transferId,
      state: value.state,
      destinationKeyFingerprint: typeof value.destinationKeyFingerprint === "string"
        ? value.destinationKeyFingerprint.slice(0, 256) : null,
      backupSha256: typeof value.backupSha256 === "string" ? value.backupSha256.slice(0, 256) : null
    } };
  } catch { return structuredError("TRANSFER_ORIGIN_FAILED", "No se pudo completar la operación de traslado"); }
});
registerIpc("tpv:backups:open-directory", async (_event, token) => {
  try {
    if (process.platform !== "win32" || desktopAppConfig.key !== "gestion")
      return structuredError("BACKUP_FOLDER_LOCAL_ONLY", "La carpeta solo se abre en el servidor local");
    const endpoint = installedLocalEndpoint();
    if (!endpoint) return structuredError("BACKUP_FOLDER_LOCAL_ONLY", "No hay servidor local instalado");
    const identity = await readTerminalIdentity();
    if (!identity.ok || identity.identity?.terminalCode !== "001")
      return structuredError("BACKUP_FOLDER_SERVER_ONLY", "Solo el servidor 001 puede abrir la carpeta");
    if (typeof token !== "string" || !token || token.length > 8192)
      return structuredError("BACKUP_FOLDER_UNAUTHORIZED", "Sesión no válida");
    const response = await fetch(`${endpoint}/api/v1/backups/configuration`, {
      headers: { Authorization: `Bearer ${token}` }, signal: AbortSignal.timeout(8000)
    });
    if (!response.ok) return structuredError("BACKUP_FOLDER_UNAUTHORIZED", "No se puede consultar la configuración");
    const config = await response.json();
    if (!config?.configured || !isSafeBackupDirectory(config.directory))
      return structuredError("BACKUP_FOLDER_UNAVAILABLE", "Carpeta no disponible");
    const result = await shell.openPath(config.directory);
    return result ? structuredError("BACKUP_FOLDER_OPEN_FAILED", "No se pudo abrir la carpeta") : { ok: true };
  } catch { return structuredError("BACKUP_FOLDER_OPEN_FAILED", "No se pudo abrir la carpeta"); }
});
registerIpc("tpv:server-transfer:maintenance", async (_event, request) => {
  if (process.platform !== "win32" || desktopAppConfig.key !== "gestion"
      || !request
      || typeof request !== "object" || Array.isArray(request)
      || Object.keys(request).length !== 1
      || !SERVER_TRANSFER_MAINTENANCE_ACTIONS.has(request.action)) {
    return structuredError("TRANSFER_MAINTENANCE_DENIED", "Mantenimiento no autorizado");
  }
  const script = installedMaintenanceScript();
  if (!installedLocalEndpoint() || !script)
    return structuredError("TRANSFER_MAINTENANCE_UNAVAILABLE", "Herramienta de mantenimiento no instalada");
  try {
    await new Promise((resolve, reject) => {
      const process = spawn("powershell.exe", ["-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script,
        "-Action", request.action], { detached: true, stdio: "ignore", windowsHide: false });
      process.once("error", reject);
      process.once("spawn", () => { process.unref(); resolve(); });
    });
    return { ok: true, started: true };
  } catch { return structuredError("TRANSFER_MAINTENANCE_START_FAILED", "No se pudo iniciar el mantenimiento"); }
});
registerIpc("tpv:server-transfer:read-status", () => {
  if (process.platform !== "win32" || desktopAppConfig.key !== "gestion" || !installedLocalEndpoint()
      || !installedMaintenanceScript()
      || !/^[a-z]:\\ProgramData\\?$/i.test(process.env.ProgramData || "")) {
    return structuredError("TRANSFER_STATUS_DENIED", "Estado no disponible");
  }
  const directory = path.join(process.env.ProgramData, "TPV ERP", "transfer", "public");
  const statusFile = path.join(directory, "status.json");
  if (!fs.existsSync(statusFile)) return { ok: true, state: "NONE" };
  try {
    if (!nonLinkedFile(statusFile, process.env.ProgramData) || fs.statSync(statusFile).size > 32768)
      return structuredError("TRANSFER_STATUS_INVALID", "Estado local no válido");
    const value = JSON.parse(fs.readFileSync(statusFile, "utf8"));
    if (!value || typeof value !== "object"
        || !["NONE", "DESTINATION_READY", "VALIDATING", "DATABASE_RESTORED", "RECEIVED", "ACTIVATING", "ACTIVE",
          "ACTIVE_SERVICE_UNREADY", "CANCELLED"].includes(value.state))
      return structuredError("TRANSFER_STATUS_INVALID", "Estado local no válido");
    const result = { ok: true, state: value.state };
    for (const key of ["transferId", "destinationKeyFingerprint", "destinationPublicKey", "destinationProof", "releaseId", "checkedAt"]) {
      if (typeof value[key] === "string" && value[key].length <= 8192) result[key] = value[key];
    }
    return result;
  } catch { return structuredError("TRANSFER_STATUS_INVALID", "Estado local no válido"); }
});
registerIpc("tpv:disaster-recovery:maintenance", async (_event, request) => {
  if (process.platform !== "win32" || desktopAppConfig.key !== "gestion"
      || !request || typeof request !== "object" || Array.isArray(request)
      || Object.keys(request).length !== 1 || !DISASTER_RECOVERY_ACTIONS.has(request.action))
    return structuredError("RECOVERY_MAINTENANCE_DENIED", "Recuperación no autorizada");
  const script = installedDisasterRecoveryScript();
  if (!installedLocalEndpoint() || !script)
    return structuredError("RECOVERY_MAINTENANCE_UNAVAILABLE", "Herramienta de recuperación no instalada");
  try {
    await new Promise((resolve, reject) => {
      const process = spawn("powershell.exe", ["-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script,
        "-Action", request.action], { detached: false, stdio: "ignore", windowsHide: false });
      process.once("error", reject);
      process.once("spawn", () => { process.unref(); resolve(); });
    });
    return { ok: true, started: true };
  } catch { return structuredError("RECOVERY_MAINTENANCE_START_FAILED", "No se pudo iniciar la recuperación"); }
});
registerIpc("tpv:disaster-recovery:read-status", () => {
  if (process.platform !== "win32" || desktopAppConfig.key !== "gestion"
      || !installedLocalEndpoint() || !installedDisasterRecoveryScript())
    return structuredError("RECOVERY_STATUS_DENIED", "Estado de recuperación no disponible");
  const statusFile = publicStatusPath();
  if (!statusFile) return structuredError("RECOVERY_STATUS_DENIED", "Estado de recuperación no disponible");
  if (!fs.existsSync(statusFile)) return { ok: true, state: "NONE" };
  try {
    if (!nonLinkedFile(statusFile, process.env.ProgramData) || fs.statSync(statusFile).size > 32768)
      return structuredError("RECOVERY_STATUS_INVALID", "Estado de recuperación no válido");
    const status = sanitizeStatus(JSON.parse(fs.readFileSync(statusFile, "utf8")));
    return status ? { ok: true, ...status } : structuredError("RECOVERY_STATUS_INVALID", "Estado de recuperación no válido");
  } catch { return structuredError("RECOVERY_STATUS_INVALID", "Estado de recuperación no válido"); }
});
registerIpc("tpv:server-transfer:open-request", async () => {
  if (process.platform !== "win32" || desktopAppConfig.key !== "gestion" || !installedLocalEndpoint())
    return structuredError("TRANSFER_REQUEST_DENIED", "Solicitud no disponible");
  const identity = await readTerminalIdentity();
  if (!identity.ok || identity.identity?.terminalCode !== "001")
    return structuredError("TRANSFER_REQUEST_DENIED", "Solo el servidor 001 puede importar solicitudes");
  const picked = await dialog.showOpenDialog(mainWindow, {
    title: "Seleccionar solicitud del servidor destino", properties: ["openFile"],
    filters: [{ name: "Solicitud de traslado", extensions: ["json"] }]
  });
  if (picked.canceled || picked.filePaths.length !== 1) return { ok: false, canceled: true, code: "CANCELLED" };
  const file = picked.filePaths[0];
  try {
    if (path.basename(file).toLowerCase() !== "destination-request.json"
        || !nonLinkedFile(file, path.parse(file).root) || fs.statSync(file).size > 32768)
      return structuredError("TRANSFER_REQUEST_INVALID", "Solicitud no válida");
    const request = JSON.parse(fs.readFileSync(file, "utf8"));
    if (request?.state !== "DESTINATION_READY"
        || typeof request.destinationPublicKey !== "string" || request.destinationPublicKey.length > 2048
        || typeof request.destinationProof !== "string" || request.destinationProof.length > 2048)
      return structuredError("TRANSFER_REQUEST_INVALID", "Solicitud no válida");
    return { ok: true, destinationPublicKey: request.destinationPublicKey, destinationProof: request.destinationProof };
  } catch { return structuredError("TRANSFER_REQUEST_INVALID", "Solicitud no válida"); }
});
const controlStorageCall = (action) => {
  try {
    if (!saleControlOutbox) throw new Error("CONTROL_STORAGE_UNAVAILABLE");
    return { ok: true, ...action(saleControlOutbox) };
  } catch (error) {
    const code = String(error?.message || "");
    return { ok: false, code: /^CONTROL_[A-Z_]+$/.test(code) ? code : "CONTROL_STORAGE_FAILED" };
  }
};
registerIpc("tpv:sale-control:list", (_event, context) =>
  controlStorageCall(store => ({ events: store.list(context) })));
registerIpc("tpv:sale-control:put", (_event, value) =>
  controlStorageCall(store => { store.put(value); return {}; }));
registerIpc("tpv:sale-control:remove", (_event, context, id) =>
  controlStorageCall(store => { store.remove(context, id); return {}; }));
registerIpc("tpv:terminal-identity:save", (_event, identity) => writeTerminalIdentity(identity));
const connectionCall = async (method, ...args) => {
  try {
    if (!backendConnection) throw new Error("Vinculación no disponible");
    return { ok: true, ...await backendConnection[method](...args) };
  } catch (error) {
    return structuredError(error?.code || "BACKEND_CONNECTION_FAILED", error instanceof Error ? error.message : "Error de conexión");
  }
};
for (const method of ["load", "discover", "refreshLink", "cancelLink", "restart"]) {
  registerIpc(`tpv:backend-connection:${method}`, () => connectionCall(method));
}
for (const method of ["probe", "requestLink", "saveAddress"]) {
  registerIpc(`tpv:backend-connection:${method}`, (_event, input) => connectionCall(method, input));
}
registerIpc("tpv:reports:save-file", (_event, request) => saveBinaryFile(request), mainAndSalesWindows);
registerIpc("tpv:reports:prepare-pdf", (_event, request) => exportPreview.preparePdf(request), mainAndSalesWindows);
registerIpc("tpv:reports:print-export", (_event, request) => exportPreview.printExport(request), mainAndSalesWindows);
registerIpc("tpv:reports:export-pdf", (_event, defaultFileName) => exportCurrentPagePdf(defaultFileName));
registerIpc("tpv:reports:export-table-pdf", (_event, report, defaultFileName) =>
  exportTableReportPdf(report, defaultFileName));
registerIpc("tpv:reports:print", () => printCurrentPage());

registerIpc("tpv:hardware:list-printers", async () => {
  if (!mainWindow) {
    return structuredError("HARDWARE_UNAVAILABLE", "Ventana principal no disponible");
  }

  try {
    const printers = await mainWindow.webContents.getPrintersAsync();
    return {
      ok: true,
      printers: printers.map((printer) => ({
        name: printer.name,
        displayName: printer.displayName || printer.name,
        isDefault: Boolean(printer.isDefault)
      }))
    };
  } catch (error) {
    return structuredError("HARDWARE_UNAVAILABLE", error instanceof Error ? error.message : "No se pueden listar impresoras");
  }
});

registerIpc("tpv:hardware:get-ticket-printer-health", async () => {
  const config = normalizeHardwareConfig(readHardwareConfig());
  if (!mainWindow) {
    return {
      ...unavailableTicketPrinterHealth(config, new Error("Ventana principal no disponible")),
      checkedAt: new Date().toISOString()
    };
  }
  try {
    const printers = await mainWindow.webContents.getPrintersAsync();
    return {
      ...ticketPrinterHealthFromPrinters(config, printers),
      checkedAt: new Date().toISOString()
    };
  } catch (error) {
    return {
      ...unavailableTicketPrinterHealth(config, error),
      checkedAt: new Date().toISOString()
    };
  }
});

registerIpc("tpv:hardware:list-serial-ports", async () => {
  try {
    return { ok: true, ports: await listSerialPorts() };
  } catch {
    return structuredError("HARDWARE_UNAVAILABLE", "No se pudieron detectar los puertos COM");
  }
});

registerIpc("tpv:hardware:list-customer-displays", () => ({
  ok: true,
  displays: listCustomerDisplays()
}));

registerIpc("tpv:hardware:get-config", () => readHardwareConfig(), mainAndSalesWindows);

registerIpc("tpv:hardware:save-config", (_event, config) => {
  const nextConfig = writeHardwareConfig(config);
  void customerDisplayController.configurationChanged(nextConfig).catch(() => {});
  return { ok: true };
});

registerIpc("tpv:hardware:print-ticket", (_event, ticket, config) => printTicket(ticket, config), mainAndSalesDocument);
registerIpc("tpv:hardware:export-ticket-pdf", (_event, ticket, defaultFileName) =>
  exportTicketPdf(ticket, defaultFileName), mainAndSalesDocument);
registerIpc("tpv:hardware:export-a4-document-pdf", (_event, document, defaultFileName) =>
  exportA4DocumentPdf(document, defaultFileName), mainAndSalesDocument);

registerIpc("tpv:hardware:print-a4-document", (_event, document, config) => printA4Document(document, config), mainAndSalesDocument);
registerIpc("tpv:hardware:print-product-label", (_event, request, config) => printProductLabel(request, config), mainAndSalesUtility);
registerIpc("tpv:hardware:export-product-label-pdf", (_event, request, defaultFileName) =>
  exportProductLabelPdf(request, defaultFileName), mainAndSalesUtility);

registerIpc("tpv:hardware:open-cash-drawer", async (_event, config) => {
  try {
    await openCashDrawerWithConfig(config);
    return { ok: true };
  } catch (error) {
    const message = error instanceof Error ? error.message : "Error al abrir cajon";
    if (message.includes("Impresora no configurada")) {
      return structuredError("PRINTER_NOT_CONFIGURED", message);
    }
    return structuredError("CASH_DRAWER_UNAVAILABLE", message);
  }
});

registerIpc("tpv:hardware:test-scanner-input", (_event, code) => ({
  ok: true,
  code: String(code || ""),
  readAt: new Date().toISOString()
}));

registerIpc("tpv:hardware:open-customer-display", async (_event, config, state) => {
  try {
    return await openCustomerDisplay({ ...readHardwareConfig(), ...config }, state);
  } catch (error) {
    return structuredError("CUSTOMER_DISPLAY_UNAVAILABLE", error instanceof Error ? error.message : "No se pudo abrir pantalla cliente");
  }
});

registerIpc("tpv:hardware:close-customer-display", async () => {
  try {
    return await customerDisplayController.close();
  } catch (error) {
    return structuredError("CUSTOMER_DISPLAY_UNAVAILABLE", error instanceof Error ? error.message : "No se pudo cerrar el visor de cliente");
  }
});

registerIpc("tpv:hardware:update-customer-display", (_event, state) => loadCustomerDisplayState(state));

registerIpc("tpv:sales-documents:open", (_event, bootstrap) =>
  createSalesDocumentWindow(bootstrap));

registerIpc("tpv:sales-documents:consume-bootstrap", (event) => {
  const bootstrap = salesDocumentBootstraps.get(event.sender.id) ?? null;
  salesDocumentBootstraps.delete(event.sender.id);
  return bootstrap;
}, () => salesDocumentWindow);

registerIpc("tpv:sales-documents:close", () => {
  if (salesDocumentWindow && !salesDocumentWindow.isDestroyed()) {
    salesDocumentWindow.close();
  }
  return { ok: true };
}, () => salesDocumentWindow);

registerIpc("tpv:sales-utility:open", (_event, bootstrap) =>
  createSalesUtilityWindow(bootstrap));

registerIpc("tpv:sales-utility:consume-bootstrap", (event) => {
  const bootstrap = salesUtilityBootstraps.get(event.sender.id) ?? null;
  salesUtilityBootstraps.delete(event.sender.id);
  return bootstrap;
}, () => salesUtilityWindow);

registerIpc("tpv:sales-utility:complete", (event, result) => {
  if (!salesUtilityWindow || salesUtilityWindow.isDestroyed()
      || event.sender.id !== salesUtilityWindow.webContents.id) {
    return structuredError(
      "SALES_UTILITY_WINDOW_INVALID",
      "La ventana de la herramienta ya no esta disponible"
    );
  }
  salesUtilityResult = {
    ok: true,
    canceled: false,
    catalogChanged: result?.catalogChanged === true,
    printed: result?.printed === true,
    pdf: result?.pdf === true
  };
  salesUtilityWindow.close();
  return { ok: true };
}, () => salesUtilityWindow);

registerIpc("tpv:sales-utility:close", (event) => {
  if (salesUtilityWindow && !salesUtilityWindow.isDestroyed()
      && event.sender.id === salesUtilityWindow.webContents.id) {
    salesUtilityWindow.close();
  }
  return { ok: true };
}, () => salesUtilityWindow);

async function initializeDesktopRuntime() {
  const isPackaged = app.isPackaged === true;
  const configuredAppUrl = process.env.TPV_DESKTOP_APP_URL;
  const configPath = isPackaged
    ? productionBackendConfigPath()
    : path.join(app.getPath("userData"), "backend-config.json");
  const legacyName = desktopAppConfig.key === "venta" ? "esPOS GESTIÓN" : "esPOS VENTA";
  const legacyPackageName = desktopAppConfig.key === "venta" ? "tpv-erp-app-gestion" : "tpv-erp-app-venta";
  const profileCrypto = createWindowsProfileCrypto();
  linkingStorage = createLinkingStorage({
    safeStorage,
    sharedCrypto: profileCrypto,
    legacyPaths: [
      path.join(app.getPath("userData"), "server-terminal-identity.dpapi"),
      path.join(app.getPath("appData"), legacyPackageName, "server-terminal-identity.dpapi"),
      path.join(app.getPath("appData"), legacyName, "server-terminal-identity.dpapi")
    ]
  });
  await linkingStorage.initialize();
  workRecovery = createWorkRecoveryStorage({ userDataPath: app.getPath("userData"),
    appKind: desktopAppConfig.key, profileCrypto: createWindowsProfileCrypto({ maxPlaintextBytes: 8 * 1024 * 1024 }),
    getIdentity: () => linkingStorage.read()?.identity });
  const linkingConfig = createLinkingConfig({
    configPath, packaged: isPackaged,
    helperPath: isPackaged
      ? path.join(process.resourcesPath, "write-backend-config.ps1")
      : path.join(__dirname, "..", "tools", "write-backend-config.ps1")
  });
  backendConnection = createTerminalLinking({
    storage: linkingStorage, config: linkingConfig,
    discover: () => discoverBackends(),
    request: (url, options) => connectionRecovery ? connectionRecovery.request(url, options) : fetch(url, options),
    getRuntimeBackendUrl: () => runtimeBackendUrl,
    getRuntimeBindingId: () => runtimeBindingId,
    getLegacyBackendScope: () => {
      try {
        const original = readBackendConfig(configPath).backendUrl;
        return original ? new URL(original).toString().replace(/\/$/, "") : runtimeBackendUrl;
      } catch { return runtimeBackendUrl; }
    },
    restart: () => {
      if ((salesDocumentWindow && !salesDocumentWindow.isDestroyed())
          || (salesUtilityWindow && !salesUtilityWindow.isDestroyed())) {
        throw Object.assign(new Error("Cierre los documentos y herramientas de venta antes de reiniciar"),
          { code: "UNSAFE_RESTART" });
      }
      app.relaunch(); app.quit();
    }
  });
  if (isPackaged || !configuredAppUrl) {
    let backendConfig;
    try {
      backendConfig = resolveBackendConfig({
        envValue: isPackaged ? undefined : process.env.TPV_DESKTOP_BACKEND_URL,
        envAllowedHosts: isPackaged ? undefined : process.env.TPV_DESKTOP_BACKEND_ALLOWED_HOSTS,
        useEnvironment: !isPackaged,
        configPath
      });
    } catch {
      // Keep the static renderer available so the setup wizard can repair an invalid configuration.
      backendConfig = resolveBackendConfig({ configPath: undefined, useEnvironment: false });
    }
    runtimeBackendUrl = backendConfig.backendUrl;
    connectionRecovery = createBackendConnectionRecovery({ backendUrl: runtimeBackendUrl,
      storage: linkingStorage, discover: () => discoverBackends(),
      onStatus: status => {
        if (mainWindow && !mainWindow.isDestroyed()) mainWindow.webContents.send("tpv:connection-recovery:status", status);
      } });
    await connectionRecovery.startup();
    desktopServer = createDesktopServer({
      staticRoot: resolveDesktopDist(desktopAppConfig),
      backendUrl: backendConfig.backendUrl,
      backendAllowedHosts: backendConfig.allowedHosts,
      backendTransport: connectionRecovery.getTransport(),
      canProxy: connectionRecovery.canProxy,
      onTransportFailure: connectionRecovery.transportFailure
    });
    const storedIdentity = linkingStorage.read()?.identity;
    const bindingIdentity = storedIdentity?.installationId && storedIdentity?.bindingId
      ? { installationId: storedIdentity.installationId, bindingId: storedIdentity.bindingId,
        storeId: storedIdentity.storeId, terminalId: storedIdentity.terminalId,
        ...(storedIdentity.legacyBackendScope ? { legacyBackendScope: storedIdentity.legacyBackendScope } : {}) }
      : undefined;
    runtimeBindingId = bindingIdentity?.bindingId;
    saleControlOutbox = createSaleControlOutbox({
      userDataPath: app.getPath("userData"), backendScope: backendConfig.backendUrl, bindingIdentity
    });
    appUrl = await desktopServer.start();
  } else {
    appUrl = resolveRendererAppUrl({
      isPackaged: false,
      envValue: configuredAppUrl,
      allowRemoteDevelopment: process.env.TPV_DESKTOP_ALLOW_REMOTE_DEV_URL === "1"
    });
    // Development renderer URLs are stable; production always uses the configured backend above.
    const storedIdentity = linkingStorage.read()?.identity;
    const bindingIdentity = storedIdentity?.installationId && storedIdentity?.bindingId
      ? { installationId: storedIdentity.installationId, bindingId: storedIdentity.bindingId,
        storeId: storedIdentity.storeId, terminalId: storedIdentity.terminalId,
        ...(storedIdentity.legacyBackendScope ? { legacyBackendScope: storedIdentity.legacyBackendScope } : {}) }
      : undefined;
    runtimeBindingId = bindingIdentity?.bindingId;
    saleControlOutbox = createSaleControlOutbox({
      userDataPath: app.getPath("userData"), backendScope: process.env.TPV_DESKTOP_BACKEND_URL || appUrl,
      bindingIdentity
    });
  }
  trustedAppOrigin = trustedOrigin(appUrl);
}

app.whenReady().then(async () => {
  try {
    await initializeDesktopRuntime();
    // A fresh installation must retain its linking wizard. A new approved binding
    // requires restart before login, so its next startup goes through this gate.
    if ((linkingStorage.read()?.identity || (!app.isPackaged && process.env.TPV_DESKTOP_APP_URL))
        && !await startupClockGate()) return;
    startupReady = true;
    customerDisplayController.start();
    createWindow();
    if (customerDisplayWindowed && desktopAppConfig.key === "venta") {
      const displayConfig = readHardwareConfig();
      if (displayConfig.customerDisplayEnabled && displayConfig.customerDisplayMode === "DIGITAL_SCREEN") {
        void customerDisplayController.open(displayConfig, { phase: "IDLE",
          line1: displayConfig.customerDisplayIdleLine1, line2: displayConfig.customerDisplayIdleLine2,
        }).then(() => console.info("Visor de cliente abierto en ventana redimensionable"))
          .catch(error => console.error("No se pudo abrir el visor de cliente", error));
      }
    }
    connectionRecovery?.startMonitor();
  } catch (error) {
    dialog.showErrorBox("No se puede iniciar TPV ERP", error instanceof Error ? error.message : "Error de inicio");
    app.quit();
  }
});

app.on("will-quit", () => {
  connectionRecovery?.close();
  void desktopServer?.close();
});

app.on("window-all-closed", () => {
  app.quit();
});

app.on("activate", () => {
  if (startupReady && BrowserWindow.getAllWindows().length === 0) {
    createWindow();
  }
});
