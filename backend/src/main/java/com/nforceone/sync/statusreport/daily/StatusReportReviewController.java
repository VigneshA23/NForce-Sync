package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportDtos.DecisionRequest;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.HistoryItem;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ReviewRow;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * The reviewers' side of the Daily Report: the queue, approve and reject ("send-back" on the wire; the state is stored as SENT_BACK).
 * No class-level role annotation: the project-scoped {@link StatusReportPolicy} / service scope decides. The Team Lead is the approver
 * and decides; the PM decides once a report has escalated; Admins and Super Admins only read.
 */
@RestController
@RequestMapping("/api/status-reports")
public class StatusReportReviewController {

    private final StatusReportReviewService service;

    public StatusReportReviewController(StatusReportReviewService service) {
        this.service = service;
    }

    /**
     * {@code ?type=daily|weekly} (default daily), {@code ?state=SUBMITTED|APPROVED|SENT_BACK} (default all three), {@code ?projectId=},
     * {@code ?q=}, and {@code ?from=} / {@code ?to=} (yyyy-MM-dd, the report's day, both ends included).
     */
    @GetMapping("/review")
    public List<ReviewRow> queue(@RequestParam(required = false) String type, @RequestParam(required = false) String state,
                                 @RequestParam(required = false) Long projectId, @RequestParam(required = false) String q,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.queue(email(), type, state, projectId, q, from, to);
    }

    /** The report's audit trail: when it was submitted, escalated, approved or rejected, by whom, with a rejection's full comment. */
    @GetMapping("/{id}/history")
    public List<HistoryItem> history(@PathVariable long id) {
        return service.history(email(), id);
    }

    /** The report's earlier versions (kept when it was rejected), oldest first, each marked Superseded with its rejection comment. */
    @GetMapping("/{id}/versions")
    public List<DailyReportDtos.VersionItem> versions(@PathVariable long id) {
        return service.versions(email(), id);
    }

    /** One earlier version in full, read-only: its content as it was rejected. 404 when the report has no such version. */
    @GetMapping("/{id}/versions/{no}")
    public DailyReportDtos.VersionDetail version(@PathVariable long id, @PathVariable int no) {
        return service.version(email(), id, no);
    }

    @PostMapping("/{id}/approve")
    public Map<String, Object> approve(@PathVariable long id, @RequestBody(required = false) DecisionRequest body) {
        service.approve(email(), id, body == null ? null : body.expectedVersion());
        return Map.of("ok", true);
    }

    @PostMapping("/{id}/send-back")
    public Map<String, Object> sendBack(@PathVariable long id, @RequestBody(required = false) DecisionRequest body) {
        service.sendBack(email(), id, body == null ? null : body.expectedVersion(), body == null ? null : body.comment());
        return Map.of("ok", true);
    }

    @ExceptionHandler(StatusReportRejection.class)
    public ResponseEntity<Map<String, Object>> rejected(StatusReportRejection ex) {
        return StatusReportErrors.body(ex);
    }

    private static String email() {
        return (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}
