package com.example.schedulingsoftware.auth;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.example.schedulingsoftware.employee.EmployeeRepository;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private static final String ADMIN = "ADMIN";
    private static final String MANAGER = "MANAGER";
    private static final String MARKET_MANAGER = "MARKET_MANAGER";
    private static final String BACK_OFFICE = "BACK_OFFICE";

    private final JwtService jwtService;
    private final EmployeeRepository employeeRepository;
    private final RevokedTokenRepository revokedTokenRepository;

    @Value("${alliancetel.security.cors-allowed-origins:}")
    private String corsAllowedOrigins;

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsSource()))
                // Tokens travel in the Authorization header, never in cookies, so CSRF protection is not needed.
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // The live stream (and any other async response) finishes on a second dispatch with no
                        // token on it; the first dispatch was already checked.
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        // "Forgot password?": only ever sends a link to the account's own email / phone.
                        .requestMatchers(HttpMethod.POST, "/api/auth/forgot-password").permitAll()
                        // Set-password links from the welcome / reset email: the link's secret is the proof.
                        .requestMatchers(HttpMethod.POST, "/api/auth/setup-password", "/api/auth/setup-password/check")
                                .permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        // Twilio delivery reports: no sign-in, checked by Twilio's signature instead.
                        .requestMatchers(HttpMethod.POST, "/api/webhooks/twilio/status").permitAll()
                        .requestMatchers("/api/auth/**").authenticated()

                        // Areas and employees are maintained by admins; managers can look at their own team.
                        .requestMatchers(HttpMethod.GET, "/api/areas/**").authenticated()
                        // Market Managers run their areas like an admin: sub areas, stores and people there (each
                        // service checks the area). Areas themselves stay with admins.
                        .requestMatchers("/api/areas/*/sub-areas", "/api/areas/*/sub-areas/**")
                        .hasAnyRole(ADMIN, MARKET_MANAGER)
                        .requestMatchers("/api/areas/**").hasRole(ADMIN)
                        // Holiday closures: managers close their own area's stores on a date (checked in StoreService).
                        .requestMatchers("/api/stores/closures", "/api/stores/closures/**")
                        .hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER)
                        .requestMatchers(HttpMethod.GET, "/api/stores/**").authenticated()
                        .requestMatchers("/api/stores/**").hasAnyRole(ADMIN, MARKET_MANAGER)
                        .requestMatchers(HttpMethod.GET, "/api/employees/**").hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER)
                        // Managers rotate their own staff between stores.
                        .requestMatchers(HttpMethod.PATCH, "/api/employees/*/home-store").hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER)
                        .requestMatchers(HttpMethod.PUT, "/api/employees/*/regular-days-off").hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER)
                        .requestMatchers(HttpMethod.PUT, "/api/employees/*/work-days").hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER)
                        // Managers edit the employees in their area (no adding, deactivating or role changes: see EmployeeService).
                        .requestMatchers(HttpMethod.PUT, "/api/employees/*").hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER)
                        // Giving a manager other areas to help in: admins, and Market Managers for their own areas.
                        .requestMatchers(HttpMethod.PUT, "/api/employees/*/managed-areas").hasAnyRole(ADMIN, MARKET_MANAGER)
                        // Market Managers add people to their areas and reset passwords; removing someone is for admins.
                        .requestMatchers(HttpMethod.POST, "/api/employees", "/api/employees/*/reset-password")
                        .hasAnyRole(ADMIN, MARKET_MANAGER)
                        .requestMatchers("/api/employees/**").hasRole(ADMIN)

                        // Everyone can request days off; only managers and admins decide on them.
                        .requestMatchers("/api/day-off-requests/*/approve", "/api/day-off-requests/*/reject",
                                "/api/day-off-requests/*/change-decision", "/api/day-off-requests/approve-many")
                                .hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER)
                        .requestMatchers("/api/day-off-requests/**").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/notifications", "/api/notifications/**").hasRole(ADMIN)
                        .requestMatchers("/api/notifications/**").hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER)

                        // Time clock: back office (and admins) clock people in and out; managers look at their area.
                        // Everyone sees their own late days and penalties (on their profile).
                        .requestMatchers(HttpMethod.GET, "/api/time-clock/mine").authenticated()
                        .requestMatchers("/api/time-clock/**").hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER, BACK_OFFICE)

                        // Everyone can read a schedule (employees only once published); managers build them.
                        .requestMatchers(HttpMethod.GET, "/api/schedules/**").authenticated()
                        // Operations people mark the store they are visiting on their own work day (checked in ScheduleService).
                        .requestMatchers(HttpMethod.PUT, "/api/schedules/*/entries/*/visit").authenticated()
                        .requestMatchers("/api/schedules/**").hasAnyRole(ADMIN, MANAGER, MARKET_MANAGER)

                        // Change requests: Area Managers ask, the area's managers and admins answer (checked in
                        // ChangeRequestService).
                        .requestMatchers("/api/change-requests", "/api/change-requests/**").authenticated()

                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) ->
                                writeProblem(res, HttpStatus.UNAUTHORIZED, "Please sign in."))
                        .accessDeniedHandler((req, res, e) ->
                                writeProblem(res, HttpStatus.FORBIDDEN, "You don't have permission to do that.")))
                .addFilterBefore(new JwtAuthenticationFilter(jwtService, employeeRepository, revokedTokenRepository),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new PasswordChangeRequiredFilter(), JwtAuthenticationFilter.class)
                .addFilterAfter(new BackOfficeFilter(), PasswordChangeRequiredFilter.class)
                .addFilterAfter(new AreaManagerFilter(), BackOfficeFilter.class);
        return http.build();
    }

    /** Only used when the frontend is hosted on a different domain (alliancetel.security.cors-allowed-origins). */
    private CorsConfigurationSource corsSource() {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        List<String> origins = Arrays.stream(corsAllowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        if (!origins.isEmpty()) {
            CorsConfiguration config = new CorsConfiguration();
            config.setAllowedOrigins(origins);
            config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
            config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Client-Id", "X-Area-Id"));
            config.setMaxAge(3600L);
            source.registerCorsConfiguration("/api/**", config);
        }
        return source;
    }

    /**
     * Sign-in is handled by AuthService with JWTs, so Spring's own username/password store is never used.
     * Declaring this stops Spring from creating a default user and logging a generated password.
     */
    @Bean
    UserDetailsService userDetailsService() {
        return username -> {
            throw new UsernameNotFoundException("Sign in through /api/auth/login.");
        };
    }

    /**
     * BCrypt with cost 12 by default (about a quarter second per check on a small server), which makes offline
     * guessing from a leaked database far slower. Older, cheaper hashes are upgraded at the next sign-in.
     */
    @Bean
    PasswordEncoder passwordEncoder(@Value("${alliancetel.security.bcrypt-strength:12}") int strength) {
        return new BCryptPasswordEncoder(strength);
    }

    static void writeProblem(HttpServletResponse res, HttpStatus status, String detail) throws IOException {
        res.setStatus(status.value());
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.getWriter().write("{\"status\":" + status.value() + ",\"title\":\"" + status.getReasonPhrase()
                + "\",\"detail\":\"" + detail.replace("\"", "'") + "\"}");
    }
}
