const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("migration", Object.freeze({
  openSource: () => ipcRenderer.invoke("migration:open-source"),
  command: (command, args = {}) => ipcRenderer.invoke("migration:command", command, args),
  loadPlan: () => ipcRenderer.invoke("migration:load-plan"),
  savePlan: (value) => ipcRenderer.invoke("migration:save-plan", value),
  loadTemplate: () => ipcRenderer.invoke("migration:load-template"),
  saveCoverage: () => ipcRenderer.invoke("migration:save-coverage"),
  saveTemplate: (value) => ipcRenderer.invoke("migration:save-template", value),
  confirmDiscard: () => ipcRenderer.invoke("migration:confirm-discard"),
  setDirty: (dirty) => ipcRenderer.send("migration:dirty", dirty),
  setLocale: (locale) => ipcRenderer.send("migration:locale", locale),
  checkTarget: (args) => ipcRenderer.invoke("migration:check-target", args),
  prepareTarget: (args) => ipcRenderer.invoke("migration:prepare-target", args),
  importPrepared: () => ipcRenderer.invoke("migration:import-prepared"),
  cancelPrepared: () => ipcRenderer.invoke("migration:cancel-prepared"),
  recoverReceipt: (args) => ipcRenderer.invoke("migration:recover-receipt", args),
  recoveryContext: () => ipcRenderer.invoke("migration:recovery-context"),
  saveReceipt: () => ipcRenderer.invoke("migration:save-receipt"),
}));
