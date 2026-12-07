package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportDtos.DecisionRequest;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ReviewRow;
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

import java.util.List;
import java.util.Map;

/**
 * The reviewers' side of the Daily Report: the queue, approve and send back. No class-level role annotation: the project-scoped
 * {@link StatusReportPolicy} / service scope decides, and a Team Lead reads the queue but every decision is 403 for them.
 */
@RestController
@RequestMapping("/api/status-reports")
public class StatusReportReviewController {

    private final StatusReportReviewService service;

    public StatusReportReviewController(StatusReportReviewService service) {
        this.service = service;
    }

    /** {@code ?type=daily|weekly} (default daily), {@code ?state=SUBMITTED|APPROVED|SENT_BACK} (default all three), {@code ?projectId=}, {@code ?q=}. */
    @GetMapping("/review")
    public List<ReviewRow> queue(@RequestParam(required = false) String type, @RequestParam(required = false) String state,
                                 @RequestParam(required = false) Long projectId, @RequestParam(required = false) String q) {
        return service.queue(email(), type, state, projectId, q);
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
