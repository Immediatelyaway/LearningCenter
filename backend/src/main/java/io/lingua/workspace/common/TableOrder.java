package io.lingua.workspace.common;

import java.util.Map;

public final class TableOrder {
    private TableOrder() {}

    public static String by(String request, Map<String,String> columns, String fallback, String tieBreaker) {
        if (request == null) return fallback;
        String[] parts = request.split(",", -1);
        if (parts.length != 2) return fallback;
        String column = columns.get(parts[0]);
        if (column == null) return fallback;
        String direction = switch (parts[1]) {
            case "asc" -> " ASC";
            case "desc" -> " DESC";
            default -> "";
        };
        return direction.isEmpty() ? fallback : column + direction + "," + tieBreaker;
    }
}
