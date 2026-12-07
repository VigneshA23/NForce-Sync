package com.nforceone.sync.statusreport;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A throwaway schema for the database-backed integration tests. Two modes; the DEFAULT one is unchanged.
 *
 * <h3>Default mode: a LOCAL test database</h3>
 * <ul>
 *   <li>It reads ONLY {@code POC_IT_DB_URL} / {@code POC_IT_DB_USER} / {@code POC_IT_DB_PASSWORD}, never {@code SPRING_DATASOURCE_*}
 *       and never application-local.yml. With the URL unset the tests are SKIPPED, visibly.</li>
 *   <li>The URL must be exactly {@code jdbc:postgresql://localhost|127.0.0.1|[::1][:port]/<name>_test} (no query string). Anything else
 *       is REFUSED. After connecting it checks {@code current_database()} ends in {@code _test} and the server address is loopback.</li>
 *   <li>It creates and drops only a schema named {@code poc_it_<8 hex>}. {@code public} stays on the search_path.</li>
 * </ul>
 *
 * <h3>Remote mode: an existing database such as the shared Sync database (opt-in, stricter)</h3>
 * Active ONLY when {@code POC_IT_ALLOW_REMOTE_HOST} is set. Everything below is enforced BEFORE the first write:
 * <ul>
 *   <li>{@code POC_IT_ALLOW_REMOTE_HOST} names ONE exact host. The URL must be
 *       {@code jdbc:postgresql://<that host>[:port]/<database>?sslmode=require} and nothing else (no other parameter). Any other host is
 *       refused, localhost included. The {@code _test} database-name rule is waived ONLY in this mode.</li>
 *   <li>{@code POC_IT_SCHEMA} must be exactly {@code ^poc_it_[0-9a-f]{8}$} and must NOT already exist.</li>
 *   <li>{@code POC_IT_CONFIRM} must equal {@code <schema>@<host>}; the harness prints host, database and schema first.</li>
 *   <li>{@code btree_gist} must already exist in {@code public}. The harness NEVER runs CREATE EXTENSION here.</li>
 *   <li>Search-path safety: the migration connection and every test connection use the throwaway schema ONLY (no {@code public}), so a
 *       table or object that is missing from the schema cannot resolve to a live one: it fails with "does not exist". After the chain
 *       runs, the harness proves this (see {@link #verifyIsolation()}), and the tests assert the tables they touch
 *       ({@link #requireTables}). Before anything is written it also (a) refuses a chain containing statements that reach beyond one
 *       schema ({@link #forbiddenStatements}) and (b) checks that no unqualified DROP of an object the chain does not itself create
 *       ({@link #unprovenDrops}) would find a live object of that name.</li>
 *   <li>The Flyway history lives in the throwaway schema; Flyway is told to manage only that schema; nothing is ever applied to
 *       {@code public}, V122 included.</li>
 *   <li>The schema is dropped with {@code DROP SCHEMA <that exact name> CASCADE}: in a failed start, in {@link #close()} (which the test
 *       classes call from @AfterAll) and from a JVM shutdown hook. If the drop fails it is logged loudly with the manual statement.</li>
 * </ul>
 * The schema is built by Flyway from the FILTERED chain: the AI-assistant migrations that need pgvector (V92, V93, V94, V95, V107, which
 * touch only the ai_* tables) are left out; everything else comes from {@code db/migration}, plus the proposed V122.
 */
final class PocItDatabase {

    static final String ENV_URL = "POC_IT_DB_URL";
    static final String ENV_USER = "POC_IT_DB_USER";
    static final String ENV_PASSWORD = "POC_IT_DB_PASSWORD";
    static final String ENV_ALLOW_REMOTE_HOST = "POC_IT_ALLOW_REMOTE_HOST";
    static final String ENV_SCHEMA = "POC_IT_SCHEMA";
    static final String ENV_CONFIRM = "POC_IT_CONFIRM";

    private static final Pattern LOCAL_TEST_URL = Pattern.compile(
            "^jdbc:postgresql://(localhost|127\\.0\\.0\\.1|\\[::1])(?::(\\d{1,5}))?/([A-Za-z0-9_]+_test)$");
    /** Remote: one host, any database name, and ONLY ?sslmode=require. */
    private static final Pattern REMOTE_URL = Pattern.compile(
            "^jdbc:postgresql://([A-Za-z0-9][A-Za-z0-9.-]*)(?::(\\d{1,5}))?/([A-Za-z0-9_]+)\\?sslmode=require$");
    private static final Pattern HOST = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9.-]*$");
    static final Pattern SCHEMA_NAME = Pattern.compile("^poc_it_[0-9a-f]{8}$");

    /** The AI-assistant migrations that need the pgvector extension. */
    static final Pattern EXCLUDED = Pattern.compile("^V(92|93|94|95|107)__.*\\.sql$");

    /** What the URL guard decided. Pure data: nothing has been connected to or written. */
    record Target(String host, int port, String database, String schema, boolean remote) {}

    private final Target target;
    private final String user;
    private final String password;
    private Path migrationsDir;
    private boolean created;
    private boolean closed;

    private PocItDatabase(Target target, String user, String password) {
        this.target = target;
        this.user = user;
        this.password = password;
    }

    /* ------------------------------------------------------------------------------------------------ the guard */

    static String randomSchema() {
        return "poc_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static IllegalStateException refuse(String why) {
        return new IllegalStateException("REFUSING to run: " + why);
    }

    /**
     * The whole URL / environment guard, with no I/O: it either returns the target or throws "REFUSING to run: ...".
     *
     * @param allowRemoteHost value of POC_IT_ALLOW_REMOTE_HOST; null or blank = default (local) mode
     * @param schemaEnv       value of POC_IT_SCHEMA (remote mode only)
     * @param confirm         value of POC_IT_CONFIRM (remote mode only)
     */
    static Target checkTarget(String url, String allowRemoteHost, String schemaEnv, String confirm) {
        String u = url == null ? "" : url.trim();
        boolean remote = allowRemoteHost != null && !allowRemoteHost.isBlank();
        if (!remote) {
            Matcher m = LOCAL_TEST_URL.matcher(u);
            if (!m.matches()) {
                throw refuse(ENV_URL + " must be jdbc:postgresql://localhost[:port]/<name>_test "
                        + "(host localhost, 127.0.0.1 or [::1]; database name ending in _test; no query string). Got a value that is not.");
            }
            return new Target(m.group(1), m.group(2) == null ? 5432 : Integer.parseInt(m.group(2)), m.group(3), randomSchema(), false);
        }

        String allowed = allowRemoteHost.trim();
        if (!HOST.matcher(allowed).matches()) {
            throw refuse(ENV_ALLOW_REMOTE_HOST + " must be one exact host name (letters, digits, dots and hyphens; no wildcard, port or scheme).");
        }
        Matcher m = REMOTE_URL.matcher(u);
        if (!m.matches()) {
            throw refuse(ENV_URL + " must be jdbc:postgresql://" + allowed + "[:port]/<database>?sslmode=require and nothing else "
                    + "(sslmode=require is mandatory and no other parameter is accepted).");
        }
        if (!m.group(1).equals(allowed)) {
            throw refuse("the URL host \"" + m.group(1) + "\" is not the one allowed by " + ENV_ALLOW_REMOTE_HOST + " (\"" + allowed + "\").");
        }
        String schema = schemaEnv == null ? "" : schemaEnv.trim();
        if (!SCHEMA_NAME.matcher(schema).matches()) {
            throw refuse(ENV_SCHEMA + " must be exactly poc_it_ followed by 8 lowercase hex digits (for example " + randomSchema() + ").");
        }
        String expected = schema + "@" + allowed;
        if (confirm == null || !confirm.trim().equals(expected)) {
            throw refuse("to confirm that THIS schema will be created in THIS database, set " + ENV_CONFIRM + "=" + expected
                    + " (database \"" + m.group(3) + "\" on " + allowed + ").");
        }
        return new Target(allowed, m.group(2) == null ? 5432 : Integer.parseInt(m.group(2)), m.group(3), schema, true);
    }

    /**
     * Validates the environment, builds the throwaway schema and migrates it. Skips (an aborted assumption, shown as "skipped" with the
     * message) when {@code POC_IT_DB_URL} is not set; throws when it is set but not acceptable. A failed start drops what it created.
     */
    static PocItDatabase prepare() {
        String url = System.getenv(ENV_URL);
        assumeTrue(url != null && !url.isBlank(),
                "SKIPPED: " + ENV_URL + " is not set. To run the database-backed tests, create a LOCAL database whose name ends in _test and set "
                        + ENV_URL + " (e.g. jdbc:postgresql://localhost:5432/nforce_poc_test), " + ENV_USER + " and " + ENV_PASSWORD + ".");

        Target t = checkTarget(url, System.getenv(ENV_ALLOW_REMOTE_HOST), System.getenv(ENV_SCHEMA), System.getenv(ENV_CONFIRM));
        String user = System.getenv(ENV_USER);
        if (user == null || user.isBlank()) {
            throw refuse(ENV_USER + " is not set.");
        }
        String password = System.getenv(ENV_PASSWORD);
        PocItDatabase db = new PocItDatabase(t, user, password == null ? "" : password);
        if (t.remote()) {
            System.out.println("POC_IT remote mode: host=" + t.host() + " database=" + t.database() + " schema=" + t.schema()
                    + " (writes go ONLY to that throwaway schema; nothing is written to public; confirmed by " + ENV_CONFIRM + ")");
        }
        try {
            db.build();
        } catch (RuntimeException | Error e) {
            db.close(); // never leave a half-built schema behind
            throw e;
        }
        return db;
    }

    /* ----------------------------------------------------------------------------------------------- accessors */

    private String baseUrl() {
        return "jdbc:postgresql://" + target.host() + ":" + target.port() + "/" + target.database();
    }

    private String ssl() {
        return target.remote() ? "&sslmode=require" : "";
    }

    /**
     * URL for the application's connections. Default: the throwaway schema first, public after it. Remote: the throwaway schema ONLY, so
     * nothing can resolve to a live table. Both carry safety timeouts.
     */
    String jdbcUrl() {
        return baseUrl() + "?currentSchema=" + target.schema() + (target.remote() ? "" : ",public") + ssl() + "&ApplicationName=poc-it"
                + "&options=-c%20lock_timeout%3D15000%20-c%20statement_timeout%3D60000";
    }

    /** URL for Flyway: the same schema search path, without the statement timeout (migrations may take a while). */
    private String flywayUrl() {
        return baseUrl() + "?currentSchema=" + target.schema() + (target.remote() ? "" : ",public") + ssl();
    }

    String user() { return user; }

    String password() { return password; }

    String schema() { return target.schema(); }

    private Connection admin() throws SQLException {
        return DriverManager.getConnection(baseUrl() + (target.remote() ? "?sslmode=require" : ""), user, password);
    }

    /* -------------------------------------------------------------------------------------------------- build */

    private void build() {
        // Local only (a temp folder): assemble the chain and, in remote mode, prove its DROPs before touching the database.
        migrationsDir = filteredMigrations();
        List<Drop> unproven = List.of();
        if (target.remote()) {
            List<Path> chain = chainFiles(migrationsDir);
            List<String> forbidden = forbiddenStatements(chain);
            if (!forbidden.isEmpty()) {
                throw refuse("the migration chain contains statements that reach beyond one schema: " + forbidden);
            }
            unproven = unprovenDrops(chain);
        }

        try (Connection c = admin(); Statement s = c.createStatement()) {
            checkIdentity(s);
            checkSchemaIsFree(c);
            prepareExtension(c, s);
            if (target.remote()) refuseIfLiveObjectsWouldBeHit(c, unproven);
            // every refusal above happens before the first write; this is the first one
            if (!SCHEMA_NAME.matcher(target.schema()).matches()) {
                throw refuse("the schema name \"" + target.schema() + "\" is not a poc_it_ throwaway name.");
            }
            s.execute("CREATE SCHEMA " + target.schema());
            created = true;
            if (target.remote()) {
                Runtime.getRuntime().addShutdownHook(new Thread(this::close, "poc-it-drop-schema"));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not prepare the test database: " + e.getMessage(), e);
        }

        MigrateResult result = Flyway.configure()
                .dataSource(flywayUrl(), user, password)
                .locations("filesystem:" + migrationsDir.toAbsolutePath())
                // Flyway manages ONLY the throwaway schema; its history table lives there. clean is never used.
                .schemas(target.schema())
                .defaultSchema(target.schema())
                .cleanDisabled(true)
                .validateOnMigrate(true)
                .load()
                .migrate();
        if (!result.success) {
            throw new IllegalStateException("Flyway did not apply the filtered migration chain cleanly: " + result.warnings);
        }
        verifyIsolation();
    }

    private void checkIdentity(Statement s) throws SQLException {
        try (ResultSet rs = s.executeQuery("SELECT current_database(), COALESCE(host(inet_server_addr()), 'socket')")) {
            rs.next();
            String db = rs.getString(1);
            String addr = rs.getString(2);
            if (target.remote()) {
                if (!db.equals(target.database())) {
                    throw refuse("connected to database \"" + db + "\" but the URL named \"" + target.database() + "\".");
                }
                System.out.println("POC_IT connected: host=" + target.host() + " database=" + db + " (server address " + addr + ")");
            } else {
                // defence in depth: whatever the URL said, this must really be a local *_test database
                if (!db.endsWith("_test")) {
                    throw refuse("connected to database \"" + db + "\", which does not end in _test.");
                }
                if (!(addr.equals("127.0.0.1") || addr.equals("::1") || addr.equals("socket"))) {
                    throw refuse("the server address is " + addr + ", not loopback.");
                }
            }
        }
    }

    private void checkSchemaIsFree(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pg_namespace WHERE nspname = ?")) {
            ps.setString(1, target.schema());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw refuse("the schema \"" + target.schema() + "\" already exists in " + target.database()
                            + ". Choose another " + ENV_SCHEMA + "; nothing was changed.");
                }
            }
        }
    }

    private void prepareExtension(Connection c, Statement s) throws SQLException {
        if (!target.remote()) {
            // btree_gist lives in public BEFORE the schema exists, so no throwaway object can ever own (and drop) it
            try {
                s.execute("CREATE EXTENSION IF NOT EXISTS btree_gist SCHEMA public");
            } catch (SQLException e) {
                throw new IllegalStateException("Could not create the btree_gist extension in " + target.database()
                        + " (a database owner can; PostgreSQL ships it): " + e.getMessage(), e);
            }
        }
        try (ResultSet rs = s.executeQuery("SELECT n.nspname FROM pg_extension e JOIN pg_namespace n ON n.oid = e.extnamespace WHERE e.extname = 'btree_gist'")) {
            boolean there = rs.next();
            String ns = there ? rs.getString(1) : null;
            if (target.remote() && !there) {
                throw refuse("btree_gist does not exist in " + target.database() + ". This harness does NOT run CREATE EXTENSION on a remote "
                        + "database; ask the database owner to create it in public, then run again. Nothing was changed.");
            }
            if (!there || !"public".equals(ns)) {
                throw refuse("btree_gist exists but not in the public schema (" + ns + "), so a throwaway schema could not use it safely.");
            }
        }
    }

    /** A temp folder with db/migration minus the pgvector-dependent AI migrations, plus the proposed V120 / V121 / V122 while not promoted. */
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
            // V120, V121, V122 and V123 may still be only proposed: add each from db-proposed, but only while db/migration has no file of that
            // version, so promoting one later cannot produce a duplicate version. Flyway orders by version, so they run after V119.
            addProposedUnlessPromoted(dir, "V120__", "V120__status_report_poc_nudge.sql");
            addProposedUnlessPromoted(dir, "V121__", "V121__status_report_daily.sql");
            addProposedUnlessPromoted(dir, "V122__", "V122__status_report_period_start.sql");
            // V123 (Team Lead approval, escalation and the sprint plan) is proposed too: it runs after V122.
            addProposedUnlessPromoted(dir, "V123__", "V123__status_report_tl_escalation_sprint.sql");
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException("Could not assemble the filtered migrations: " + e.getMessage(), e);
        }
    }

    private static void addProposedUnlessPromoted(Path dir, String versionPrefix, String proposedName) throws IOException {
        boolean promoted;
        try (Stream<Path> files = Files.list(dir)) {
            promoted = files.anyMatch(f -> f.getFileName().toString().startsWith(versionPrefix));
        }
        Path proposed = Path.of("db-proposed", proposedName);
        if (!promoted && Files.isRegularFile(proposed)) {
            Files.copy(proposed, dir.resolve(proposed.getFileName()), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static List<Path> chainFiles(Path dir) {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(Files::isRegularFile).toList();
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the migration folder: " + e.getMessage(), e);
        }
    }

    /* ------------------------------------------------------------------------------------ drop-safety preflight */

    private static final Pattern CREATES = Pattern.compile(
            "(?im)^\\s*CREATE\\s+(?:OR\\s+REPLACE\\s+)?(?:UNIQUE\\s+)?(?:TABLE|INDEX|FUNCTION|VIEW|TYPE|SEQUENCE|TRIGGER)\\s+"
                    + "(?:CONCURRENTLY\\s+)?(?:IF\\s+NOT\\s+EXISTS\\s+)?([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern RENAMES = Pattern.compile(
            "(?im)^\\s*ALTER\\s+(?:TABLE|INDEX|SEQUENCE|VIEW)\\s+(?:IF\\s+EXISTS\\s+)?[A-Za-z0-9_]+\\s+RENAME\\s+TO\\s+([A-Za-z_][A-Za-z0-9_]*)");
    /** A constraint that owns an index (UNIQUE / PRIMARY KEY / EXCLUDE) creates an index of the same name. */
    private static final Pattern CONSTRAINT_INDEX = Pattern.compile(
            "(?im)\\bCONSTRAINT\\s+([A-Za-z_][A-Za-z0-9_]*)\\s+(?:UNIQUE|PRIMARY\\s+KEY|EXCLUDE)\\b");
    private static final Pattern DROPS = Pattern.compile(
            "(?im)^\\s*DROP\\s+(TABLE|INDEX|FUNCTION|VIEW|TYPE|SEQUENCE)\\s+(?:CONCURRENTLY\\s+)?(?:IF\\s+EXISTS\\s+)?([A-Za-z_][A-Za-z0-9_]*)");
    /** Anything that reaches beyond one schema, or is destructive without a name to check. */
    private static final Pattern FORBIDDEN = Pattern.compile(
            "(?im)^\\s*(?:TRUNCATE\\b|DROP\\s+(?:SCHEMA|DATABASE|ROLE|USER|EXTENSION)\\b|ALTER\\s+(?:SYSTEM|DATABASE|ROLE|USER)\\b|"
                    // "SET ROLE <name>" is a statement; "SET role = 'X'" (an UPDATE's column assignment) is not
                    + "CREATE\\s+(?:ROLE|USER|DATABASE)\\b|GRANT\\b|REVOKE\\b|SET\\s+(?:SESSION\\s+|LOCAL\\s+)?ROLE\\s+(?!=))");

    private static String stripComments(String sql) {
        return sql.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)--.*$", "");
    }

    private static int versionOf(Path f) {
        Matcher m = Pattern.compile("^V(\\d+)__").matcher(f.getFileName().toString());
        return m.find() ? Integer.parseInt(m.group(1)) : Integer.MAX_VALUE;
    }

    /** An unqualified DROP whose target no earlier (or same) migration of the chain creates. */
    record Drop(String file, String kind, String name) {
        @Override public String toString() { return file + ": DROP " + kind + " " + name; }
    }

    /**
     * Every unqualified {@code DROP TABLE|INDEX|FUNCTION|VIEW|TYPE|SEQUENCE <name>} in the chain whose name no earlier (or same)
     * migration creates. On a fresh throwaway schema such a DROP finds nothing (a no-op with IF EXISTS, an error without it); it could
     * only ever hit a LIVE object if public were reachable. The remote run therefore keeps public off the search path AND checks, before
     * writing anything, that no such object exists in the live database ({@link #refuseIfLiveObjectsWouldBeHit}).
     */
    static List<Drop> unprovenDrops(List<Path> files) {
        List<Drop> out = new ArrayList<>();
        analyse(files, out, new ArrayList<>());
        return out;
    }

    /**
     * Statements that reach beyond one schema, which a throwaway-schema run must never contain: TRUNCATE, DROP SCHEMA / DATABASE / ROLE /
     * USER / EXTENSION, ALTER SYSTEM / DATABASE / ROLE / USER, CREATE ROLE / USER / DATABASE, GRANT, REVOKE, SET ROLE. (V54's
     * {@code CREATE EXTENSION IF NOT EXISTS btree_gist} is deliberately allowed: the extension must already exist in public.)
     */
    static List<String> forbiddenStatements(List<Path> files) {
        List<String> out = new ArrayList<>();
        analyse(files, new ArrayList<>(), out);
        return out;
    }

    private static void analyse(List<Path> files, List<Drop> unproven, List<String> forbidden) {
        List<Path> ordered = new ArrayList<>(files);
        ordered.sort(Comparator.comparingInt(PocItDatabase::versionOf));
        Set<String> made = new HashSet<>();
        for (Path f : ordered) {
            String sql;
            try {
                sql = stripComments(Files.readString(f));
            } catch (IOException e) {
                throw new IllegalStateException("Could not read " + f + ": " + e.getMessage(), e);
            }
            for (Pattern p : List.of(CREATES, RENAMES, CONSTRAINT_INDEX)) {
                Matcher m = p.matcher(sql);
                while (m.find()) made.add(m.group(1).toLowerCase(Locale.ROOT));
            }
            Matcher d = DROPS.matcher(sql);
            while (d.find()) {
                if (!made.contains(d.group(2).toLowerCase(Locale.ROOT))) {
                    unproven.add(new Drop(f.getFileName().toString(), d.group(1).toUpperCase(Locale.ROOT), d.group(2)));
                }
            }
            Matcher bad = FORBIDDEN.matcher(sql);
            while (bad.find()) forbidden.add(f.getFileName() + ": " + bad.group().trim());
        }
    }

    /**
     * Read-only, before the first write: for each unproven DROP, the named object must not exist in the live database (a relation is
     * looked up with to_regclass on the admin connection, whose search_path includes public). A FUNCTION or TYPE cannot be checked that
     * way, so one of those is refused outright.
     */
    private void refuseIfLiveObjectsWouldBeHit(Connection c, List<Drop> unproven) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            for (Drop d : unproven) {
                if (d.kind().equals("FUNCTION") || d.kind().equals("TYPE")) {
                    throw refuse("the chain contains " + d + ", which cannot be checked against the live database. Nothing was changed.");
                }
                ps.setString(1, d.name());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getBoolean(1)) {
                        throw refuse("the chain contains " + d + " and an object of that name EXISTS in " + target.database()
                                + ", so the DROP could hit it. Nothing was changed.");
                    }
                }
                System.out.println("POC_IT preflight: " + d + " finds nothing live (absent in " + target.database() + "; public is off the search path)");
            }
        }
    }

    /* ------------------------------------------------------------------------------------------ isolation proof */

    /**
     * Remote mode: proves, on a real test connection, that the search_path is the throwaway schema alone and that NO table that exists
     * only in public (a live table the chain did not create, for example the excluded ai_* tables) can be resolved by name.
     * Default mode keeps public on the path by design and skips this.
     */
    private void verifyIsolation() {
        if (!target.remote()) return;
        try (Connection c = DriverManager.getConnection(jdbcUrl(), user, password); Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("SHOW search_path")) {
                rs.next();
                String path = rs.getString(1).replace("\"", "").trim();
                if (!path.equals(target.schema())) {
                    throw refuse("the test connection's search_path is \"" + path + "\", not just the throwaway schema; a live table could be reached.");
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT count(*) FROM pg_tables p WHERE p.schemaname = 'public' "
                            + "AND NOT EXISTS (SELECT 1 FROM pg_tables t WHERE t.schemaname = ? AND t.tablename = p.tablename) "
                            + "AND to_regclass(quote_ident(p.tablename)) IS NOT NULL")) {
                ps.setString(1, target.schema());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getInt(1) != 0) {
                        throw refuse(rs.getInt(1) + " live table(s) that are not in the throwaway schema can still be resolved by name from a test connection.");
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not verify search-path isolation: " + e.getMessage(), e);
        }
    }

    /**
     * Fails unless every named table exists IN the throwaway schema. The tests call this with exactly the tables they (and the code under
     * test) read or write, so a table missing from the schema is caught before any test runs, never silently served from public.
     */
    void requireTables(String... tables) {
        try (Connection c = DriverManager.getConnection(jdbcUrl(), user, password);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT n.nspname FROM pg_class k JOIN pg_namespace n ON n.oid = k.relnamespace WHERE k.oid = to_regclass(?) AND k.relkind = 'r'")) {
            for (String t : tables) {
                ps.setString(1, target.schema() + "." + t);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || !target.schema().equals(rs.getString(1))) {
                        throw new IllegalStateException("The table \"" + t + "\" is not in the throwaway schema " + target.schema()
                                + ", so a test could be reading or writing a live table. Stopping before any test runs.");
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not verify the throwaway tables: " + e.getMessage(), e);
        }
    }

    /* ------------------------------------------------------------------------------------------------- cleanup */

    /**
     * Drops the throwaway schema (only if THIS run created it, and only a schema named exactly poc_it_<8 hex>) and the temp migration
     * folder. Safe to call more than once. A failed drop is reported loudly with the manual statement; it never throws.
     */
    synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            if (created) dropSchema();
        } finally {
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

    private void dropSchema() {
        String schema = target.schema();
        if (!SCHEMA_NAME.matcher(schema).matches()) {
            throw new IllegalStateException("REFUSING to drop schema \"" + schema + "\": it is not a poc_it_ throwaway schema.");
        }
        try (Connection c = admin(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        } catch (SQLException e) {
            System.err.println("!!!!!! COULD NOT DROP THE THROWAWAY SCHEMA " + schema + " on " + target.host() + " / " + target.database()
                    + ": " + e.getMessage());
            System.err.println("!!!!!! Clean it up by hand (it holds only test data):  DROP SCHEMA IF EXISTS " + schema + " CASCADE;");
        }
    }
}
