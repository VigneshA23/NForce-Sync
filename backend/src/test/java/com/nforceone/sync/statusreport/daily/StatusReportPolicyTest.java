package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.project.Project;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void decidingIsTheProjectsActivePmOrAnAdminAndNeverTheOwner() {
        long owner = w.a.getId();
        assertTrue(w.policy.canDecide(w.pm1, w.p1, owner));
        assertTrue(w.policy.canDecide(w.admin, w.p1, owner));
        assertTrue(w.policy.canDecide(w.superAdmin, w.p1, owner));
        for (AppUser no : new AppUser[]{w.pm2, w.lead1, w.lead2, w.b, w.a}) assertFalse(w.policy.canDecide(no, w.p1, owner), no.getFullName());
        // never the owner, even an Admin or the project's own PM
        assertFalse(w.policy.canDecide(w.admin, w.p1, w.admin.getId()));
        assertFalse(w.policy.canDecide(w.pm1, w.p1, w.pm1.getId()));
        // "role PM AND pm_id": an employee who is merely named as the project's PM does not qualify
        w.p3.setPm(w.lead1);
        assertFalse(w.policy.canDecide(w.lead1, w.p3, owner));
        // an inactive PM / Admin cannot decide
        w.pm1.setStatus(AppUser.Status.INACTIVE);
        assertFalse(w.policy.canDecide(w.pm1, w.p1, owner));
        w.admin.setDeletedAt(OffsetDateTime.now());
        assertFalse(w.policy.canDecide(w.admin, w.p1, owner));
    }

    @Test
    void decidingDoesNotDependOnPocValiditySoAPendingReportSurvivesAPocChange() {
        long owner = w.a.getId();
        w.setPoc(w.p1, w.b); // the POC changed; a's report is still pending
        w.deallocate(w.p1, w.a);
        assertTrue(w.policy.canDecide(w.pm1, w.p1, owner));
        assertTrue(w.policy.canDecide(w.admin, w.p1, owner));
        w.setPoc(w.p1, null); // POC cleared altogether
        assertTrue(w.policy.canDecide(w.pm1, w.p1, owner));
    }
}
