package com.tpverp.tools.migration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class LegacyBackupRow {

    private final LegacyBackupSchema.Table tableDefinition;
    private final List<String> physicalValues;
    private final long logicalRowNumber;
    private final int physicalRows;

    LegacyBackupRow(
            LegacyBackupSchema.Table tableDefinition,
            List<String> physicalValues,
            long logicalRowNumber,
            int physicalRows) {
        if (physicalValues.size() != tableDefinition.physicalColumns().size()) {
            throw new IllegalArgumentException("La fila no coincide con el esquema permitido");
        }
        if (logicalRowNumber <= 0 || physicalRows <= 0) {
            throw new IllegalArgumentException("La posicion de la fila no es valida");
        }
        this.tableDefinition = tableDefinition;
        this.physicalValues = Collections.unmodifiableList(new ArrayList<>(physicalValues));
        this.logicalRowNumber = logicalRowNumber;
        this.physicalRows = physicalRows;
    }

    String table() {
        return tableDefinition.name();
    }

    String value(String column) {
        int index = tableDefinition.physicalIndex(column);
        if (index < 0) {
            throw new IllegalArgumentException("La columna solicitada no existe en el esquema permitido");
        }
        return physicalValues.get(index);
    }

    boolean hasColumn(String column) {
        return tableDefinition.physicalIndex(column) >= 0;
    }

    long logicalRowNumber() {
        return logicalRowNumber;
    }

    int physicalRows() {
        return physicalRows;
    }
}
