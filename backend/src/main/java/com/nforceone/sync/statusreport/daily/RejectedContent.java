package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.StatusReportStore.VersionRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;

/**
 * SYNC-923: a rejected (SENT_BACK) report cannot be submitted again until its content has changed. The content that was rejected is kept
 * as the report's latest earlier version (see StatusReportReviewService#keepRejectedVersion), so "changed" means: the canonical content
 * ({@link DailyReportContent#hash}, the same rule as the identical-content check) differs from that version's. Without the version table
 * (or on a body that cannot be read) there is nothing to compare, so the report is not blocked.
 */
final class RejectedContent {

    private static final Logger log = LoggerFactory.getLogger(RejectedContent.class);
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    static final String CODE = "UNCHANGED_SINCE_REJECTION";
    static final String MESSAGE = "This report was rejected. Make at least one change to it before submitting it again.";

    private RejectedContent() {}

    /** True when {@code current} has exactly the content that was rejected last. */
    static boolean unchangedSinceRejection(StatusReportStore store, long reportId, DailyReportBody current) {
        VersionRecord last = store.versions(reportId).stream().max(Comparator.comparingInt(VersionRecord::versionNo)).orElse(null);
        if (last == null || last.bodyJson() == null) return false;
        try {
            DailyReportBody rejected = MAPPER.readValue(last.bodyJson(), DailyReportBody.class);
            return DailyReportContent.hash(rejected).equals(DailyReportContent.hash(current));
        } catch (RuntimeException e) {
            log.warn("Could not compare status report {} with its rejected version: {}", reportId, e.toString());
            return false;
        }
    }
}
