package com.nforceone.sync.auth;

import com.nforceone.sync.admin.UserService;
import com.nforceone.sync.auth.dto.ChangePasswordRequest;
import com.nforceone.sync.auth.dto.ForgotPasswordRequest;
import com.nforceone.sync.auth.dto.LoginRequest;
import com.nforceone.sync.auth.dto.LoginResponse;
import com.nforceone.sync.auth.dto.UserDto;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;
    private final AppUserRepository appUserRepository;
    private final PasswordEncoder passwordEncoder;
    private final UserService userService;
    private final AccountLockoutService accountLockoutService;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final ProjectRepository projectRepository;
    private final AllocationRepository allocationRepository;
    private final com.nforceone.sync.eod.BenchModePolicy benchModePolicy;
    private final com.nforceone.sync.project.PmScopeService pmScopeService;
    private final com.nforceone.sync.reporting.ReportingScopeService reportingScopeService;
    private final PasswordResetPolicy resetPolicy;
    private final ResetRequestRateLimiter resetRateLimiter;
    private final com.nforceone.sync.statusreport.PocCapabilityService pocCapabilityService;
    private final com.nforceone.sync.integration.StatusAppSettings statusAppSettings;

    public AuthController(AuthenticationManager authenticationManager,
                          JwtService jwtService,
                          AppUserRepository appUserRepository,
                          PasswordEncoder passwordEncoder,
                          UserService userService,
                          AccountLockoutService accountLockoutService,
                          PasswordResetTokenRepository passwordResetTokenRepository,
                          ProjectRepository projectRepository,
                          AllocationRepository allocationRepository,
                          com.nforceone.sync.project.PmScopeService pmScopeService,
                          com.nforceone.sync.reporting.ReportingScopeService reportingScopeService,
                          com.nforceone.sync.eod.BenchModePolicy benchModePolicy,
                          PasswordResetPolicy resetPolicy,
                          ResetRequestRateLimiter resetRateLimiter,
                          com.nforceone.sync.statusreport.PocCapabilityService pocCapabilityService,
                          com.nforceone.sync.integration.StatusAppSettings statusAppSettings) {
        this.pocCapabilityService = pocCapabilityService;
        this.statusAppSettings = statusAppSettings;
        this.resetPolicy = resetPolicy;
        this.resetRateLimiter = resetRateLimiter;
        this.benchModePolicy = benchModePolicy;
        this.authenticationManager = authenticationManager;
        this.jwtService = jwtService;
        this.appUserRepository = appUserRepository;
        this.passwordEncoder = passwordEncoder;
        this.userService = userService;
        this.accountLockoutService = accountLockoutService;
        this.passwordResetTokenRepository = passwordResetTokenRepository;
        this.projectRepository = projectRepository;
        this.allocationRepository = allocationRepository;
        this.pmScopeService = pmScopeService;
        this.reportingScopeService = reportingScopeService;
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request) {
        String email = request.email() == null ? null : request.email().trim().toLowerCase();

        // Deactivated accounts are reported plainly and never touch the lockout counters — a
        // super-admin already made the "you're out" decision, so counting attempts here (or
        // hiding it behind the generic bad-credentials message) would only confuse the user.
        Optional<AppUser> existing = email == null || email.isBlank()
                ? Optional.empty()
                : appUserRepository.findByEmailAndDeletedAtIsNull(email);
        if (existing.isPresent() && existing.get().getStatus() == AppUser.Status.INACTIVE) {
            return deactivatedResponse();
        }

        // Locked accounts never reach the authentication manager — a correct password must not
        // unlock early, otherwise the lock is only a speed bump for a credential-stuffing run.
        // Reuses `existing` (looked up once above) rather than re-querying by email — see
        // AccountLockoutService for why that repeat query mattered.
        Optional<Long> lockedFor = accountLockoutService.lockedSecondsRemaining(existing);
        if (lockedFor.isPresent()) {
            return lockedResponse(lockedFor.get());
        }

        try {
            Authentication auth = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(email, request.password())
            );
            AppUser user = ((AppUserDetails) auth.getPrincipal()).getAppUser();

            // The temporary password from a reset lives exactly as long as its link. Checked only after the
            // password matched, so a wrong guess can't probe expiry, and the stored UTC expiry is compared
            // directly — no formatted text involved. Not a failed attempt: it never counts towards lockout.
            if (isTempPasswordExpired(user)) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                        "error", "This temporary password has expired. Please request a new link.",
                        "code", "TEMP_PASSWORD_EXPIRED"));
            }
            accountLockoutService.recordSuccess(existing);
            String token = jwtService.generateToken(user);
            return ResponseEntity.ok(
                    new LoginResponse(token, buildUserDto(user), user.isMustChangePassword()));
        } catch (BadCredentialsException e) {
            OptionalInt attemptsRemaining = accountLockoutService.recordFailure(existing);
            if (attemptsRemaining.isPresent() && attemptsRemaining.getAsInt() == 0) {
                // This failure tripped the lock — report the full window straight away rather than
                // making the user submit once more to discover they are locked out.
                return lockedResponse((long) accountLockoutService.durationMinutes() * 60);
            }

            // Same message for wrong password and unknown email.
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", "Invalid email or password");
            // Only sent when there is a real account counting down to a lockout. Omitted for an
            // unknown email, where the client would otherwise show a countdown toward a lockout
            // that can never happen.
            attemptsRemaining.ifPresent(remaining -> body.put("attemptsRemaining", remaining));
            return ResponseEntity.status(401).body(body);
        }
    }

    /**
     * 423 Locked — the account exists but is temporarily barred. Deliberately not 429, which would
     * describe request throttling rather than account state. retryAfterSeconds drives the countdown
     * on the sign-in and lockout screens, so the clock is anchored to the server, not the browser.
     */
    private ResponseEntity<Map<String, Object>> lockedResponse(long retryAfterSeconds) {
        return ResponseEntity.status(HttpStatus.LOCKED)
                .header("Retry-After", String.valueOf(retryAfterSeconds))
                .body(Map.of("error", "Account temporarily locked",
                             "retryAfterSeconds", retryAfterSeconds));
    }

    /** 403 Forbidden — the account exists but has been deactivated by a super admin. */
    private ResponseEntity<Map<String, Object>> deactivatedResponse() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error",
                        "Your account has been deactivated. Please reach out to your Super Admin."));
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<Map<String, String>> forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest request) {
        String normalized = request.email().toLowerCase().trim();
        // Throttled per address whether or not it is registered, so a 429 reveals nothing about accounts.
        if (!resetRateLimiter.tryAcquire(normalized, resetPolicy.now())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of(
                    "error", "Too many requests. Please wait a few minutes before trying again."));
        }
        userService.forgotPassword(normalized);
        // Identical for registered and unregistered addresses (and for a send that failed).
        return ResponseEntity.ok(Map.of(
                "message", "If this email is registered, a new link has been sent."
        ));
    }

    /**
     * True when the user is still on a reset-issued temporary password whose stored expiry has passed.
     * Only the newest token counts: issuing a new reset retires the older ones. Users with no token
     * (e.g. a fresh invite) are unaffected.
     */
    private boolean isTempPasswordExpired(AppUser user) {
        if (!user.isMustChangePassword()) {
            return false;
        }
        return passwordResetTokenRepository.findFirstByUserIdOrderByIdDesc(user.getId())
                .filter(t -> !t.isUsed())
                .map(t -> resetPolicy.isExpired(t.getExpiresAt(), resetPolicy.now()))
                .orElse(false);
    }

    @GetMapping("/me")
    public ResponseEntity<UserDto> me() {
        String email = (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        AppUser user = appUserRepository.findByEmailAndDeletedAtIsNull(email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Authenticated user record missing"));
        return ResponseEntity.ok(buildUserDto(user));
    }

    @PostMapping("/change-password")
    public ResponseEntity<?> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        String email = (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        AppUser user = appUserRepository.findByEmailAndDeletedAtIsNull(email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Authenticated user record missing"));

        // A forced password change (temporary password from Super Admin reset or the self-service
        // forgot-password flow) already proved the caller knows the current password: that's exactly
        // what /login just checked to issue this JWT. Re-checking it here would only make the user
        // retype the temporary password a second time. A voluntary change (mustChangePassword already
        // false) still requires it, since here it's the only proof the caller isn't a hijacked session.
        if (!user.isMustChangePassword()) {
            if (request.currentPassword() == null || request.currentPassword().isBlank()
                    || !passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(Map.of("error", "Current password is incorrect"));
            }
        }

        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        user.setMustChangePassword(false);
        // Setting a new password releases any lockout — otherwise "Reset password", the escape
        // hatch the lock screen offers, would leave the user just as locked out as before.
        accountLockoutService.clearLock(user);
        appUserRepository.save(user);
        // A real password is now set: any reset link still outstanding must not be usable again.
        passwordResetTokenRepository.invalidateAllForUser(user.getId());

        // Issue a fresh token with mustChangePassword=false
        String newToken = jwtService.generateToken(user);
        return ResponseEntity.ok(
                new LoginResponse(newToken, buildUserDto(user), false));
    }

    /**
     * Lets the frontend pre-fill the email field on the sign-in screen when opened from the
     * "Sign in to NForce Sync" link in the password-reset email, and check the link's validity
     * up front. Read-only and does not authenticate — the temporary password itself must still be
     * submitted through the normal /login endpoint for authentication to actually occur.
     */
    @GetMapping("/reset-password-token-status")
    public ResponseEntity<Map<String, Object>> resetPasswordTokenStatus(@RequestParam("token") String token) {
        Optional<PasswordResetToken> resetToken = findValidResetToken(token);
        if (resetToken.isEmpty()) {
            return ResponseEntity.ok(Map.of("valid", false));
        }
        // First name + email, for the "Welcome, X" greeting and pre-filling the sign-in form —
        // the token itself already proves the caller owns this account, so this reveals nothing
        // the link didn't already imply. It never returns a password or grants any access.
        AppUser user = resetToken.get().getUser();
        return ResponseEntity.ok(Map.of(
                "valid", true,
                "firstName", firstNameOf(user),
                "email", user.getEmail()));
    }

    /**
     * Whether the native Report Review is offered: the SAME scope the review queue uses (StatusReportReviewService.scope) - an Admin /
     * Super Admin, the PM role with a project of any status, or someone who leads a project of any status (read-only). The sidebar
     * lists above hold ACTIVE projects only, so they cannot be used for this: a PM whose projects are all On Hold still has a queue.
     */
    static boolean reviewVisible(AppUser user, List<Project> ledAll, List<Project> managedAll) {
        if (user.getDeletedAt() != null || user.getStatus() != AppUser.Status.ACTIVE) return false;   // the same "live user" test as StatusReportPolicy.isActive
        if (user.getRole() == AppUser.Role.ADMIN || user.getRole() == AppUser.Role.SUPERADMIN) return true;
        if (user.getRole() == AppUser.Role.PM && !managedAll.isEmpty()) return true;
        return !ledAll.isEmpty();
    }

    private UserDto buildUserDto(AppUser user) {
        List<Project> ledAll = projectRepository.findByLeadIdOrderByNameAsc(user.getId());
        List<Project> led = ledAll
                .stream().filter(p -> p.getStatus() == Project.Status.ACTIVE).toList();
        List<Project> managedAll = pmScopeService.managedProjects(user.getId());
        List<Project> managed = managedAll
                .stream().filter(p -> p.getStatus() == Project.Status.ACTIVE).toList();
        // The sidebar flag uses the one shared ACTIVE-only definition (ReportingScopeService), the same as the
        // reporting team lists: only ACTIVE people count towards having a My Reporting Team section.
        boolean hasDirectReports = reportingScopeService.hasDirectReports(user.getId());
        String eodForm = computeEodForm(user);
        boolean benchMode = benchModePolicy.isBenchMode(user, java.time.LocalDate.now());
        // Status Report POC: computed fresh on every read (login, /me and change-password all come through here), so a POC who
        // stopped qualifying loses the project, and the menu, on their next read.
        com.nforceone.sync.statusreport.PocCapabilityService.PocCapability poc = pocCapabilityService.forUser(user);
        boolean approvalsPending = holdsPendingApprovals(user);
        return UserDto.from(user, led, managed, hasDirectReports, eodForm, benchMode,
                poc.pocProjectIds(), poc.statusReportMenuVisible(), statusAppSettings.configured(),
                reviewVisible(user, ledAll, managedAll) || approvalsPending, approvalsPending, holdsEodApprovals(user))
                .withPocViewProjectIds(poc.pocViewProjectIds());
    }

    /** Optional on purpose (a field, not a constructor argument): a deployment without the Status Report store simply has nothing pending. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.nforceone.sync.statusreport.daily.StatusReportStore statusReportStore;

    /**
     * SYNC-773: a daily report is still waiting on this user as the approver fixed at submit time (they may no longer lead the project).
     * Never allowed to break a login: any failure of the lookup (for example a database without the V123 columns) means "none".
     */
    private boolean holdsPendingApprovals(AppUser user) {
        if (statusReportStore == null || user.getDeletedAt() != null || user.getStatus() != AppUser.Status.ACTIVE) return false;
        try {
            return !statusReportStore.approverPendingProjectIds(user.getId(), "DAILY").isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Optional on purpose, like the store above: a context without the EOD piece repository simply has none. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.nforceone.sync.approval2.EodProjectApprovalRepository eodPieceRepository;

    /** SYNC-773 (EOD): this user was routed at least one EOD piece as Team Lead, in any status. Never allowed to break a login. */
    private boolean holdsEodApprovals(AppUser user) {
        if (eodPieceRepository == null || user.getDeletedAt() != null || user.getStatus() != AppUser.Status.ACTIVE) return false;
        try {
            return eodPieceRepository.existsByApprover_IdAndApproverTypeAndSupersededAtIsNull(
                    user.getId(), com.nforceone.sync.approval2.EodProjectApproval.ApproverType.LEAD);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String firstNameOf(AppUser user) {
        String fullName = user.getFullName();
        if (fullName == null || fullName.isBlank()) return "";
        return fullName.trim().split("\\s+")[0];
    }

    private Optional<PasswordResetToken> findValidResetToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return passwordResetTokenRepository.findByToken(token)
                .filter(t -> !t.isUsed())
                .filter(t -> !resetPolicy.isExpired(t.getExpiresAt(), resetPolicy.now()))
                .filter(t -> {
                    AppUser user = t.getUser();
                    return user != null && user.getDeletedAt() == null
                            && user.getStatus() == AppUser.Status.ACTIVE;
                });
    }

    /**
     * Determines which EOD submission form this user should use.
     * - EMPLOYEE with an active project allocation today gets PROJECT_GROUPED (task-based form); an EMPLOYEE
     *   on the bench (no allocation on an ACTIVE project today — BenchModePolicy) gets PLAIN_LOG, the Daily Log.
     *   Checked before the manager test below; every employee has a manager anyway (UserService requires one).
     * - Any other role with an active project allocation today gets PROJECT_GROUPED.
     * - Any role with a reporting manager but no active allocation gets PLAIN_LOG (daily summary).
     * - No reporting manager (top-level SuperAdmin) → null (no EOD submission).
     */
    private String computeEodForm(AppUser user) {
        if (user.getRole() == AppUser.Role.EMPLOYEE) {
            java.time.LocalDate day = java.time.LocalDate.now();
            if (benchModePolicy.isBenchMode(user, day)) return "PLAIN_LOG";
            // Not on the bench because they lead a project or have direct reports, yet allocated to no ACTIVE project: nothing to log
            // tasks against, so the Daily Log (with the normal management categories), not the project-based Submit EOD.
            return allocationRepository.existsActiveProjectAllocationOn(user.getId(), day) ? "PROJECT_GROUPED" : "PLAIN_LOG";
        }
        if (user.getManager() == null) {
            return null;
        }
        java.time.LocalDate today = java.time.LocalDate.now();
        // Same question BenchModePolicy asks of an EMPLOYEE: an allocation counts only on an ACTIVE project. The
        // any-project query used here before sent a PM/Admin whose only allocation was to an inactive, completed or
        // on-hold project to the project-based Submit EOD form (time adjustment and all) instead of the Daily Log.
        boolean hasAllocation = allocationRepository.existsActiveProjectAllocationOn(user.getId(), today);
        return hasAllocation ? "PROJECT_GROUPED" : "PLAIN_LOG";
    }
}
