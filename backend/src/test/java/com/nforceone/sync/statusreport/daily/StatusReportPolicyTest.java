package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.project.Project;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The three questions: may they file, may they read, may they decide. */
class StatusReportPolicyTest {

    StatusReportWorld w = new StatusReportWorld().withPocA();

    @Test
    void filingNeedsTheStoredPocAndTheFilingValidityRuleToday() {
        assertTrue(w.policy.isFilingPoc(w.a, w.p1));
        assertFalse(w.policy.isFilingPoc(w.b, w.p1));                // someone else
        for (AppUser nobody : new AppUser[]{w.pm1, w.admin, w.superAdmin, w.lead1}) assertFalse(w.policy.isFilingPoc(nobody, w.p1)); // no role is exempt
        w.deallocate(w.p1, w.a);
        assertFalse(w.policy.isFilingPoc(w.a, w.p1));                // allocation ended, stored POC not cleared yet
        w.allocate(w.p1, w.a);
        for (Project.Status s : new Project.Status[]{Project.Status.ON_HOLD, Project.Status.COMPLETED, Project.Status.INACTIVE}) {
            w.p1.setStatus(s);
            assertFalse(w.policy.isFilingPoc(w.a, w.p1), s.name());  // only an ACTIVE project is filed for
        }
        w.p1.setStatus(Project.Status.ACTIVE);
        w.a.setDeletedAt(OffsetDateTime.now());
        assertFalse(w.policy.isFilingPoc(w.a, w.p1));
        w.a.setDeletedAt(null);
        w.a.setStatus(AppUser.Status.INACTIVE);
        assertFalse(w.policy.isFilingPoc(w.a, w.p1));
    }

    @Test
    void readingIsForTheOwnerThePocThePmAdminsAndTheProjectsLeadOnly() {
        long owner = w.a.getId();
        for (AppUser ok : new AppUser[]{w.a, w.pm1, w.lead1, w.admin, w.superAdmin}) assertTrue(w.policy.canRead(ok, w.p1, owner), ok.getFullName());
        for (AppUser no : new AppUser[]{w.b, w.pm2, w.lead2}) assertFalse(w.policy.canRead(no, w.p1, owner), no.getFullName());
        // the current POC may read what a previous POC filed; a previous POC may still read their own
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        assertTrue(w.policy.canRead(w.b, w.p1, owner));
        assertTrue(w.policy.canRead(w.a, w.p1, owner));
        // a deactivated person reads nothing, whatever their role
        w.pm1.setStatus(AppUser.Status.INACTIVE);
        assertFalse(w.policy.canRead(w.pm1, w.p1, owner));
    }

    @Test
    void aDraftIsReadableOnlyByItsOwnerAndTheCurrentFilingPoc_notByTheTeamLeadPmOrAdmins() {
        long owner = w.a.getId();
        assertTrue(w.policy.canRead(w.a, w.p1, owner, "DRAFT"));
        for (AppUser no : new AppUser[]{w.lead1, w.pm1, w.admin, w.superAdmin, w.b, w.pm2, w.lead2}) assertFalse(w.policy.canRead(no, w.p1, owner, "DRAFT"), no.getFullName());
        // once submitted they all may, exactly as before
        for (AppUser ok : new AppUser[]{w.a, w.lead1, w.pm1, w.admin, w.superAdmin}) assertTrue(w.policy.canRead(ok, w.p1, owner, "SUBMITTED"), ok.getFullName());
        for (String s : new String[]{"APPROVED", "SENT_BACK"}) assertTrue(w.policy.canRead(w.lead1, w.p1, owner, s), s);
        // a new POC may pick up the previous POC's draft; the previous POC keeps their own
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        assertTrue(w.policy.canRead(w.b, w.p1, owner, "DRAFT"));
        assertTrue(w.policy.canRead(w.a, w.p1, owner, "DRAFT"));
        // an inactive owner reads nothing
        w.a.setStatus(AppUser.Status.INACTIVE);
        assertFalse(w.policy.canRead(w.a, w.p1, owner, "DRAFT"));
    }

    @Test
    void decidingIsTheStoredApproverAndThePmOnlyAfterEscalation_neverAnAdminOrTheOwner() {
        long owner = w.a.getId();
        Long tl = w.lead1.getId();
        // before escalation: only the approver (the Team Lead)
        assertTrue(w.policy.canDecide(w.lead1, w.p1, owner, tl, false));
        for (AppUser no : new AppUser[]{w.pm1, w.pm2, w.lead2, w.b, w.a, w.admin, w.superAdmin}) assertFalse(w.policy.canDecide(no, w.p1, owner, tl, false), no.getFullName());
        // after escalation the project's own PM joins; another project's PM and the Admins still do not
        assertTrue(w.policy.canDecide(w.pm1, w.p1, owner, tl, true));
        assertTrue(w.policy.canDecide(w.lead1, w.p1, owner, tl, true));
        for (AppUser no : new AppUser[]{w.pm2, w.lead2, w.b, w.a, w.admin, w.superAdmin}) assertFalse(w.policy.canDecide(no, w.p1, owner, tl, true), no.getFullName());
        // never the owner, even the approver
        assertFalse(w.policy.canDecide(w.lead1, w.p1, w.lead1.getId(), tl, true));
        assertFalse(w.policy.canDecide(w.pm1, w.p1, w.pm1.getId(), w.pm1.getId(), false));
        // the PM is a PROJECT role (pm_id), whatever the system role: an employee named as the project's PM joins after escalation
        w.p3.setPm(w.lead2);
        assertTrue(w.policy.canDecide(w.lead2, w.p3, owner, tl, true));
        // an inactive approver or PM cannot decide
        w.lead1.setStatus(AppUser.Status.INACTIVE);
        assertFalse(w.policy.canDecide(w.lead1, w.p1, owner, tl, false));
        w.pm1.setStatus(AppUser.Status.INACTIVE);
        assertFalse(w.policy.canDecide(w.pm1, w.p1, owner, tl, true));
    }

    @Test
    void aReportWithoutAStoredApproverIsDecidedByTheProjectsCurrentTeamLeadOrPm() {
        long owner = w.a.getId();
        assertTrue(w.policy.canDecide(w.lead1, w.p1, owner, null, false));
        assertTrue(w.policy.canDecide(w.pm1, w.p1, owner, null, false));
        for (AppUser no : new AppUser[]{w.pm2, w.lead2, w.b, w.a, w.admin, w.superAdmin}) assertFalse(w.policy.canDecide(no, w.p1, owner, null, false), no.getFullName());
    }

    @Test
    void theApproverIsTheTeamLeadOrThePmWhenThePocIsTheTeamLeadOrThereIsNoLead() {
        assertEquals(w.lead1.getId(), w.policy.approverFor(w.p1, w.a.getId()).getId());
        assertEquals(w.pm1.getId(), w.policy.approverFor(w.p1, w.lead1.getId()).getId());   // nobody approves their own report
        w.p1.setLead(null);
        assertEquals(w.pm1.getId(), w.policy.approverFor(w.p1, w.a.getId()).getId());
        w.p1.setLead(w.lead1);
        w.lead1.setStatus(AppUser.Status.INACTIVE);
        assertEquals(w.pm1.getId(), w.policy.approverFor(w.p1, w.a.getId()).getId());        // an inactive lead is skipped
        w.pm1.setStatus(AppUser.Status.INACTIVE);
        assertNull(w.policy.approverFor(w.p1, w.a.getId()));
    }

    @Test
    void decidingDoesNotDependOnPocValiditySoAPendingReportSurvivesAPocChange() {
        long owner = w.a.getId();
        Long tl = w.lead1.getId();
        w.setPoc(w.p1, w.b); // the POC changed; a's report is still pending
        w.deallocate(w.p1, w.a);
        assertTrue(w.policy.canDecide(w.lead1, w.p1, owner, tl, false));
        assertTrue(w.policy.canDecide(w.pm1, w.p1, owner, tl, true));
        assertFalse(w.policy.canDecide(w.admin, w.p1, owner, tl, true));   // an Admin who is not the PM never decides
        w.setPoc(w.p1, null); // POC cleared altogether
        assertTrue(w.policy.canDecide(w.lead1, w.p1, owner, tl, false));
    }
}
