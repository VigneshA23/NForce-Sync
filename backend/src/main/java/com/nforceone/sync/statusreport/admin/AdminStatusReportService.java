package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.ExportRequest;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.ListResponse;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Row;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.statusreport.admin.AdminStatusReportExporter.Item;
import com.nforceone.sync.statusreport.daily.StatusReportStore;
import com.nforceone.sync.statusreport.daily.StatusReportStore.StoredReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The Admin / Super Admin Status Reports page: the filtered list with counts, and the synchronous PDF / Excel exports, for the
 * Daily and the Weekly tab. The type is chosen per call and goes into every query; no query mixes the two.
 *
 * <p>The caller's role is enforced by {@code @PreAuthorize} on the controller; nothing here reads the caller. Drafts are excluded
 * by {@link AdminStatusReportRepository} itself, so every path below (list, counts, ids, filters) is draft-free.
 *
 * <p>Exports are built in memory and returned in the same request. {@code app.status-reports.export.max-reports} (default 500) is the
 * most reports one export may hold; above it the answer is a clear 413 until a background job exists.
 */
@Service
public class AdminStatusReportService {

    private static final Logger log = LoggerFactory.getLogger(AdminStatusReportService.class);

    public record ExportFile(byte[] bytes, String filename, String contentType) {}

    private final AdminStatusReportRepository repository;
    private final AdminStatusReportExporter exporter;
    private final StatusReportStore store;
    private final BusinessClock clock;
    private final int maxExport;

    public AdminStatusReportService(AdminStatusReportRepository repository, AdminStatusReportExporter exporter, StatusReportStore store,
                                    BusinessClock clock,
                                    @Value("${app.status-reports.export.max-reports:500}") int maxExport) {
        this.repository = repository;
        this.exporter = exporter;
        this.store = store;
        this.clock = clock;
        this.maxExport = Math.max(1, maxExport);
    }

    public ListResponse list(String type, Filters filters) {
        String t = reportType(type);
        store.requireSchema();
        Filters f = checked(filters);
        List<Row> rows = repository.list(t, f, AdminStatusReportRepository.LIST_LIMIT + 1);
        boolean truncated = rows.size() > AdminStatusReportRepository.LIST_LIMIT;
        if (truncated) rows = rows.subList(0, AdminStatusReportRepository.LIST_LIMIT);
        return new ListResponse(t.toLowerCase(Locale.ROOT), rows, withAll(repository.counts(t, f)), repository.options(t),
                truncated, maxExport);
    }

    private static java.util.Map<String, Integer> withAll(java.util.Map<String, Integer> counts) {
        java.util.Map<String, Integer> out = new java.util.LinkedHashMap<>(counts);
        // PENDING is the three pending buckets together (the "Pending" chip). ALL is summed from the buckets BEFORE it is added, so nothing counts twice.
        int all = counts.values().stream().mapToInt(Integer::intValue).sum();
        out.put("PENDING", counts.getOrDefault("PENDING_TL", 0) + counts.getOrDefault("PENDING_PM", 0) + counts.getOrDefault("ESCALATED", 0));
        out.put("ALL", all);
        return out;
    }

    public ExportFile export(ExportRequest req) {
        if (req == null) throw bad("Send the export request.");
        String t = reportType(req.type());
        store.requireSchema();
        String format = req.format() == null ? "" : req.format().toLowerCase(Locale.ROOT);
        if (!format.equals("pdf") && !format.equals("xlsx")) throw bad("Choose PDF or Excel (xlsx) as the format.");
        String scope = req.scope() == null ? "" : req.scope();

        List<Row> rows;
        switch (scope) {
            case "report", "group", "selection" -> {
                LinkedHashSet<Long> ids = new LinkedHashSet<>(req.reportIds() == null ? List.of() : req.reportIds());
                ids.removeIf(java.util.Objects::isNull);
                if (ids.isEmpty()) throw bad("Choose at least one report to download.");
                if (scope.equals("report") && ids.size() != 1) throw bad("A single-report download takes exactly one report.");
                if (ids.size() > maxExport) throw tooMany(ids.size());
                rows = repository.byIds(t, ids);
            }
            case "filter" -> {
                rows = repository.list(t, checked(req.filters()), maxExport + 1);
                if (rows.size() > maxExport) throw tooMany(-1);
            }
            default -> throw bad("scope must be report, group, selection or filter.");
        }
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No submitted reports match this download.");

        List<Row> ordered = new ArrayList<>(rows);
        ordered.sort(Comparator.comparing(Row::projectName, String.CASE_INSENSITIVE_ORDER).thenComparingLong(Row::projectId)
                .thenComparing(Row::periodDate, Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(Row::pocName, String.CASE_INSENSITIVE_ORDER));
        List<Item> items = new ArrayList<>();
        // Weekly reports have no content fields yet (decision: none for now), so a weekly export carries the table columns only.
        boolean weekly = t.equals("WEEKLY");
        for (Row r : ordered) items.add(new Item(r, weekly ? null : store.find(r.id()).map(StoredReport::body).orElse(null)));

        try {
            byte[] bytes = format.equals("pdf") ? exporter.pdf(t, items) : exporter.excel(t, items);
            String ext = format.equals("pdf") ? "pdf" : "xlsx";
            String mime = format.equals("pdf") ? "application/pdf" : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            return new ExportFile(bytes, filename(t, scope, ordered, ext), mime);
        } catch (IOException | RuntimeException e) {
            String ref = UUID.randomUUID().toString().substring(0, 8);
            log.error("Status report export failed [ref={}] reports={} format={}", ref, items.size(), format, e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The export could not be built (ref " + ref + ").");
        }
    }

    /** One report or one group: status-report_<type>_<project>_<date>; many: status-reports_<type>_<from>_<to>. For Weekly the date is the week ending (Friday). */
    static String filename(String reportType, String scope, List<Row> rows, String ext) {
        String kind = reportType.toLowerCase(Locale.ROOT);
        Row first = rows.get(0);
        boolean oneGroup = rows.stream().allMatch(r -> r.projectId() == first.projectId() && java.util.Objects.equals(r.periodDate(), first.periodDate()));
        if (rows.size() == 1 || ("group".equals(scope) && oneGroup)) {
            return "status-report_" + kind + "_" + slug(first.projectName()) + "_" + iso(first.periodDate()) + "." + ext;
        }
        LocalDate lo = null, hi = null;
        for (Row r : rows) {
            if (r.periodDate() == null) continue;
            if (lo == null || r.periodDate().isBefore(lo)) lo = r.periodDate();
            if (hi == null || r.periodDate().isAfter(hi)) hi = r.periodDate();
        }
        return "status-reports_" + kind + "_" + iso(lo) + "_" + iso(hi) + "." + ext;
    }

    private static String iso(LocalDate d) {
        return d == null ? "undated" : d.toString();
    }

    static String slug(String s) {
        String out = s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return out.isEmpty() ? "project" : (out.length() > 40 ? out.substring(0, 40) : out);
    }

    /** "daily" (also the default when absent) or "weekly", any case, to the stored report_type value. Anything else is a clean 400. */
    static String reportType(String type) {
        if (type == null || type.isBlank() || type.equalsIgnoreCase("daily")) return "DAILY";
        if (type.equalsIgnoreCase("weekly")) return "WEEKLY";
        throw bad("type must be daily or weekly.");
    }

    /** Parses the dates up front so a malformed one is a clean 400, not a database error. */
    /** Validated filters with, when "submitted today" is on, today's business-day bounds from BusinessClock (never from the request). */
    private Filters checked(Filters f) {
        Filters v = validated(f);
        return v.isSubmittedToday() ? v.withToday(BusinessDayBounds.of(clock.today(), clock.zone())) : v.withToday(null);
    }

    /** Dates and state are well-formed; shared with the summary so both reject the same bad input the same way. */
    static Filters validated(Filters f) {
        if (f == null) return new Filters(null, null, null, null, null, null, null, null);
        try {
            if (f.from() != null && !f.from().isBlank()) LocalDate.parse(f.from());
            if (f.to() != null && !f.to().isBlank()) LocalDate.parse(f.to());
        } catch (DateTimeParseException e) {
            throw bad("Dates must look like 2026-11-30.");
        }
        if (f.state() != null && !f.state().isBlank() && !AdminStatusReportDtos.STATES.contains(f.state())) {
            throw bad("state must be one of " + String.join(", ", AdminStatusReportDtos.STATES) + ".");
        }
        return f;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private ResponseStatusException tooMany(int n) {
        String count = n < 0 ? "more than " + maxExport : String.valueOf(n);
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "This download holds " + count + " reports and the limit is " + maxExport
                + ". Narrow the filters or select fewer reports. Bigger exports will be possible when background exports are added.");
    }
}
