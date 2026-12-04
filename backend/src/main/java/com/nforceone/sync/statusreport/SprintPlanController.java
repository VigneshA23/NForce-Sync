package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.dto.SprintPlanDto;
import com.nforceone.sync.statusreport.dto.SprintRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A project's sprint plan, for its Project Manager. There is deliberately no class-level role annotation: the project-scoped
 * {@link StatusReportPocPolicy} (the same rule as the Status Report POC) is the authority, so a role never grants or hides anything.
 * Every call answers the whole updated plan, so the page never has to guess.
 */
@RestController
@RequestMapping("/api/projects/{projectId}/sprint-plan")
public class SprintPlanController {

    private final SprintPlanService service;

    public SprintPlanController(SprintPlanService service) {
        this.service = service;
    }

    @GetMapping
    public SprintPlanDto get(@PathVariable Long projectId) {
        return service.get(actingEmail(), projectId);
    }

    /** Adds sprint {@code number}, or changes its dates when it exists. {@code required = false}: a missing body is judged AFTER authorization. */
    @PutMapping("/{number}")
    public SprintPlanDto save(@PathVariable Long projectId, @PathVariable Integer number, @RequestBody(required = false) SprintRequest request) {
        return service.save(actingEmail(), projectId, number, request);
    }

    @DeleteMapping("/{number}")
    public SprintPlanDto remove(@PathVariable Long projectId, @PathVariable Integer number) {
        return service.remove(actingEmail(), projectId, number);
    }

    private String actingEmail() {
        return (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}
