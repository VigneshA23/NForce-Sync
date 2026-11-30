package com.nforceone.sync.integration;

import com.nforceone.sync.statusreport.PocEligibilityService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Project Status asks: may this person file Status Reports for this project right now? See {@link PocEligibilityService}.
 *
 * <p>Only the Project Status server can call it: it needs the shared integration key (see {@link StatusAppKeyFilter}); no key
 * or a wrong key is 401, and a signed-in person's token is not enough. Every other outcome is 200 with exactly
 * {@code {allowed, reason, enforced}}: a refusal is an answer, not an error. The response carries no names, emails or ids, is
 * never cached, and nothing about the question (least of all an email) is written to a log.
 *
 * <p>400 only when the question itself is incomplete: no {@code projectCode} at all, or neither {@code employeeCode} nor
 * {@code email}. A project code that is present but blank or unknown is the answer {@code UNKNOWN_PROJECT}.
 */
@RestController
@RequestMapping("/api/integration/status-app")
public class StatusAppPocEligibilityController {

    private final PocEligibilityService eligibility;

    public StatusAppPocEligibilityController(PocEligibilityService eligibility) {
        this.eligibility = eligibility;
    }

    @GetMapping("/poc-eligibility")
    @PreAuthorize("hasRole('STATUS_APP')")
    public ResponseEntity<PocEligibilityService.Eligibility> pocEligibility(
            @RequestParam(required = false) String employeeCode,
            @RequestParam(required = false) String email,
            @RequestParam(required = false) String projectCode) {
        if (projectCode == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectCode is required");
        }
        if ((employeeCode == null || employeeCode.isBlank()) && (email == null || email.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "employeeCode or email is required");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(eligibility.check(employeeCode, email, projectCode));
    }
}
