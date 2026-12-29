package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Filters;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Page;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Summary;
import com.nforceone.sync.statusreport.daily.StatusReportStore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The Admin / Super Admin Status Report Audit page: a read-only, paged, filtered view of every status-report action (POC assignment,
 * submit, resubmit, approve, reject, escalation...) with who did it, on which project, for which report date and when. The caller's
 * role is enforced by {@code @PreAuthorize} on the controller. No write path exists here.
 */
@Service
public class StatusReportAuditService {

    public static final int MAX_PAGE_SIZE = 100;

    private final StatusReportAuditRepository repository;
    private final StatusReportStore store;

    public StatusReportAuditService(StatusReportAuditRepository repository, StatusReportStore store) {
        this.repository = repository;
        this.store = store;
    }

    @Transactional(readOnly = true)
    public Page list(Filters filters, int page, int size, boolean newestFirst) {
        store.requireSchema();
        Filters f = checked(filters);
        int pageSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        int pageNo = Math.max(page, 0);
        int total = repository.count(f);
        int totalPages = (total + pageSize - 1) / pageSize;
        var rows = total == 0 ? java.util.List.<StatusReportAuditDtos.Entry>of() : repository.page(f, newestFirst, pageNo * pageSize, pageSize);
        return new Page(rows, total, totalPages, pageNo, pageSize, repository.projects());
    }

    @Transactional(readOnly = true)
    public Summary summary(Filters filters) {
        store.requireSchema();
        return repository.summary(checked(filters));
    }

    private static Filters checked(Filters f) {
        if (f == null) return new Filters(null, null, null, null, null, null);
        if (f.type() != null && !f.type().isBlank() && !StatusReportAuditDtos.TYPES.contains(f.type())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "type must be one of " + String.join(", ", StatusReportAuditDtos.TYPES) + ".");
        }
        if (f.action() != null && !f.action().isBlank() && !StatusReportAuditDtos.ACTIONS.contains(f.action())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "action must be one of " + String.join(", ", StatusReportAuditDtos.ACTIONS) + ".");
        }
        if (f.from() != null && f.to() != null && f.from().isAfter(f.to())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The start of the date range is after its end.");
        }
        return f;
    }
}
