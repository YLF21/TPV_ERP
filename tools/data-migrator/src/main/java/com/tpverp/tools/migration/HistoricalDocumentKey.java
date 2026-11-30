package com.tpverp.tools.migration;

record HistoricalDocumentKey(HistoricalDocumentEntityCode entityCode, String id) {

    HistoricalDocumentKey {
        if (entityCode == null || id == null || id.isBlank()) {
            throw new IllegalArgumentException("HISTORICAL_DOCUMENT_KEY_INVALID");
        }
    }
}
