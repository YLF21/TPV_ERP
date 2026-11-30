import type { MigrationResolution } from "./types";

export function hasLegacyVoucherChoices(value: MigrationResolution | null | undefined): boolean {
  return Boolean(value?.vouchers.some(group => group.retainedSourceId?.trim()
    || group.candidates.some(candidate => candidate.replacementLocalizer?.trim())));
}

/** Reuse decisions only when the engine still reports the identical unresolved item. */
export function rebaseResolution(template: MigrationResolution, previous: MigrationResolution): MigrationResolution {
  if (template.sourceSha256 !== previous.sourceSha256) throw new Error("MIGRATION_SOURCE_MISMATCH");
  return { ...template,
    parties: template.parties.map(item => {
      const before = previous.parties.find(candidate => candidate.token === item.token && candidate.kind === item.kind
        && candidate.sourceId === item.sourceId && candidate.displayName === item.displayName
        && candidate.currentDocumentNumber === item.currentDocumentNumber);
      return before ? { ...item, resolvedDocumentType: before.resolvedDocumentType,
        resolvedDocumentNumber: before.resolvedDocumentNumber } : item;
    }),
    productIdentifiers: template.productIdentifiers.map(item => ({ ...item, selectedOwnerSourceId: null })),
    vouchers: template.vouchers,
  };
}
