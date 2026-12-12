package com.example.schedulingsoftware.auth;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.schedulingsoftware.auth.AuthDtos.ChangePasswordRequest;
import com.example.schedulingsoftware.auth.AuthDtos.LoginRequest;
import com.example.schedulingsoftware.auth.AuthDtos.LoginResponse;
import com.example.schedulingsoftware.auth.AuthDtos.Me;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final com.example.schedulingsoftware.employee.EmployeeService employeeService;
    private final com.example.schedulingsoftware.notify.ScheduleNotifier notifier;

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        // getRemoteAddr() is the real client address: server.forward-headers-strategy reads X-Forwarded-For.
        return authService.login(request.email(), request.password(), http.getRemoteAddr());
    }

    /** Public: who a set-password link (from the welcome or reset email / text) is for. */
    @PostMapping("/setup-password/check")
    public AuthDtos.SetupLinkInfo checkSetupLink(@RequestBody AuthDtos.SetupPasswordRequest body, HttpServletRequest http) {
        return authService.setupLinkInfo(body.token(), http.getRemoteAddr());
    }

    /** Public: choose a password from a set-password link; signs them in. */
    @PostMapping("/setup-password")
    public LoginResponse setupPassword(@Valid @RequestBody AuthDtos.SetupPasswordRequest body, HttpServletRequest http) {
        return authService.setupPassword(body.token(), body.newPassword(), http.getRemoteAddr());
    }

    /**
     * Public: "Forgot password?". Sends a set-password link to the account's email (or a text when there's no email).
     * Always answers the same way, so it doesn't reveal which emails or numbers have accounts.
     */
    @PostMapping("/forgot-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void forgotPassword(@Valid @RequestBody AuthDtos.ForgotPasswordRequest body, HttpServletRequest http) {
        authService.forgotPassword(body.login(), http.getRemoteAddr());
    }

    /**
     * Deletes the signed-in person's own account (required by the App Store and Google Play): their personal
     * details and messages are erased and they're signed out everywhere.
     */
    @PostMapping("/me/delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAccount(@Valid @RequestBody AuthDtos.DeleteAccountRequest body, HttpServletRequest http) {
        authService.deleteOwnAccount(body.password(), http.getRemoteAddr());
    }

    /** Your own phone number and birth date (name, NTID, email, role and store are kept by admins). */
    @PutMapping("/me/profile")
    public Me updateProfile(@Valid @RequestBody AuthDtos.ProfileUpdate body) {
        return authService.updateProfile(body.phone(), body.birthDate());
    }

    /** Market Managers: go on one of their areas' schedules (optionally at a store), or come off it. */
    @PutMapping("/me/schedule")
    public Me ownSchedule(@RequestBody OwnScheduleRequest body) {
        return employeeService.setOwnSchedule(Boolean.TRUE.equals(body.onSchedule()), body.areaId(), body.homeStoreId());
    }

    public record OwnScheduleRequest(Boolean onSchedule, Long areaId, Long homeStoreId) {
    }

    @GetMapping("/me")
    public Me me() {
        return authService.me();
    }

    /**
     * How someone gets schedule updates is decided by an admin (on the Employees page), not by managers or employees
     * themselves. Admins can still change their own here.
     */
    private void requireAdmin() {
        if (authService.me().role() != com.example.schedulingsoftware.employee.Role.ADMIN) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "How you get schedule updates is set by an admin.");
        }
    }

    /** Admins: turn their own WhatsApp schedule updates on (with a phone number on file) or off. */
    @PutMapping("/me/whatsapp")
    public Me whatsapp(@Valid @RequestBody AuthDtos.WhatsAppPreference body) {
        requireAdmin();
        return authService.setWhatsapp(body.optIn());
    }

    /** Admins: turn their own text-message updates on (with a phone number on file) or off. */
    @PutMapping("/me/sms")
    public Me sms(@Valid @RequestBody AuthDtos.WhatsAppPreference body) {
        requireAdmin();
        boolean wasOn = authService.me().smsOptIn();
        Me me = authService.setSms(body.optIn());
        if (me.smsOptIn() && !wasOn) {
            notifier.smsOptInConfirmation(me.id());
        }
        return me;
    }

    /** Admins: turn their own email schedule updates off or back on. */
    @PutMapping("/me/email")
    public Me email(@Valid @RequestBody AuthDtos.WhatsAppPreference body) {
        requireAdmin();
        return authService.setEmailUpdates(body.optIn());
    }

    /** Returns a fresh token; every other session (other browsers, phones) is signed out. */
    @PostMapping("/change-password")
    public LoginResponse changePassword(@Valid @RequestBody ChangePasswordRequest request, HttpServletRequest http) {
        return authService.changePassword(request.currentPassword(), request.newPassword(), http.getRemoteAddr());
    }

    /** Signs out this device: the token used for this call stops working. */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout() {
        authService.logout();
    }

    /** Signs the person out on every device, e.g. after losing a phone. */
    @PostMapping("/logout-everywhere")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logoutEverywhere() {
        authService.logoutEverywhere();
    }
}
