package com.nforceone.sync.statusreport.views;

import com.nforceone.sync.statusreport.daily.StatusReportErrors;
import com.nforceone.sync.statusreport.daily.StatusReportRejection;
import com.nforceone.sync.statusreport.views.MyStatusHistoryService.Filters;
import com.nforceone.sync.statusreport.views.MyStatusHistoryService.Response;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** GET /api/status-reports/mine: the caller's own Daily reports on the projects where they are the POC. Opening one reuses GET /api/status-reports/{id} and its /excel. */
@RestController
@RequestMapping("/api/status-reports/mine")
public class MyStatusHistoryController {

    private final MyStatusHistoryService service;

    public MyStatusHistoryController(MyStatusHistoryService service) {
        this.service = service;
    }

    @GetMapping
    public Response list(@RequestParam(required = false) Long project, @RequestParam(required = false) String state,
                         @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return service.list((String) SecurityContextHolder.getContext().getAuthentication().getPrincipal(), new Filters(project, state, from, to));
    }

    @ExceptionHandler(StatusReportRejection.class)
    public ResponseEntity<Map<String, Object>> rejected(StatusReportRejection ex) {
        return StatusReportErrors.body(ex);
    }
}
