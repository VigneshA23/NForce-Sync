package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.dto.MissingPocProjectDto;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Admin view of Status Report POC coverage. Admin and Super Admin only; a Project Manager manages their own projects through the
 * project settings page, not here.
 */
@RestController
@RequestMapping("/api/admin/status-report-poc")
@PreAuthorize("hasAnyRole('ADMIN','SUPERADMIN')")
public class StatusReportPocAdminController {

    private final StatusReportPocAdminService service;
    private final StatusReportPocNudgeService nudges;

    public StatusReportPocAdminController(StatusReportPocAdminService service, StatusReportPocNudgeService nudges) {
        this.service = service;
        this.nudges = nudges;
    }

    /**
     * The one write: reminds the Project Manager of each listed project, once per project (see StatusReportPocNudgeService). Answers
     * how many were sent and how many skipped; 503 with a clear message if the reminder table (V120) is not in this database.
     */
    @PostMapping("/remind-pms")
    public StatusReportPocNudgeService.NudgeResult remindPms() {
        return nudges.remindPms();
    }

    /** ACTIVE and ON_HOLD projects with no POC, or whose POC no longer qualifies, by project name. Read-only. */
    @GetMapping("/missing")
    public List<MissingPocProjectDto> missing() {
        return service.missing();
    }
}
