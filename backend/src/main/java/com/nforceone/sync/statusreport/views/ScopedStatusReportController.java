package com.nforceone.sync.statusreport.views;

import com.nforceone.sync.statusreport.daily.StatusReportErrors;
import com.nforceone.sync.statusreport.daily.StatusReportRejection;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.ListResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * GET /api/status-reports/scoped: the Daily reports of the projects the caller leads ({@code role=tl}) or manages ({@code role=pm}).
 * No class-level role annotation: the project scope in {@link ScopedStatusReportService} decides, as for the review queue. Opening one
 * report (and its Excel) reuses GET /api/status-reports/{id} and /{id}/excel, which answer 403 for another project's report.
 */
@RestController
@RequestMapping("/api/status-reports/scoped")
public class ScopedStatusReportController {

    private final ScopedStatusReportService service;

    public ScopedStatusReportController(ScopedStatusReportService service) {
        this.service = service;
    }

    @GetMapping
    public ListResponse list(@RequestParam String role, @RequestParam(required = false) Long project, @RequestParam(required = false) Long poc,
                             @RequestParam(required = false) String state, @RequestParam(required = false) String from,
                             @RequestParam(required = false) String to) {
        return service.list(email(), role, new Filters(project, poc, state, from, to));
    }

    @ExceptionHandler(StatusReportRejection.class)
    public ResponseEntity<Map<String, Object>> rejected(StatusReportRejection ex) {
        return StatusReportErrors.body(ex);
    }

    private static String email() {
        return (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}
