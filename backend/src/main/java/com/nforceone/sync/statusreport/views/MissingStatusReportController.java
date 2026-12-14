package com.nforceone.sync.statusreport.views;

import com.nforceone.sync.statusreport.daily.StatusReportErrors;
import com.nforceone.sync.statusreport.daily.StatusReportRejection;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.RemindResult;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.Response;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/**
 * The Missing status reports tab for a Team Lead ({@code role=tl}) or a PM ({@code role=pm}): GET the projects with gaps, POST a reminder to one
 * project's POC or to every POC in the filtered list. No class-level role annotation: the project scope in {@link MissingStatusReportService} decides.
 * {@code from} and {@code to} are required (yyyy-MM-dd); the server clips {@code to} to today.
 */
@RestController
@RequestMapping("/api/status-reports/missing")
public class MissingStatusReportController {

    private final MissingStatusReportService service;

    public MissingStatusReportController(MissingStatusReportService service) {
        this.service = service;
    }

    @GetMapping
    public Response list(@RequestParam String role, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                         @RequestParam(required = false) Long project, @RequestParam(required = false) String q) {
        return service.list(email(), role, new Filters(project, q, from, to));
    }

    @PostMapping("/{projectId}/remind")
    public RemindResult remind(@PathVariable long projectId, @RequestParam String role,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) java.util.List<LocalDate> dates) {
        return service.remind(email(), role, projectId, new Filters(projectId, null, from, to), dates);
    }

    @PostMapping("/remind-all")
    public RemindResult remindAll(@RequestParam String role, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                  @RequestParam(required = false) Long project, @RequestParam(required = false) String q) {
        return service.remindAll(email(), role, new Filters(project, q, from, to));
    }

    @ExceptionHandler(StatusReportRejection.class)
    public ResponseEntity<Map<String, Object>> rejected(StatusReportRejection ex) {
        return StatusReportErrors.body(ex);
    }

    private static String email() {
        return (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}
