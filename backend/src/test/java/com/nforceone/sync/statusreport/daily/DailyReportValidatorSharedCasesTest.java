package com.nforceone.sync.statusreport.daily;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server half of the validator parity check. The page carries a TypeScript copy of {@link DailyReportValidator}
 * (frontend/src/lib/statusReport/dailyValidator.ts) to show "N to fix before submitting" while typing; both are run against the SAME
 * file, statusreport/daily-validator-cases.json: the same issues in the same order with the same path, section, label, message and
 * format flag. Change a rule in both validators and in that file, or one of the two tests fails.
 */
class DailyReportValidatorSharedCasesTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void everySharedCaseGivesExactlyTheExpectedIssues() throws Exception {
        JsonNode root;
        try (InputStream in = getClass().getResourceAsStream("/statusreport/daily-validator-cases.json")) {
            assertTrue(in != null, "shared cases file is missing from the test resources");
            root = JSON.readTree(in);
        }
        JsonNode cases = root.get("cases");
        assertTrue(cases.size() >= 50, "the shared cases file looks truncated");
        for (JsonNode c : cases) {
            String name = c.get("name").asText();
            DailyReportBody body = JSON.treeToValue(c.get("body"), DailyReportBody.class);
            List<DailyReportIssue> actual = DailyReportValidator.validate(body);

            List<String> expected = new ArrayList<>();
            for (JsonNode i : c.get("issues")) expected.add(show(i.get("path").asText(), i.get("section").asText(), i.get("label").asText(),
                    i.get("message").asText(), i.get("format").asBoolean()));
            List<String> got = actual.stream().map(i -> show(i.path(), i.section(), i.label(), i.message(), i.format())).toList();
            assertEquals(expected, got, "case: " + name);

            assertEquals(c.get("total").asInt(), actual.size(), "total, case: " + name);
            assertEquals(c.get("formatCount").asInt(), DailyReportValidator.formatIssues(body).size(), "format count, case: " + name);
            Map<String, Integer> bySection = new LinkedHashMap<>();
            for (DailyReportIssue i : actual) bySection.merge(i.section(), 1, Integer::sum);
            Map<String, Integer> expectedBySection = new LinkedHashMap<>();
            c.get("bySection").fields().forEachRemaining(e -> expectedBySection.put(e.getKey(), e.getValue().asInt()));
            assertEquals(expectedBySection, bySection, "sections, case: " + name);
        }
    }

    @Test
    void theEmptyFormIsTheHeadlineCase() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/statusreport/daily-validator-cases.json")) {
            JsonNode first = JSON.readTree(in).get("cases").get(0);
            assertEquals("the empty form the page starts with", first.get("name").asText());
            assertEquals(25, first.get("total").asInt());
            assertEquals(8, first.get("bySection").get("Details").asInt());
            assertEquals(4, first.get("bySection").get("Summary").asInt());
            assertEquals(7, first.get("bySection").get("Test execution").asInt());
            assertEquals(5, first.get("bySection").get("Defects raised today").asInt());
            assertEquals(1, first.get("bySection").get("Plan for tomorrow").asInt());
        }
    }

    private static String show(String path, String section, String label, String message, boolean format) {
        return path + " | " + section + " | " + label + " | " + message + " | " + format;
    }
}
