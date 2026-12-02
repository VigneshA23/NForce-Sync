package com.nforceone.sync.statusreport;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A throwaway schema in a LOCAL test database, for the database-backed integration tests. Everything about it is built to be
 * unable to touch a shared or hosted database:
 * <ul>
 *   <li>It reads ONLY {@code POC_IT_DB_URL} / {@code POC_IT_DB_USER} / {@code POC_IT_DB_PASSWORD} — never
 *       {@code SPRING_DATASOURCE_*} and never application-local.yml. With the URL unset the tests are SKIPPED, visibly.</li>
 *   <li>The URL must be exactly {@code jdbc:postgresql://localhost|127.0.0.1|[::1][:port]/<name>_test} (no query string). Anything else
 *       is REFUSED: the run fails immediately with the reason, it does not fall back to anything.</li>
 *   <li>After connecting it checks {@code current_database()} really ends in {@code _test} and the server address is loopback.</li>
 *   <li>It only ever creates and drops a schema named {@code poc_it_<8 hex>}; the DROP is guarded by that exact pattern, and it
 *       never drops an extension (btree_gist is created up front in {@code public} and {@code public} stays on the search_path,
 *       so the V54 exclusion-constraint operators resolve and nothing in the throwaway schema owns the extension).</li>
 * </ul>
 * The schema is built by Flyway from the FILTERED migration chain: the AI-assistant migrations that need pgvector
 * (V92, V93, V94, V95, V107 — they touch only ai_* tables) are left out; everything else, V119 included, comes
 * from {@code db/migration}. If pgvector becomes available, drop {@link #EXCLUDED} to switch to the full chain.
 */
final class PocItDatabase {

    static final String ENV_URL = "POC_IT_DB_URL";
    static final String ENV_USER = "POC_IT_DB_USER";
    static final String ENV_PASSWORD = "POC_IT_DB_PASSWORD";

    private static final Pattern LOCAL_TEST_URL = Pattern.compile(
            "^jdbc:postgresql://(localhost|127\\.0\\.0\\.1|\\[::1])(?::(\\d{1,5}))?/([A-Za-z0-9_]+_test)$");
    private static final Pattern SCHEMA_NAME = Pattern.compile("^poc_it_[0-9a-f]{8}$");

    /** The AI-assistant migrations that need the pgvector extension. */
    static final Pattern EXCLUDED = Pattern.compile("^V(92|93|94|95|107)__.*\\.sql$");

    private final String host;
    private final int port;
    private final String database;
    private final String user;
    private final String password;
    private final String schema;
    private Path migrationsDir;

    private PocItDatabase(String host, int port, String database, String user, String password) {
        this.host = host;
        this.port = port;
        this.database = database;
        this.user = user;
        this.password = password;
        this.schema = "poc_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    /**
     * Validates the environment, builds the throwaway schema and migrates it. Skips (an aborted assumption, shown as
     * "skipped" with the message) when {@code POC_IT_DB_URL} is not set; throws when it is set but not acceptable.
     */
    static PocItDatabase prepare() {
        String url = System.getenv(ENV_URL);
        assumeTrue(url != null && !url.isBlank(),
                "SKIPPED: " + ENV_URL + " is not set. To run the database-backed tests, create a LOCAL database whose name ends in _test and set "
                        + ENV_URL + " (e.g. jdbc:postgresql://localhost:5432/nforce_poc_test), " + ENV_USER + " and " + ENV_PASSWORD + ".");

        Matcher m = LOCAL_TEST_URL.matcher(url.trim());
        if (!m.matches()) {
            throw new IllegalStateException("REFUSING to run: " + ENV_URL + " must be jdbc:postgresql://localhost[:port]/<name>_test "
                    + "(host localhost, 127.0.0.1 or [::1]; database name ending in _test; no query string). Got a value that is not.");
        }
        String user = System.getenv(ENV_USER);
        if (user == null || user.isBlank()) {
            throw new IllegalStateException("REFUSING to run: " + ENV_USER + " is not set.");
        }
        String password = System.getenv(ENV_PASSWORD);
        PocItDatabase db = new PocItDatabase(m.group(1), m.group(2) == null ? 5432 : Integer.parseInt(m.group(2)), m.group(3), user,
                password == null ? "" : password);
        db.build();
        return db;
    }

    private String baseUrl() {
        return "jdbc:postgresql://" + host + ":" + port + "/" + database;
    }

    /** URL for the application's connections: the throwaway schema first, public after it, plus safety timeouts. */
    String jdbcUrl() {
        return baseUrl() + "?currentSchema=" + schema + ",public&ApplicationName=poc-it"
                + "&options=-c%20lock_timeout%3D15000%20-c%20statement_timeout%3D60000";
    }

    /** URL for Flyway: the same schema search path, without the statement timeout (migrations may take a while). */
    private String flywayUrl() {
        return baseUrl() + "?currentSchema=" + schema + ",public";
    }

    String user() { return user; }

    String password() { return password; }

    String schema() { return schema; }

    private Connection admin() throws SQLException {
        return DriverManager.getConnection(baseUrl(), user, password);
    }

    private void build() {
        try (Connection c = admin(); Statement s = c.createStatement()) {
            // defence in depth: whatever the URL said, this must really be a local *_test database
            try (ResultSet rs = s.executeQuery("SELECT current_database(), COALESCE(host(inet_server_addr()), 'socket')")) {
                rs.next();
                String db = rs.getString(1);
                String addr = rs.getString(2);
                if (!db.endsWith("_test")) {
                    throw new IllegalStateException("REFUSING to run: connected to database \"" + db + "\", which does not end in _test.");
                }
                if (!(addr.equals("127.0.0.1") || addr.equals("::1") || addr.equals("socket"))) {
                    throw new IllegalStateException("REFUSING to run: the server address is " + addr + ", not loopback.");
                }
            }
            // btree_gist lives in public BEFORE the schema exists, so no throwaway object can ever own (and drop) it
            try {
                s.execute("CREATE EXTENSION IF NOT EXISTS btree_gist SCHEMA public");
            } catch (SQLException e) {
                throw new IllegalStateException("Could not create the btree_gist extension in " + database
                        + " (a database owner can; PostgreSQL ships it): " + e.getMessage(), e);
            }
            try (ResultSet rs = s.executeQuery("SELECT n.nspname FROM pg_extension e JOIN pg_namespace n ON n.oid = e.extnamespace WHERE e.extname = 'btree_gist'")) {
                if (!rs.next() || !"public".equals(rs.getString(1))) {
                    throw new IllegalStateException("REFUSING to run: btree_gist exists but not in the public schema, so a throwaway schema could not use it safely.");
                }
            }
            s.execute("CREATE SCHEMA " + schema);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not prepare the test database: " + e.getMessage(), e);
        }

        migrationsDir = filteredMigrations();
        MigrateResult result = Flyway.configure()
                .dataSource(flywayUrl(), user, password)
                .locations("filesystem:" + migrationsDir.toAbsolutePath())
                // Flyway manages ONLY the throwaway schema (listing public would make it inspect/own a shared schema);
                // public stays on the connection's search_path through currentSchema=<schema>,public in the URL.
                .schemas(schema)
                .defaultSchema(schema)
                .validateOnMigrate(true)
                .load()
                .migrate();
        if (!result.success) {
            throw new IllegalStateException("Flyway did not apply the filtered migration chain cleanly: " + result.warnings);
        }
    }

    /** A temp folder with db/migration minus the pgvector-dependent AI migrations (V119 is now part of db/migration itself). */
    private Path filteredMigrations() {
        Path source = Path.of("src", "main", "resources", "db", "migration");
        if (!Files.isDirectory(source)) {
            throw new IllegalStateException("Run from the backend folder: " + source.toAbsolutePath() + " not found.");
        }
        if (!Files.isRegularFile(source.resolve("V119__status_report_poc.sql"))) {
            throw new IllegalStateException("V119 not found in " + source.toAbsolutePath() + ".");
        }
        try {
            Path dir = Files.createTempDirectory("poc-it-migrations-");
            try (Stream<Path> files = Files.list(source)) {
                for (Path f : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                    if (!EXCLUDED.matcher(f.getFileName().toString()).matches()) {
                        Files.copy(f, dir.resolve(f.getFileName()), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
            // V120 (the Remind PMs table) is still only proposed: add it from db-proposed, but only while db/migration has no V120
            // of its own, so promoting it later cannot produce a duplicate version.
            boolean promoted;
            try (Stream<Path> files = Files.list(dir)) {
                promoted = files.anyMatch(f -> f.getFileName().toString().startsWith("V120__"));
            }
            Path proposed = Path.of("db-proposed", "V120__status_report_poc_nudge.sql");
            if (!promoted && Files.isRegularFile(proposed)) {
                Files.copy(proposed, dir.resolve(proposed.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
            // V121 (the native Status Report tables) is also only proposed: added AFTER V119 and V120 from db-proposed, again only
            // while db/migration has no V121 of its own. Flyway orders by version, so it always runs after V119 and V120.
            boolean promoted121;
            try (Stream<Path> files = Files.list(dir)) {
                promoted121 = files.anyMatch(f -> f.getFileName().toString().startsWith("V121__"));
            }
            Path proposed121 = Path.of("db-proposed", "V121__status_report_daily.sql");
            if (!promoted121 && Files.isRegularFile(proposed121)) {
                Files.copy(proposed121, dir.resolve(proposed121.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
            // V123 (Team Lead approval, escalation and the sprint plan) is proposed too: added after V121, only while db/migration has no V123.
            boolean promoted123;
            try (Stream<Path> files = Files.list(dir)) {
                promoted123 = files.anyMatch(f -> f.getFileName().toString().startsWith("V123__"));
            }
            Path proposed123 = Path.of("db-proposed", "V123__status_report_tl_escalation_sprint.sql");
            if (!promoted123 && Files.isRegularFile(proposed123)) {
                Files.copy(proposed123, dir.resolve(proposed123.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException("Could not assemble the filtered migrations: " + e.getMessage(), e);
        }
    }

    /** Drops the throwaway schema (and only a schema named exactly poc_it_<8 hex>) and the temp migration folder. */
    void close() {
        if (!SCHEMA_NAME.matcher(schema).matches()) {
            throw new IllegalStateException("REFUSING to drop schema \"" + schema + "\": it is not a poc_it_ throwaway schema.");
        }
        try (Connection c = admin(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        } catch (SQLException e) {
            System.err.println("Could not drop throwaway schema " + schema + ": " + e.getMessage());
        }
        if (migrationsDir != null) {
            try (Stream<Path> files = Files.list(migrationsDir)) {
                files.forEach(f -> f.toFile().delete());
                Files.deleteIfExists(migrationsDir);
            } catch (IOException ignored) {
                // a leftover temp folder is harmless
            }
        }
    }
}
