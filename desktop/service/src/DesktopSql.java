package io.lingua.embedded;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.datasource.AbstractDataSource;

/** Desktop-only syntax adaptations on prepared SQL. Bound user input never passes through rewrite(). */
@Configuration
public class DesktopSql {
    @Bean(destroyMethod="close") LocalPool database() throws SQLException {
        return new LocalPool();
    }

    static class LocalPool extends AbstractDataSource implements AutoCloseable {
        private final HikariDataSource pool = new HikariDataSource();
        LocalPool() throws SQLException {
            pool.setJdbcUrl("jdbc:h2:./library;MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=VALUE,KEY,DAY,MONTH,YEAR,USER,ROLE,POSITION;TRACE_LEVEL_FILE=0");
            pool.setMaximumPoolSize(6);
            try (var c = pool.getConnection(); var st = c.createStatement()) {
                // The desktop database does not run Flyway. Apply the same idempotent DDL on upgrades.
                var lessons = new org.springframework.core.io.ClassPathResource("db/migration/V33__subtitle_lessons.sql");
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c, lessons);
                var dictation = new org.springframework.core.io.ClassPathResource("db/migration/V34__study_dictation.sql");
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c, dictation);
                var favorites = new org.springframework.core.io.ClassPathResource("db/migration/V35__favorite_document.sql");
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c, favorites);
                var bookmarks = new org.springframework.core.io.ClassPathResource("db/migration/V36__practice_bookmarks.sql");
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c, bookmarks);
                var practiceItems = new org.springframework.core.io.ClassPathResource("db/migration/V37__practice_items.sql");
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c, practiceItems);
                var onlineVideos = new org.springframework.core.io.ClassPathResource("db/migration/V38__online_video.sql");
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c, onlineVideos);
                var practice = new org.springframework.core.io.ClassPathResource("db/migration/V39__video_practice.sql");
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c, practice);
                for (String name : List.of("extractValue","containsJson","quoteJson","arraySize","removeKey","setKey","answerCount"))
                    st.execute("CREATE ALIAS IF NOT EXISTS " + name + " FOR 'io.lingua.embedded.DesktopSql." + name + "'");
            }
        }
        public void close() { pool.close(); }
        public Connection getConnection(String user,String password) throws SQLException {
            throw new SQLFeatureNotSupportedException();
        }
        public Connection getConnection() throws SQLException {
            Connection c = pool.getConnection();
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{Connection.class},
                (proxy,method,args) -> {
                    if (method.getName().equals("prepareStatement")) {
                        args[0] = rewrite((String)args[0]);
                        if (args.length == 2 && Integer.valueOf(Statement.RETURN_GENERATED_KEYS).equals(args[1]))
                            return c.prepareStatement((String)args[0],new String[]{"id"});
                    }
                    try { return method.invoke(c,args); }
                    catch (InvocationTargetException ex) { throw ex.getCause(); }
                });
        }
    }

    static String rewrite(String sql) {
        // MySQL's ->> shorthand on a column (optionally qualified) and a top-level JSON key.
        if (sql.contains("->>"))
            sql = sql.replaceAll("\\b((?:\\w+\\.)?\\w+)\\s*->>\\s*('\\$\\.\\w+')", "extractValue($1,$2)");
        if (sql.contains("ON DUPLICATE KEY"))
            sql = sql.replaceAll(" AS (incoming|updated)\\s+ON DUPLICATE", " ON DUPLICATE")
                    .replaceAll("(incoming|updated)\\.(\\w+)","VALUES($2)");
        if (sql.contains("JSON_TABLE(p.state")) {
            sql = sql.replaceAll("LEFT JOIN JSON_TABLE.*","")
                .replaceAll("SUM\\(a.answer_state='(\\w+)'\\)", "SUM(CASE WHEN p.submitted THEN answerCount(p.state,'$1') ELSE 0 END)");
        }
        if (sql.contains("HAVING meaning IS NOT NULL"))
            sql = "SELECT * FROM (" + sql.replace("HAVING meaning IS NOT NULL",") words WHERE meaning IS NOT NULL");
        return sql.replace("RECURSIVE ancestors AS", "RECURSIVE ancestors(id,parent_id) AS")
            .replaceAll("RECURSIVE (tree|scoped_folder|descendants) AS", "RECURSIVE $1(id) AS")
            .replace("UNION DISTINCT","UNION")
            .replace("FOR SHARE","FOR UPDATE").replace("STRAIGHT_JOIN","JOIN")
            .replace("CONVERT(? USING utf8mb4)","?").replace(" COLLATE utf8mb4_bin","")
            .replace("MATCH(definition_native) AGAINST (? IN BOOLEAN MODE)", "? IS NOT NULL")
            .replace("DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL 10 MINUTE)", "TIMESTAMPADD(MINUTE,10,CURRENT_TIMESTAMP(3))")
            .replace(" AS CHAR)", " AS VARCHAR)").replaceAll("\\bIF\\(", "CASEWHEN(")
            .replace("FIELD(w.mastery_status, 'UNLEARNED', 'LEARNING', 'MASTERED')",
                     "CASE w.mastery_status WHEN 'UNLEARNED' THEN 1 WHEN 'LEARNING' THEN 2 ELSE 3 END")
            .replace("JSON_OBJECT()", "'{}'").replace("CAST(? AS JSON)", "?")
            .replace("JSON_ARRAY('TEXT', 'VISION')", "'[\"TEXT\",\"VISION\"]'")
            .replace("JSON_ARRAY('TRANSLATION')", "'[\"TRANSLATION\"]'")
            .replace("JSON_UNQUOTE(", "(").replace("JSON_EXTRACT(", "extractValue(")
            .replace("JSON_CONTAINS(", "containsJson(").replace("JSON_QUOTE(", "quoteJson(")
            .replace("JSON_LENGTH(", "arraySize(").replace("JSON_REMOVE(", "removeKey(").replace("JSON_SET(", "setKey(");
    }

    private static final ObjectMapper json = new ObjectMapper();
    public static String quoteJson(String s) throws Exception { return json.writeValueAsString(s); }
    public static String extractValue(String s,String path) throws Exception {
        return s == null ? null : json.readTree(s).path(path.substring(2)).asText(null);
    }
    public static int arraySize(String s) throws Exception { return s==null ? 0 : json.readTree(s).size(); }
    public static int answerCount(String s,String value) throws Exception {
        int n=0;
        for (var a : json.readTree(s).path("statuses")) if (value.equals(a.asText())) n++;
        return n;
    }
    public static String removeKey(String s,String path) throws Exception {
        if (s==null) return null;
        var node=(ObjectNode)json.readTree(s);
        node.remove(path.substring(2));
        return node.toString();
    }
    public static String setKey(String s,String path,String value) throws Exception {
        var node=(ObjectNode)json.readTree(s);
        node.set(path.substring(2),json.readTree(value));
        return node.toString();
    }
    public static boolean containsJson(String s,String target,String... path) throws Exception {
        if (s==null || target==null) return false;
        var data = json.readTree(s);
        if (path.length>0) data=data.path(path[0].substring(2));
        var search=json.readTree(target);
        Set<JsonNode> values = new HashSet<>();
        data.forEach(values::add);
        if (!search.isArray()) return values.contains(search);
        for (var part:search) if (!values.contains(part)) return false;
        return true;
    }
}
