package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.statusreport.dto.MissingPocProjectDto;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * The Admin's one-time "Remind PMs": for every project on the coverage list ({@link StatusReportPocAdminService}: Active or On
 * Hold, no POC or a POC that no longer qualifies) it sends the project's Project Manager one in-app reminder.
 *
 * <p>"Already reminded" is a row (project_id, pm_id) in {@code status_report_poc_nudge} (proposed V120). The row is inserted with
 * {@code ON CONFLICT DO NOTHING} in the SAME transaction as the notification and the notice goes out only when a row was inserted,
 * so a Project Manager is reminded at most once per project even when two admins press the button together. Inactive or
 * soft-deleted Project Managers are skipped (and get no row). Nothing else touches that table.
 *
 * <p><b>JDBC only.</b> There is no JPA entity for the table, so a backend without V120 breaks nothing but this action, which
 * answers 503 with a clear message and sends nothing.
 */
@Service
public class StatusReportPocNudgeService {

    public static final String TYPE = "STATUS_REPORT_POC_NUDGE";
    public static final String TITLE = "Assign a Status Report POC";
    static final String TABLE = "status_report_poc_nudge";

    /** What one press of the button did. */
    public record NudgeResult(int sent, int skippedAlreadyNudged, int skippedPmInactive) {}

    private final StatusReportPocAdminService coverage;
    private final JdbcTemplate jdbc;
    private final NotificationService notifications;
    private final AppUserRepository users;

    public StatusReportPocNudgeService(StatusReportPocAdminService coverage, JdbcTemplate jdbc,
                                       NotificationService notifications, AppUserRepository users) {
        this.coverage = coverage;
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.users = users;
    }

    @Transactional
    public NudgeResult remindPms() {
        requireTable();
        List<MissingPocProjectDto> projects = coverage.missing();

        int sent = 0, already = 0, inactive = 0;
        for (MissingPocProjectDto p : projects) {
            AppUser pm = p.pmId() == null ? null : users.findById(p.pmId()).orElse(null);
            if (pm == null || pm.getStatus() != AppUser.Status.ACTIVE || pm.getDeletedAt() != null) {
                inactive++;
                continue;
            }
            if (!recordNudge(p.projectId(), pm.getId())) {
                already++;
                continue;
            }
            // Only the person who may open the settings page gets the link (a Project Manager by role); anyone else gets none.
            String link = pm.getRole() == AppUser.Role.PM ? PocNotifier.settingsLink(p.projectId()) : null;
            notifications.send(pm.getId(), TYPE, TITLE,
                    "Please assign a Status Report POC for " + p.code() + " – " + p.name() + ".", link);
            sent++;
        }
        return new NudgeResult(sent, already, inactive);
    }

    /** True if THIS call recorded the reminder (inserted the row); false if one was already there. */
    private boolean recordNudge(Long projectId, Long pmId) {
        try {
            return jdbc.update("INSERT INTO " + TABLE + " (project_id, pm_id) VALUES (?, ?) ON CONFLICT DO NOTHING", projectId, pmId) == 1;
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
    }

    /** A clear 503 instead of a SQL error when V120 has not been applied to this database. Checked before anything is sent. */
    private void requireTable() {
        Boolean exists;
        try {
            exists = jdbc.queryForObject("SELECT to_regclass('" + TABLE + "') IS NOT NULL", Boolean.class);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
        if (!Boolean.TRUE.equals(exists)) {
            throw unavailable(null);
        }
    }

    private static ResponseStatusException unavailable(Exception cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Reminders are not available yet: this database does not have the reminder table (V120). Nothing was sent.", cause);
    }
}
