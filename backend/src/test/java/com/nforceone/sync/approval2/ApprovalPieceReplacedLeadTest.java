package com.nforceone.sync.approval2;

import com.nforceone.sync.approval2.dto.ApprovalPieceDto;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.eod.EodClarificationRepository;
import com.nforceone.sync.eod.EodEntry;
import com.nforceone.sync.eod.EodEntryRepository;
import com.nforceone.sync.eod.EodLogLineRepository;
import com.nforceone.sync.eod.EodTaskRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.project.PmScopeService;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.teamlead.LeadTeamPolicy;
import com.nforceone.sync.utilization.UtilizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * SYNC-773 for the EOD flow: after the User Admin replaces a project's Team Lead, a piece routed to the previous Team Lead stays with them
 * AND becomes actionable by the project's current Team Lead. Nobody else (another project's lead, a stranger) gains anything.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApprovalPieceReplacedLeadTest {

    @Mock EodProjectApprovalRepository pieceRepository;
    @Mock EodProjectApprovalActionRepository actionRepository;
    @Mock EodEntryRepository entryRepository;
    @Mock AppUserRepository userRepository;
    @Mock UtilizationService utilizationService;
    @Mock NotificationService notificationService;
    @Mock AuditLogRepository auditLogRepository;
    @Mock PmScopeService pmScopeService;
    @Mock EodLogLineRepository logLineRepository;
    @Mock EodTaskRepository taskRepository;
    @Mock EodClarificationRepository clarificationRepository;
    @Mock ProjectRepository projectRepository;

    private ApprovalPieceService service;
    private AppUser oldLead, newLead, stranger, employee;
    private Project proj;
    private EodProjectApproval piece;

    @BeforeEach
    void setUp() {
        service = new ApprovalPieceService(pieceRepository, actionRepository, entryRepository, userRepository,
                utilizationService, notificationService, auditLogRepository, pmScopeService, logLineRepository,
                taskRepository, clarificationRepository, new LeadTeamPolicy(null, projectRepository, null));
        oldLead  = user(1L, "old@example.test");
        newLead  = user(2L, "new@example.test");
        stranger = user(3L, "stranger@example.test");
        employee = user(9L, "emp@example.test");
        for (AppUser u : List.of(oldLead, newLead, stranger)) {
            when(userRepository.findByEmailAndDeletedAtIsNull(u.getEmail())).thenReturn(Optional.of(u));
        }
        proj = new Project(); proj.setId(10L); proj.setCode("SYNC"); proj.setName("SYNC");
        proj.setLead(newLead);                                  // the Admin replaced oldLead with newLead after the report was submitted
        when(projectRepository.findByLeadIdOrderByNameAsc(newLead.getId())).thenReturn(List.of(proj));
        when(projectRepository.findByLeadIdOrderByNameAsc(oldLead.getId())).thenReturn(List.of());
        when(projectRepository.findByLeadIdOrderByNameAsc(stranger.getId())).thenReturn(List.of());
        when(logLineRepository.findByEntryIdInOrderBySortOrderAscIdAsc(any())).thenReturn(List.of());
        when(taskRepository.findByEodEntryIdInWithDetails(any())).thenReturn(List.of());

        EodEntry e = new EodEntry();
        e.setId(500L); e.setEmployee(employee); e.setEntryDate(LocalDate.of(2026, 12, 8));
        e.setEntryForm(EodEntry.EntryForm.PROJECT_GROUPED); e.setStatus(EodEntry.Status.SUBMITTED);
        piece = new EodProjectApproval();
        piece.setId(5L); piece.setEodEntry(e); piece.setProject(proj);
        piece.setApprover(oldLead); piece.setApproverType(EodProjectApproval.ApproverType.LEAD);
        piece.setStatus(EodProjectApproval.Status.PENDING);
        piece.setFrozenAt(OffsetDateTime.now(ZoneOffset.UTC)); piece.setCreatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        when(pieceRepository.findById(5L)).thenReturn(Optional.of(piece));
        when(pieceRepository.findByEodEntryId(500L)).thenReturn(List.of(piece));
        when(pieceRepository.findByEodEntryIdWithDetails(500L)).thenReturn(List.of(piece));
        when(entryRepository.findById(500L)).thenReturn(Optional.of(e));
    }

    private AppUser user(Long id, String email) {
        AppUser u = new AppUser(); u.setId(id); u.setRole(AppUser.Role.EMPLOYEE); u.setEmail(email); u.setFullName(email); return u;
    }

    @Test
    void thePreviousLeadStillHasItInTheirPendingList() {
        when(pieceRepository.findByApproverIdAndApproverTypeAndStatus(oldLead.getId(),
                EodProjectApproval.ApproverType.LEAD, EodProjectApproval.Status.PENDING)).thenReturn(List.of(piece));

        List<ApprovalPieceDto> result = service.getLeadPendingPieces(oldLead.getEmail(), null, null);

        assertThat(result).hasSize(1);
    }

    @Test
    void theNewLeadAlsoGetsItInTheirPendingList() {
        when(pieceRepository.findByApproverIdAndApproverTypeAndStatus(newLead.getId(),
                EodProjectApproval.ApproverType.LEAD, EodProjectApproval.Status.PENDING)).thenReturn(List.of());
        when(pieceRepository.findPendingLeadPiecesOnProjects(Set.of(10L), newLead.getId())).thenReturn(List.of(piece));

        assertThat(service.getLeadPendingPieces(newLead.getEmail(), null, null)).hasSize(1);
    }

    @Test
    void aLeadOfNothingGetsNoExtraPiecesAndTheRepositoryIsNotAskedForThem() {
        when(pieceRepository.findByApproverIdAndApproverTypeAndStatus(stranger.getId(),
                EodProjectApproval.ApproverType.LEAD, EodProjectApproval.Status.PENDING)).thenReturn(List.of());

        assertThat(service.getLeadPendingPieces(stranger.getEmail(), null, null)).isEmpty();
        org.mockito.Mockito.verify(pieceRepository, org.mockito.Mockito.never()).findPendingLeadPiecesOnProjects(any(), any());
    }

    @Test
    void theNewLeadMayOpenThePieceButAStrangerMayNot() {
        assertThat(service.getPiecesForEntry(500L, newLead.getEmail())).hasSize(1);
        assertThat(service.getPiecesForEntry(500L, oldLead.getEmail())).hasSize(1);
        assertThatThrownBy(() -> service.getPiecesForEntry(500L, stranger.getEmail())).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void theNewLeadMayDecideThePieceButAStrangerMayNot() {
        assertThatThrownBy(() -> service.approve(5L, stranger.getEmail(), "ok"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("designated approver");
        // the new Team Lead gets past the authorisation (anything it raises later is not a 403 about who may decide)
        try {
            service.approve(5L, newLead.getEmail(), "ok");
        } catch (ResponseStatusException e) {
            assertThat(e.getReason()).doesNotContain("designated approver");
        } catch (RuntimeException ignored) {
            // the rest of the approve flow is mocked out; reaching it is what matters here
        }
        try {
            service.approve(5L, oldLead.getEmail(), "ok");
        } catch (ResponseStatusException e) {
            assertThat(e.getReason()).doesNotContain("designated approver");
        } catch (RuntimeException ignored) {
        }
    }
}
