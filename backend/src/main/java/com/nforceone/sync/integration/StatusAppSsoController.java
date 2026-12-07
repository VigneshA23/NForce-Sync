package com.nforceone.sync.integration;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.Allocation;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.PocCapabilityService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.SecretKey;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Single sign-on into the NForce One "Project Status" application.
 *
 * The signed-in Sync user asks for a launch address. The reply carries a short-lived (60 second),
 * single-use token signed with a secret shared only with NForce One. NForce One verifies it, finds or
 * creates the matching user by email and starts its own session, so nobody signs in twice.
 *
 * Both settings come from the environment (see application.yml: app.integration.status-app):
 *   STATUS_APP_URL         address of NForce One, e.g. http://localhost:4000 (empty = not connected)
 *   STATUS_APP_SSO_SECRET  at least 32 characters; must equal NForce One's SSO_SHARED_SECRET
 */
@RestController
@RequestMapping("/api/integration/status-app")
public class StatusAppSsoController {

    private static final long TOKEN_TTL_MS = 60_000;
    private static final int PROBE_TIMEOUT_MS = 1_500;
    private static final long PROBE_CACHE_MS = 8_000;
    /** The ways into Project Status, as the {@code module} request parameter: filing reports, reviewing them, and the Project Workspace. */
    static final String MODULE_FILING = "status";
    static final String MODULE_REVIEW = "review";
    static final String MODULE_WORKSPACE = "workspace";
    /**
     * Who may open the Project Workspace: today's per-role rule from the checkpoint (commit 75521a8, ROLE_MODULES), unchanged and
     * independent of STATUS_REPORT_POC_ENFORCED: Employee and Super Admin. Admin and Project Manager do not have it.
     */
    private static final Set<String> WORKSPACE_ROLES = Set.of("SUPERADMIN", "EMPLOYEE");
    /**
     * Who may REVIEW reports: the reviewer roles, whatever the Status Report POC flag says. (Project Status narrows what each
     * reviewer sees to their own projects.) Filing is decided by {@link PocCapabilityService}: today's per-role rule while
     * STATUS_REPORT_POC_ENFORCED is off, a valid filing POC of any role (Super Admin included) while it is on.
     */
    private static final Set<String> REVIEWER_ROLES = Set.of("PM", "ADMIN", "SUPERADMIN");

    private final AppUserRepository userRepository;
    private final PocCapabilityService pocCapabilityService;
    private final ProjectRepository projectRepository;
    private final AllocationRepository allocationRepository;
    private final String baseUrl;
    private final SecretKey key;
    private final byte[] secretBytes;
    private final boolean probeEnabled;
    private volatile boolean probeResult = true;
    private volatile long probeAt = 0;

    public StatusAppSsoController(AppUserRepository userRepository,
                                  ProjectRepository projectRepository,
                                  AllocationRepository allocationRepository,
                                  PocCapabilityService pocCapabilityService,
                                  @Value("${app.integration.status-app.url:}") String baseUrl,
                                  @Value("${app.integration.status-app.secret:}") String secret,
                                  @Value("${app.integration.status-app.probe-enabled:true}") boolean probeEnabled) {
        this.probeEnabled = probeEnabled;
        this.pocCapabilityService = pocCapabilityService;
        this.userRepository = userRepository;
        this.projectRepository = projectRepository;
        this.allocationRepository = allocationRepository;
        this.baseUrl = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        // A short or missing secret leaves the integration switched off rather than weakly signed.
        this.secretBytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        this.key = (secret != null && secret.length() >= 32)
                ? Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)) : null;
    }

    /**
     * {"configured": false} until both settings are present; otherwise {"configured": true, "url": "...", "reachable": bool}.
     * "reachable" is false only when Project Status refuses the connection or its host name does not resolve.
     *
     * <p>Three paths, decided here on the server (the left menu only mirrors it):
     * <ul>
     *   <li>{@code module=status} — FILING reports. Allowed exactly when the Status Report menu is: with enforcement off,
     *       today's per-role rule; with it on, only a valid filing POC of at least one project, of any role (Super Admin
     *       included). Anyone else is 403.</li>
     *   <li>{@code module=review} — REVIEWING reports: PM, Admin and Super Admin only, whatever the flag says. Anyone else
     *       is 403.</li>
     *   <li>{@code module=workspace} — the Project Workspace: Employee and Super Admin (the checkpoint's per-role rule), whatever
     *       the flag says. Anyone else is 403.</li>
     * </ul>
     * Any other {@code module} is 400. The token's {@code module} claim is {@code status} for filing and review (the part Project
     * Status already opens) and {@code workspace} for the Project Workspace; a separate {@code intent} claim says which of the
     * three was asked for.
     */
    @GetMapping("/launch")
    public Map<String, Object> launch(@RequestParam(defaultValue = MODULE_FILING) String module) {
        if (baseUrl.isEmpty() || key == null) return Map.of("configured", false);
        if (!MODULE_FILING.equals(module) && !MODULE_REVIEW.equals(module) && !MODULE_WORKSPACE.equals(module)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown part of Project Status");
        }

        String email = (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        AppUser user = userRepository.findByEmailAndDeletedAtIsNull(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unknown user"));
        boolean reviewing = MODULE_REVIEW.equals(module);
        boolean workspace = MODULE_WORKSPACE.equals(module);
        if (workspace) {
            if (!WORKSPACE_ROLES.contains(user.getRole().name())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Your role cannot open the Project Workspace");
            }
        } else if (reviewing) {
            if (!REVIEWER_ROLES.contains(user.getRole().name())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only a Project Manager or an Administrator can review reports");
            }
        } else if (!pocCapabilityService.forUser(user).statusReportMenuVisible()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You are not allowed to file status reports");
        }

        Date now = new Date();
        String token = Jwts.builder()
                .issuer("nforce-sync")
                .audience().add("nforce-one").and()
                .subject(user.getEmail())
                .claim("name", user.getFullName())
                .claim("employeeCode", user.getEmployeeCode())
                .claim("role", user.getRole().name())
                .claim("module", workspace ? MODULE_WORKSPACE : MODULE_FILING)
                .claim("intent", workspace ? "workspace" : reviewing ? "review" : "filing")
                .id(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiration(new Date(now.getTime() + TOKEN_TTL_MS))
                .signWith(key, Jwts.SIG.HS256)
                .compact();

        return Map.of("configured", true,
                "reachable", isReachable(),
                "url", baseUrl + "/api/sso?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8));
    }

    /**
     * Cheap check that something is listening at STATUS_APP_URL, cached for a few seconds. Fails open: only a hard
     * refusal (connection refused / unknown host) counts as down; timeouts, TLS or HTTP-level behaviour, or any
     * unexpected error count as reachable. Every address the host name resolves to is tried (localhost can be
     * IPv4 or IPv6). Nothing here logs or returns the address or any secret.
     */
    private boolean isReachable() {
        if (!probeEnabled) return true;
        long now = System.currentTimeMillis();
        if (now - probeAt < PROBE_CACHE_MS) return probeResult;
        boolean result = probe();
        probeResult = result;
        probeAt = now;
        return result;
    }

    private boolean probe() {
        try {
            URI uri = URI.create(baseUrl);
            String host = uri.getHost();
            if (host == null) return true;
            int port = uri.getPort() != -1 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
            for (InetAddress address : InetAddress.getAllByName(host)) {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(address, port), PROBE_TIMEOUT_MS);
                    return true;
                } catch (ConnectException refused) {
                    // try the next address
                } catch (Exception other) {
                    return true; // timeout or anything unexpected: do not claim it is down
                }
            }
            return false;
        } catch (UnknownHostException e) {
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * Everyone in Sync, for Project Status's People list. Called by the Project Status server (not by a person's
     * browser), so it is protected by the shared secret in the X-Integration-Key header instead of a user sign-in.
     * Returns name, email, employee code, role and whether the account is active. Never a password or token.
     */
    @GetMapping("/users")
    public List<Map<String, Object>> users(@RequestHeader(value = "X-Integration-Key", required = false) String presented) {
        requireKey(presented);
        List<Map<String, Object>> out = new ArrayList<>();
        for (AppUser u : userRepository.findAll()) {
            if (u.getDeletedAt() != null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("email", u.getEmail());
            m.put("fullName", u.getFullName());
            m.put("employeeCode", u.getEmployeeCode());
            m.put("role", u.getRole().name());
            m.put("active", u.getStatus() == AppUser.Status.ACTIVE);
            out.add(m);
        }
        return out;
    }

    private void requireKey(String presented) {
        if (key == null || presented == null
                || !MessageDigest.isEqual(secretBytes, presented.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid integration key");
        }
    }

    /**
     * Every project with who is assigned to it, for Project Status. Sync stays the one place where projects and
     * assignments are made; Project Status only reads them. Protected by the shared key like /users.
     * Each project carries its code, name, client, status, dates, project manager and lead (by email), and its
     * assignments (employee email, from, to). No passwords or tokens.
     */
    @GetMapping("/projects")
    @Transactional(readOnly = true)
    public List<Map<String, Object>> projects(@RequestHeader(value = "X-Integration-Key", required = false) String presented) {
        requireKey(presented);
        Map<Long, List<Map<String, Object>>> byProject = new HashMap<>();
        for (Allocation a : allocationRepository.findAllWithRefsOrderByEffectiveFromDesc()) {
            if (a.getEmployee() == null || a.getProject() == null || a.getEmployee().getDeletedAt() != null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("email", a.getEmployee().getEmail());
            m.put("from", a.getEffectiveFrom() == null ? null : a.getEffectiveFrom().toString());
            m.put("to", a.getEffectiveTo() == null ? null : a.getEffectiveTo().toString());
            byProject.computeIfAbsent(a.getProject().getId(), k -> new ArrayList<>()).add(m);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Project p : projectRepository.findAll()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", p.getCode());
            m.put("name", p.getName());
            m.put("client", p.getClient());
            m.put("status", p.getStatus() == null ? null : p.getStatus().name());
            m.put("startDate", p.getStartDate() == null ? null : p.getStartDate().toString());
            m.put("endDate", p.getEndDate() == null ? null : p.getEndDate().toString());
            m.put("pmEmail", p.getPm() == null ? null : p.getPm().getEmail());
            m.put("leadEmail", p.getLead() == null ? null : p.getLead().getEmail());
            m.put("members", byProject.getOrDefault(p.getId(), List.of()));
            out.add(m);
        }
        return out;
    }
}
