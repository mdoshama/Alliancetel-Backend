package com.example.schedulingsoftware.timeclock;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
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

    public TimeClockService(TimeEntryRepository repository, ScheduleEntryRepository shifts,
            EmployeeRepository employees, StoreRepository stores, AccessPolicy accessPolicy,
            ScheduleService scheduleService, StoreService storeService, ScheduleNotifier notifier,
            LiveUpdates liveUpdates,
            @Value("${alliancetel.scheduling.zone:America/Los_Angeles}") String zone,
            @Value("${alliancetel.time-clock.grace-minutes:10}") int graceMinutes) {
        this.repository = repository;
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
        Map<Long, TimeEntry> byEmployee = new HashMap<>();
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

        List<Row> rows = new ArrayList<>();
        List<Row> out = new ArrayList<>();
        Set<Long> placed = new HashSet<>();
        for (ScheduleEntry shift : dayOf.values()) {
            Employee e = shift.getEmployee();
            if (!e.isActive() || !e.isStoreStaff()) {
                continue;
            }
            if (shift.getType() == DayType.WORK) {
                rows.add(row(e, shift.getStore(), true, byEmployee.get(e.getId()), date, today, now, shift));
                placed.add(e.getId());
            } else if (shift.getDayNote() != null) {
                // Taken off the day (sick, no show...): listed apart, with the reason.
                TimeEntry t = byEmployee.get(e.getId());
                out.add(row(e, t != null ? t.getStore() : null, false, t, date, today, now, shift));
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
                        dayOf.get(e.getId())));
            }
        }
        // Unscheduled people who were clocked in come first.
        others.sort(Comparator.comparing((Row r) -> r.clockIn() == null).thenComparing(Row::name));

        int clockedIn = (int) rows.stream().filter(r -> r.clockIn() != null).count();
        int missing = (int) rows.stream().filter(Row::missing).count();
        int late = (int) rows.stream().filter(r -> r.minutesLate() > 0).count();
        int pending = (int) dayOf.values().stream().filter(TimeClockService::unsent).count();
        boolean changeable = !date.isBefore(today) && !dayOf.isEmpty();
        return new Day(date, date.equals(today), rows.size(), clockedIn, missing, late, canEdit(), graceMinutes, rows,
                others, canChange(), changeable, pending, out, storeDays(areaId, date, rows));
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
        Store where = t != null && t.getStore() != null ? t.getStore() : store;
        LocalTime opens = opensAt(where, date);
        int late = 0;
        if (t != null && opens != null && t.getClockIn().isAfter(opens.plusMinutes(graceMinutes))) {
            late = (int) Duration.between(opens, t.getClockIn()).toMinutes();
        }
        boolean missing = scheduled && t == null && (date.isBefore(today)
                || (date.equals(today) && (opens == null || now.isAfter(opens.plusMinutes(graceMinutes)))));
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
                day == null ? null : day.getDayNote(), day != null && unsent(day));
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
        repository.save(t);
        log.info("{} clocked in {} at {} on {}", user.email(), e.getEmployeeCode(), time, date);
        return row(e, store, store != null && scheduledStore(e, date) != null, t, date, today,
                LocalTime.now(zone));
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
        if (repository.findByEmployeeIdAndWorkDate(e.getId(), date).isPresent()) {
            throw new BusinessRuleException(e.getFirstName() + " is already clocked in. Remove the clock-in first.");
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
