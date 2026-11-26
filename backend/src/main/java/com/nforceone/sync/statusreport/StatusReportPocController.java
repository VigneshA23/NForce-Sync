package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.dto.PocCandidateDto;
import com.nforceone.sync.statusreport.dto.StatusReportPocDto;
import com.nforceone.sync.statusreport.dto.UpdateStatusReportPocRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The Status Report POC of a project: who files its status reports. Only the project's own Project Manager may use any of
 * these (see StatusReportPocPolicy) — there is deliberately no class-level role annotation, the project-scoped policy is
 * the authority and everyone else gets 403.
 */
@RestController
@RequestMapping("/api/projects/{projectId}/status-report-poc")
public class StatusReportPocController {

    private final StatusReportPocService service;

    public StatusReportPocController(StatusReportPocService service) {
        this.service = service;
    }

    @GetMapping
    public StatusReportPocDto get(@PathVariable Long projectId) {
        return service.get(actingEmail(), projectId);
    }

    /** Search for who could be the POC: {@code ?q=} is a name fragment, server-side, id + name only. */
    @GetMapping("/candidates")
    public List<PocCandidateDto> candidates(@PathVariable Long projectId,
                                            @RequestParam(required = false) String q) {
        return service.candidates(actingEmail(), projectId, q);
    }

    /** Set the POC. {@code required = false} so a missing body is judged AFTER authorization (403 before 400). */
    @PutMapping
    public StatusReportPocDto change(@PathVariable Long projectId,
                                     @RequestBody(required = false) UpdateStatusReportPocRequest request) {
        return service.change(actingEmail(), projectId, request);
    }

    private String actingEmail() {
        return (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}
