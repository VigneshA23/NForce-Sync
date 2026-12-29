package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Filters;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Page;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Summary;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * Admin and Super Admin only (everyone else gets 403 from {@code @PreAuthorize}, on the API as well as in the menu). Read-only: there is
 * no POST, PUT or DELETE, so an audit entry cannot be edited or removed from here.
 */
@RestController
@RequestMapping("/api/admin/status-report-audit")
@PreAuthorize("hasAnyRole('ADMIN','SUPERADMIN')")
public class StatusReportAuditController {

    private final StatusReportAuditService service;

    public StatusReportAuditController(StatusReportAuditService service) {
        this.service = service;
    }

    @GetMapping
    public Page list(@RequestParam(required = false) Long project, @RequestParam(required = false) String action,
                     @RequestParam(required = false) String actorName,
                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                     @RequestParam(required = false) String type,
                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "8") int size,
                     @RequestParam(defaultValue = "desc") String sort) {
        return service.list(new Filters(project, action, actorName, from, to, type), page, size, !"asc".equalsIgnoreCase(sort));
    }

    /** The tile counts for the same filters. */
    @GetMapping("/summary")
    public Summary summary(@RequestParam(required = false) Long project, @RequestParam(required = false) String action,
                           @RequestParam(required = false) String actorName,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                           @RequestParam(required = false) String type) {
        return service.summary(new Filters(project, action, actorName, from, to, type));
    }
}
