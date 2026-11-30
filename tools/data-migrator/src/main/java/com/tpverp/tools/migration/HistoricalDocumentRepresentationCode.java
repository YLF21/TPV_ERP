package com.tpverp.tools.migration;

/** Aggregate-only representation of the V165 canonical-document contract. */
public enum HistoricalDocumentRepresentationCode {
    CANONICAL_SALES_INCLUDED,
    NON_CANONICAL_SALES_EXCLUDED,
    CANONICAL_PURCHASE_INCLUDED,
    TECHNICAL_HISTORY_EXCLUDED
}
