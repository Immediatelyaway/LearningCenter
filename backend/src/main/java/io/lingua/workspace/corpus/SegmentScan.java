package io.lingua.workspace.corpus;

import java.util.Map;
import org.springframework.jdbc.core.PreparedStatementCallback;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Keep Connector/J from materializing a user's entire subtitle library on the application heap. */
@Component
public class SegmentScan {
    private final NamedParameterJdbcTemplate jdbc;

    public SegmentScan(NamedParameterJdbcTemplate jdbc) { this.jdbc=jdbc; }

    public void read(String sql, Map<String,Object> parameters, RowCallbackHandler consumer) {
        jdbc.execute(sql, parameters, (PreparedStatementCallback<Void>) statement -> {
            // Connector/J's forward-only text protocol has a special streaming fetch size.
            // Set it on this statement alone. All metadata queries run after closing the cursor.
            if ("MySQL".equalsIgnoreCase(statement.getConnection().getMetaData().getDatabaseProductName())) {
                statement.setFetchSize(Integer.MIN_VALUE);
            }
            try (var rows=statement.executeQuery()) {
                while (rows.next()) consumer.processRow(rows);
            }
            return null;
        });
    }
}
