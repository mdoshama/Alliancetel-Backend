package com.example.schedulingsoftware.notify;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Service;

import com.example.schedulingsoftware.area.Area;
import com.example.schedulingsoftware.dayoff.DayOffRequest;
import com.example.schedulingsoftware.dayoff.DayOffRequestRepository;
import com.example.schedulingsoftware.dayoff.DayOffStatus;
import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.schedule.DayType;
import com.example.schedulingsoftware.schedule.ScheduleEntry;
import com.example.schedulingsoftware.schedule.ScheduleStatus;
import com.example.schedulingsoftware.schedule.WeeklyScheduleRepository;
import com.example.schedulingsoftware.schedule.WeeklySchedule;
import com.example.schedulingsoftware.store.Store;
import com.example.schedulingsoftware.store.StoreDayHours;

import lombok.RequiredArgsConstructor;

/**
 * Writes the messages (email, and WhatsApp once connected) people get about their schedule and queues them (saved in the same transaction as
 * the change). Each message is a Meta-approved template; {@link #TEMPLATE_TEXT} is the text to create in Meta.
 */
@Service
@RequiredArgsConstructor
public class ScheduleNotifier {

    /**
     * Template bodies to create (category Utility) in WhatsApp Manager or Twilio's Content Template Builder, with these
     * exact {{n}} values. Meta's rules: enough fixed words per variable, and no variable at the start or end.
     */
    public static final Map<NotificationKind, String> TEMPLATE_TEXT = Map.of(
            NotificationKind.WEEK_PUBLISHED,
            "Hi {{1}}, your AllianceTel work schedule for {{2}} is posted: {{3}}. View your full week here: {{4}} Thank you!",
            NotificationKind.WEEK_CHANGED,
            "Hi {{1}}, your AllianceTel work schedule for {{2}} has changed: {{3}}. View your full week here: {{4}} Thank you!",
            NotificationKind.DAY_OFF_DECISION,
            "Hi {{1}}, your AllianceTel day-off request for {{2}} was {{3}}. Details: {{4}} Contact your manager with any questions.",
            NotificationKind.ANNOUNCEMENT,
            "New message from {{1}} for the AllianceTel {{2}} team: {{3}} Please contact your manager with any questions.");

    private static final String NO_PHONE = "No phone number on file.";
    private static final String NO_CONSENT = "Hasn't agreed to WhatsApp messages yet.";
    private static final String EMAIL_OFF = "Turned off email updates.";
    private static final String NO_SMS_CONSENT = "Hasn't agreed to text messages yet.";
    /** One SMS part: Twilio bills each 160 characters, so every text is written to fit in one. */
    static final int SMS_MAX = 160;
    static final String SMS_STOP = "\nReply STOP to stop";

    private final NotificationRepository repository;
    private final WhatsAppSettings settings;
    private final SmsSettings smsSettings;
    private final com.example.schedulingsoftware.employee.EmployeeRepository employeeRepository;
    private final WeeklyScheduleRepository scheduleRepository;
    private final DayOffRequestRepository dayOffRepository;

    /** Sent once when someone agrees to texts (the opt-in confirmation carriers expect); fits one SMS part. */
    public static final String SMS_OPT_IN_TEXT = "AllianceTel Enterprise: You're signed up for work schedule texts. "
            + "Msg freq varies. Msg&data rates may apply. Reply HELP for help, STOP to cancel.";

    /**
     * Right after a week is published. The first time, everyone gets their whole week; when it is published again
     * after changes, only people whose days changed get a message, listing just those days.
     */
    public void weekPublished(WeeklySchedule schedule) {
        boolean firstTime = schedule.getEntries().stream().allMatch(e -> e.getPublishedLabel() == null);
        byEmployee(schedule).forEach((employee, days) -> {
            if (firstTime) {
                queueWeek(schedule, employee, days);
            } else {
                queueChanges(schedule, employee, days);
            }
        });
        snapshot(schedule);
        sendHeldDecisions(schedule);
    }

    // ---------- Day-off decisions wait for the week to be published ----------

    /**
     * Until a week is published its schedule is the schedule maker's to change freely, so nobody is told how their
     * day off was decided yet: the decision is marked as not sent, and goes out when the week is published. On a
     * published week (and for someone with no area) they're told straight away.
     */
    private boolean heldUntilPublished(DayOffRequest request) {
        Area area = request.getEmployee().getArea();
        LocalDate week = request.getOffDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
        boolean published = area == null || scheduleRepository.findByAreaIdAndWeekStart(area.getId(), week)
                .map(w -> w.getStatus() == ScheduleStatus.PUBLISHED).orElse(false);
        request.setDecisionUnsent(!published);
        return !published;
    }

    /**
     * The week was just published: everyone whose day off was decided while it was being made is told now, with the
     * decision as it stands. Only days they know about: ones they asked for, and their regular day when they lost it
     * (a day the system picked that never reached them is skipped).
     */
    private void sendHeldDecisions(WeeklySchedule schedule) {
        for (DayOffRequest r : dayOffRepository.findUnsentDecisions(schedule.getArea().getId(), schedule.getWeekStart(),
                schedule.getWeekEnd())) {
            r.setDecisionUnsent(false);
            boolean asked = !r.isReserved();
            if (r.getStatus() == DayOffStatus.APPROVED && asked) {
                tellDecision(r, true, r.getReviewNote());
            } else if (r.getStatus() == DayOffStatus.REJECTED && (asked || r.isRegular())) {
                tellDecision(r, false, r.getDecisionChangeReason() != null ? r.getDecisionChangeReason() : r.getReviewNote());
            }
        }
    }

    /**
     * After a published week changed without being republished (e.g. an approved day off): tells the people whose
     * days changed. {@code skipEmployeeId} hears about it another way (their day-off decision) and is skipped.
     */
    public void publishedWeekChanged(WeeklySchedule schedule, Long skipEmployeeId) {
        byEmployee(schedule).forEach((employee, days) -> {
            if (!employee.getId().equals(skipEmployeeId)) {
                queueChanges(schedule, employee, days);
            }
        });
        snapshot(schedule);
    }

    /** Tells the person their day-off request was approved or rejected (once that week is published). */
    public void dayOffDecided(DayOffRequest request, boolean approved, String note) {
        if (heldUntilPublished(request)) {
            return;
        }
        tellDecision(request, approved, note);
    }

    private void tellDecision(DayOffRequest request, boolean approved, String note) {
        Employee e = request.getEmployee();
        String when = day(request.getOffDate(), true);
        String result = approved ? "approved" : "not approved";
        String extra;
        if (note != null && !note.isBlank()) {
            extra = "Note from your manager: " + note.trim();
        } else {
            extra = approved ? "Enjoy your day off." : "Ask your manager if you have questions.";
        }
        queue(e, NotificationKind.DAY_OFF_DECISION, List.of(e.getFirstName(), when, result, extra),
                "Your day off on " + when + " was " + result,
                "Hi " + e.getFirstName() + ",\n\nYour day-off request for " + when + " was " + result + ".\n\n" + extra);
    }

    /** Tells the person a decision already made on their day off was changed, and why. */
    public void dayOffDecisionChanged(DayOffRequest request, boolean nowApproved, String reason) {
        if (heldUntilPublished(request)) {
            return;
        }
        Employee e = request.getEmployee();
        String when = day(request.getOffDate(), true);
        String result = nowApproved ? "changed to approved" : "changed to not approved";
        String extra = "Reason: " + reason.trim() + (nowApproved ? " Enjoy your day off."
                : " You're scheduled to work that day; check your schedule.");
        queue(e, NotificationKind.DAY_OFF_DECISION, List.of(e.getFirstName(), when, result, extra),
                "Update: your day off on " + when + " was " + result,
                "Hi " + e.getFirstName() + ",\n\nThe decision on your day-off request for " + when + " was " + result
                        + ".\n\n" + extra);
    }

    /**
     * A manager changed the schedule so the person now works a day they had off (asked for, regular, or given by the
     * system). Tells them, with their new day off when the manager gave one, and that they can ask for it again as an
     * emergency.
     */
    public void dayOffTakenBack(DayOffRequest request, LocalDate newDayOff) {
        if (heldUntilPublished(request)) {
            return;
        }
        Employee e = request.getEmployee();
        String when = day(request.getOffDate(), true);
        String result = "changed by your manager";
        // Most important first: a text message is cut to one part.
        String extra = "It's a work day now. Still need it? Send an emergency request in the app."
                + (newDayOff == null ? "" : " New day off: " + day(newDayOff, false) + ".");
        queue(e, NotificationKind.DAY_OFF_DECISION, List.of(e.getFirstName(), when, result, extra),
                "Your day off on " + when + " was changed",
                "Hi " + e.getFirstName() + ",\n\nYour manager changed the schedule: your day off on " + when
                        + " is now a work day.\n\n" + extra);
    }

    /** The opt-in confirmation text, right after someone agrees to texts (only when texting is connected). */
    @org.springframework.transaction.annotation.Transactional
    public void smsOptInConfirmation(Long employeeId) {
        Employee e = employeeRepository.findById(employeeId).orElse(null);
        if (e == null || !smsSettings.isConnected() || e.getPhone() == null || !e.isSmsOptIn()) {
            return;
        }
        Notification sms = base(e, NotificationKind.SMS_OPT_IN, NotificationChannel.SMS);
        sms.setPhone(e.getPhone());
        sms.setTemplate("sms");
        sms.setParamList(List.of());
        sms.setBody(SMS_OPT_IN_TEXT);
        sms.setPreview(SMS_OPT_IN_TEXT);
        repository.save(sms);
    }

    /**
     * The set-password link, by email always (it's needed to sign in, so it ignores the email-updates switch), and
     * by text when texting is connected, there's a phone number, and they agreed to texts or {@code textToo} (the
     * admin confirms they agreed to get this link by text). The Messages page shows it without the link.
     *
     * @return whether a text was queued
     */
    public boolean passwordLink(Employee e, String link, boolean newAccount, String validFor, boolean textToo) {
        String subject = newAccount ? "Set up your AllianceTel account" : "Reset your AllianceTel password";
        String text = newAccount
                ? "Hi " + e.getFirstName() + ",\n\nAn AllianceTel Enterprise account was created for you. You'll sign in with "
                        + (e.getEmail() != null ? "this email: " + e.getEmail() : "this phone number: " + e.getPhone())
                        + "\n\nChoose your password here:\n" + link
                        + "\n\nThe link works once and expires in " + validFor + ". If you didn't expect this, contact your manager."
                : "Hi " + e.getFirstName() + ",\n\nYour AllianceTel password was reset. Choose a new one here:\n" + link
                        + "\n\nThe link works once and expires in " + validFor + ". If you didn't ask for this, tell your manager.";
        String hidden = subject + " — set-password link sent to " + e.getFirstName() + " (hidden here for security).";
        if (e.getEmail() != null) {
            Notification mail = base(e, NotificationKind.ACCOUNT_SETUP, NotificationChannel.EMAIL);
            mail.setEmail(e.getEmail());
            mail.setTemplate("email");
            mail.setParamList(List.of());
            mail.setSubject(subject);
            mail.setBody(cut(text, 4000));
            mail.setPreview(hidden);
            repository.save(mail);
        }
        if (!smsSettings.isConnected() || e.getPhone() == null || !(textToo || e.isSmsOptIn())) {
            return false;
        }
        String intro = newAccount ? "AllianceTel: Hi " + tidy(e.getFirstName()) + ", your account is ready. Set your password: "
                : "AllianceTel: Reset your password: ";
        String body = fitSms(intro + link);
        if (!body.contains(link)) {
            body = fitSms("AllianceTel password link: " + link);
        }
        if (!body.contains(link)) {
            return false; // The app address is too long for one text; the email has the link.
        }
        Notification sms = base(e, NotificationKind.ACCOUNT_SETUP, NotificationChannel.SMS);
        sms.setPhone(e.getPhone());
        sms.setTemplate("sms");
        sms.setParamList(List.of());
        sms.setBody(body);
        sms.setPreview(hidden);
        repository.save(sms);
        return true;
    }

    /** A message from a manager or admin to everyone active in an area. @return people it was queued for */
    public int announce(Area area, List<Employee> people, String fromName, String message) {
        int n = 0;
        for (Employee e : people) {
            if (e.isActive()) {
                queue(e, NotificationKind.ANNOUNCEMENT, List.of(fromName, area.getName(), message),
                        "Message from " + fromName + " (" + area.getName() + ")",
                        "Hi " + e.getFirstName() + ",\n\n" + message + "\n\n— " + fromName + ", AllianceTel "
                                + area.getName());
                n++;
            }
        }
        return n;
    }

    /**
     * An Operations person's report on one of their tasks, to the people who make their schedule, by every way each
     * of them gets messages (email, WhatsApp, text). Sent as a message from that person for the "Operations" team.
     *
     * @param what  where the task stands, in words: "Not done", "In progress", "Done" or "Note"
     * @param store the store the task is for, or null
     * @param note  what they wrote about it, or null
     * @return people it was queued for
     */
    public int opsReport(Employee from, List<Employee> to, String what, String title, String store, LocalDate date,
            String note) {
        String message = what + ": " + title + (store == null ? "" : " at " + store) + " (" + day(date, false) + ")"
                + (note == null || note.isBlank() ? "" : ". " + note.strip());
        int n = 0;
        for (Employee e : to) {
            if (e.isActive() && !e.getId().equals(from.getId())) {
                queue(e, NotificationKind.ANNOUNCEMENT, List.of(from.getFullName(), "Operations", message),
                        "Operations update from " + from.getFullName(),
                        "Hi " + e.getFirstName() + ",\n\n" + message + "\n\n— " + from.getFullName()
                                + ", AllianceTel Operations\n\nSee the team's week: " + settings.link("/operations"));
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------------------------------------------------

    private void queueWeek(WeeklySchedule schedule, Employee employee, List<ScheduleEntry> days) {
        List<String> parts = days.stream().map(d -> day(d.getWorkDate(), false) + " " + label(d)).toList();
        String week = weekLabel(schedule);
        queue(employee, NotificationKind.WEEK_PUBLISHED, List.of(employee.getFirstName(), week,
                String.join(" · ", parts), link(schedule)),
                "Your schedule for " + week,
                "Hi " + employee.getFirstName() + ",\n\nYour AllianceTel schedule for " + week + " is posted:\n\n"
                        + bullets(parts) + "\n\nSee it anytime: " + link(schedule));
    }

    private void queueChanges(WeeklySchedule schedule, Employee employee, List<ScheduleEntry> days) {
        if (days.stream().allMatch(d -> d.getPublishedLabel() == null)) {
            // Published before messages existed: nothing to compare with, so start tracking from now on quietly
            // rather than sending the whole week as "changed".
            return;
        }
        List<String> changes = new ArrayList<>();
        for (ScheduleEntry d : days) {
            String now = label(d);
            String before = d.getPublishedLabel();
            if (before == null) {
                changes.add(day(d.getWorkDate(), false) + " " + now);
            } else if (!before.equals(now)) {
                changes.add(day(d.getWorkDate(), false) + " now " + now + " (was " + before + ")");
            }
        }
        if (!changes.isEmpty()) {
            String week = weekLabel(schedule);
            queue(employee, NotificationKind.WEEK_CHANGED, List.of(employee.getFirstName(), week,
                    String.join(" · ", changes), link(schedule)),
                    "Your schedule for " + week + " changed",
                    "Hi " + employee.getFirstName() + ",\n\nThese days in your schedule for " + week + " changed:\n\n"
                            + bullets(changes) + "\n\nSee your full week: " + link(schedule));
        }
    }

    /** Remembers how each day reads now, to compare against next time. */
    private static void snapshot(WeeklySchedule schedule) {
        schedule.getEntries().forEach(e -> e.setPublishedLabel(label(e)));
    }

    /**
     * Queues the message on each channel: email (on by default; people can turn it off), and WhatsApp and text
     * messages (each only once it's connected, so the Messages page isn't full of messages that could never be sent).
     */
    private void queue(Employee e, NotificationKind kind, List<String> rawParams, String subject, String text) {
        if (!e.isActive()) {
            return;
        }
        List<String> params = rawParams.stream().map(ScheduleNotifier::tidy).toList();
        String waText = cut(fill(TEMPLATE_TEXT.get(kind), params), 1500);
        if (e.getEmail() != null) {
            Notification mail = base(e, kind, NotificationChannel.EMAIL);
            mail.setEmail(e.getEmail());
            mail.setTemplate("email");
            mail.setParamList(List.of());
            mail.setSubject(cut(tidy(subject), 200));
            mail.setBody(cut(text, 4000));
            mail.setPreview(cut(subject + " — " + text.replaceAll("\\s+", " ").trim(), 1500));
            if (!e.isEmailOptIn()) {
                mail.setStatus(NotificationStatus.NOT_SENT);
                mail.setError(EMAIL_OFF);
            }
            repository.save(mail);
        }
        if (settings.isConnected()) {
            Notification wa = base(e, kind, NotificationChannel.WHATSAPP);
            wa.setPhone(e.getPhone());
            wa.setTemplate(settings.template(kind));
            wa.setParamList(params);
            wa.setPreview(waText);
            if (e.getPhone() == null) {
                wa.setStatus(NotificationStatus.NOT_SENT);
                wa.setError(NO_PHONE);
            } else if (!e.isWhatsappOptIn()) {
                wa.setStatus(NotificationStatus.NOT_SENT);
                wa.setError(NO_CONSENT);
            }
            repository.save(wa);
        }
        if (smsSettings.isConnected()) {
            Notification sms = base(e, kind, NotificationChannel.SMS);
            sms.setPhone(e.getPhone());
            sms.setTemplate("sms");
            sms.setParamList(List.of());
            sms.setBody(smsShort(kind, params));
            sms.setPreview(sms.getBody());
            if (e.getPhone() == null) {
                sms.setStatus(NotificationStatus.NOT_SENT);
                sms.setError(NO_PHONE);
            } else if (!e.isSmsOptIn()) {
                sms.setStatus(NotificationStatus.NOT_SENT);
                sms.setError(NO_SMS_CONSENT);
            }
            repository.save(sms);
        }
    }

    /**
     * The short text-message version, one SMS part (160 characters) including the opt-out line: just what changed
     * and the link; the full details are in the app, the email and WhatsApp.
     */
    static String smsShort(NotificationKind kind, List<String> p) {
        String body = switch (kind) {
            case WEEK_PUBLISHED -> "AllianceTel: Hi " + p.get(0) + ", your " + p.get(1) + " schedule is posted. " + smsLink(p.get(3));
            case WEEK_CHANGED -> "AllianceTel: Hi " + p.get(0) + ", your " + p.get(1) + " schedule changed. " + smsLink(p.get(3));
            case DAY_OFF_DECISION -> "AllianceTel: Hi " + p.get(0) + ", your day off " + p.get(1) + " was " + p.get(2)
                    + ". " + p.get(3);
            case ANNOUNCEMENT -> "AllianceTel " + p.get(1) + " (" + p.get(0) + "): " + p.get(2);
            case SMS_OPT_IN -> SMS_OPT_IN_TEXT;
            case BIRTHDAY_REMINDER -> "AllianceTel: team birthdays coming up. See the dashboard for details.";
            case ACCOUNT_SETUP -> "AllianceTel: check your email to set your password.";
        };
        return fitSms(body);
    }

    private static String smsLink(String link) {
        return link.startsWith("http") ? link : "See it in the AllianceTel app.";
    }

    /**
     * Plain characters only (one dash or bullet outside the basic SMS alphabet makes each part hold 70 characters
     * instead of 160), cut to one part with the opt-out line at the end.
     */
    static String fitSms(String text) {
        String plain = text.replace('\u2013', '-').replace('\u2014', '-').replace("\u00b7", ",")
                .replace("\u2022", "-").replace('\u2018', '\'').replace('\u2019', '\'').replace('\u201c', '"')
                .replace('\u201d', '"').replace("\u2026", "...").replaceAll("\\s+", " ")
                .replaceAll("[^\\x20-\\x7E]", "").trim();
        int room = SMS_MAX - SMS_STOP.length();
        if (plain.length() > room) {
            plain = plain.substring(0, room - 3).trim() + "...";
        }
        return plain + SMS_STOP;
    }

    private static Notification base(Employee e, NotificationKind kind, NotificationChannel channel) {
        Notification n = new Notification();
        n.setEmployee(e);
        n.setAreaId(e.getArea() == null ? null : e.getArea().getId());
        n.setKind(kind);
        n.setChannel(channel);
        return n;
    }

    private static String bullets(List<String> lines) {
        return String.join("\n", lines.stream().map(l -> "• " + l).toList());
    }

    private static Map<Employee, List<ScheduleEntry>> byEmployee(WeeklySchedule schedule) {
        Map<Employee, List<ScheduleEntry>> result = new LinkedHashMap<>();
        schedule.getEntries().stream()
                .sorted(Comparator.comparing((ScheduleEntry e) -> e.getEmployee().getId()).thenComparing(ScheduleEntry::getWorkDate))
                .forEach(e -> result.computeIfAbsent(e.getEmployee(), k -> new ArrayList<>()).add(e));
        return result;
    }

    /** "Oceanside 10am–8pm", "Work" (no store), or "Off". */
    public static String label(ScheduleEntry e) {
        if (e.getType() != DayType.WORK) {
            return "Off";
        }
        Store store = e.getStore();
        if (store == null) {
            return "Work";
        }
        StoreDayHours h = store.hoursOn(e.getWorkDate());
        if (h.isClosed() || h.getOpensAt() == null) {
            return store.getName();
        }
        return store.getName() + " " + time(h.getOpensAt()) + "–" + time(h.getClosesAt());
    }

    /** 10:00 → "10am", 9:30 → "9:30am", 12:00 → "12pm". */
    static String time(LocalTime t) {
        int h = t.getHour() % 12 == 0 ? 12 : t.getHour() % 12;
        String suffix = t.getHour() < 12 ? "am" : "pm";
        return t.getMinute() == 0 ? h + suffix : h + ":" + String.format("%02d", t.getMinute()) + suffix;
    }

    /** "Mon 11/2", or with long = true "Wednesday, Nov 4". */
    static String day(LocalDate d, boolean full) {
        if (full) {
            return d.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.US) + ", "
                    + d.getMonth().getDisplayName(TextStyle.SHORT, Locale.US) + " " + d.getDayOfMonth();
        }
        return d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.US) + " " + d.getMonthValue() + "/" + d.getDayOfMonth();
    }

    private static String weekLabel(WeeklySchedule s) {
        LocalDate a = s.getWeekStart();
        LocalDate b = s.getWeekEnd();
        return a.getMonth().getDisplayName(TextStyle.SHORT, Locale.US) + " " + a.getDayOfMonth() + "–"
                + (a.getMonth() == b.getMonth() ? "" : b.getMonth().getDisplayName(TextStyle.SHORT, Locale.US) + " ")
                + b.getDayOfMonth();
    }

    private String link(WeeklySchedule s) {
        return settings.link("/schedules?week=" + s.getWeekStart());
    }

    /** WhatsApp template values can't have line breaks, tabs or long runs of spaces, or be empty. */
    static String tidy(String value) {
        String v = Objects.requireNonNullElse(value, "").replaceAll("[\\p{Cntrl}]", " ").replaceAll(" {2,}", " ").trim();
        return v.isEmpty() ? "-" : cut(v, 900);
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    static String fill(String template, List<String> params) {
        String out = template;
        for (int i = 0; i < params.size(); i++) {
            out = out.replace("{{" + (i + 1) + "}}", params.get(i));
        }
        return out;
    }
}
