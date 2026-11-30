package com.tpverp.tools.migration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

final class LegacyBackupSchema {

    private final String databaseVersion;
    private final Map<String, Table> tablesByName;

    LegacyBackupSchema(String databaseVersion, Map<String, List<String>> columnsByTable) {
        this.databaseVersion = databaseVersion;
        var immutableTables = new LinkedHashMap<String, Table>();
        columnsByTable.forEach((tableName, columns) -> {
            String normalizedName = normalizeTableName(tableName);
            if (immutableTables.containsKey(normalizedName)) {
                throw new IllegalArgumentException("El esquema contiene una tabla duplicada");
            }
            immutableTables.put(normalizedName, new Table(normalizedName, columns));
        });
        this.tablesByName = Collections.unmodifiableMap(immutableTables);
    }

    String databaseVersion() {
        return databaseVersion;
    }

    java.util.Set<String> tableNames() {
        return tablesByName.keySet();
    }

    List<String> columns(String table) {
        Table definition = table(table);
        return definition == null ? List.of() : definition.ddlColumns();
    }

    List<String> physicalColumns(String table) {
        Table definition = table(table);
        return definition == null ? List.of() : definition.physicalColumns();
    }

    Table table(String table) {
        if (table == null) {
            return null;
        }
        return tablesByName.get(table.toLowerCase(Locale.ROOT));
    }

    private static String normalizeTableName(String table) {
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("El esquema contiene una tabla sin nombre");
        }
        return table.toLowerCase(Locale.ROOT);
    }

    static final class Table {

        private final String name;
        private final List<String> ddlColumns;
        private final List<String> physicalColumns;
        private final Map<String, Integer> physicalIndexes;

        private Table(String name, List<String> columns) {
            this.name = name;
            this.ddlColumns = List.copyOf(columns);
            var indexes = new TreeMap<String, Integer>(String.CASE_INSENSITIVE_ORDER);
            for (String column : ddlColumns) {
                if (column == null || column.isBlank()) {
                    throw new IllegalArgumentException("El esquema contiene una columna sin nombre");
                }
                if (indexes.putIfAbsent(column, -1) != null) {
                    throw new IllegalArgumentException("El esquema contiene una columna duplicada");
                }
            }
            var sortedColumns = new ArrayList<>(ddlColumns);
            sortedColumns.sort(String.CASE_INSENSITIVE_ORDER);
            for (int index = 0; index < sortedColumns.size(); index++) {
                indexes.put(sortedColumns.get(index), index);
            }
            this.physicalColumns = List.copyOf(sortedColumns);
            this.physicalIndexes = Collections.unmodifiableMap(indexes);
        }

        String name() {
            return name;
        }

        List<String> ddlColumns() {
            return ddlColumns;
        }

        List<String> physicalColumns() {
            return physicalColumns;
        }

        int physicalIndex(String column) {
            if (column == null) {
                return -1;
            }
            return physicalIndexes.getOrDefault(column, -1);
        }
    }
}
