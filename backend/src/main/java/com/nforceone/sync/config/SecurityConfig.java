package com.nforceone.sync.config;

import org.springframework.beans.factory.ObjectProvider;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.JwtFilter;
import com.nforceone.sync.auth.JwtService;
import com.nforceone.sync.integration.StatusAppKeyFilter;
import jakarta.servlet.http.HttpServletResponse;
// import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    // JwtFilter injected via filterChain method param — NOT via constructor — so
    // SecurityConfig does not need @Lazy and there is no circular dependency.
    @Bean
    public JwtFilter jwtFilter(JwtService jwtService, ObjectProvider<AppUserRepository> userRepository) {
        // SYNC-932. ObjectProvider, not the repository itself: a web-layer test slice imports this class without any repositories, and there
        // the account check is simply absent (as before), while the running application always has it.
        return new JwtFilter(jwtService, email -> {
            AppUserRepository users = userRepository.getIfAvailable();
            return users == null || users.existsByEmailAndStatusAndDeletedAtIsNull(email, AppUser.Status.ACTIVE);
        });
    }

    // Authenticates Project Status's server (not a person) on the integration endpoints that need more than the old
    // controller-side key check. Same secret as single sign-on; switched off when it is missing or under 32 characters.
    @Bean
    public StatusAppKeyFilter statusAppKeyFilter(@Value("${app.integration.status-app.secret:}") String secret) {
        return new StatusAppKeyFilter(secret);
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, JwtFilter jwtFilter, StatusAppKeyFilter statusAppKeyFilter) throws Exception {
        http
            .cors(Customizer.withDefaults())
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // Path-only matchers (no HttpMethod arg) — Spring Security 7's
                // MvcRequestMatcher with an HttpMethod constraint does not correctly
                // whitelist the path in Boot 4.x; removing the method constraint fixes it.
                // /error must be permitted: Spring Boot forwards exceptions there, and
                // the Security filter chain re-runs for FORWARD dispatches — without this,
                // any controller exception (409, 404, 500…) gets silently converted to 401.
                .requestMatchers("/api/auth/login", "/api/auth/forgot-password",
                        "/api/auth/reset-password-token-status",
                        "/error").permitAll()
                // Project Status's server reads the user list with a shared key (checked inside the controller), not a sign-in.
                .requestMatchers("/api/integration/status-app/users", "/api/integration/status-app/projects").permitAll()
                // The Holiday Calendar for Project Status: NOT public. Only the machine caller that presents the shared
                // integration key (StatusAppKeyFilter) gets in; no key, a wrong key, or a person's JWT is refused here.
                .requestMatchers("/api/integration/status-app/holidays").hasRole("STATUS_APP")
                // May this person file Status Reports for this project? Same machine-caller rule as the holidays.
                .requestMatchers("/api/integration/status-app/poc-eligibility").hasRole("STATUS_APP")
                // Public liveness/readiness probe for browser checks and deploy health checks.
                // ONLY health — every other /actuator/** path falls through to authenticated(),
                // and is not exposed anyway (management.endpoints.web.exposure.include=health).
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .anyRequest().authenticated()
            )
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((req, res, authEx) -> {
                    res.setContentType("application/json");
                    res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    res.getWriter().write("{\"error\":\"Unauthorized\"}");
                })
                .accessDeniedHandler((req, res, accessDeniedException) -> {
                    res.setContentType("application/json");
                    res.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    res.getWriter().write("{\"error\":\"Forbidden\"}");
                })
            )
            .addFilterBefore(statusAppKeyFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    // UserDetailsService injected via method param — avoids the circular dependency
    // that would arise from constructor-injecting it here.
    @Bean
    public AuthenticationManager authenticationManager(
            UserDetailsService userDetailsService,
            PasswordEncoder passwordEncoder) {
        // Spring Security 7 (Boot 4): UserDetailsService is a required constructor arg.
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder);
        return new ProviderManager(provider);
    }
}
