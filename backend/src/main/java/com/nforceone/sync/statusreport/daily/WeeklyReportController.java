package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportDtos.RulesCheck;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.SaveResult;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.Board;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.Generated;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.Report;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.Row;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * The Weekly Report, filing side. Like the Daily controller there is deliberately NO class-level role annotation: the project-scoped
 * {@link StatusReportPolicy} (the filing POC, or an Admin / Super Admin as an audited override) answers 403 itself. The reviewers'
 * queue, approve and send back are the Daily controller's own endpoints ({@code /review?type=weekly}, {@code /{id}/approve},
 * {@code /{id}/send-back}); they work on a report of either type.
 */
@RestController
@RequestMapping("/api/status-reports/weekly")
public class WeeklyReportController {

    private final WeeklyReportService service;

    public WeeklyReportController(WeeklyReportService service) {
        this.service = service;
    }

    @GetMapping("/board")
    public Board board(@RequestParam(required = false) Long projectId) {
        return service.board(email(), projectId);
    }

    @GetMapping
    public List<Row> list(@RequestParam(required = false) Long projectId, @RequestParam(required = false) String q) {
        return service.list(email(), projectId, q);
    }

    @GetMapping("/{id}")
    public Report get(@PathVariable long id) {
        return service.get(email(), id);
    }

    @PostMapping("/rules-check")
    public RulesCheck rulesCheck(@RequestBody DailyReportBody body, @RequestParam(required = false) Long excludeId) {
        return service.rulesCheck(email(), body, excludeId);
    }

    /** "Generate": merges the week's approved dailies into a weekly body (nothing is saved). Body: projectId and date (the Monday). */
    @PostMapping("/generate")
    public Generated generate(@RequestBody DailyReportBody body, @RequestParam(required = false) Long excludeId) {
        return service.generate(email(), body, excludeId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SaveResult create(@RequestBody DailyReportBody body) {
        return service.create(email(), body);
    }

    @PutMapping("/{id}")
    public SaveResult update(@PathVariable long id, @RequestBody DailyReportBody body) {
        return service.update(email(), id, body);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable long id) {
        service.delete(email(), id);
        return Map.of("ok", true);
    }

    @PostMapping("/{id}/copy")
    @ResponseStatus(HttpStatus.CREATED)
    public SaveResult copy(@PathVariable long id) {
        return service.copy(email(), id);
    }

    @PostMapping("/{id}/submit")
    public Map<String, Object> submit(@PathVariable long id) {
        service.submit(email(), id);
        return Map.of("ok", true);
    }

    /** The POC takes back a submitted weekly report nobody has decided yet (back to Draft). 403 for anyone but its owner-POC, 409 once decided. */
    @PostMapping("/{id}/withdraw")
    public Map<String, Object> withdraw(@PathVariable long id) {
        service.withdraw(email(), id);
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
