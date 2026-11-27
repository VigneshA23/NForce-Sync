package com.nforceone.sync.admin;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.auth.PasswordResetPolicy;
import com.nforceone.sync.auth.PasswordResetTokenRepository;
import com.nforceone.sync.auth.dto.UserDto;
import com.nforceone.sync.businessrules.ShiftDefinitionRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.email.EmailService;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.org.DepartmentRepository;
import com.nforceone.sync.org.DesignationRepository;
import com.nforceone.sync.org.OrgLocationRepository;
import com.nforceone.sync.statusreport.PocAutoClearer;
import com.nforceone.sync.statusreport.PocChangeReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.ZoneId;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Story 3, the user hooks: deactivating a user (and soft-deleting one) clears them as Status Report POC of every project, in the
 * same transaction, through PocAutoClearer. Which projects, the audit row and the notices are PocAutoClearer's and are tested
 * there and in the database-backed tests; this pins WHEN UserService asks, and with which reason.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserServicePocHookTest {

    @Mock AppUserRepository userRepository;
    @Mock AuditLogRepository auditLogRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock DepartmentRepository departmentRepository;
    @Mock DesignationRepository designationRepository;
    @Mock OrgLocationRepository locationRepository;
    @Mock ShiftDefinitionRepository shiftRepository;
    @Mock EmailService emailService;
    @Mock NotificationService notificationService;
    @Mock PasswordResetTokenRepository tokenRepository;
    @Mock PocAutoClearer pocAutoClearer;

    private UserService service;
    private AppUser user;

    @BeforeEach
    void setUp() {
        PasswordResetPolicy policy = new PasswordResetPolicy(10, new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.systemUTC()));
        service = new UserService(userRepository, auditLogRepository, passwordEncoder, new ObjectMapper(),
                departmentRepository, designationRepository, locationRepository, shiftRepository,
                emailService, notificationService, tokenRepository, policy, pocAutoClearer);

        AppUser admin = new AppUser();
        admin.setId(1L);
        admin.setFullName("Ada Admin");
        admin.setEmail("ada@x.com");
        admin.setRole(AppUser.Role.ADMIN);
        admin.setStatus(AppUser.Status.ACTIVE);
        when(userRepository.findByEmailAndDeletedAtIsNull("ada@x.com")).thenReturn(Optional.of(admin));

        user = new AppUser();
        user.setId(7L);
        user.setFullName("Asha Rao");
        user.setEmail("asha@x.com");
        user.setRole(AppUser.Role.EMPLOYEE);
        user.setStatus(AppUser.Status.ACTIVE);
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));
        when(userRepository.save(any(AppUser.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void deactivatingClearsThePocOfEveryProject_afterTheSaveAndTheAudit() {
        service.setStatus(7L, AppUser.Status.INACTIVE, "ada@x.com");

        InOrder order = inOrder(userRepository, auditLogRepository, pocAutoClearer);
        order.verify(userRepository).save(user);
        order.verify(auditLogRepository).save(any());
        order.verify(pocAutoClearer).onUserLeft(7L, PocChangeReason.USER_DEACTIVATED);
    }

    @Test
    void reactivatingNeverTouchesAnyPoc_aClearedPocIsNeverRestored() {
        user.setStatus(AppUser.Status.INACTIVE);
        service.setStatus(7L, AppUser.Status.ACTIVE, "ada@x.com");
        verifyNoInteractions(pocAutoClearer);
    }

    @Test
    void anUnknownUserIs404AndNothingIsCleared() {
        when(userRepository.findById(99L)).thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class, () -> service.setStatus(99L, AppUser.Status.INACTIVE, "ada@x.com"));
        verifyNoInteractions(pocAutoClearer);
    }

    @Test
    void softDeletingClearsThePocOfEveryProjectWithTheDeletedReason() {
        service.softDeleteUser(7L, "ada@x.com");

        InOrder order = inOrder(userRepository, auditLogRepository, pocAutoClearer);
        order.verify(userRepository).save(user);
        order.verify(auditLogRepository).save(any());
        order.verify(pocAutoClearer).onUserLeft(7L, PocChangeReason.USER_DELETED);
    }

    @Test
    void theReturnedUserIsBuiltBeforeTheClearerRuns_becauseClearingDetachesWhatWasLoaded() {
        doAnswer(inv -> {
            user.setFullName(null);          // what a cleared persistence context could leave behind
            return 0;
        }).when(pocAutoClearer).onUserLeft(7L, PocChangeReason.USER_DEACTIVATED);

        UserDto result = service.setStatus(7L, AppUser.Status.INACTIVE, "ada@x.com");

        assertEquals("Asha Rao", result.fullName());
    }

    @Test
    void aFailureWhileClearingFailsTheWholeDeactivation_theyShareOneTransaction() {
        doThrow(new IllegalStateException("could not clear")).when(pocAutoClearer).onUserLeft(7L, PocChangeReason.USER_DEACTIVATED);
        assertThrows(IllegalStateException.class, () -> service.setStatus(7L, AppUser.Status.INACTIVE, "ada@x.com"));
        // (UserService is @Transactional: the exception rolls the status change back with the clear; proven for real by the
        // database-backed rollback test.)
        verify(pocAutoClearer).onUserLeft(7L, PocChangeReason.USER_DEACTIVATED);
    }
}
