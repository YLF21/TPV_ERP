export type Locale = "es" | "en" | "zh";
export type CellValue = string | number | boolean | null;
export type MappingTarget = {
  field: string; label: string; valueType: "TEXT" | "DECIMAL" | "ENUM" | "DATE" | "REFERENCE" | "COUNTRY";
  defaultSourceFields: string[]; required: boolean; maxLength?: number; allowedValues?: string[];
};
export type SourceColumn = { name: string; masked: boolean; mappingAllowed?: boolean;
  disposition?: string; targetFields?: string[];
  protectedReason?: string; defaultTargetFields?: string[] };
export type SourceTable = {
  name: string; category: string; rowCount: number; columns: SourceColumn[];
  status: "AVAILABLE" | "EXCLUDED"; destination: "MASTER" | "HISTORY" | "DEBT" | "REVIEW" | "EXCLUDED";
  rowCountKnown?: boolean; exclusionReason?: string;
  scopeStatus?: string; scopeReason?: string;
  mappingTargets?: MappingTarget[];
};
export type MigrationSource = {
  sessionId: string; sourceSha256: string; sourceBytes: number; tableCount: number; totalRows: number;
  tables: SourceTable[];
  sourceSchemaVersion?: string;
  scannedRows?: number; countedExcludedRows?: number;
};
export type RuleSelection = { rowIds?: string[]; query?: string; filters?: Record<string, string> };
export type Rounding = "EXACT" | "HALF_UP" | "DOWN";
type RuleBase = { id: string; table: string; selection?: RuleSelection };
export type AddressOmissionCandidate = { targetField: "targetCountry" | "targetPostalCode"; sourceField: "CountryID" | "Pais" | "CodigoPostal"; expectedValue: string };
export type MigrationRule = RuleBase & (
  { type: "PRODUCT_IDENTIFIER"; mode: "KEEP" | "SWAP" | "COPY_BARCODE_TO_CODE" }
  | { type: "POINTS_TO_LOYALTY"; pointsField: string; customerField: string; expiryField?: string;
      pointsPerUnit: string; eurosPerUnit: string; destination: "LOYALTY"; rounding?: Rounding }
  | { type: "FIELD_MAPPING"; sourceField?: string; targetField: string; mapping?: Record<string, string>; constantValue?: string }
  | ({ type: "ADDRESS_FIELD_OMISSION"; selection: { rowIds: [string] } } & AddressOmissionCandidate)
  | { type: "COLUMN_MAPPING"; sourceField: string; targetField: string }
  | { type: "UNIT_FACTOR"; quantityFields: string[]; priceFields: string[]; factor: string; rounding?: Rounding }
  | { type: "DECIMAL_ROUNDING"; fields: string[]; scale: number; rounding: Rounding }
);
export type MigrationPlan = { version: 1; sourceSha256: string; rules: MigrationRule[]; sourceOnlyTables?: string[];
  conversions?: { customerDefaultCountry?: string };
  openPriceBootstrap?: { rowId: string; sourceCode: "0"; sourceName: string; targetTaxPercent: string };
  sourceOnlyParties?: { cliente?: number[]; proveedor?: number[] };
  sourceOnlyTypoCustomers?: number[];
  historyOnlyCustomers?: number[];
  partyReviews?: PartyReviewDecision[];
  debtReconciliationEvidence?: {sha256:string; json:string} };
export type PartyReviewDecision = { members: string[]; primary: string; legalName: string; documentType: string; documentNumber: string; mergeIntoExisting?: true };
export type PartyReviewTarget = { primary: string; members: string[]; legalName: string; documentType: string; documentNumber: string };
export type PartyReviewMember = { rowId: string; sourceId: string; legalName: string; documentType: string; documentNumber: string;
  originalLegalName?: string; originalDocumentNumber?: string; addresses: string[]; documentCount: number };
export type PartyReviewCase = { id: string; role: "cliente" | "proveedor"; reasons: string[]; members: PartyReviewMember[]; resolved: boolean; sharedCustomerCif?: string };
export type PartyReviewResult = { cases: PartyReviewCase[]; total: number; page: number; size: number; hasMore: boolean; unresolved?: number };
export type ColumnRecipe = { format: "MIGRACION_DATOS_COLUMNAS_V1"; schemaVersion: string; columns: {table: string; sourceField: string; targetField: string}[] };
export type IssueLocation = { table: string; sourceRowId?: string; field?: string; filters?: Record<string,string> };
export type MigrationIssue = { code: string; severity: string; field?: string };
export type MigrationRow = {
  sourceRowId: string; source: Record<string, CellValue>; result: Record<string, CellValue>;
  addressFieldOmissionCandidates?: AddressOmissionCandidate[];
  changes: { field: string; before: CellValue; after: CellValue; rule: string }[]; issues: MigrationIssue[];
};
export type RowsPage = { table: string; page: number; size: number; total: number; columns: SourceColumn[]; rows: MigrationRow[] };
export type PartyConflict = {
  token: string; kind: "CUSTOMER" | "SUPPLIER"; sourceId: string; displayName: string;
  currentDocumentNumber: string | null; resolvedDocumentType: string | null; resolvedDocumentNumber: string | null;
};
export type ProductConflict = {
  token: string; identifier: string; selectedOwnerSourceId?: string | null;
  candidates: { sourceId: string; displayName: string }[];
};
export type VoucherConflict = {
  token: string; currentLocalizer: string; retainedSourceId: string | null;
  candidates: { sourceId: string; amount: string | number; date: string | null; originType: string | null;
    originId: string | null; replacementLocalizer: string | null }[];
};
export type MigrationResolution = {
  format: string; sourceSha256: string; generatedAt: string; sensitive: boolean;
  parties: PartyConflict[]; productIdentifiers: ProductConflict[]; vouchers: VoucherConflict[];
};
export type SavedMigrationPlan = { format: "MIGRACION_DATOS_PLAN_V1"; plan: MigrationPlan; resolution: MigrationResolution | null };
export type Simulation = {
  accepted: boolean;
  ready: boolean;
  validationBlocking: number;
  pendingResolutions: number;
  sourceSha256: string; planSha256: string; manifest: unknown;
  conversionImpacts?: { customerDefaultCountry?: { country: string; customers: number } };
  counts: { rows: number; changed: number; blocked: number; warnings: number };
  sourceOnlyParties?: { status: "SOLO_ORIGEN"; customers: number; suppliers: number; supplierContacts?: number;
    productSupplierLinks: number; evidenceSha256?: string };
  issues: { code: string; count: number; countUnit?: string; locations?: IssueLocation[]; locationsTruncated?: boolean; severity?: string }[]; loyaltyTotal: string;
  ruleImpacts?: {ruleId: string; matchedRows: number; changedRows: number; example?: {field: string; before: CellValue; after: CellValue} | null}[];
};
export type TargetResult = {
  accepted: boolean; expiresAt?: string; simulation?: Simulation;
  target?: { companyId: string; storeId: string; companyName: string; storeName: string; database: string; schema: string };
  preflight?: { checks: { code: string; passed: boolean; observed: number | null }[]; actualSchemaVersion: number | null; expectedSchemaVersion: number };
  manifest?: { backupToken: string; backupSha256: string; backupBytes: number };
};
export type ImportReconciliation = {
  ambito: string; registrosOrigen: number; registrosImportados: number; registrosOmitidos: number;
  totalOrigen: string | null; totalImportado: string | null; resultadoCodigo: string | null;
};
export type ImportResult = { completed: boolean; migrationId: string; backupToken?: string; sourceSha256: string; planSha256: string;
  recovered?: boolean;
  cleanupWarning?: string;
  reconciliation?: { estado: string; finalizadoEn: string; reconciliaciones: ImportReconciliation[] };
};
export type TargetArguments = { companyId: string; storeId: string; plan: MigrationPlan; resolution: MigrationResolution | null };
export type RecoveryArguments = { companyId: string; storeId: string; sourceSha256: string; expectedPlanSha256?: string; expectedMigrationId?: string };
export type ReceiptRecovery = { status: "CONFIRMED" | "NOT_FOUND" | "UNVERIFIABLE"; retryAllowed: false; receipt?: ImportResult };
export type MigrationBridge = {
  openSource(): Promise<MigrationSource | null>;
  command<T>(command: "TABLES" | "ROWS" | "RESOLUTIONS" | "SIMULATE" | "PARTY_REVIEW", args?: Record<string, unknown>): Promise<T>;
  loadPlan(): Promise<SavedMigrationPlan | null>;
  savePlan(value: SavedMigrationPlan): Promise<boolean>;
  loadTemplate?(): Promise<ColumnRecipe | null>;
  saveCoverage?(): Promise<boolean>;
  saveTemplate?(value: ColumnRecipe): Promise<boolean>;
  confirmDiscard(): Promise<boolean>;
  setDirty(dirty: boolean): void;
  setLocale(locale: Locale): void;
  checkTarget(args: TargetArguments): Promise<TargetResult>;
  prepareTarget(args: TargetArguments): Promise<TargetResult | null>;
  importPrepared(): Promise<ImportResult | null>;
  cancelPrepared(): Promise<void>;
  recoverReceipt(args: RecoveryArguments): Promise<ReceiptRecovery>;
  recoveryContext(): Promise<RecoveryArguments | null>;
  saveReceipt(): Promise<boolean>;
};
declare global { interface Window { migration?: MigrationBridge } }
