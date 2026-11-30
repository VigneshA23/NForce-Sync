package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportDtos.Excuse;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ExcuseRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Admin and Super Admin only (the service checks the role again). Excuse a missed day with a reason, and take it back. */
@RestController
@RequestMapping("/api/admin/status-report-excuses")
@PreAuthorize("hasAnyRole('ADMIN','SUPERADMIN')")
public class StatusReportExcuseController {

    private final StatusReportExcuseService service;

    public StatusReportExcuseController(StatusReportExcuseService service) {
        this.service = service;
    }

    @GetMapping
    public List<Excuse> list(@RequestParam long projectId, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return service.list(email(), projectId, from, to);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Excuse excuse(@RequestBody ExcuseRequest body) {
        return service.excuse(email(), body);
    }

    @DeleteMapping
    public Map<String, Object> unexcuse(@RequestParam long projectId, @RequestParam String date) {
        service.unexcuse(email(), projectId, date);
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
