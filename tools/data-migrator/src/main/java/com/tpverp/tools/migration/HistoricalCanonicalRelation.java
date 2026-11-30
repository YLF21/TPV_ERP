package com.tpverp.tools.migration;

/**
 * Explicit V165 relation: a transformed ticket is retained as a
 * non-canonical/excluded source and its target is canonical/included.
 */
record HistoricalCanonicalRelation(
        HistoricalDocumentRelationCode code,
        HistoricalDocumentKey nonCanonicalSource,
        HistoricalDocumentKey canonicalTarget) {

    HistoricalCanonicalRelation {
        if (code == null || nonCanonicalSource == null || canonicalTarget == null
                || nonCanonicalSource.entityCode() != HistoricalDocumentEntityCode.TICKET
                || !validTarget(code, canonicalTarget.entityCode())) {
            throw new IllegalArgumentException("HISTORICAL_CANONICAL_RELATION_INVALID");
        }
    }

    private static boolean validTarget(
            HistoricalDocumentRelationCode code, HistoricalDocumentEntityCode target) {
        return switch (code) {
            case TICKET_TRANSFORMED_TO_INVOICE ->
                    target == HistoricalDocumentEntityCode.SALES_INVOICE;
            case TICKET_TRANSFORMED_TO_EXTRA_DOCUMENT ->
                    target == HistoricalDocumentEntityCode.SALES_EXTRA_DOCUMENT;
        };
    }
}
