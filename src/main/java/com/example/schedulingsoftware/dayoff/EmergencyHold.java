package com.example.schedulingsoftware.dayoff;

import java.time.LocalDate;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

/**
 * An emergency puts the person's week on hold: while it waits, none of their days off that week are given by the
 * system. Days the system gave (or would give) go back to waiting, next to the emergency, so a manager or admin
 * approves or rejects each day.
 */
@Component
@RequiredArgsConstructor
public class EmergencyHold {

    public static final String NOTE = "Waiting with the emergency.";

    private final DayOffRequestRepository repository;
    private final com.example.schedulingsoftware.schedule.WeekRequests weekRequests;

    /**
     * At start-up: weeks with an emergency already waiting (sent before this rule) are put on hold the same way, so
     * their system-given days wait for a manager too. Safe to repeat.
     */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    @Transactional
    public void holdWaitingWeeks() {
        java.util.Set<String> done = new java.util.HashSet<>();
        int n = 0;
        for (DayOffRequest e : repository.findByEmergencyTrueAndStatusAndOffDateGreaterThanEqual(DayOffStatus.PENDING,
                LocalDate.now())) {
            LocalDate week = DayOffService.weekStart(e.getOffDate());
            if (done.add(e.getEmployee().getId() + "|" + week)) {
                n += holdWeek(e.getEmployee().getId(), week);
            }
        }
        if (n > 0) {
            org.slf4j.LoggerFactory.getLogger(EmergencyHold.class).info("Put {} day(s) off on hold next to emergencies", n);
        }
    }

    /** Whether they have an emergency still waiting in the week of that date. */
    public boolean emergencyWaiting(Long employeeId, LocalDate anyDayInWeek) {
        LocalDate week = DayOffService.weekStart(anyDayInWeek);
        return repository.existsByEmployeeIdAndEmergencyTrueAndStatusAndOffDateBetween(employeeId,
                DayOffStatus.PENDING, week, week.plusDays(6));
    }

    /** Puts one day back to waiting for a manager (nobody has decided it). */
    public void hold(DayOffRequest r) {
        r.setStatus(DayOffStatus.PENDING);
        r.setHeldForEmergency(true);
        r.setReviewedBy(null);
        r.setReviewedAt(null);
        r.setReviewNote(NOTE);
    }

    /**
     * Someone who asked for their own day off doesn't also keep a day the system picked for them: while their week
     * waits with an emergency, days the system holds for them beyond their usual number (1 for a 6-day worker, 2
     * for a 5-day worker) are removed, so the manager only sees the days the person asked for. Days the system
     * picked go first, then regular days; only days still waiting (none that were already given).
     *
     * @return how many days were removed
     */
    @Transactional
    public int dropSystemDaysOfAskers(Long employeeId, LocalDate anyDayInWeek) {
        LocalDate week = DayOffService.weekStart(anyDayInWeek);
        java.util.List<DayOffRequest> all = repository.findByEmployeeIdAndOffDateBetween(employeeId, week,
                week.plusDays(6));
        long asked = all.stream()
                .filter(r -> !r.isEmergency() && !r.isReserved() && r.getStatus() != DayOffStatus.REJECTED)
                .count();
        if (asked == 0) {
            return 0;
        }
        java.util.List<DayOffRequest> held = all.stream()
                .filter(r -> !r.isEmergency() && r.isReserved() && r.getStatus() != DayOffStatus.REJECTED)
                .toList();
        int usual = weekRequests.usualDaysOff(all.get(0).getEmployee(), week);
        long extra = asked + held.size() - usual;
        int n = 0;
        for (DayOffRequest r : held.stream()
                .filter(x -> x.getStatus() == DayOffStatus.PENDING)
                .sorted(java.util.Comparator.comparing(DayOffRequest::isRegular))
                .toList()) {
            if (extra <= 0) {
                break;
            }
            repository.delete(r);
            extra--;
            n++;
        }
        repository.flush();
        return n;
    }

    /**
     * A new emergency was just sent for that week: every other day off they have there waits for a manager or admin
     * too, whoever gave it (the system, or a person earlier), so all their days that week are decided together.
     * Only called when the emergency is created, never again later: a day decided after that stays decided.
     *
     * @return how many days were put on hold
     */
    @Transactional
    public int holdWholeWeek(Long employeeId, LocalDate anyDayInWeek) {
        LocalDate week = DayOffService.weekStart(anyDayInWeek);
        int n = 0;
        for (DayOffRequest r : repository.findByEmployeeIdAndOffDateBetween(employeeId, week, week.plusDays(6))) {
            if (r.isEmergency() || r.getStatus() == DayOffStatus.REJECTED
                    || (r.isHeldForEmergency() && r.getStatus() == DayOffStatus.PENDING)) {
                continue;
            }
            hold(r);
            n++;
        }
        repository.flush();
        dropSystemDaysOfAskers(employeeId, week);
        return n;
    }

    /**
     * Their week with an emergency waiting: every day off the system gave by itself (or holds for them) waits for a
     * manager too. Days a manager or admin decided stay as they are.
     *
     * @return how many days were put on hold
     */
    @Transactional
    public int holdWeek(Long employeeId, LocalDate anyDayInWeek) {
        LocalDate week = DayOffService.weekStart(anyDayInWeek);
        int n = 0;
        for (DayOffRequest r : repository.findByEmployeeIdAndOffDateBetween(employeeId, week, week.plusDays(6))) {
            if (r.isEmergency() || r.isHeldForEmergency()) {
                continue;
            }
            boolean bySystem = r.getStatus() == DayOffStatus.APPROVED && DayOffRequest.SYSTEM.equals(r.getReviewedBy())
                    && r.getDecisionChangedAt() == null;
            boolean held = r.getStatus() == DayOffStatus.PENDING && r.isReserved();
            if (bySystem || held) {
                hold(r);
                n++;
            }
        }
        repository.flush();
        dropSystemDaysOfAskers(employeeId, week);
        return n;
    }
}
