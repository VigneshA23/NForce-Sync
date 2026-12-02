package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Who is told what (in the app only), skipping the actor and anyone not a live user. Delivery after commit is by the listener. */
class StatusReportNotifierTest {

    NotificationService notifications = mock(NotificationService.class);
    AppUserRepository users = mock(AppUserRepository.class);
    ProjectRepository projects = mock(ProjectRepository.class);
    StatusReportNotifier notifier = new StatusReportNotifier(notifications, users, projects, mock(PlatformTransactionManager.class));

    AppUser pm = user(3, "PM One", AppUser.Role.PM);
    AppUser admin1 = user(7, "Admin One", AppUser.Role.ADMIN);
    AppUser admin2 = user(8, "Admin Two", AppUser.Role.ADMIN);
    AppUser root = user(9, "Super One", AppUser.Role.SUPERADMIN);
    AppUser owner = user(1, "Emp A", AppUser.Role.EMPLOYEE);
    Project project = new Project();

    StatusReportNotifierTest() {
        project.setId(10L);
        project.setName("P1");
        project.setPm(pm);
        when(projects.findById(10L)).thenReturn(Optional.of(project));
        when(users.findByRoleInAndStatusAndDeletedAtIsNullOrderByFullNameAsc(any(), eq(AppUser.Status.ACTIVE))).thenReturn(List.of(admin1, admin2, root));
        when(users.findById(1L)).thenReturn(Optional.of(owner));
    }

    private static AppUser user(long id, String name, AppUser.Role role) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setFullName(name);
        u.setRole(role);
        u.setStatus(AppUser.Status.ACTIVE);
        return u;
    }

    private StatusReportNotice submitted(long actor) {
        return new StatusReportNotice(StatusReportNotice.Kind.SUBMITTED, 55, 10, actor, "Emp A", 1, "Emp A", "Daily - P1 - 2026-11-23", null);
    }

    private Set<Long> sentTo() {
        return org.mockito.Mockito.mockingDetails(notifications).getInvocations().stream().map(i -> (Long) i.getArgument(0)).collect(java.util.stream.Collectors.toSet());
    }

    @Test
    void aSubmitGoesToTheProjectsActivePmAndNobodyElse() {
        notifier.deliver(submitted(1));
        verify(notifications).send(eq(3L), eq("STATUS_REPORT_SUBMITTED"), eq("Report awaiting approval: Daily - P1 - 2026-11-23"),
                eq("Emp A submitted \"Daily - P1 - 2026-11-23\" for approval."), eq("/report-review?report=55"));
        assertEquals(Set.of(3L), sentTo());
    }

    private StatusReportNotice weekly(StatusReportNotice.Kind kind, long actor, String comment) {
        return new StatusReportNotice(kind, 56, 10, actor, "PM One", 1, "Emp A", "Weekly - P1 - 2026-11-23 to 2026-11-27", comment, true);
    }

    @Test
    void aWeeklyReportSaysWeeklyInItsWordsAndLinksToTheWeeklyPages() {
        // submitted: to the PM, with the weekly wording and the review link carrying the type
        notifier.deliver(weekly(StatusReportNotice.Kind.SUBMITTED, 1, null));
        verify(notifications).send(eq(3L), eq("STATUS_REPORT_SUBMITTED"), eq("Weekly report awaiting approval: Weekly - P1 - 2026-11-23 to 2026-11-27"),
                eq("Emp A submitted \"Weekly - P1 - 2026-11-23 to 2026-11-27\" for approval."), eq("/report-review?report=56&type=weekly"));
        // approved / sent back: to the owner, linking to the weekly report
        notifier.deliver(weekly(StatusReportNotice.Kind.APPROVED, 3, null));
        verify(notifications).send(eq(1L), eq("STATUS_REPORT_APPROVED"), eq("Weekly report approved: Weekly - P1 - 2026-11-23 to 2026-11-27"),
                eq("PM One approved \"Weekly - P1 - 2026-11-23 to 2026-11-27\"."), eq("/status-report/weekly/56"));
        notifier.deliver(weekly(StatusReportNotice.Kind.SENT_BACK, 3, "Add the risks"));
        verify(notifications).send(eq(1L), eq("STATUS_REPORT_SENT_BACK"), eq("Weekly report sent back: Weekly - P1 - 2026-11-23 to 2026-11-27"),
                eq("PM One sent \"Weekly - P1 - 2026-11-23 to 2026-11-27\" back: Add the risks"), eq("/status-report/weekly/56"));
    }

    @Test
    void withoutAnActivePmTheAdminAndSuperAdminPoolMinusTheActorGetsAnInformationalNoticeWithNoDecideLink() {
        pm.setStatus(AppUser.Status.INACTIVE);
        notifier.deliver(submitted(7)); // admin1 happens to be the actor
        assertEquals(Set.of(8L, 9L), sentTo());
        for (long id : new long[]{8L, 9L}) {
            verify(notifications).send(eq(id), eq("STATUS_REPORT_NO_PM"), eq("Report cannot be decided: Daily - P1 - 2026-11-23"),
                    eq("\"Daily - P1 - 2026-11-23\" is Pending and cannot be decided: project P1 has no active PM. Assign a PM for P1."), eq("/admin/projects"));
        }
        // nobody is ever sent the "awaiting approval" notice or a /report-review link: Admins cannot decide it
        verify(notifications, never()).send(anyLong(), eq("STATUS_REPORT_SUBMITTED"), anyString(), anyString(), anyString());
    }

    @Test
    void aDeletedPmOrAPmWhoIsTheSubmitterMeansAnInformationalNoticeToThePoolAndAPmOfAnySystemRoleStillDecides() {
        pm.setDeletedAt(OffsetDateTime.now());
        notifier.deliver(submitted(1));
        assertEquals(Set.of(7L, 8L, 9L), sentTo());

        pm.setDeletedAt(null);
        org.mockito.Mockito.clearInvocations(notifications);
        notifier.deliver(submitted(3)); // the PM filed it themselves: they cannot approve it and Admins cannot either: Pending, told informationally
        assertEquals(Set.of(7L, 8L, 9L), sentTo());
        verify(notifications).send(eq(7L), eq("STATUS_REPORT_NO_PM"), eq("Report cannot be decided: Daily - P1 - 2026-11-23"),
                eq("\"Daily - P1 - 2026-11-23\" is Pending and cannot be decided: its PM submitted it, and nobody else can decide it. Assign a PM for P1."), eq("/admin/projects"));
        verify(notifications, never()).send(anyLong(), eq("STATUS_REPORT_SUBMITTED"), anyString(), anyString(), anyString());

        org.mockito.Mockito.clearInvocations(notifications);
        pm.setRole(AppUser.Role.ADMIN); // named as PM on this project: the PM is per project, not the PM system role, so they are the decider
        notifier.deliver(submitted(1));
        assertEquals(Set.of(3L), sentTo());
        verify(notifications).send(eq(3L), eq("STATUS_REPORT_SUBMITTED"), anyString(), anyString(), eq("/report-review?report=55"));
    }

    @Test
    void aTeamLeadIsNeverToldAboutASubmit_soTheyAreNeverGivenALinkTheyMayNotBeAbleToUse() {
        // A Team Lead holds the employee role (they only read the review queue): recipients are the project's PM, or (no PM) the Admin pool, nobody else.
        AppUser teamLead = user(20, "Lead A", AppUser.Role.EMPLOYEE);
        when(users.findById(20L)).thenReturn(Optional.of(teamLead));
        notifier.deliver(submitted(1));
        assertTrue(!sentTo().contains(20L));
        pm.setStatus(AppUser.Status.INACTIVE);
        org.mockito.Mockito.clearInvocations(notifications);
        notifier.deliver(submitted(1));
        assertEquals(Set.of(7L, 8L, 9L), sentTo());   // the informational pool does not include them either
    }

    @Test
    void anInactiveOrDeletedPoolMemberIsSkipped() {
        pm.setStatus(AppUser.Status.INACTIVE);
        admin2.setStatus(AppUser.Status.INACTIVE);
        root.setDeletedAt(OffsetDateTime.now());
        notifier.deliver(submitted(1));
        assertEquals(Set.of(7L), sentTo());
    }

    @Test
    void approvedAndSentBackGoToTheOwnerWithTheCommentOnASendBack() {
        notifier.deliver(new StatusReportNotice(StatusReportNotice.Kind.APPROVED, 55, 10, 3, "PM One", 1, "Emp A", "Daily - P1 - 2026-11-23", null));
        verify(notifications).send(eq(1L), eq("STATUS_REPORT_APPROVED"), eq("Report approved: Daily - P1 - 2026-11-23"),
                eq("PM One approved \"Daily - P1 - 2026-11-23\"."), eq("/status-report?report=55"));
        notifier.deliver(new StatusReportNotice(StatusReportNotice.Kind.SENT_BACK, 56, 10, 3, "PM One", 1, "Emp A", "Daily - P1 - 2026-11-24", "Add the failed ids"));
        verify(notifications).send(eq(1L), eq("STATUS_REPORT_SENT_BACK"), eq("Report sent back: Daily - P1 - 2026-11-24"),
                eq("PM One sent \"Daily - P1 - 2026-11-24\" back: Add the failed ids"), eq("/status-report?report=56"));
    }

    @Test
    void theOwnerIsNotToldAboutTheirOwnDecisionOrWhenNotALiveUser() {
        notifier.deliver(new StatusReportNotice(StatusReportNotice.Kind.APPROVED, 55, 10, 1, "Emp A", 1, "Emp A", "t", null));
        owner.setStatus(AppUser.Status.INACTIVE);
        notifier.deliver(new StatusReportNotice(StatusReportNotice.Kind.APPROVED, 55, 10, 3, "PM One", 1, "Emp A", "t", null));
        owner.setStatus(AppUser.Status.ACTIVE);
        owner.setDeletedAt(OffsetDateTime.now());
        notifier.deliver(new StatusReportNotice(StatusReportNotice.Kind.SENT_BACK, 55, 10, 3, "PM One", 1, "Emp A", "t", "c"));
        verifyNoInteractions(notifications);
    }

    @Test
    void aLongTitleIsClippedToTheColumn() {
        String title = "Daily - " + "x".repeat(300);
        notifier.deliver(new StatusReportNotice(StatusReportNotice.Kind.APPROVED, 55, 10, 3, "PM One", 1, "Emp A", title, null));
        org.mockito.ArgumentCaptor<String> sent = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(notifications).send(eq(1L), anyString(), sent.capture(), anyString(), anyString());
        assertTrue(sent.getValue().length() <= 200);
    }

    @Test
    void aNotificationFailureNeverEscapesTheListener() {
        doThrow(new IllegalStateException("db down")).when(notifications).send(anyLong(), anyString(), anyString(), anyString(), any());
        assertDoesNotThrow(() -> notifier.onNotice(submitted(1)));
        verify(notifications, never()).sendWithRelated(anyLong(), anyString(), anyString(), anyString(), any(), isNull());
    }
}
