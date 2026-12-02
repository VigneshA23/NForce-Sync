package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.PocItDatabase.Target;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The URL / environment guard of {@link PocItDatabase}, and the drop-safety preflight. Pure: no database is contacted and no environment
 * variable is read, so this always runs. Fictional host names only.
 */
class PocItDatabaseGuardTest {

    static final String HOST = "db.sync-test.example.test";
    static final String REMOTE = "jdbc:postgresql://" + HOST + "/syncdb?sslmode=require";
    static final String SCHEMA = "poc_it_0a1b2c3d";
    static final String CONFIRM = SCHEMA + "@" + HOST;

    private static void refused(String url, String allow, String schema, String confirm, String... mentions) {
        var thrown = assertThatThrownBy(() -> PocItDatabase.checkTarget(url, allow, schema, confirm))
                .isInstanceOf(IllegalStateException.class).hasMessageStartingWith("REFUSING to run");
        for (String m : mentions) thrown.hasMessageContaining(m);
    }

    /* ----------------------------------------------------------------------------- default (local) mode unchanged */

    @Test
    void theDefaultModeStillAcceptsOnlyALocalTestDatabase() {
        Target t = PocItDatabase.checkTarget("jdbc:postgresql://localhost:5433/nforce_poc_test", null, null, null);
        assertThat(t.remote()).isFalse();
        assertThat(t.host()).isEqualTo("localhost");
        assertThat(t.port()).isEqualTo(5433);
        assertThat(t.schema()).matches(PocItDatabase.SCHEMA_NAME);
        assertThat(PocItDatabase.checkTarget("jdbc:postgresql://127.0.0.1/x_test", "", null, null).remote()).isFalse(); // blank = unset
    }

    @Test
    void theDefaultModeStillRefusesEverythingElse() {
        refused("jdbc:postgresql://localhost:5432/syncdb", null, null, null, "_test");               // not a _test name
        refused(REMOTE, null, null, null);                                                           // a remote host without the opt-in
        refused("jdbc:postgresql://localhost/x_test?sslmode=require", null, null, null);             // a query string
        refused("jdbc:postgresql://db.example.test/x_test", null, null, null);                       // another host
        refused("", null, null, null);
    }

    /* --------------------------------------------------------------------------------------------- remote mode */

    @Test
    void theAllowedHostPassesWithSslmodeRequireAndAnyDatabaseName() {
        Target t = PocItDatabase.checkTarget(REMOTE, HOST, SCHEMA, CONFIRM);
        assertThat(t.remote()).isTrue();
        assertThat(t.host()).isEqualTo(HOST);
        assertThat(t.database()).isEqualTo("syncdb");          // the _test rule is waived only here
        assertThat(t.schema()).isEqualTo(SCHEMA);
        assertThat(t.port()).isEqualTo(5432);
        assertThat(PocItDatabase.checkTarget("jdbc:postgresql://" + HOST + ":6543/syncdb?sslmode=require", HOST, SCHEMA, CONFIRM).port()).isEqualTo(6543);
    }

    @Test
    void anyOtherHostIsRefusedEvenWithTheOptInSet() {
        refused("jdbc:postgresql://other.example.test/syncdb?sslmode=require", HOST, SCHEMA, CONFIRM, "not the one allowed");
        refused("jdbc:postgresql://" + HOST + ".evil.example.test/syncdb?sslmode=require", HOST, SCHEMA, CONFIRM, "not the one allowed");
        refused("jdbc:postgresql://localhost/syncdb?sslmode=require", HOST, SCHEMA, CONFIRM, "not the one allowed"); // one single host
        refused(REMOTE, "*.example.test", SCHEMA, CONFIRM, "one exact host");                                         // no wildcard
        refused(REMOTE, "db.sync-test.example.test:5432", SCHEMA, CONFIRM, "one exact host");
    }

    @Test
    void aMissingOrDifferentSslmodeOrAnyExtraParameterIsRefused() {
        refused("jdbc:postgresql://" + HOST + "/syncdb", HOST, SCHEMA, CONFIRM, "sslmode=require");
        refused("jdbc:postgresql://" + HOST + "/syncdb?sslmode=disable", HOST, SCHEMA, CONFIRM, "sslmode=require");
        refused("jdbc:postgresql://" + HOST + "/syncdb?sslmode=prefer", HOST, SCHEMA, CONFIRM, "sslmode=require");
        refused(REMOTE + "&channel_binding=require", HOST, SCHEMA, CONFIRM, "no other parameter");
        refused("jdbc:postgresql://" + HOST + "/syncdb?currentSchema=public&sslmode=require", HOST, SCHEMA, CONFIRM, "no other parameter");
    }

    @Test
    void aBadOrMissingSchemaNameIsRefused() {
        refused(REMOTE, HOST, null, CONFIRM, "POC_IT_SCHEMA");
        refused(REMOTE, HOST, "", CONFIRM, "POC_IT_SCHEMA");
        refused(REMOTE, HOST, "public", "public@" + HOST, "POC_IT_SCHEMA");
        refused(REMOTE, HOST, "poc_it_0A1B2C3D", "poc_it_0A1B2C3D@" + HOST, "POC_IT_SCHEMA");   // upper case
        refused(REMOTE, HOST, "poc_it_0a1b2c3", "poc_it_0a1b2c3@" + HOST, "POC_IT_SCHEMA");    // 7 hex
        refused(REMOTE, HOST, "poc_it_0a1b2c3d0", "poc_it_0a1b2c3d0@" + HOST, "POC_IT_SCHEMA"); // 9 hex
        refused(REMOTE, HOST, "poc_it_0a1b2c3d; DROP SCHEMA public", CONFIRM, "POC_IT_SCHEMA");
    }

    @Test
    void theConfirmationMustNameThisSchemaAndThisHost() {
        refused(REMOTE, HOST, SCHEMA, null, "POC_IT_CONFIRM=" + CONFIRM);
        refused(REMOTE, HOST, SCHEMA, "", "POC_IT_CONFIRM=" + CONFIRM);
        refused(REMOTE, HOST, SCHEMA, SCHEMA, "POC_IT_CONFIRM=" + CONFIRM);
        refused(REMOTE, HOST, SCHEMA, "poc_it_ffffffff@" + HOST, "POC_IT_CONFIRM=" + CONFIRM);   // another schema
        refused(REMOTE, HOST, SCHEMA, SCHEMA + "@other.example.test", "POC_IT_CONFIRM=" + CONFIRM); // another host
        assertThat(PocItDatabase.checkTarget(REMOTE, HOST, SCHEMA, " " + CONFIRM + " ").schema()).isEqualTo(SCHEMA);
    }

    @Test
    void theRefusalNeverContainsACredential() {
        assertThatThrownBy(() -> PocItDatabase.checkTarget("jdbc:postgresql://" + HOST + "/syncdb?user=u&password=hunter2&sslmode=require", HOST, SCHEMA, CONFIRM))
                .hasMessageNotContaining("hunter2");
    }

    /* ----------------------------------------------------------------------------------- drop-safety preflight */

    private static List<Path> realChain() throws IOException {
        List<Path> chain;
        try (Stream<Path> files = Files.list(Path.of("src", "main", "resources", "db", "migration"))) {
            chain = new java.util.ArrayList<>(files.filter(f -> !PocItDatabase.EXCLUDED.matcher(f.getFileName().toString()).matches()).toList());
        }
        Path v122 = Path.of("db-proposed", "V122__status_report_period_start.sql");
        if (Files.isRegularFile(v122) && chain.stream().noneMatch(f -> f.getFileName().toString().startsWith("V122__"))) chain.add(v122);
        assertThat(chain).isNotEmpty();
        return chain;
    }

    @Test
    void theRealMigrationChainHasNoStatementThatReachesBeyondOneSchema() throws IOException {
        assertThat(PocItDatabase.forbiddenStatements(realChain())).isEmpty();
    }

    /**
     * The only unqualified DROPs in the chain whose target the chain itself does not create: V91 drops three LEGACY assistant tables
     * that were created by migrations which are not in this repository. On a fresh schema they find nothing; the remote run also checks
     * they do not exist in the live database before writing anything. Any NEW entry here must be reviewed, so it fails this test.
     */
    @Test
    void theOnlyDropsOfObjectsTheChainDoesNotCreateAreTheThreeLegacyAssistantTablesOfV91() throws IOException {
        assertThat(PocItDatabase.unprovenDrops(realChain()).stream().map(PocItDatabase.Drop::toString).toList())
                .containsExactlyInAnyOrder(
                        "V91__drop_legacy_assistant_tables.sql: DROP TABLE assistant_message",
                        "V91__drop_legacy_assistant_tables.sql: DROP TABLE assistant_conversation",
                        "V91__drop_legacy_assistant_tables.sql: DROP TABLE assistant_knowledge");
    }

    @Test
    void thePreflightFlagsADropOfSomethingTheChainNeverCreatesAndSchemaWideStatements(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("V1__a.sql"), "CREATE TABLE made (id INT);\nCREATE UNIQUE INDEX made_idx ON made (id);\n-- DROP TABLE commented;\n");
        Files.writeString(dir.resolve("V2__b.sql"),
                "DROP INDEX made_idx;\nDROP TABLE IF EXISTS live_only;\nDROP INDEX IF EXISTS also_live;\nTRUNCATE made;\nGRANT ALL ON made TO someone;\nDROP SCHEMA public CASCADE;\n"
                        + "SET ROLE postgres;\nUPDATE made\nSET role = 'X';\n");
        List<Path> files = List.of(dir.resolve("V2__b.sql"), dir.resolve("V1__a.sql"));
        List<String> unproven = PocItDatabase.unprovenDrops(files).stream().map(PocItDatabase.Drop::toString).toList();
        assertThat(unproven).containsExactlyInAnyOrder("V2__b.sql: DROP TABLE live_only", "V2__b.sql: DROP INDEX also_live");
        List<String> forbidden = PocItDatabase.forbiddenStatements(files);
        assertThat(forbidden).anyMatch(s -> s.contains("TRUNCATE")).anyMatch(s -> s.contains("GRANT")).anyMatch(s -> s.contains("DROP SCHEMA"))
                .anyMatch(s -> s.contains("SET ROLE"));
        assertThat(forbidden).noneMatch(s -> s.contains("role = 'X'"));   // a column assignment is not SET ROLE
    }

    @Test
    void aDropBeforeTheCreateIsFlagged(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("V1__a.sql"), "DROP TABLE later;\n");
        Files.writeString(dir.resolve("V2__b.sql"), "CREATE TABLE later (id INT);\n");
        assertThat(PocItDatabase.unprovenDrops(List.of(dir.resolve("V1__a.sql"), dir.resolve("V2__b.sql")))).hasSize(1);
    }
}
