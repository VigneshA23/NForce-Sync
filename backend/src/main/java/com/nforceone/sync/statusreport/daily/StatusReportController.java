package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportDtos.Board;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.Context;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.Report;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ReportRow;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.RulesCheck;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.SaveResult;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
 * The native Status Report (Daily). Deliberately NO class-level role annotation: the project-scoped
 * {@link StatusReportPolicy} is the authority and answers 403 itself, so a role never grants or hides anything here.
 * Withdraw does not exist (deferred). Approve / send back / review queue / excuses arrive in Phase 2.
 */
@RestController
@RequestMapping("/api/status-reports")
public class StatusReportController {

    private final StatusReportService service;

    public StatusReportController(StatusReportService service) {
        this.service = service;
    }

    /** Without {@code projectId}: a strip for every project the caller is the filing POC of. */
    @GetMapping("/board")
    public Board board(@RequestParam(required = false) Long projectId) {
        return service.board(email(), projectId);
    }

    @GetMapping
    public List<ReportRow> list(@RequestParam(required = false) Long projectId, @RequestParam(required = false) String q) {
        return service.list(email(), projectId, q);
    }

    /** What the form fills in by itself for a project the caller files for: Prepared by, Reviewed by and the sprint plan. */
    @GetMapping("/context")
    public Context context(@RequestParam Long projectId) {
        return service.context(email(), projectId);
    }

    /** The report as an Excel file (same read rules as opening it: a draft is private to its owner and the filing POC). */
    @GetMapping("/{id}/excel")
    public ResponseEntity<byte[]> excel(@PathVariable long id) {
        DailyReportDtos.ExcelFile f = service.excel(email(), id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.filename()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(DailyReportExcel.XLSX_TYPE))
                .body(f.bytes());
    }

    @GetMapping("/{id}")
    public Report get(@PathVariable long id) {
        return service.get(email(), id);
    }

    @PostMapping("/rules-check")
    public RulesCheck rulesCheck(@RequestBody DailyReportBody body, @RequestParam(required = false) Long excludeId) {
        return service.rulesCheck(email(), body, excludeId);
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

    /** The POC takes back a submitted report nobody has decided yet (back to Draft). 403 for anyone but the project's POC, 409 once decided. */
    @PostMapping("/{id}/withdraw")
    public Map<String, Object> withdraw(@PathVariable long id) {
        service.withdraw(email(), id);
        return Map.of("ok", true);
    }

    /** {"error": message, "reason": code} plus "issues" (422) or "rules" (409) and, for a duplicate, "existingReportId". */
    @ExceptionHandler(StatusReportRejection.class)
    public ResponseEntity<Map<String, Object>> rejected(StatusReportRejection ex) {
        return StatusReportErrors.body(ex);
    }

    private static String email() {
        return (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}
