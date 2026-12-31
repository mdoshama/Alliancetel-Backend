package com.example.schedulingsoftware.auth;

import java.io.IOException;

import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Area Managers work like an employee and look over their area: their own account (/api/auth), the live-updates
 * stream, their own days off, reading their area, its stores and its weekly schedule, and their change requests to
 * the area's manager. Everything else is refused, whatever other rules say.
 */
public class AreaManagerFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean areaManager = CurrentUser.find().map(CurrentUser::isAreaManager).orElse(false);
        if (areaManager && !allowed(request)) {
            SecurityConfig.writeProblem(response, HttpStatus.FORBIDDEN,
                    "Area Managers view the schedule and send change requests; the manager makes the changes.");
            return;
        }
        chain.doFilter(request, response);
    }

    static boolean allowed(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (!path.startsWith("/api/")) {
            return true;
        }
        if (path.startsWith("/api/auth/") || path.equals("/api/live")) {
            return true;
        }
        // Asking for a change (and taking the ask back) is the one thing they can write.
        if (path.equals("/api/change-requests") || path.startsWith("/api/change-requests/")) {
            return !path.endsWith("/decide");
        }
        // Their own days off, like any employee (deciding on requests is for managers: see SecurityConfig).
        if (path.equals("/api/day-off-requests") || path.startsWith("/api/day-off-requests/")) {
            return true;
        }
        boolean read = "GET".equalsIgnoreCase(request.getMethod());
        // Their own late days and penalties, like any employee.
        if (read && path.equals("/api/time-clock/mine")) {
            return true;
        }
        // The week's schedule itself: not the drafts, day-off requests or past-week access behind it.
        return read && (path.startsWith("/api/areas") || path.startsWith("/api/stores")
                || path.equals("/api/schedules"));
    }
}
