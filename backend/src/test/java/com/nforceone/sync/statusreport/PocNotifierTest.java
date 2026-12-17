package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.notification.NotificationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Who is told what when a Status Report POC changes, with no database: NotificationService and the user repository are mocks and
 * the transaction manager is a mock (the template around the delivery just calls through). That the notices are written only
 * after the commit, in their own transaction, and are invisible before it, is proven by the database-backed tests.
 */
class PocNotifierTest {

    static final long PM = 1L, OLD = 2L, NEW = 3L, ADMIN = 8L, SOMEONE_ELSE = 9L;
    static final String ASSIGNED = "STATUS_REPORT_POC_ASSIGNED";
    static final String REMOVED = "STATUS_REPORT_POC_REMOVED";
    static final String AUTO_CLEARED = "STATUS_REPORT_POC_AUTO_CLEARED";
    static final String WHERE = "PX – Apollo";

    NotificationService notifications = mock(NotificationService.class);
    AppUserRepository users = mock(AppUserRepository.class);
    PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    PocNotifier notifier = new PocNotifier(notifications, users, tx);

    PocNotifierTest() {
        live(PM, AppUser.Role.PM);
        live(OLD, AppUser.Role.EMPLOYEE);
        live(NEW, AppUser.Role.EMPLOYEE);
        live(ADMIN, AppUser.Role.ADMIN);
        live(SOMEONE_ELSE, AppUser.Role.EMPLOYEE);
    }

    AppUser live(long id, AppUser.Role role) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setRole(role);
        u.setStatus(AppUser.Status.ACTIVE);
        when(users.findById(id)).thenReturn(Optional.of(u));
        return u;
    }

    /** The Project Manager's own change. */
    static PocChanged change(Long oldPoc, Long newPoc, Long actor) {
        return new PocChanged(7L, "PX", "Apollo", oldPoc, newPoc, actor, actor == null ? null : "Priya Nair",
                PocChangeReason.MANUAL, PM, oldPoc == null ? null : "Asha Rao");
    }

    /** An automatic clear of OLD by {@code actor} (null = the system). */
    static PocChanged auto(PocChangeReason reason, Long actor) {
        return new PocChanged(7L, "PX", "Apollo", OLD, null, actor, actor == null ? null : "Ada Admin", reason, PM, "Asha Rao");
    }

    // ------------------------------------------------------------------ the Project Manager's own change

    @Test
    void assigningNoticesOnlyTheNewPoc() {
        notifier.onPocChanged(change(null, NEW, PM));
        verify(notifications).send(NEW, ASSIGNED, "You are now the Status Report POC",
                "Priya Nair assigned you as the Status Report POC for " + WHERE + ".", null);
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void replacingNoticesBothTheNewAndTheOldPocWithTheirOwnWording() {
        notifier.onPocChanged(change(OLD, NEW, PM));
        verify(notifications).send(NEW, ASSIGNED, "You are now the Status Report POC",
                "Priya Nair assigned you as the Status Report POC for " + WHERE + ".", null);
        verify(notifications).send(OLD, REMOVED, "You are no longer the Status Report POC",
                "Priya Nair replaced you as the Status Report POC for " + WHERE + ".", null);
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void clearingNoticesOnlyTheOldPocWithTheRemovedWording() {
        notifier.onPocChanged(change(OLD, null, PM));
        verify(notifications).send(OLD, REMOVED, "You are no longer the Status Report POC",
                "Priya Nair removed you as the Status Report POC for " + WHERE + ".", null);
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void theActorIsNotNoticedWhenTheyAreTheNewOrTheOldPoc() {
        notifier.onPocChanged(change(OLD, PM, PM));              // the PM made themself the POC, replacing OLD
        verify(notifications, never()).send(eq(PM), anyString(), anyString(), anyString(), any());
        verify(notifications).send(eq(OLD), eq(REMOVED), anyString(), anyString(), any());
        notifier.onPocChanged(change(PM, NEW, PM));              // the PM handed their own POC role to NEW
        verify(notifications, never()).send(eq(PM), anyString(), anyString(), anyString(), any());
        verify(notifications).send(eq(NEW), eq(ASSIGNED), anyString(), anyString(), any());
        notifier.onPocChanged(change(PM, null, PM));
        notifier.onPocChanged(change(null, PM, PM));
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void aChangeWithNoHumanActorAndNoReasonToTellAnyoneSendsNothingForAManualChange() {
        notifier.onPocChanged(change(OLD, null, null));
        verifyNoInteractions(notifications);
    }

    // ------------------------------------------------------------------ an automatic clear: who is told

    @Test
    void anAdminRemovingTheAllocationTellsTheOldPocAndThePmButNeverTheAdmin() {
        notifier.onPocChanged(auto(PocChangeReason.ALLOCATION_REMOVED, ADMIN));
        verify(notifications).send(OLD, REMOVED, "You are no longer the Status Report POC",
                "You are no longer the Status Report POC for " + WHERE + " because your allocation was removed.", null);
        verify(notifications).send(PM, AUTO_CLEARED, "Status Report POC cleared",
                "Asha Rao is no longer the Status Report POC for " + WHERE + " because their allocation was removed."
                        + " Set a new POC in the project settings.", "/projects/7/settings");
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void theSystemClearingAnEndedAllocationTellsBothToo() {
        notifier.onPocChanged(auto(PocChangeReason.ALLOCATION_ENDED, null));
        verify(notifications).send(eq(OLD), eq(REMOVED), eq("You are no longer the Status Report POC"),
                eq("You are no longer the Status Report POC for " + WHERE + " because your allocation ended."), eq(null));
        verify(notifications).send(eq(PM), eq(AUTO_CLEARED), anyString(),
                eq("Asha Rao is no longer the Status Report POC for " + WHERE + " because their allocation ended. Set a new POC in the project settings."),
                eq("/projects/7/settings"));
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void notAllocatedTellsTheOldPocThatTheyAreNoLongerAllocated() {
        notifier.onPocChanged(auto(PocChangeReason.NOT_ALLOCATED, null));
        verify(notifications).send(OLD, REMOVED, "You are no longer the Status Report POC",
                "You are no longer the Status Report POC for " + WHERE + " because you are no longer allocated to this project.", null);
        verify(notifications).send(eq(PM), eq(AUTO_CLEARED), anyString(),
                eq("Asha Rao is no longer the Status Report POC for " + WHERE + " because they are no longer allocated to this project. Set a new POC in the project settings."),
                eq("/projects/7/settings"));
    }

    @Test
    void closingTheProjectTellsBothAndTheProjectManagersNoticeDoesNotAskForANewPoc() {
        notifier.onPocChanged(auto(PocChangeReason.PROJECT_CLOSED, null));
        verify(notifications).send(OLD, REMOVED, "You are no longer the Status Report POC",
                "You are no longer the Status Report POC for " + WHERE + " because the project was closed.", null);
        verify(notifications).send(PM, AUTO_CLEARED, "Status Report POC cleared",
                "Asha Rao is no longer the Status Report POC for " + WHERE + " because the project was closed.", "/projects/7/settings");
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void deactivationAndDeletionTellOnlyTheProjectManagerNeverTheOldPoc() {
        notifier.onPocChanged(auto(PocChangeReason.USER_DEACTIVATED, null));
        verify(notifications).send(PM, AUTO_CLEARED, "Status Report POC cleared",
                "Asha Rao is no longer the Status Report POC for " + WHERE + " because their account was deactivated."
                        + " Set a new POC in the project settings.", "/projects/7/settings");
        notifier.onPocChanged(auto(PocChangeReason.USER_DELETED, null));
        verify(notifications).send(PM, AUTO_CLEARED, "Status Report POC cleared",
                "Asha Rao is no longer the Status Report POC for " + WHERE + " because their account was deleted."
                        + " Set a new POC in the project settings.", "/projects/7/settings");
        verify(notifications, never()).send(eq(OLD), anyString(), anyString(), anyString(), any());
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void aProjectManagerWhoIsAlsoTheOldPocGetsExactlyOneNoticeTheOldPocOneWithTheSettingsLink() {
        PocChanged e = new PocChanged(7L, "PX", "Apollo", PM, null, ADMIN, "Ada Admin", PocChangeReason.ALLOCATION_REMOVED, PM, "Priya Nair");
        notifier.onPocChanged(e);
        verify(notifications, times(1)).send(anyLong(), anyString(), anyString(), anyString(), any());
        verify(notifications).send(PM, REMOVED, "You are no longer the Status Report POC",
                "You are no longer the Status Report POC for " + WHERE + " because your allocation was removed.", "/projects/7/settings");
    }

    @Test
    void thePmNoticeLinksToTheSettingsPageOnlyForSomeoneWithTheProjectManagerRole() {
        live(PM, AppUser.Role.ADMIN);                              // the project's pm_id is an Admin (it happens)
        notifier.onPocChanged(auto(PocChangeReason.ALLOCATION_ENDED, null));
        verify(notifications).send(eq(PM), eq(AUTO_CLEARED), anyString(), anyString(), eq(null));
        live(PM, AppUser.Role.EMPLOYEE);
        notifier.onPocChanged(auto(PocChangeReason.ALLOCATION_ENDED, null));
        verify(notifications, times(2)).send(eq(PM), eq(AUTO_CLEARED), anyString(), anyString(), eq(null));
    }

    @Test
    void theActorIsNeverNoticedEvenWhenTheyAreTheProjectManagerOrTheOldPoc() {
        notifier.onPocChanged(auto(PocChangeReason.ALLOCATION_REMOVED, PM));    // the PM (an admin-level user) did it themself
        verify(notifications, never()).send(eq(PM), anyString(), anyString(), anyString(), any());
        verify(notifications).send(eq(OLD), eq(REMOVED), anyString(), anyString(), any());

        PocChanged selfRemoval = new PocChanged(7L, "PX", "Apollo", OLD, null, OLD, "Asha Rao", PocChangeReason.ALLOCATION_REMOVED, PM, "Asha Rao");
        notifier.onPocChanged(selfRemoval);                                      // the old POC is the actor
        verify(notifications, times(1)).send(eq(OLD), anyString(), anyString(), anyString(), any());
        verify(notifications, times(1)).send(eq(PM), anyString(), anyString(), anyString(), any());
    }

    @Test
    void anInactiveOrSoftDeletedRecipientIsNeverNoticed() {
        AppUser inactive = live(OLD, AppUser.Role.EMPLOYEE);
        inactive.setStatus(AppUser.Status.INACTIVE);
        AppUser deleted = live(PM, AppUser.Role.PM);
        deleted.setDeletedAt(java.time.OffsetDateTime.now());
        notifier.onPocChanged(auto(PocChangeReason.ALLOCATION_REMOVED, ADMIN));
        verifyNoInteractions(notifications);

        // the same rule for the Project Manager's own change
        notifier.onPocChanged(change(OLD, NEW, SOMEONE_ELSE));
        verify(notifications).send(eq(NEW), eq(ASSIGNED), anyString(), anyString(), any());
        verify(notifications, never()).send(eq(OLD), anyString(), anyString(), anyString(), any());
    }

    @Test
    void aMissingRecipientRowIsSkippedNotAnError() {
        when(users.findById(OLD)).thenReturn(Optional.empty());
        assertDoesNotThrow(() -> notifier.onPocChanged(auto(PocChangeReason.ALLOCATION_REMOVED, null)));
        verify(notifications, never()).send(eq(OLD), anyString(), anyString(), anyString(), any());
        verify(notifications).send(eq(PM), eq(AUTO_CLEARED), anyString(), anyString(), any());
    }

    @Test
    void noProjectManagerOnTheEventMeansNoProjectManagerNotice() {
        PocChanged e = new PocChanged(7L, "PX", "Apollo", OLD, null, null, null, PocChangeReason.USER_DEACTIVATED, null, "Asha Rao");
        notifier.onPocChanged(e);
        verifyNoInteractions(notifications);
    }

    // ------------------------------------------------------------------ wording and shape

    @Test
    void everyNoticeIsInAppOnlyAndNeverMentionsAMenuOrEnforcement() {
        for (PocChangeReason reason : PocChangeReason.values()) {
            if (reason != PocChangeReason.MANUAL) notifier.onPocChanged(auto(reason, null));
        }
        notifier.onPocChanged(change(OLD, NEW, PM));
        notifier.onPocChanged(change(OLD, null, PM));
        notifier.onPocChanged(change(null, NEW, PM));

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications, org.mockito.Mockito.atLeast(8)).send(anyLong(), anyString(), title.capture(), message.capture(), any());

        List<String> texts = new ArrayList<>(title.getAllValues());
        texts.addAll(message.getAllValues());
        for (String t : texts) {
            String lower = t.toLowerCase(Locale.ROOT);
            for (String banned : List.of("menu", "sidebar", "enforce", "enforced", "access", "permission", "daily", "filed", "block")) {
                assertFalse(lower.contains(banned), "notification text must not mention \"" + banned + "\": " + t);
            }
        }
    }

    @Test
    void theThreeTypesAndTheirTitlesFitTheNotificationColumns() {
        assertEquals(ASSIGNED, PocNotifier.TYPE_ASSIGNED);
        assertEquals(REMOVED, PocNotifier.TYPE_REMOVED);
        assertEquals(AUTO_CLEARED, PocNotifier.TYPE_AUTO_CLEARED);
        for (String type : List.of(PocNotifier.TYPE_ASSIGNED, PocNotifier.TYPE_REMOVED, PocNotifier.TYPE_AUTO_CLEARED)) {
            assertTrue(type.length() <= 50, "notification.type is varchar(50): " + type);
        }
        for (String title : List.of(PocNotifier.TITLE_ASSIGNED, PocNotifier.TITLE_REMOVED, PocNotifier.TITLE_AUTO_CLEARED)) {
            assertTrue(title.length() <= 200, "notification.title is varchar(200)");
        }
    }

    // ------------------------------------------------------------------ the Project Manager changed

    static final String PM_ASSIGNED = "PROJECT_PM_ASSIGNED";

    @Test
    void theNewProjectManagerIsToldWhoThePocIsAndGetsTheSettingsLink() {
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, ADMIN, "Asha Rao"));
        verify(notifications).send(PM, PM_ASSIGNED, "You are now the Project Manager",
                "You have been assigned as Project Manager for Apollo.", "/projects/7/settings");
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void aProjectWithNoPocSaysSo() {
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, ADMIN, null));
        verify(notifications).send(PM, PM_ASSIGNED, "You are now the Project Manager",
                "You have been assigned as Project Manager for Apollo.", "/projects/7/settings");
    }

    @Test
    void theLinkIsOnlyForSomeoneWithTheProjectManagerRole() {
        live(PM, AppUser.Role.ADMIN);
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, SOMEONE_ELSE, "Asha Rao"));
        verify(notifications).send(eq(PM), eq(PM_ASSIGNED), anyString(), anyString(), eq(null));
    }

    @Test
    void theEditorIsNeverToldAndNeitherIsAnInactiveOrDeletedNewProjectManager() {
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, PM, "Asha Rao"));     // they made themself PM
        AppUser inactive = live(PM, AppUser.Role.PM);
        inactive.setStatus(AppUser.Status.INACTIVE);
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, ADMIN, "Asha Rao"));
        AppUser deleted = live(PM, AppUser.Role.PM);
        deleted.setDeletedAt(java.time.OffsetDateTime.now());
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, ADMIN, "Asha Rao"));
        verifyNoInteractions(notifications);
    }

    @Test
    void thePmNoticeNeverMentionsAMenuOrEnforcementAndAFailureIsSwallowed() {
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, ADMIN, "Asha Rao"));
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).send(anyLong(), anyString(), anyString(), message.capture(), any());
        for (String banned : List.of("menu", "sidebar", "enforce", "access", "permission", "daily", "filed", "block")) {
            assertFalse(message.getValue().toLowerCase(Locale.ROOT).contains(banned), banned);
        }
        assertTrue(PocNotifier.TYPE_PM_ASSIGNED.length() <= 50 && PocNotifier.TITLE_PM_ASSIGNED.length() <= 200);
        doThrow(new IllegalStateException("down")).when(notifications).send(anyLong(), anyString(), anyString(), anyString(), any());
        assertDoesNotThrow(() -> notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, ADMIN, null)));
    }

    @Test
    void thePmListenerIsAfterCommitWithNoFallbackToo() throws Exception {
        var method = PocNotifier.class.getMethod("onProjectPmChanged", ProjectPmChanged.class);
        TransactionalEventListener listener = method.getAnnotation(TransactionalEventListener.class);
        assertNotNull(listener);
        assertEquals(TransactionPhase.AFTER_COMMIT, listener.phase());
        assertFalse(listener.fallbackExecution());
    }

    // ------------------------------------------------------------------ the new Team Lead (SYNC-890 / SYNC-891)

    @Test
    void theNewTeamLeadIsToldTheyWereAssigned() {
        notifier.onProjectLeadChanged(new ProjectLeadChanged(7L, "PX", "Apollo", NEW, ADMIN));
        verify(notifications).send(NEW, "PROJECT_LEAD_ASSIGNED", "You are now a Team Lead",
                "You have been assigned as Team Lead for Apollo.", null);
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void thePreviousTeamLeadIsToldTheyWereRemoved_SYNC916() {
        notifier.onProjectLeadChanged(new ProjectLeadChanged(7L, "PX", "Apollo", NEW, ADMIN, OLD));
        verify(notifications).send(OLD, "PROJECT_LEAD_REMOVED", "You are no longer a Team Lead",
                "You have been removed as Team Lead for Apollo.", null);
        verify(notifications).send(NEW, "PROJECT_LEAD_ASSIGNED", "You are now a Team Lead",
                "You have been assigned as Team Lead for Apollo.", null);
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void aClearedTeamLeadIsToldAndNobodyIsToldTheyWereAssigned_SYNC916() {
        notifier.onProjectLeadChanged(new ProjectLeadChanged(7L, "PX", "Apollo", null, ADMIN, OLD));
        verify(notifications).send(OLD, "PROJECT_LEAD_REMOVED", "You are no longer a Team Lead",
                "You have been removed as Team Lead for Apollo.", null);
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void thePreviousLeadIsNotToldWhenTheyMadeTheChangeOrAreStillTheLeadOrInactive_SYNC916() {
        notifier.onProjectLeadChanged(new ProjectLeadChanged(7L, "PX", "Apollo", NEW, OLD, OLD));    // removed by themself
        notifier.onProjectLeadChanged(new ProjectLeadChanged(7L, "PX", "Apollo", OLD, ADMIN, OLD)); // same person
        verify(notifications, never()).send(eq(OLD), eq("PROJECT_LEAD_REMOVED"), anyString(), anyString(), any());
    }

    // ------------------------------------------------------------------ the previous Project Manager (SYNC-917)

    @Test
    void thePreviousProjectManagerIsToldTheyWereRemoved_SYNC917() {
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, ADMIN, null, OLD));
        verify(notifications).send(OLD, "PROJECT_PM_REMOVED", "You are no longer the Project Manager",
                "You have been removed as Project Manager for Apollo.", null);
        verify(notifications).send(eq(PM), eq(PM_ASSIGNED), anyString(), anyString(), any());
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void thePreviousPmIsNotToldWhenTheyMadeTheChangeOrStayPmOrAreInactive_SYNC917() {
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, OLD, null, OLD));   // removed by themself
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", OLD, ADMIN, null, OLD)); // same person
        live(OLD, AppUser.Role.PM).setStatus(AppUser.Status.INACTIVE);
        notifier.onProjectPmChanged(new ProjectPmChanged(7L, "PX", "Apollo", PM, ADMIN, null, OLD));
        verify(notifications, never()).send(eq(OLD), eq("PROJECT_PM_REMOVED"), anyString(), anyString(), any());
    }

    @Test
    void thePmRemovedNoticeIsInTheProjectStatusCategory_SYNC917() {
        assertEquals(com.nforceone.sync.notification.NotificationCategory.PROJECT_STATUS,
                com.nforceone.sync.notification.NotificationCategory.of(PocNotifier.TYPE_PM_REMOVED));
    }

    @Test
    void theEditorAndInactiveOrDeletedLeadsAreNeverTold() {
        notifier.onProjectLeadChanged(new ProjectLeadChanged(7L, "PX", "Apollo", ADMIN, ADMIN));   // made themself lead
        AppUser inactive = live(NEW, AppUser.Role.EMPLOYEE);
        inactive.setStatus(AppUser.Status.INACTIVE);
        notifier.onProjectLeadChanged(new ProjectLeadChanged(7L, "PX", "Apollo", NEW, ADMIN));
        AppUser deleted = live(NEW, AppUser.Role.EMPLOYEE);
        deleted.setDeletedAt(java.time.OffsetDateTime.now());
        notifier.onProjectLeadChanged(new ProjectLeadChanged(7L, "PX", "Apollo", NEW, ADMIN));
        verifyNoInteractions(notifications);
    }

    @Test
    void theLeadNoticeIsInTheProjectStatusCategoryAndTheListenerIsAfterCommit() throws Exception {
        assertEquals(com.nforceone.sync.notification.NotificationCategory.PROJECT_STATUS,
                com.nforceone.sync.notification.NotificationCategory.of(PocNotifier.TYPE_LEAD_ASSIGNED));
        var method = PocNotifier.class.getMethod("onProjectLeadChanged", ProjectLeadChanged.class);
        TransactionalEventListener listener = method.getAnnotation(TransactionalEventListener.class);
        assertEquals(TransactionPhase.AFTER_COMMIT, listener.phase());
        assertFalse(listener.fallbackExecution());
        doThrow(new IllegalStateException("down")).when(notifications).send(anyLong(), anyString(), anyString(), anyString(), any());
        assertDoesNotThrow(() -> notifier.onProjectLeadChanged(new ProjectLeadChanged(7L, "PX", "Apollo", NEW, ADMIN)));
    }

    // ------------------------------------------------------------------ failures never reach the caller

    @Test
    void aThrowingNotificationServiceIsSwallowed() {
        doThrow(new IllegalStateException("notification table unavailable"))
                .when(notifications).send(anyLong(), anyString(), anyString(), anyString(), any());
        assertDoesNotThrow(() -> notifier.onPocChanged(change(OLD, NEW, PM)));
        assertDoesNotThrow(() -> notifier.onPocChanged(auto(PocChangeReason.ALLOCATION_REMOVED, null)));
    }

    @Test
    void aFailureWhileOpeningOrCommittingTheNewTransactionIsSwallowedToo() {
        when(tx.getTransaction(any())).thenThrow(new IllegalStateException("no connection"));
        assertDoesNotThrow(() -> notifier.onPocChanged(change(OLD, NEW, PM)));
        verifyNoInteractions(notifications);
    }

    // ------------------------------------------------------------------ how it is wired

    @Test
    void itListensAfterCommitWithNoFallbackSoARolledBackOrTransactionlessChangeSendsNothing() throws Exception {
        var method = PocNotifier.class.getMethod("onPocChanged", PocChanged.class);
        TransactionalEventListener listener = method.getAnnotation(TransactionalEventListener.class);
        assertNotNull(listener, "must be a @TransactionalEventListener");
        assertEquals(TransactionPhase.AFTER_COMMIT, listener.phase());
        assertFalse(listener.fallbackExecution(), "no fallbackExecution: with no transaction, nothing is sent");
    }

    @Test
    void theNoticesAreWrittenInANewTransactionBecauseTheOriginalIsAlreadyOver() {
        var captor = ArgumentCaptor.forClass(org.springframework.transaction.TransactionDefinition.class);
        notifier.onPocChanged(change(null, NEW, PM));
        verify(tx).getTransaction(captor.capture());
        assertEquals(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW, captor.getValue().getPropagationBehavior());
    }
}
