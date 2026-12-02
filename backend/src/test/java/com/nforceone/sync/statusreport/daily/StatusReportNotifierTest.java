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
    void aSubmitWithNoStoredApproverFallsBackToTheProjectsLeadElseItsPm() {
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

    private StatusReportNotice submittedTo(long actor, long approverId) {
        return new StatusReportNotice(StatusReportNotice.Kind.SUBMITTED, 55, 10, actor, "Emp A", 1, "Emp A", "Daily - P1 - 2026-11-23", null, approverId);
    }

    private AppUser teamLead() {
        AppUser lead = user(20, "Lead A", AppUser.Role.EMPLOYEE);
        when(users.findById(20L)).thenReturn(Optional.of(lead));
        return lead;
    }

    @Test
    void aSubmitGoesToTheFixedApproverAndTheProjectsPmForInformation() {
        teamLead();
        notifier.deliver(submittedTo(1, 20));
        assertEquals(Set.of(20L, 3L), sentTo());
        verify(notifications).send(eq(20L), eq("STATUS_REPORT_SUBMITTED"), eq("Report awaiting approval: Daily - P1 - 2026-11-23"),
                eq("Emp A submitted \"Daily - P1 - 2026-11-23\" for approval."), eq("/report-review?report=55"));
    }

    @Test
    void whenThePmIsTheApproverTheyAreToldOnce_andAdminsAreNeverTold() {
        when(users.findById(3L)).thenReturn(Optional.of(pm));
        notifier.deliver(submittedTo(20, 3)); // the POC is the Team Lead, so the PM approves
        assertEquals(Set.of(3L), sentTo());
        verify(notifications, org.mockito.Mockito.times(1)).send(eq(3L), anyString(), anyString(), anyString(), anyString());
        assertTrue(!sentTo().contains(7L) && !sentTo().contains(8L) && !sentTo().contains(9L));
    }

    @Test
    void theActorAndAnyoneNotALiveUserAreSkipped() {
        AppUser lead = teamLead();
        notifier.deliver(submittedTo(20, 20));       // the approver is the actor: only the PM is told
        assertEquals(Set.of(3L), sentTo());

        org.mockito.Mockito.clearInvocations(notifications);
        lead.setStatus(AppUser.Status.INACTIVE);
        pm.setDeletedAt(OffsetDateTime.now());
        notifier.deliver(submittedTo(1, 20));         // an inactive Team Lead and a deleted PM: nobody
        assertEquals(Set.of(), sentTo());

        org.mockito.Mockito.clearInvocations(notifications);
        pm.setDeletedAt(null);
        pm.setRole(AppUser.Role.EMPLOYEE);           // named as PM but without the PM role: not told for information
        lead.setStatus(AppUser.Status.ACTIVE);
        notifier.deliver(submittedTo(1, 20));
        assertEquals(Set.of(20L), sentTo());
    }

    @Test
    void anEscalationAsksThePmToDecideAndTellsTheTeamLeadItMoved_butNeverTheOwnerOrAnAdmin() {
        teamLead();
        StatusReportNotice n = new StatusReportNotice(StatusReportNotice.Kind.ESCALATED, 55, 10, -1L, "System", 1, "Emp A", "Daily - P1 - 2026-11-23", null, 20L);
        notifier.deliver(n);
        assertEquals(Set.of(3L, 20L), sentTo());
        verify(notifications).send(eq(3L), eq("STATUS_REPORT_ESCALATED"), eq("Report escalated to you: Daily - P1 - 2026-11-23"),
                anyString(), eq("/report-review?report=55"));
        verify(notifications).send(eq(20L), eq("STATUS_REPORT_ESCALATED"), eq("Report escalated to the PM: Daily - P1 - 2026-11-23"),
                anyString(), eq("/report-review?report=55"));
    }

    @Test
    void anEscalationIsSkippedForAnInactiveTeamLeadOrAPmWithoutThePmRole() {
        AppUser lead = teamLead();
        lead.setStatus(AppUser.Status.INACTIVE);
        pm.setRole(AppUser.Role.EMPLOYEE);
        notifier.deliver(new StatusReportNotice(StatusReportNotice.Kind.ESCALATED, 55, 10, -1L, "System", 1, "Emp A", "t", null, 20L));
        assertEquals(Set.of(), sentTo());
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
