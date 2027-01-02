package com.example.schedulingsoftware.timeclock;

import java.math.BigDecimal;
import java.io.IOException;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.auth.AccessPolicy;
import com.example.schedulingsoftware.auth.CurrentUser;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.common.InputRules;
import com.example.schedulingsoftware.common.ResourceNotFoundException;
import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.employee.EmployeeRepository;
import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.live.LiveUpdates;
import com.example.schedulingsoftware.notify.ScheduleNotifier;
import com.example.schedulingsoftware.schedule.BorrowedShift;
import com.example.schedulingsoftware.schedule.BorrowedShiftRepository;
import com.example.schedulingsoftware.schedule.DayType;
import com.example.schedulingsoftware.schedule.ScheduleEntry;
import com.example.schedulingsoftware.schedule.ScheduleEntryRepository;
import com.example.schedulingsoftware.schedule.ScheduleService;
import com.example.schedulingsoftware.schedule.WeeklySchedule;
import com.example.schedulingsoftware.store.Store;
import com.example.schedulingsoftware.store.StoreDayHours;
import com.example.schedulingsoftware.store.StoreRepository;
import com.example.schedulingsoftware.store.StoreService;
import com.example.schedulingsoftware.timeclock.TimeClockDtos.Day;
import com.example.schedulingsoftware.timeclock.TimeClockDtos.Row;

import lombok.extern.slf4j.Slf4j;

/**
 * The time clock. Back office staff (and admins) clock store staff in, watching the store cameras; clocking in is
 * required for everyone on the published schedule, clocking out is optional. Managers see their own area.
 */
@Slf4j
@Service
public class TimeClockService {

    private static final Set<Role> STAFF = EnumSet.of(Role.MANAGER, Role.MARKET_MANAGER, Role.AREA_MANAGER,
            Role.EMPLOYEE);

    private final TimeEntryRepository repository;
    private final CameraEntryRepository cameraEntries;
    private final BorrowedShiftRepository borrowedShifts;
    private final LatePenaltySettingsRepository penaltySettings;
    private final ScheduleEntryRepository shifts;
    private final EmployeeRepository employees;
    private final StoreRepository stores;
    private final AccessPolicy accessPolicy;
    private final ScheduleService scheduleService;
    private final StoreService storeService;
    private final ScheduleNotifier notifier;
    private final LiveUpdates liveUpdates;
    private final ZoneId zone;
    private final int graceMinutes;

    public TimeClockService(TimeEntryRepository repository, CameraEntryRepository cameraEntries,
            BorrowedShiftRepository borrowedShifts,
            LatePenaltySettingsRepository penaltySettings,
            ScheduleEntryRepository shifts,
            EmployeeRepository employees, StoreRepository stores, AccessPolicy accessPolicy,
            ScheduleService scheduleService, StoreService storeService, ScheduleNotifier notifier,
            LiveUpdates liveUpdates,
            @Value("${alliancetel.scheduling.zone:America/Los_Angeles}") String zone,
            @Value("${alliancetel.time-clock.grace-minutes:10}") int graceMinutes) {
        this.repository = repository;
        this.cameraEntries = cameraEntries;
        this.borrowedShifts = borrowedShifts;
        this.penaltySettings = penaltySettings;
        this.shifts = shifts;
        this.employees = employees;
        this.stores = stores;
        this.accessPolicy = accessPolicy;
        this.scheduleService = scheduleService;
        this.storeService = storeService;
        this.notifier = notifier;
        this.liveUpdates = liveUpdates;
        this.zone = ZoneId.of(zone);
        this.graceMinutes = graceMinutes;
    }

    /**
     * The day's sheet: everyone on the published schedule (by store), the people taken off it that day, and everyone
     * else who could be clocked in or sent to cover. Future days can be looked at (to change who works); only today
     * and earlier can be clocked in.
     */
    @Transactional(readOnly = true)
    public Day day(Long requestedAreaId, LocalDate requestedDate) {
        Long areaId = accessPolicy.restrictToArea(requestedAreaId);
        LocalDate today = LocalDate.now(zone);
        LocalDate date = requestedDate != null ? requestedDate : today;
        LocalTime now = LocalTime.now(zone).truncatedTo(ChronoUnit.MINUTES);
        LatePenaltySettings rule = rule();
        Map<Long, TimeEntry> byEmployee = new HashMap<>();
        // What the camera team saw that day (all areas: someone covering here may belong to another area).
        Map<Long, CameraEntry> cameraOf = new HashMap<>();
        cameraEntries.findForArea(null, date, date).forEach(c -> cameraOf.put(c.getEmployee().getId(), c));
        repository.findForArea(areaId, date, date).forEach(t -> byEmployee.put(t.getEmployee().getId(), t));
        // Everyone's day on the published schedules (work or off), to know who works where and what changed.
        Map<Long, ScheduleEntry> dayOf = new HashMap<>();
        for (ScheduleEntry s : shifts.findPublishedOn(areaId, date)) {
            // "All areas" leaves out areas that are turned off (not ready for scheduling yet).
            if (areaId == null && !s.getSchedule().getArea().isActive()) {
                continue;
            }
            dayOf.putIfAbsent(s.getEmployee().getId(), s);
        }

        // People brought into another area for the day: they count at the store they cover, not at home.
        Map<Long, BorrowedShift> awayTo = new HashMap<>();
        borrowedShifts.findByWorkDateBetween(date, date).forEach(b -> awayTo.put(b.getEmployee().getId(), b));

        List<Row> rows = new ArrayList<>();
        List<Row> out = new ArrayList<>();
        Set<Long> placed = new HashSet<>();
        for (BorrowedShift b : awayTo.values()) {
            Employee e = b.getEmployee();
            Store at = b.getStore();
            boolean inView = areaId == null ? at.getArea() == null || at.getArea().isActive()
                    : at.getArea() != null && areaId.equals(at.getArea().getId());
            if (inView && e.isActive()) {
                rows.add(row(e, at, true, byEmployee.get(e.getId()), date, today, now, null, rule,
                        cameraOf.get(e.getId())));
            }
            placed.add(e.getId());
        }
        for (ScheduleEntry shift : dayOf.values()) {
            Employee e = shift.getEmployee();
            if (!e.isActive() || !e.isStoreStaff() || awayTo.containsKey(e.getId())) {
                continue;
            }
            if (shift.getType() == DayType.WORK) {
                rows.add(row(e, shift.getStore(), true, byEmployee.get(e.getId()), date, today, now, shift, rule,
                        cameraOf.get(e.getId())));
                placed.add(e.getId());
            } else if (shift.getDayNote() != null) {
                // Taken off the day (sick, no show...): listed apart, with the reason.
                TimeEntry t = byEmployee.get(e.getId());
                out.add(row(e, t != null ? t.getStore() : null, false, t, date, today, now, shift, rule,
                        cameraOf.get(e.getId())));
                placed.add(e.getId());
            }
        }
        rows.sort(Comparator.comparing((Row r) -> r.storeName() == null ? "~" : r.storeName())
                .thenComparing(TimeClockService::roleOrder).thenComparing(Row::name));
        out.sort(Comparator.comparing(Row::name));

        List<Row> others = new ArrayList<>();
        List<Employee> staff = areaId == null
                ? employees.findAll().stream().filter(Employee::isActive).filter(Employee::worksShifts)
                        .filter(e -> e.getArea() != null && e.getArea().isActive()).toList()
                : employees.findByAreaIdAndActiveTrueAndRoleInOrderByLastNameAscFirstNameAsc(areaId, STAFF).stream()
                        .filter(Employee::worksShifts).toList();
        for (Employee e : staff) {
            if (!placed.contains(e.getId())) {
                TimeEntry t = byEmployee.get(e.getId());
                others.add(row(e, t != null ? t.getStore() : e.getHomeStore(), false, t, date, today, now,
                        dayOf.get(e.getId()), rule, cameraOf.get(e.getId())));
            }
        }
        // Unscheduled people who were clocked in come first.
        others.sort(Comparator.comparing((Row r) -> r.clockIn() == null).thenComparing(Row::name));

        int clockedIn = (int) rows.stream().filter(r -> r.clockIn() != null).count();
        int missing = (int) rows.stream().filter(Row::missing).count();
        int late = (int) rows.stream().filter(r -> r.minutesLate() > 0).count();
        int pending = (int) dayOf.values().stream().filter(TimeClockService::unsent).count();
        boolean changeable = !date.isBefore(today) && !dayOf.isEmpty();
        BigDecimal totalPenalty = java.util.stream.Stream.concat(rows.stream(), others.stream())
                .filter(r -> r.penalty() != null && !r.penaltyWaived()).map(Row::penalty)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Day(date, date.equals(today), rows.size(), clockedIn, missing, late, canEdit(),
                rule.getGraceMinutes(), rows, others, canChange(), changeable, pending, out,
                storeDays(areaId, date, rows), toRule(rule), accessPolicy.current().isAdmin(), totalPenalty);
    }

    /** Managers first, then the team, trainees last (as on the schedule). */
    private static int roleOrder(Row r) {
        if ("MANAGER".equals(r.role()) || "MARKET_MANAGER".equals(r.role())) {
            return 0;
        }
        return r.trainee() ? 2 : 1;
    }

    /** The day changed since the week was last sent to the team. */
    private static boolean unsent(ScheduleEntry e) {
        return e.getPublishedLabel() != null && !e.getPublishedLabel().equals(ScheduleNotifier.label(e));
    }

    private List<TimeClockDtos.StoreDay> storeDays(Long areaId, LocalDate date, List<Row> rows) {
        List<Store> list = areaId == null ? stores.findAll() : stores.findByAreaIdOrderByNameAsc(areaId);
        Map<Long, Long> working = new HashMap<>();
        rows.forEach(r -> {
            if (r.storeId() != null) {
                working.merge(r.storeId(), 1L, Long::sum);
            }
        });
        return list.stream().filter(Store::isActive)
                .filter(st -> areaId != null || st.getArea() == null || st.getArea().isActive())
                .sorted(Comparator.comparing(Store::getName))
                .map(st -> {
                    StoreDayHours h = st.hoursOn(date);
                    boolean open = st.isOpenOn(date);
                    return new TimeClockDtos.StoreDay(st.getId(), st.getName(), st.getDisplayColor(),
                            st.getArea() == null ? null : st.getArea().getId(),
                            st.getArea() == null ? null : st.getArea().getName(), st.getAddress(), open,
                            open && h != null ? h.getOpensAt() : null, open && h != null ? h.getClosesAt() : null,
                            working.getOrDefault(st.getId(), 0L).intValue(), open ? st.minStaffOn(date) : 0);
                })
                .toList();
    }

    private Row row(Employee e, Store store, boolean scheduled, TimeEntry t, LocalDate date, LocalDate today,
            LocalTime now) {
        return row(e, store, scheduled, t, date, today, now, null);
    }

    private Row row(Employee e, Store store, boolean scheduled, TimeEntry t, LocalDate date, LocalDate today,
            LocalTime now, ScheduleEntry day) {
        return row(e, store, scheduled, t, date, today, now, day, rule());
    }

    private Row row(Employee e, Store store, boolean scheduled, TimeEntry t, LocalDate date, LocalDate today,
            LocalTime now, ScheduleEntry day, LatePenaltySettings rule) {
        return row(e, store, scheduled, t, date, today, now, day, rule,
                cameraEntries.findByEmployeeIdAndWorkDate(e.getId(), date).orElse(null));
    }

    /**
     * @param t      their own clock-in in the stores' system (by NTID), if any
     * @param camera what the camera team saw, if anything: kept apart, and where the late penalty comes from
     */
    private Row row(Employee e, Store store, boolean scheduled, TimeEntry t, LocalDate date, LocalDate today,
            LocalTime now, ScheduleEntry day, LatePenaltySettings rule, CameraEntry camera) {
        Store where = t != null && t.getStore() != null ? t.getStore() : store;
        LocalTime opens = opensAt(where, date);
        int grace = rule.getGraceMinutes();
        // Kept from clock-in when it was; older entries are worked out from the times.
        int late = t == null ? 0
                : t.getLateMinutes() != null ? t.getLateMinutes() : minutesLate(opens, t.getClockIn(), grace);
        boolean missing = scheduled && t == null && (date.isBefore(today)
                || (date.equals(today) && (opens == null || now.isAfter(opens.plusMinutes(grace)))));
        Double hours = t != null && t.getClockOut() != null
                ? Math.round(Duration.between(t.getClockIn(), t.getClockOut()).toMinutes() / 6.0) / 10.0
                : null;
        return new Row(e.getId(), e.getFullName(), e.getEmployeeCode(),
                e.getArea() == null ? null : e.getArea().getName(),
                where == null ? null : where.getId(), where == null ? null : where.getName(),
                where == null ? null : where.getDisplayColor(), scheduled, opens,
                t == null ? null : t.getId(), t == null ? null : t.getClockIn(), t == null ? null : t.getClockOut(),
                t == null ? null : t.getClockedInBy(), t == null ? null : t.getClockedOutBy(),
                t == null ? null : t.getNote(), late, missing, hours,
                e.getRole() == null ? null : e.getRole().name(), e.isTrainee(),
                e.getArea() == null ? null : e.getArea().getId(),
                e.getHomeStore() == null ? null : e.getHomeStore().getId(),
                day == null ? null : day.getDayNote(), day != null && unsent(day),
                camera == null ? null : camera.getPenalty(), camera != null && camera.isPenaltyWaived(),
                camera == null ? null : camera.getPenaltyNote(),
                camera == null ? null : camera.getId(), camera == null ? null : camera.getClockIn(),
                camera == null ? null : camera.getClockOut(),
                camera == null || camera.getLateMinutes() == null ? 0 : camera.getLateMinutes(),
                camera == null ? null : camera.getUniformOk(), uniformMissing(camera));
    }

    // ---------- Late minutes and the penalty ----------

    /** The rule in force. Until an admin sets one: nothing charged, with the configured grace period. */
    private LatePenaltySettings rule() {
        return penaltySettings.findById(LatePenaltySettings.ID).orElseGet(() -> {
            LatePenaltySettings s = new LatePenaltySettings();
            s.setGraceMinutes(graceMinutes);
            return s;
        });
    }

    private static TimeClockDtos.PenaltyRule toRule(LatePenaltySettings s) {
        return new TimeClockDtos.PenaltyRule(s.isEnabled(), s.getRatePerMinute(), s.getGraceMinutes(),
                s.getMaxPerDay(), s.isManagersExempt(), s.isTraineesExempt(), s.getUpdatedBy(), s.getUpdatedAt());
    }

    /**
     * Minutes late: on time up to the grace period after the store opens; past it, every minute since opening counts
     * (grace 10, in at 10:14 when the store opens at 10: 14 minutes).
     */
    static int minutesLate(LocalTime opens, LocalTime clockIn, int grace) {
        if (opens == null || clockIn == null || !clockIn.isAfter(opens.plusMinutes(grace))) {
            return 0;
        }
        return (int) Duration.between(opens, clockIn).toMinutes();
    }

    /** What that many minutes late cost by the rule; null when nothing is charged. */
    static BigDecimal penaltyFor(int minutesLate, LatePenaltySettings rule) {
        if (minutesLate <= 0 || !rule.isEnabled() || rule.getRatePerMinute() == null
                || rule.getRatePerMinute().signum() <= 0) {
            return null;
        }
        BigDecimal amount = rule.getRatePerMinute().multiply(BigDecimal.valueOf(minutesLate));
        if (rule.getMaxPerDay() != null && amount.compareTo(rule.getMaxPerDay()) > 0) {
            amount = rule.getMaxPerDay();
        }
        return amount.setScale(2, RoundingMode.HALF_UP);
    }

    private static boolean exempt(Employee e, LatePenaltySettings rule) {
        boolean manager = e.getRole() == Role.MANAGER || e.getRole() == Role.MARKET_MANAGER;
        return (rule.isManagersExempt() && manager) || (rule.isTraineesExempt() && e.isTrainee());
    }

    /**
     * Works out how late the person's own clock-in (by NTID) was and keeps it on the entry, to show. It is never
     * charged: the late penalty comes from the camera time only (see {@link #settleCamera}).
     */
    private void settleLateness(TimeEntry t, boolean scheduled) {
        LatePenaltySettings rule = rule();
        t.setLateMinutes(minutesLate(opensAt(t.getStore(), t.getWorkDate()), t.getClockIn(), rule.getGraceMinutes()));
        t.setPenalty(null);
        t.setPenaltyWaived(false);
        t.setPenaltyWaivedBy(null);
        t.setPenaltyNote(null);
    }

    /**
     * Works out how late the camera showed someone coming in and what it costs by the rule in force now, and keeps
     * both on the camera entry. Only people on the published schedule that day are charged (someone who came in
     * extra isn't late).
     */
    private void settleCamera(CameraEntry c, boolean scheduled) {
        LatePenaltySettings rule = rule();
        int late = minutesLate(opensAt(c.getStore(), c.getWorkDate()), c.getClockIn(), rule.getGraceMinutes());
        c.setLateMinutes(late);
        c.setPenalty(scheduled && !exempt(c.getEmployee(), rule) ? penaltyFor(late, rule) : null);
        if (c.getPenalty() == null) {
            c.setPenaltyWaived(false);
            c.setPenaltyWaivedBy(null);
            c.setPenaltyNote(null);
        }
    }

    @Transactional(readOnly = true)
    public TimeClockDtos.PenaltyRule penaltyRule() {
        return toRule(rule());
    }

    /** Admins set the rule. It applies to clock-ins from now on; what was charged before stays as it was. */
    @Transactional
    public TimeClockDtos.PenaltyRule savePenaltyRule(TimeClockDtos.PenaltyRuleRequest request) {
        CurrentUser user = requireAdmin("Only admins set the late penalty.");
        LatePenaltySettings s = rule();
        s.setEnabled(request.enabled());
        s.setRatePerMinute(request.ratePerMinute().setScale(2, RoundingMode.HALF_UP));
        s.setGraceMinutes(request.graceMinutes());
        s.setMaxPerDay(request.maxPerDay() == null || request.maxPerDay().signum() <= 0 ? null
                : request.maxPerDay().setScale(2, RoundingMode.HALF_UP));
        s.setManagersExempt(request.managersExempt());
        s.setTraineesExempt(request.traineesExempt());
        s.setUpdatedBy(user.fullName());
        s.setUpdatedAt(Instant.now());
        log.info("{} set the late penalty: {} per minute after {} minutes, on={}", user.email(),
                s.getRatePerMinute(), s.getGraceMinutes(), s.isEnabled());
        return toRule(penaltySettings.save(s));
    }

    /** Admins excuse one late penalty (it stays on record, not counted), or charge it again. */
    @Transactional
    public Row waivePenalty(Long entryId, TimeClockDtos.WaiveRequest request) {
        CurrentUser user = requireAdmin("Only admins excuse a late penalty.");
        // The penalty is on the camera entry (the id is the camera entry's).
        CameraEntry c = camera(entryId);
        if (c.getPenalty() == null) {
            throw new BusinessRuleException("There is no late penalty on this day.");
        }
        c.setPenaltyWaived(request.waived());
        c.setPenaltyWaivedBy(request.waived() ? user.fullName() : null);
        c.setPenaltyNote(request.waived() ? InputRules.clean(request.note()) : null);
        return rowOf(c.getEmployee(), c.getWorkDate());
    }

    /**
     * One person's late days and penalties in a month: their own for anyone ({@code employeeId} null), someone
     * else's for admins and the managers of that person's area.
     */
    @Transactional(readOnly = true)
    public TimeClockDtos.Lateness lateness(Long employeeId, String month) {
        CurrentUser user = accessPolicy.current();
        Long id = employeeId == null ? user.id() : employeeId;
        Employee e = employees.findById(id).orElseThrow(() -> new ResourceNotFoundException("Employee", id));
        // Payroll is for admins: everyone else sees their own late days only.
        if (!id.equals(user.id()) && !user.isAdmin()) {
            throw new AccessDeniedException("You can only see your own late days.");
        }
        YearMonth ym = monthOf(month);
        LatePenaltySettings rule = rule();
        List<TimeClockDtos.LateDay> days = new ArrayList<>();
        int minutes = 0;
        BigDecimal total = BigDecimal.ZERO;
        for (CameraEntry t : cameraEntries.findByEmployeeIdAndWorkDateBetweenOrderByWorkDateAsc(id, ym.atDay(1),
                ym.atEndOfMonth())) {
            LocalTime opens = opensAt(t.getStore(), t.getWorkDate());
            int late = lateOf(t, opens, rule);
            if (late <= 0) {
                continue;
            }
            minutes += late;
            if (t.getPenalty() != null && !t.isPenaltyWaived()) {
                total = total.add(t.getPenalty());
            }
            days.add(new TimeClockDtos.LateDay(t.getWorkDate(), t.getStore() == null ? null : t.getStore().getName(),
                    opens, t.getClockIn(), late, t.getPenalty(), t.isPenaltyWaived(), t.getPenaltyNote(), t.getId()));
        }
        return new TimeClockDtos.Lateness(id, e.getFullName(), ym.toString(), days.size(), minutes, total, days,
                toRule(rule));
    }

    /** The month's penalties in an area (or every area the viewer may see): a line per person who was late. */
    @Transactional(readOnly = true)
    public List<TimeClockDtos.PenaltyTotal> penalties(Long requestedAreaId, String month) {
        requireAdmin("Only admins see payroll.");
        Long areaId = accessPolicy.restrictToArea(requestedAreaId);
        YearMonth ym = monthOf(month);
        LatePenaltySettings rule = rule();
        Map<Long, TimeClockDtos.PenaltyTotal> byPerson = new LinkedHashMap<>();
        for (CameraEntry t : cameraEntries.findForArea(areaId, ym.atDay(1), ym.atEndOfMonth())) {
            int late = lateOf(t, opensAt(t.getStore(), t.getWorkDate()), rule);
            if (late <= 0) {
                continue;
            }
            Employee e = t.getEmployee();
            BigDecimal charged = t.getPenalty() != null && !t.isPenaltyWaived() ? t.getPenalty() : BigDecimal.ZERO;
            BigDecimal excused = t.getPenalty() != null && t.isPenaltyWaived() ? t.getPenalty() : BigDecimal.ZERO;
            TimeClockDtos.PenaltyTotal p = byPerson.get(e.getId());
            byPerson.put(e.getId(), p == null
                    ? new TimeClockDtos.PenaltyTotal(e.getId(), e.getFullName(), e.getEmployeeCode(),
                            e.getArea() == null ? null : e.getArea().getName(), 1, late, charged, excused)
                    : new TimeClockDtos.PenaltyTotal(p.employeeId(), p.name(), p.employeeCode(), p.areaName(),
                            p.lateDays() + 1, p.minutes() + late, p.total().add(charged), p.waived().add(excused)));
        }
        return byPerson.values().stream()
                .sorted(Comparator.comparing(TimeClockDtos.PenaltyTotal::total).reversed()
                        .thenComparing(TimeClockDtos.PenaltyTotal::name))
                .toList();
    }

    /** Adds up clock-ins for one line of the statistics (a person, an area, a store, a weekday). */
    private static final class Tally {
        private final Long id;
        private final String name;
        private final String sub;
        private int clockIns;
        private int late;
        private int minutes;
        private BigDecimal total = BigDecimal.ZERO;

        Tally(Long id, String name, String sub) {
            this.id = id;
            this.name = name;
            this.sub = sub;
        }

        void add(int lateMinutes, BigDecimal charged) {
            clockIns++;
            if (lateMinutes > 0) {
                late++;
                minutes += lateMinutes;
            }
            total = total.add(charged);
        }

        TimeClockDtos.StatGroup toGroup() {
            return new TimeClockDtos.StatGroup(id, name, sub, clockIns, late, minutes, total);
        }
    }

    private static List<TimeClockDtos.StatGroup> groups(java.util.Collection<Tally> tallies) {
        return tallies.stream().map(Tally::toGroup)
                .sorted(Comparator.comparing(TimeClockDtos.StatGroup::name, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    /**
     * The month's timing in an area (or every area the viewer may see): every clock-in counted as on time or late,
     * in all and by area, store, weekday and person, with the minutes late and the penalties charged.
     */
    @Transactional(readOnly = true)
    public TimeClockDtos.Stats stats(Long requestedAreaId, String month) {
        requireAdmin("Only admins see payroll.");
        Long areaId = accessPolicy.restrictToArea(requestedAreaId);
        YearMonth ym = monthOf(month);
        LatePenaltySettings rule = rule();
        Tally all = new Tally(null, "All", null);
        BigDecimal waived = BigDecimal.ZERO;
        Map<Long, Tally> people = new LinkedHashMap<>();
        Map<Long, Tally> areas = new LinkedHashMap<>();
        Map<Long, Tally> storesSeen = new LinkedHashMap<>();
        List<Tally> weekdays = new ArrayList<>();
        for (java.time.DayOfWeek d : java.time.DayOfWeek.values()) {
            weekdays.add(new Tally((long) d.getValue(),
                    d.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH), null));
        }
        for (CameraEntry t : cameraEntries.findForArea(areaId, ym.atDay(1), ym.atEndOfMonth())) {
            Employee e = t.getEmployee();
            Store store = t.getStore();
            int late = lateOf(t, opensAt(store, t.getWorkDate()), rule);
            boolean charged = t.getPenalty() != null && !t.isPenaltyWaived();
            BigDecimal amount = charged ? t.getPenalty() : BigDecimal.ZERO;
            if (t.getPenalty() != null && t.isPenaltyWaived()) {
                waived = waived.add(t.getPenalty());
            }
            all.add(late, amount);
            people.computeIfAbsent(e.getId(), k -> new Tally(k, e.getFullName(), e.getEmployeeCode())).add(late, amount);
            if (e.getArea() != null) {
                areas.computeIfAbsent(e.getArea().getId(), k -> new Tally(k, e.getArea().getName(), null))
                        .add(late, amount);
            }
            if (store != null) {
                storesSeen.computeIfAbsent(store.getId(), k -> new Tally(k, store.getName(),
                        store.getArea() == null ? null : store.getArea().getName())).add(late, amount);
            }
            weekdays.get(t.getWorkDate().getDayOfWeek().getValue() - 1).add(late, amount);
        }
        return new TimeClockDtos.Stats(ym.toString(), all.clockIns, all.late, all.minutes, all.total, waived,
                groups(areas.values()), groups(storesSeen.values()),
                weekdays.stream().map(Tally::toGroup).toList(), groups(people.values()));
    }

    /** Minutes late by the camera time (kept when it was entered; worked out from the time otherwise). */
    private static int lateOf(CameraEntry t, LocalTime opens, LatePenaltySettings rule) {
        return t.getLateMinutes() != null ? t.getLateMinutes()
                : minutesLate(opens, t.getClockIn(), rule.getGraceMinutes());
    }

    private YearMonth monthOf(String month) {
        if (month == null || month.isBlank()) {
            return YearMonth.now(zone);
        }
        try {
            return YearMonth.parse(month.trim());
        } catch (DateTimeParseException ex) {
            throw new BusinessRuleException("Pick a month, like 2026-12.");
        }
    }

    private CurrentUser requireAdmin(String message) {
        CurrentUser u = accessPolicy.current();
        if (!u.isAdmin()) {
            throw new AccessDeniedException(message);
        }
        return u;
    }

    private static LocalTime opensAt(Store store, LocalDate date) {
        if (store == null) {
            return null;
        }
        StoreDayHours h = store.hoursOn(date);
        return h == null || h.isClosed() ? null : h.getOpensAt();
    }

    /** Clocks someone in (required each work day). Time defaults to now; store to where they're scheduled. */
    @Transactional
    public Row clockIn(TimeClockDtos.ClockInRequest request) {
        CurrentUser user = requireEditor();
        Employee e = employees.findById(request.employeeId())
                .orElseThrow(() -> new ResourceNotFoundException("Employee", request.employeeId()));
        if (!e.isStoreStaff()) {
            throw new BusinessRuleException(e.getFullName() + " isn't store staff who works shifts, so they aren't "
                    + "clocked in.");
        }
        LocalDate today = LocalDate.now(zone);
        LocalDate date = request.date();
        if (date.isAfter(today)) {
            throw new BusinessRuleException("You can't clock someone in for a day that hasn't come yet.");
        }
        LocalTime time = request.time() != null ? request.time().truncatedTo(ChronoUnit.MINUTES) : null;
        if (time == null) {
            if (!date.equals(today)) {
                throw new BusinessRuleException("Enter the time they started on " + date + ".");
            }
            time = LocalTime.now(zone).truncatedTo(ChronoUnit.MINUTES);
        }
        if (date.equals(today) && time.isAfter(LocalTime.now(zone).plusMinutes(1))) {
            throw new BusinessRuleException("The clock-in time can't be in the future.");
        }
        TimeEntry existing = repository.findByEmployeeIdAndWorkDate(e.getId(), date).orElse(null);
        if (existing != null) {
            throw new BusinessRuleException(e.getFirstName() + " was already clocked in at " + existing.getClockIn()
                    + " by " + existing.getClockedInBy() + ". Edit that entry instead.");
        }
        Store store = request.storeId() != null ? stores.findById(request.storeId())
                .orElseThrow(() -> new ResourceNotFoundException("Store", request.storeId())) : scheduledStore(e, date);
        TimeEntry t = new TimeEntry();
        t.setEmployee(e);
        t.setWorkDate(date);
        t.setStore(store);
        t.setClockIn(time);
        t.setClockedInBy(user.fullName());
        t.setNote(InputRules.clean(request.note()));
        settleLateness(t, scheduledStore(e, date) != null);
        repository.save(t);
        log.info("{} clocked in {} at {} on {}", user.email(), e.getEmployeeCode(), time, date);
        return row(e, store, store != null && scheduledStore(e, date) != null, t, date, today,
                LocalTime.now(zone));
    }

    /** The longest "clocked in by" kept on an entry. */
    private static final int BY_LENGTH = 120;

    /**
     * Clocks in everyone found on the stores' time clock sheet, for one day (default today). Only the NTID and the
     * clock-in time are read; the time is kept as written on the sheet. Someone on the sheet twice that day gets
     * their earliest time; lines for another day are skipped. Whoever was already clocked in (by hand or an earlier
     * upload) is left as they were, so the same sheet can be uploaded again. Anyone who isn't on the sheet stays
     * empty, to be clocked in by hand.
     */
    @Transactional
    public TimeClockDtos.ImportResult importSheet(LocalDate requestedDate, byte[] file) {
        CurrentUser user = requireEditor();
        LocalDate date = requestedDate != null ? requestedDate : LocalDate.now(zone);
        if (date.isAfter(LocalDate.now(zone))) {
            throw new BusinessRuleException("You can't clock people in for a day that hasn't come yet.");
        }
        List<TimeSheetParser.Punch> punches = file == null ? List.of()
                : TimeSheetParser.parse(new String(file, StandardCharsets.ISO_8859_1));
        if (punches.isEmpty()) {
            throw new BusinessRuleException("No clock-ins found in that file. Upload the time clock sheet as it "
                    + "was downloaded.");
        }
        // The earliest clock-in that day for each NTID, in the sheet's order.
        Map<String, LocalTime> firstIn = new LinkedHashMap<>();
        int otherDays = 0;
        for (TimeSheetParser.Punch p : punches) {
            if (!p.clockIn().toLocalDate().equals(date)) {
                otherDays++;
                continue;
            }
            LocalTime time = p.clockIn().toLocalTime().truncatedTo(ChronoUnit.MINUTES);
            firstIn.merge(p.ntid(), time, (a, b) -> b.isBefore(a) ? b : a);
        }
        String by = "Sheet · " + user.fullName();
        if (by.length() > BY_LENGTH) {
            by = by.substring(0, BY_LENGTH);
        }
        int imported = 0;
        int alreadyIn = 0;
        List<String> unknown = new ArrayList<>();
        List<String> notStaff = new ArrayList<>();
        for (Map.Entry<String, LocalTime> in : firstIn.entrySet()) {
            Employee e = employees.findFirstByEmployeeCodeIgnoreCase(in.getKey()).orElse(null);
            if (e == null) {
                unknown.add(in.getKey());
                continue;
            }
            if (!e.isStoreStaff()) {
                notStaff.add(e.getEmployeeCode() + " " + e.getFullName());
                continue;
            }
            if (repository.findByEmployeeIdAndWorkDate(e.getId(), date).isPresent()) {
                alreadyIn++;
                continue;
            }
            Store scheduled = scheduledStore(e, date);
            TimeEntry t = new TimeEntry();
            t.setEmployee(e);
            t.setWorkDate(date);
            t.setStore(scheduled != null ? scheduled : e.getHomeStore());
            t.setClockIn(in.getValue());
            t.setClockedInBy(by);
            settleLateness(t, scheduled != null);
            repository.save(t);
            imported++;
        }
        log.info("{} uploaded the time clock sheet for {}: {} on it, {} clocked in, {} already in, {} unknown",
                user.email(), date, firstIn.size(), imported, alreadyIn, unknown.size());
        return new TimeClockDtos.ImportResult(date, firstIn.size(), imported, alreadyIn, otherDays, unknown,
                notStaff);
    }

    // ---------- The camera team's sheet ----------

    /**
     * Reads the camera team's Excel log for one area and one day (default today): only that day's rows, however
     * many months the workbook holds. Each name written on it ("Karla", "Balbhav") is matched to one of the area's
     * people; nothing is saved here. Back office checks the list and confirms it with {@link #cameraConfirm}.
     */
    @Transactional(readOnly = true)
    public TimeClockDtos.CameraPreview cameraPreview(Long areaId, LocalDate requestedDate, byte[] file) {
        requireEditor();
        if (areaId == null) {
            throw new BusinessRuleException("Pick the area this camera sheet is for.");
        }
        LocalDate date = requestedDate != null ? requestedDate : LocalDate.now(zone);
        if (date.isAfter(LocalDate.now(zone))) {
            throw new BusinessRuleException("You can't clock people in for a day that hasn't come yet.");
        }
        List<CameraSheet.StoreRow> sheetRows;
        try {
            sheetRows = CameraSheet.rowsFor(file == null ? new byte[0] : file, date);
        } catch (IOException ex) {
            throw new BusinessRuleException("That file can't be read. Upload the camera team's Excel sheet (.xlsx).");
        }

        // Who a name can be: the area's store staff, and anyone on the area's published schedule that day.
        Map<Long, Employee> pool = new LinkedHashMap<>();
        employees.findByAreaIdAndActiveTrueAndRoleInOrderByLastNameAscFirstNameAsc(areaId, STAFF).stream()
                .filter(Employee::isStoreStaff).forEach(e -> pool.put(e.getId(), e));
        Map<Long, Store> worksAt = new HashMap<>();
        for (ScheduleEntry s : shifts.findPublishedOn(areaId, date)) {
            Employee e = s.getEmployee();
            if (s.getType() == DayType.WORK && s.getStore() != null && e.isStoreStaff()) {
                pool.putIfAbsent(e.getId(), e);
                worksAt.putIfAbsent(e.getId(), s.getStore());
            }
        }
        // Who already has a camera time that day (their own clock-in by NTID is a separate record).
        Map<Long, CameraEntry> entries = new HashMap<>();
        cameraEntries.findForArea(null, date, date).forEach(t -> entries.put(t.getEmployee().getId(), t));

        List<Store> areaStores = stores.findByAreaIdOrderByNameAsc(areaId).stream().filter(Store::isActive).toList();
        List<List<String>> storeNames = new ArrayList<>();
        for (Store st : areaStores) {
            List<String> names = new ArrayList<>();
            names.add(st.getName());
            if (st.getCode() != null && !st.getCode().isBlank()) {
                names.add(st.getCode());
            }
            storeNames.add(names);
        }

        List<TimeClockDtos.CameraLine> lines = new ArrayList<>();
        for (CameraSheet.StoreRow row : sheetRows) {
            int index = NameMatch.store(row.store(), storeNames);
            Store store = index < 0 ? null : areaStores.get(index);
            for (CameraSheet.Seen seen : CameraSheet.people(row.scheduled(), row.openTime())) {
                List<NameMatch.Person> people = new ArrayList<>();
                for (Employee e : pool.values()) {
                    Store at = worksAt.get(e.getId());
                    people.add(new NameMatch.Person(e.getId(), e.getFirstName(), e.getLastName(),
                            store != null && at != null && at.getId().equals(store.getId()), at != null));
                }
                NameMatch.Result match = NameMatch.find(seen.name(), people);
                lines.add(new TimeClockDtos.CameraLine(lines.size() + 1, row.store(),
                        store == null ? null : store.getId(), store == null ? null : store.getName(), seen.name(),
                        seen.time(), seen.sharedTime(), match.sure(), match.candidates()));
            }
        }

        List<TimeClockDtos.CameraPerson> people = pool.values().stream()
                .sorted(Comparator.comparing(Employee::getFullName, String.CASE_INSENSITIVE_ORDER))
                .map(e -> {
                    Store at = worksAt.get(e.getId());
                    CameraEntry t = entries.get(e.getId());
                    return new TimeClockDtos.CameraPerson(e.getId(), e.getFullName(), e.getEmployeeCode(),
                            at == null ? null : at.getName(), at != null, t == null ? null : t.getClockIn(),
                            t == null ? null : t.getClockedInBy());
                })
                .toList();
        String areaName = areaStores.isEmpty() || areaStores.get(0).getArea() == null ? null
                : areaStores.get(0).getArea().getName();
        return new TimeClockDtos.CameraPreview(date, areaId, areaName, sheetRows.size(), lines, people);
    }

    /**
     * Clocks in the people back office confirmed from the camera sheet, at the time the camera team wrote. The
     * camera sheet only fills gaps: whoever is already clocked in that day (from the stores' sheet or by hand) is
     * left as they were. Someone confirmed twice gets their earliest time.
     */
    @Transactional
    public TimeClockDtos.CameraResult cameraConfirm(TimeClockDtos.CameraConfirmRequest request) {
        CurrentUser user = requireEditor();
        LocalDate date = request.date();
        if (date.isAfter(LocalDate.now(zone))) {
            throw new BusinessRuleException("You can't clock people in for a day that hasn't come yet.");
        }
        Map<Long, LocalTime> firstSeen = new LinkedHashMap<>();
        for (TimeClockDtos.CameraEntry entry : request.entries()) {
            firstSeen.merge(entry.employeeId(), entry.time().truncatedTo(ChronoUnit.MINUTES),
                    (a, b) -> b.isBefore(a) ? b : a);
        }
        String by = "Camera sheet · " + user.fullName();
        if (by.length() > BY_LENGTH) {
            by = by.substring(0, BY_LENGTH);
        }
        int saved = 0;
        int alreadyIn = 0;
        for (Map.Entry<Long, LocalTime> seen : firstSeen.entrySet()) {
            Employee e = employees.findById(seen.getKey())
                    .orElseThrow(() -> new ResourceNotFoundException("Employee", seen.getKey()));
            if (!e.isStoreStaff()) {
                throw new BusinessRuleException(e.getFullName() + " isn't store staff who works shifts, so they "
                        + "aren't clocked in.");
            }
            if (cameraEntries.findByEmployeeIdAndWorkDate(e.getId(), date).isPresent()) {
                alreadyIn++;
                continue;
            }
            Store scheduled = scheduledStore(e, date);
            CameraEntry c = new CameraEntry();
            c.setEmployee(e);
            c.setWorkDate(date);
            c.setStore(scheduled != null ? scheduled : e.getHomeStore());
            c.setClockIn(seen.getValue());
            c.setClockedInBy(by);
            settleCamera(c, scheduled != null);
            cameraEntries.save(c);
            saved++;
        }
        log.info("{} clocked in {} from the camera sheet for {} ({} already in)", user.email(), saved, date,
                alreadyIn);
        return new TimeClockDtos.CameraResult(date, saved, alreadyIn);
    }

    /**
     * The camera time of someone's day, entered by back office from the store's cameras: when they came in, and
     * (optional) when they left. Kept apart from their own clock-in by NTID, which it never touches; entering it
     * again corrects it. The late penalty is worked out from this time. Unlike a clock-in it may be ahead of the
     * company's clock: stores in another time zone are entered in their own time.
     */
    @Transactional
    public Row cameraClock(TimeClockDtos.CameraClockRequest request) {
        CurrentUser user = requireEditor();
        LocalDate date = request.date();
        if (date.isAfter(LocalDate.now(zone))) {
            throw new BusinessRuleException("You can't enter camera times for a day that hasn't come yet.");
        }
        Employee e = employees.findById(request.employeeId())
                .orElseThrow(() -> new ResourceNotFoundException("Employee", request.employeeId()));
        if (!e.isStoreStaff()) {
            throw new BusinessRuleException(e.getFullName() + " isn't store staff who works shifts, so they aren't "
                    + "clocked in.");
        }
        LocalTime in = request.clockIn().truncatedTo(ChronoUnit.MINUTES);
        LocalTime out = request.clockOut() == null ? null : request.clockOut().truncatedTo(ChronoUnit.MINUTES);
        if (out != null && !out.isAfter(in)) {
            throw new BusinessRuleException("Clock-out has to be after clock-in.");
        }
        Store scheduled = scheduledStore(e, date);
        CameraEntry c = cameraEntries.findByEmployeeIdAndWorkDate(e.getId(), date).orElseGet(() -> {
            CameraEntry created = new CameraEntry();
            created.setEmployee(e);
            created.setWorkDate(date);
            return created;
        });
        c.setStore(scheduled != null ? scheduled : c.getStore() != null ? c.getStore() : e.getHomeStore());
        c.setClockIn(in);
        c.setClockOut(out);
        c.setClockedInBy(user.fullName());
        settleCamera(c, scheduled != null);
        cameraEntries.save(c);
        log.info("{} entered the camera time of {} on {}: in {}, out {}", user.email(), e.getEmployeeCode(), date,
                in, out);
        return rowOf(e, date);
    }

    /** The parts of the uniform back office can mark as missing, in the order they are shown. */
    static final List<String> UNIFORM = List.of("SHIRT", "JACKET", "PANT", "SHOES", "NAME_TAG");

    private static List<String> uniformMissing(CameraEntry camera) {
        return camera == null || camera.getUniformMissing() == null || camera.getUniformMissing().isBlank()
                ? List.of() : List.of(camera.getUniformMissing().split(","));
    }

    /**
     * Someone's uniform for the day, as the camera shows it: right, or what is missing (anything missing means it
     * isn't right). Kept on their camera record, so the camera time is entered first.
     */
    @Transactional
    public Row cameraUniform(Long cameraEntryId, TimeClockDtos.UniformRequest request) {
        requireEditor();
        CameraEntry c = camera(cameraEntryId);
        List<String> missing = request.missing() == null ? List.of()
                : UNIFORM.stream().filter(request.missing()::contains).toList();
        c.setUniformMissing(missing.isEmpty() ? null : String.join(",", missing));
        c.setUniformOk(!missing.isEmpty() ? Boolean.FALSE : request.ok());
        return rowOf(c.getEmployee(), c.getWorkDate());
    }

    /** Removes a camera time entered by mistake (with its penalty). Their own clock-in by NTID stays. */
    @Transactional
    public void cameraRemove(Long cameraEntryId) {
        CurrentUser user = requireEditor();
        CameraEntry c = camera(cameraEntryId);
        log.info("{} removed the camera time of {} on {}", user.email(), c.getEmployee().getEmployeeCode(),
                c.getWorkDate());
        cameraEntries.delete(c);
    }

    private CameraEntry camera(Long id) {
        CameraEntry c = cameraEntries.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Camera entry", id));
        accessPolicy.restrictToArea(c.getEmployee().getArea() == null ? null : c.getEmployee().getArea().getId());
        return c;
    }

    /** Someone's line on a day as it stands now: their clock-in by NTID (if any) with the camera time beside it. */
    private Row rowOf(Employee e, LocalDate date) {
        TimeEntry t = repository.findByEmployeeIdAndWorkDate(e.getId(), date).orElse(null);
        Store scheduled = scheduledStore(e, date);
        Store store = t != null && t.getStore() != null ? t.getStore() : scheduled != null ? scheduled : e.getHomeStore();
        return row(e, store, scheduled != null, t, date, LocalDate.now(zone), LocalTime.now(zone));
    }

    /** Clocks someone out (optional). Time defaults to now. */
    @Transactional
    public Row clockOut(Long entryId, java.time.LocalTime requested) {
        CurrentUser user = requireEditor();
        TimeEntry t = get(entryId);
        LocalDate today = LocalDate.now(zone);
        LocalTime time = requested != null ? requested.truncatedTo(ChronoUnit.MINUTES) : null;
        if (time == null) {
            if (!t.getWorkDate().equals(today)) {
                throw new BusinessRuleException("Enter the time they finished.");
            }
            time = LocalTime.now(zone).truncatedTo(ChronoUnit.MINUTES);
        }
        if (!time.isAfter(t.getClockIn())) {
            throw new BusinessRuleException("Clock-out has to be after clock-in (" + t.getClockIn() + ").");
        }
        t.setClockOut(time);
        t.setClockedOutBy(user.fullName());
        return toRow(t);
    }

    /** Corrects an entry's times or note (clock-out can be cleared). */
    @Transactional
    public Row correct(Long entryId, TimeClockDtos.CorrectRequest request) {
        requireEditor();
        TimeEntry t = get(entryId);
        LocalTime in = request.clockIn().truncatedTo(ChronoUnit.MINUTES);
        LocalTime out = request.clockOut() == null ? null : request.clockOut().truncatedTo(ChronoUnit.MINUTES);
        if (out != null && !out.isAfter(in)) {
            throw new BusinessRuleException("Clock-out has to be after clock-in.");
        }
        t.setClockIn(in);
        // A corrected time is charged again by the rule in force now (an excused penalty stays excused).
        settleLateness(t, scheduledStore(t.getEmployee(), t.getWorkDate()) != null);
        t.setClockOut(out);
        if (out == null) {
            t.setClockedOutBy(null);
        }
        t.setNote(InputRules.clean(request.note()));
        return toRow(t);
    }

    /** Removes a clock-in made by mistake. */
    @Transactional
    public void delete(Long entryId) {
        CurrentUser user = requireEditor();
        TimeEntry t = get(entryId);
        log.info("{} removed the clock-in of {} on {}", user.email(), t.getEmployee().getEmployeeCode(),
                t.getWorkDate());
        repository.delete(t);
    }

    // ---------- Changing who works on the day ----------

    /**
     * Someone on the schedule isn't coming in (sick, an emergency, a no show): their day becomes a day off, with the
     * reason. With a cover, that person works at the same store instead (coming in on their day off, or moving from
     * another store). The team hears about it when the changes are sent ({@link #publishChanges}).
     */
    @Transactional
    public void markOut(TimeClockDtos.MarkOutRequest request) {
        CurrentUser user = requireChanger();
        LocalDate date = requireChangeable(request.date());
        ScheduleEntry day = publishedDay(request.employeeId(), date);
        Employee e = day.getEmployee();
        requireChangerOf(e);
        if (day.getType() != DayType.WORK) {
            throw new BusinessRuleException(e.getFirstName() + " isn't working that day.");
        }
        // The camera is what counts: someone it showed coming in isn't absent. Their own clock-in (by NTID, fed from
        // the stores' sheet) doesn't stop it: it stays on record beside the absence.
        if (cameraEntries.findByEmployeeIdAndWorkDate(e.getId(), date).isPresent()) {
            throw new BusinessRuleException(e.getFirstName() + " has a camera time that day. Remove it first.");
        }
        if (e.getId().equals(request.coverEmployeeId())) {
            throw new BusinessRuleException("Pick someone else to cover.");
        }
        Store store = day.getStore();
        ScheduleEntry cover = request.coverEmployeeId() == null ? null : publishedDay(request.coverEmployeeId(), date);
        Store coverAt = cover == null ? null : store != null ? store : cover.getEmployee().getHomeStore();
        if (cover != null && coverAt == null) {
            throw new BusinessRuleException("Pick the store " + cover.getEmployee().getFirstName() + " works at.");
        }
        String note = InputRules.clean(request.note());
        String reason = request.reason().label() + (note == null ? "" : " · " + note);
        day.setType(DayType.OFF);
        day.setStore(null);
        day.setManuallyEdited(true);
        day.setAutoAssigned(false);
        day.setDayNote(trim(reason));
        if (cover != null) {
            placeAt(cover, coverAt, "Covering for " + e.getFullName());
        }
        touch(day.getSchedule());
        log.info("{} marked {} out ({}) on {}{}", user.email(), e.getEmployeeCode(), reason, date,
                request.coverEmployeeId() == null ? "" : ", covered by employee " + request.coverEmployeeId());
    }

    /**
     * Puts someone to work at a store on the day: someone who came in to cover, someone moved to another store, or
     * someone taken off by mistake who is back on.
     */
    @Transactional
    public void place(TimeClockDtos.PlaceRequest request) {
        CurrentUser user = requireChanger();
        LocalDate date = requireChangeable(request.date());
        ScheduleEntry day = publishedDay(request.employeeId(), date);
        requireChangerOf(day.getEmployee());
        Store store = storeService.getStore(request.storeId());
        if (day.getType() == DayType.WORK && day.getStore() != null && day.getStore().getId().equals(store.getId())) {
            throw new BusinessRuleException(day.getEmployee().getFirstName() + " already works at " + store.getName()
                    + " that day.");
        }
        String note;
        if (day.getType() == DayType.WORK) {
            note = day.getStore() == null ? null : "Moved from " + day.getStore().getName();
        } else {
            // Taken off by mistake and back on: nothing to note. Otherwise they came in on a day off.
            note = day.getDayNote() != null ? null : "Came in on day off";
        }
        placeAt(day, store, note);
        touch(day.getSchedule());
        log.info("{} put {} to work at {} on {}", user.email(), day.getEmployee().getEmployeeCode(), store.getName(),
                date);
    }

    /**
     * Who can be put to work at a store that day: the store staff of every area that is on, with where each works
     * that day. The store's own area comes first (people who are off, then people at another store), then the other
     * areas (universal floaters first), A to Z. People already at the store are left out.
     */
    @Transactional(readOnly = true)
    public List<TimeClockDtos.BringCandidate> bringCandidates(Long storeId, LocalDate date) {
        requireChanger();
        Store store = storeService.getStore(storeId);
        Long storeArea = store.getArea() == null ? null : store.getArea().getId();
        requireChangerOfArea(storeArea);
        Map<Long, ScheduleEntry> dayOf = new HashMap<>();
        shifts.findPublishedOn(null, date).forEach(s -> dayOf.putIfAbsent(s.getEmployee().getId(), s));
        Map<Long, BorrowedShift> awayTo = new HashMap<>();
        borrowedShifts.findByWorkDateBetween(date, date).forEach(b -> awayTo.put(b.getEmployee().getId(), b));
        List<TimeClockDtos.BringCandidate> list = new ArrayList<>();
        for (Employee e : employees.findAll()) {
            if (!e.isStoreStaff() || e.getArea() == null || !e.getArea().isActive()) {
                continue;
            }
            BorrowedShift away = awayTo.get(e.getId());
            ScheduleEntry own = dayOf.get(e.getId());
            Store at = away != null ? away.getStore()
                    : own != null && own.getType() == DayType.WORK ? own.getStore() : null;
            if (at != null && at.getId().equals(storeId)) {
                continue;
            }
            list.add(new TimeClockDtos.BringCandidate(e.getId(), e.getFullName(), e.getEmployeeCode(),
                    e.getArea().getId(), e.getArea().getName(), e.getArea().getId().equals(storeArea), at != null,
                    at == null ? null : at.getName(), away != null, e.isUniversalFloater()));
        }
        list.sort(Comparator.comparing((TimeClockDtos.BringCandidate c) -> !c.sameArea())
                .thenComparing(TimeClockDtos.BringCandidate::working)
                .thenComparing(c -> !c.universalFloater())
                .thenComparing(TimeClockDtos.BringCandidate::areaName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(TimeClockDtos.BringCandidate::name, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    /**
     * Puts someone from any area to work at a store on the day. Someone of the store's own area is placed on its
     * schedule (as {@link #place}); someone of another area is brought in for the day: they stay on their own
     * area's schedule, count at this store that day, and both schedules show it.
     */
    @Transactional
    public void bring(TimeClockDtos.PlaceRequest request) {
        CurrentUser user = requireChanger();
        LocalDate date = requireChangeable(request.date());
        Employee e = employees.findById(request.employeeId())
                .orElseThrow(() -> new ResourceNotFoundException("Employee", request.employeeId()));
        Store store = storeService.getStore(request.storeId());
        Long storeArea = store.getArea() == null ? null : store.getArea().getId();
        if (e.getArea() != null && e.getArea().getId().equals(storeArea)) {
            // Back home from covering elsewhere, if they were.
            borrowedShifts.findByEmployeeIdAndWorkDate(e.getId(), date).ifPresent(borrowedShifts::delete);
            borrowedShifts.flush();
            place(request);
            return;
        }
        requireChangerOfArea(storeArea);
        if (!e.isStoreStaff() || e.getArea() == null) {
            throw new BusinessRuleException(e.getFullName() + " doesn't work store shifts.");
        }
        if (!store.isActive() || !store.isOpenOn(date)) {
            throw new BusinessRuleException(store.getName() + " is closed that day.");
        }
        if (borrowedShifts.existsByEmployeeIdAndWorkDate(e.getId(), date)) {
            throw new BusinessRuleException(e.getFirstName() + " is already covering another store that day.");
        }
        BorrowedShift b = new BorrowedShift();
        b.setEmployee(e);
        b.setStore(store);
        b.setWorkDate(date);
        b.setCreatedBy(user.fullName());
        b.setCreatedAt(java.time.Instant.now());
        borrowedShifts.save(b);
        log.info("{} brought {} in to {} on {}", user.email(), e.getEmployeeCode(), store.getName(), date);
    }

    /** Sends back someone brought in from another area for the day: they count at home again. */
    @Transactional
    public void sendBack(Long employeeId, LocalDate requestedDate) {
        CurrentUser user = requireChanger();
        LocalDate date = requireChangeable(requestedDate);
        BorrowedShift b = borrowedShifts.findByEmployeeIdAndWorkDate(employeeId, date)
                .orElseThrow(() -> new BusinessRuleException("They aren't covering another area that day."));
        requireChangerOfArea(b.getStore().getArea() == null ? null : b.getStore().getArea().getId());
        log.info("{} sent employee {} back from {} on {}", user.email(), employeeId, b.getStore().getName(), date);
        borrowedShifts.delete(b);
    }

    /**
     * Sends the changes: everyone whose day changed (on the schedules of that day) gets a message with just what
     * changed, as when a manager changes a published week. Returns how many people were told.
     */
    @Transactional
    public TimeClockDtos.PublishResult publishChanges(TimeClockDtos.PublishRequest request) {
        CurrentUser user = requireChanger();
        Long areaId = accessPolicy.restrictToArea(request.areaId());
        Map<Long, WeeklySchedule> schedules = new LinkedHashMap<>();
        for (ScheduleEntry e : shifts.findPublishedOn(areaId, request.date())) {
            if (unsent(e)) {
                schedules.putIfAbsent(e.getSchedule().getId(), e.getSchedule());
            }
        }
        Set<Long> people = new LinkedHashSet<>();
        for (WeeklySchedule s : schedules.values()) {
            requireChangerOfArea(s.getArea().getId());
            s.getEntries().stream().filter(TimeClockService::unsent).forEach(e -> people.add(e.getEmployee().getId()));
            notifier.publishedWeekChanged(s, null);
        }
        if (!schedules.isEmpty()) {
            liveUpdates.publishSystemChange("schedule");
        }
        log.info("{} sent the changes of {} to {} people", user.email(), request.date(), people.size());
        return new TimeClockDtos.PublishResult(people.size());
    }

    /** Works at {@code store} that day (taking back a day off they had), with a note on why. */
    private void placeAt(ScheduleEntry day, Store store, String note) {
        Employee e = day.getEmployee();
        Long areaId = e.getArea() == null ? null : e.getArea().getId();
        storeService.requireAssignable(store.getId(), areaId);
        if (!store.isOpenOn(day.getWorkDate())) {
            throw new BusinessRuleException(store.getName() + " is closed that day.");
        }
        if (day.getType() != DayType.WORK) {
            scheduleService.comeInOnDayOff(day);
        }
        day.setType(DayType.WORK);
        day.setStore(store);
        day.setManuallyEdited(true);
        day.setAutoAssigned(false);
        day.setDayNote(trim(note));
    }

    private static String trim(String note) {
        return note == null ? null : note.length() > 120 ? note.substring(0, 120) : note;
    }

    private void touch(WeeklySchedule schedule) {
        schedule.setUpdatedAt(java.time.Instant.now());
        // Managers looking at the schedule see it change too.
        liveUpdates.publishSystemChange("schedule");
    }

    /** Their day on the week's published schedule; there must be one. */
    private ScheduleEntry publishedDay(Long employeeId, LocalDate date) {
        Employee e = employees.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee", employeeId));
        if (e.getArea() == null) {
            throw new BusinessRuleException(e.getFullName() + " has no area, so they aren't on a schedule.");
        }
        return shifts.findPublishedOn(e.getArea().getId(), date).stream()
                .filter(s -> s.getEmployee().getId().equals(employeeId))
                .findFirst()
                .orElseThrow(() -> new BusinessRuleException(e.getFirstName() + " isn't on a published schedule that "
                        + "day. Publish the week first."));
    }

    /** Today or later: a day that has passed stays as it was. */
    private LocalDate requireChangeable(LocalDate date) {
        if (date.isBefore(LocalDate.now(zone))) {
            throw new BusinessRuleException("A day that has passed can't be changed.");
        }
        return date;
    }

    /** Back office, admins, and managers (in their own areas) change who works on the day. */
    private boolean canChange() {
        CurrentUser u = accessPolicy.current();
        return u.isAdmin() || u.isBackOffice() || u.isManager() || u.isMarketManager();
    }

    private CurrentUser requireChanger() {
        if (!canChange()) {
            throw new AccessDeniedException("Only back office, managers and admins change the day's schedule.");
        }
        return accessPolicy.current();
    }

    private void requireChangerOf(Employee e) {
        requireChangerOfArea(e.getArea() == null ? null : e.getArea().getId());
    }

    private void requireChangerOfArea(Long areaId) {
        CurrentUser u = accessPolicy.current();
        if (!u.isAdmin() && !u.isBackOffice()) {
            accessPolicy.requireManagerOf(areaId);
        }
    }

    private Row toRow(TimeEntry t) {
        LocalDate today = LocalDate.now(zone);
        return row(t.getEmployee(), t.getStore(), scheduledStore(t.getEmployee(), t.getWorkDate()) != null, t,
                t.getWorkDate(), today, LocalTime.now(zone));
    }

    private Store scheduledStore(Employee e, LocalDate date) {
        // Brought into another area that day: the store they cover is where they work.
        Store covering = borrowedShifts.findByEmployeeIdAndWorkDate(e.getId(), date).map(BorrowedShift::getStore)
                .orElse(null);
        if (covering != null) {
            return covering;
        }
        return shifts.findPublishedDay(e.getId(), date).stream()
                .filter(s -> s.getType() == com.example.schedulingsoftware.schedule.DayType.WORK)
                .map(ScheduleEntry::getStore).filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    private TimeEntry get(Long id) {
        TimeEntry t = repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Time entry", id));
        accessPolicy.restrictToArea(t.getEmployee().getArea() == null ? null : t.getEmployee().getArea().getId());
        return t;
    }

    private boolean canEdit() {
        CurrentUser u = accessPolicy.current();
        return u.isAdmin() || u.isBackOffice();
    }

    private CurrentUser requireEditor() {
        CurrentUser u = accessPolicy.current();
        if (!u.isAdmin() && !u.isBackOffice()) {
            throw new AccessDeniedException("Only back office and admins clock people in and out.");
        }
        return u;
    }
}
