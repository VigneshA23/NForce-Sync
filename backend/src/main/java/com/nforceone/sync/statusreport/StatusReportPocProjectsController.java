package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.dto.MyPocProjectDto;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The Project Manager's list of their own projects for the sidebar "Status Report POC" page. A separate class from
 * {@link StatusReportPocController} because its path has no {projectId}. Authorization is the same project-scoped policy:
 * only an ACTIVE user whose role is PM may call it, and they only ever get projects whose pm_id is themselves.
 */
@RestController
@RequestMapping("/api/projects/status-report-poc")
public class StatusReportPocProjectsController {

    private final StatusReportPocService service;

    public StatusReportPocProjectsController(StatusReportPocService service) {
        this.service = service;
    }

    @GetMapping("/mine")
    public List<MyPocProjectDto> mine() {
        return service.myProjects(actingEmail());
    }

    private String actingEmail() {
        return (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}
