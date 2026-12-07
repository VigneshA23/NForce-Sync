package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.ExportRequest;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.ListResponse;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.MissingToday;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Summary;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin and Super Admin only (everyone else gets 403 from {@code @PreAuthorize}, on the API as well as in the menu): every submitted
 * Status Report across all projects, filtered on the server, and its PDF / Excel downloads.
 */
@RestController
@RequestMapping("/api/admin/status-reports")
@PreAuthorize("hasAnyRole('ADMIN','SUPERADMIN')")
public class AdminStatusReportController {

    private final AdminStatusReportService service;
    private final AdminStatusSummaryService summary;

    public AdminStatusReportController(AdminStatusReportService service, AdminStatusSummaryService summary) {
        this.service = service;
        this.summary = summary;
    }

    /** {@code submittedToday=true}: only reports submitted today (business zone); it replaces the date range. */
    @GetMapping
    public ListResponse list(@RequestParam(defaultValue = "daily") String type,
                             @RequestParam(required = false) Long project, @RequestParam(required = false) Long poc,
                             @RequestParam(required = false) Long tl, @RequestParam(required = false) Long pm,
                             @RequestParam(required = false) String state, @RequestParam(required = false) String from,
                             @RequestParam(required = false) String to, @RequestParam(required = false) String q,
                             @RequestParam(required = false) Boolean submittedToday) {
        return service.list(type, new Filters(project, poc, tl, pm, state, from, to, q, submittedToday, null, null));
    }

    /** The Daily "Status summary" tiles. Same filters as the list (the state is ignored); read-only counting. */
    @GetMapping("/summary")
    public Summary summary(@RequestParam(defaultValue = "daily") String type,
                           @RequestParam(required = false) Long project, @RequestParam(required = false) Long poc,
                           @RequestParam(required = false) Long tl, @RequestParam(required = false) Long pm,
                           @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                           @RequestParam(required = false) String q) {
        return summary.summary(type, new Filters(project, poc, tl, pm, null, from, to, q));
    }

    /** The projects behind the "Missing today" tile: project, POC, Team Lead and PM only (a missing report has no text to search). */
    @GetMapping("/missing-today")
    public MissingToday missingToday(@RequestParam(defaultValue = "daily") String type,
                                     @RequestParam(required = false) Long project, @RequestParam(required = false) Long poc,
                                     @RequestParam(required = false) Long tl, @RequestParam(required = false) Long pm) {
        return summary.missingToday(type, new Filters(project, poc, tl, pm, null, null, null, null));
    }

    @PostMapping("/export")
    public ResponseEntity<byte[]> export(@RequestBody ExportRequest request) {
        AdminStatusReportService.ExportFile file = service.export(request);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.filename()).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.bytes());
    }
}
