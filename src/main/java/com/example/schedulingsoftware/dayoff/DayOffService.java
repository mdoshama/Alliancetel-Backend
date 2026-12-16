package com.example.schedulingsoftware.dayoff;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.security.access.AccessDeniedException;

import com.example.schedulingsoftware.auth.AccessPolicy;
import com.example.schedulingsoftware.auth.CurrentUser;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.common.InputRules;
import com.example.schedulingsoftware.common.PageResponse;
import com.example.schedulingsoftware.common.ResourceNotFoundException;
import com.example.schedulingsoftware.dayoff.DayOffDtos.ApproveManyResult;
import com.example.schedulingsoftware.dayoff.DayOffDtos.CreateDayOffRequest;
import com.example.schedulingsoftware.dayoff.DayOffDtos.SkippedRequest;
import com.example.schedulingsoftware.dayoff.DayOffDtos.DayOffResponse;
import com.example.schedulingsoftware.dayoff.DayOffDtos.TakenDay;
import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.employee.EmployeeService;
import com.example.schedulingsoftware.schedule.ScheduleDtos.DayRoom;
import com.example.schedulingsoftware.notify.ScheduleNotifier;
import com.example.schedulingsoftware.schedule.ScheduleService;

import jakarta.persistence.criteria.Predicate;

@Service
public class DayOffService {

    /** Note on days off the system gave by itself (the stores stay covered). */
    static final String AUTO_NOTE = "Given automatically: the stores stay covered.";
    /** Start of the note on a day moved to the emergency requests by an admin (see moveExtraDaysToEmergency). */
    static final String MOVED_NOTE = "Moved to emergency requests by ";


    private static final EnumSet<DayOffStatus> OPEN_STATUSES = EnumSet.of(DayOffStatus.PENDING, DayOffStatus.APPROVED);

    private final DayOffRequestRepository repository;
    private final EmployeeService employeeService;
    private final AccessPolicy accessPolicy;
    private final ScheduleService scheduleService;
    private final ScheduleNotifier notifier;
    private final int maxPerWeek;
    /** Weekly request window: people ask for next week's days off by Friday (company time zone). */
    private final boolean requestWindow;
    /** At most one emergency request per calendar month. */
    private final boolean oneEmergencyPerMonth;
    private final java.time.ZoneId zone;
    private final DayOffReservations reservations;
    private final EmergencyHold emergencyHold;
    private final RequestPortal portal;
    private final com.example.schedulingsoftware.area.AreaRepository areaRepository;

    public DayOffService(DayOffRequestRepository repository,
            EmployeeService employeeService,
            AccessPolicy accessPolicy,
            ScheduleService scheduleService,
            ScheduleNotifier notifier,
            @Value("${alliancetel.scheduling.max-day-off-requests-per-week:2}") int maxPerWeek,
            @Value("${alliancetel.scheduling.request-window:true}") boolean requestWindow,
            @Value("${alliancetel.scheduling.one-emergency-per-month:true}") boolean oneEmergencyPerMonth,
            @Value("${alliancetel.scheduling.zone:America/Los_Angeles}") String zone,
            DayOffReservations reservations,
            RequestPortal portal,
            com.example.schedulingsoftware.area.AreaRepository areaRepository,
            EmergencyHold emergencyHold) {
        this.emergencyHold = emergencyHold;
        this.areaRepository = areaRepository;
        this.reservations = reservations;
        this.portal = portal;
        this.requestWindow = requestWindow;
        this.oneEmergencyPerMonth = oneEmergencyPerMonth;
        this.zone = java.time.ZoneId.of(zone);
        this.repository = repository;
        this.employeeService = employeeService;
        this.accessPolicy = accessPolicy;
        this.scheduleService = scheduleService;
        this.notifier = notifier;
        this.maxPerWeek = maxPerWeek;
    }

    @Transactional(readOnly = true)
    public List<DayOffResponse> search(Long requestedAreaId, Long requestedEmployeeId, DayOffStatus status,
            LocalDate from, LocalDate to) {
        return withWeek(repository.findAll(filter(requestedAreaId, requestedEmployeeId, status, from, to, null),
                Sort.by("offDate", "id")).stream()
                .map(DayOffResponse::from)
                .toList());
    }

    /** One page of requests, oldest day first; "q" matches the employee's name or code. */
    @Transactional(readOnly = true)
    public PageResponse<DayOffResponse> page(Long requestedAreaId, Long requestedEmployeeId, DayOffStatus status,
            LocalDate from, LocalDate to, String query, Integer page, Integer size) {
        return page(requestedAreaId, requestedEmployeeId, status, from, to, query, null, null, null, page, size);
    }

    /**
     * Same, optionally only reserved days ({@code reserved = true}) or only ones people asked for ({@code false}),
     * only regular days off ({@code regular = true}) or none of them ({@code false}), and only emergencies
     * ({@code emergency = true}) or none ({@code false}).
     */
    @Transactional(readOnly = true)
    public PageResponse<DayOffResponse> page(Long requestedAreaId, Long requestedEmployeeId, DayOffStatus status,
            LocalDate from, LocalDate to, String query, Boolean reserved, Boolean regular, Boolean emergency,
            Integer page, Integer size) {
        var spec = filter(requestedAreaId, requestedEmployeeId, status, from, to, query, reserved, regular, emergency);
        // Managers and admins see each person's days together, people A to Z; employees see their own by date.
        Sort order = accessPolicy.current().isEmployee() ? Sort.by("offDate", "id")
                : Sort.by("employee.firstName", "employee.lastName", "employee.id", "offDate", "id");
        PageResponse<DayOffResponse> result = PageResponse.from(
                repository.findAll(spec, PageResponse.request(page, size, order)), DayOffResponse::from);
        return result.withContent(withWeek(result.content()));
    }

    /**
     * For managers and admins: adds to each emergency the person's other days off that week (regular, given by the
     * system, asked for, other emergencies; not turned down), so they see everything before deciding.
     */
    private List<DayOffResponse> withWeek(List<DayOffResponse> list) {
        if (accessPolicy.current().isEmployee() || list.stream().noneMatch(DayOffResponse::emergency)) {
            return list;
        }
        List<DayOffResponse> emergencies = list.stream().filter(DayOffResponse::emergency).toList();
        LocalDate from = emergencies.stream().map(r -> weekStart(r.date())).min(LocalDate::compareTo).orElseThrow();
        LocalDate to = emergencies.stream().map(r -> weekStart(r.date()).plusDays(6)).max(LocalDate::compareTo)
                .orElseThrow();
        java.util.Set<Long> people = new java.util.HashSet<>();
        emergencies.forEach(r -> people.add(r.employeeId()));
        List<DayOffRequest> around = repository.findByEmployeeIdInAndOffDateBetween(people, from, to).stream()
                .filter(r -> r.getStatus() != DayOffStatus.REJECTED).toList();
        return list.stream().map(r -> {
            if (!r.emergency()) {
                return r;
            }
            LocalDate monday = weekStart(r.date());
            return r.withWeekDaysOff(around.stream()
                    .filter(o -> o.getEmployee().getId().equals(r.employeeId()) && !o.getId().equals(r.id())
                            && !o.getOffDate().isBefore(monday) && !o.getOffDate().isAfter(monday.plusDays(6)))
                    .sorted(java.util.Comparator.comparing(DayOffRequest::getOffDate))
                    .map(DayOffDtos.WeekDayOff::from).toList());
        }).toList();
    }

    private Specification<DayOffRequest> filter(Long requestedAreaId, Long requestedEmployeeId, DayOffStatus status,
            LocalDate from, LocalDate to, String query) {
        return filter(requestedAreaId, requestedEmployeeId, status, from, to, query, null, null, null);
    }

    private Specification<DayOffRequest> filter(Long requestedAreaId, Long requestedEmployeeId, DayOffStatus status,
            LocalDate from, LocalDate to, String query, Boolean reserved, Boolean regular, Boolean emergency) {
        CurrentUser user = accessPolicy.current();
        Long areaId = accessPolicy.restrictToArea(requestedAreaId);
        // Employees only ever see their own requests.
        Long employeeId = user.isEmployee() ? user.id() : requestedEmployeeId;
        // Weeks already published in an employee's area: the days the system gave them there are final.
        List<LocalDate> publishedDays = user.isEmployee() ? publishedDays(user.areaId(), from, to) : List.of();
        return (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (areaId != null) {
                predicates.add(cb.equal(root.get("employee").get("area").get("id"), areaId));
            }
            if (employeeId != null) {
                predicates.add(cb.equal(root.get("employee").get("id"), employeeId));
            }
            if (user.isEmployee()) {
                // Days the system picked are planning: employees see them on the published schedule only. Their
                // regular day off is theirs, so they see it.
                // Once the week is published they're final (and on the schedule), so they see them then.
                predicates.add(publishedDays.isEmpty()
                        ? cb.or(cb.isFalse(root.get("reserved")), cb.isTrue(root.get("regular")))
                        : cb.or(cb.isFalse(root.get("reserved")), cb.isTrue(root.get("regular")),
                                root.get("offDate").in(publishedDays)));
            }
            // Planned days a schedule change set aside are internal (kept so Reset can give them back).
            predicates.add(cb.or(cb.isNull(root.get("decisionChangeReason")),
                    cb.notEqual(root.get("decisionChangeReason"), ScheduleService.SET_ASIDE)));
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (reserved != null) {
                predicates.add(cb.equal(root.get("reserved"), reserved));
            }
            if (regular != null) {
                predicates.add(cb.equal(root.get("regular"), regular));
            }
            if (Boolean.TRUE.equals(emergency)) {
                // Emergencies, with the days held next to them (they wait for a manager too).
                predicates.add(cb.or(cb.isTrue(root.get("emergency")), cb.isTrue(root.get("heldForEmergency"))));
            } else if (emergency != null) {
                predicates.add(cb.equal(root.get("emergency"), emergency));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("offDate"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("offDate"), to));
            }
            if (query != null && !query.isBlank()) {
                String like = "%" + EmployeeService.escapeLike(EmployeeService.shorten(query).toLowerCase(Locale.ROOT)) + "%";
                var employee = root.get("employee");
                predicates.add(cb.or(
                        cb.like(cb.lower(employee.get("firstName")), like, '\\'),
                        cb.like(cb.lower(employee.get("lastName")), like, '\\'),
                        cb.like(cb.lower(cb.concat(cb.concat(employee.get("firstName"), " "), employee.get("lastName"))),
                                like, '\\'),
                        cb.like(cb.lower(employee.get("employeeCode")), like, '\\')));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    @Transactional
    public List<DayOffResponse> create(CreateDayOffRequest request) {
        Employee employee = employeeService.getEmployee(request.employeeId());
        // One request at a time per area: the coverage checks below must see any request saved just before.
        if (employee.getArea() != null) {
            areaRepository.lockById(employee.getArea().getId());
        }
        CurrentUser user = accessPolicy.current();
        if (user.isEmployee() && !employee.getId().equals(user.id())) {
            throw new AccessDeniedException("You can only request days off for yourself.");
        }
        if (user.isManager() && !employee.getId().equals(user.id())) {
            accessPolicy.requireManagerOf(areaOf(employee));
        }
        if (!employee.isActive()) {
            throw new BusinessRuleException(employee.getFullName() + " is inactive and cannot request days off.");
        }
        if (!employee.worksShifts()) {
            throw new BusinessRuleException(employee.getFullName() + " isn't on the schedule.");
        }
        // A day every store is closed (a holiday) is off for everyone: there's nothing to ask for.
        for (LocalDate date : request.dates()) {
            if (reservations.closedDay(areaOf(employee), date)) {
                throw new BusinessRuleException("The stores are closed on " + dayName(date) + ", " + shortDate(date)
                        + ": everyone is off that day. Pick another day.");
            }
        }
        LocalDate today = LocalDate.now();
        TreeSet<LocalDate> dates = new TreeSet<>(request.dates());
        boolean emergency = Boolean.TRUE.equals(request.emergency());

        // Group the requested dates by week (Monday) so the weekly limit is checked per week.
        // People asking for themselves (not admins) follow the weekly window and the emergency limit; a manager
        // entering a request for someone else, or an admin, can make exceptions.
        boolean selfService = !user.isAdmin() && employee.getId().equals(user.id());
        boolean override = Boolean.TRUE.equals(request.override());
        // Entered by a manager or admin as a normal day in a week whose schedule is made (not "give it now").
        boolean madeWeekEntry = false;
        if (override && (user.isEmployee() || employee.getId().equals(user.id()))) {
            throw new AccessDeniedException("Only a manager or admin can give someone else a day off directly.");
        }
        if (emergency && !override && InputRules.clean(request.reason()) == null) {
            // A manager decides on an emergency, so they need to know why.
            throw new BusinessRuleException("Tell your manager the reason for the emergency.");
        }
        // Days a manager took back by changing the schedule: they can be asked for again as an emergency, even in
        // the current week, and that doesn't use up the month's emergency request.
        boolean allTakenBack = emergency && dates.stream().allMatch(d -> takenBackOn(employee, d));
        if (selfService && !emergency && requestWindow) {
            checkWindow(employee, dates);
        }
        if (selfService && !emergency && !override) {
            // A day off that was turned down isn't asked for again as a normal day: only as an emergency.
            for (LocalDate date : dates) {
                if (rejectedOn(employee, date)) {
                    throw new BusinessRuleException(dayName(date) + " was declined. Ask again as an emergency.");
                }
            }
        }
        if (selfService && emergency && oneEmergencyPerMonth && !allTakenBack) {
            checkEmergencyLimit(employee, dates);
        }
        // For everyone (admins and managers too): not this week (its schedule is made), and only the next two
        // weeks, or up to the date the area was opened until.
        if (!allTakenBack) {
            checkNotThisWeek(dates, selfService);
            checkHorizon(employee, dates);
        }
        if (!emergency && !override && dates.stream().anyMatch(d -> scheduleService.weekMade(areaOf(employee), d))) {
            // Once a week's schedule is made it's the manager's: the system gives nothing there by itself any more.
            if (selfService) {
                LocalDate made = dates.stream().filter(d -> scheduleService.weekMade(areaOf(employee), d)).findFirst()
                        .orElseThrow();
                throw new BusinessRuleException("Schedule already made for " + shortDate(weekStart(made))
                        + ". Send an emergency instead.");
            }
            // A manager or admin entering it for someone: that's their decision, given straight away.
            override = true;
            madeWeekEntry = true;
        }
        if (selfService && emergency) {
            checkEmergencyOnlyWhenFull(employee, dates);
        }
        // Asking for a day that is already reserved for them just keeps it, now as their own choice: it's theirs
        // (the stores were planned around it), so it's given right away.
        List<DayOffResponse> confirmed = new ArrayList<>();
        for (java.util.Iterator<LocalDate> it = dates.iterator(); it.hasNext();) {
            LocalDate date = it.next();
            DayOffRequest existing = repository.findByEmployeeIdAndOffDate(employee.getId(), date).orElse(null);
            if (existing != null && existing.isReserved() && existing.getStatus() != DayOffStatus.REJECTED
                    && !override) {
                // A regular day stays their regular day (it comes first); a day the system picked becomes theirs.
                if (!existing.isRegular()) {
                    existing.setReserved(false);
                    existing.setReason(InputRules.clean(request.reason()));
                }
                confirmed.add(existing.getStatus() == DayOffStatus.PENDING
                        ? grantAutomatically(existing, AUTO_NOTE)
                        : DayOffResponse.from(existing));
                it.remove();
            }
        }
        if (dates.isEmpty()) {
            return confirmed;
        }
        Map<LocalDate, Integer> requestedPerWeek = new LinkedHashMap<>();
        for (LocalDate date : dates) {
            if (date.isAfter(today.plusYears(1))) {
                throw new BusinessRuleException("Up to a year ahead only.");
            }
            if (date.isBefore(today)) {
                throw new BusinessRuleException("Cannot request a day off in the past (" + date + ").");
            }
            if (override) {
                DayOffRequest existing = repository.findByEmployeeIdAndOffDate(employee.getId(), date).orElse(null);
                if (existing != null && existing.getStatus() == DayOffStatus.APPROVED) {
                    throw new BusinessRuleException(employee.getFullName() + " already has " + dayName(date) + " off.");
                }
                if (existing != null) {
                    // Their pending (or reserved, or turned-down) request for that day becomes this one.
                    repository.delete(existing);
                    repository.flush();
                }
            } else if (!clearRejected(employee, date)) {
                throw new BusinessRuleException(employee.getFullName() + " already has a request for " + date + ".");
            }
            requestedPerWeek.merge(weekStart(date), 1, Integer::sum);
        }
        if (!emergency && !override) {
            requestedPerWeek.forEach((monday, count) -> {
                int limit = normalDaysOffPerWeek(employee, monday);
                long existing = usedNormalDays(employee, monday);
                if (existing + count > limit) {
                    throw new BusinessRuleException("Only " + limit + " day" + (limit == 1 ? "" : "s") + " off a week. For more, send an emergency.");
                }
            });
            String why = whyNotCovered(employee, dates);
            if (why != null) {
                throw new BusinessRuleException(why);
            }
        }

        List<DayOffRequest> saved = new ArrayList<>();
        for (LocalDate date : dates) {
            DayOffRequest r = new DayOffRequest();
            r.setEmployee(employee);
            r.setOffDate(date);
            // A normal day off needs no reason; an emergency always has one (checked above).
            r.setReason(emergency || override ? InputRules.clean(request.reason()) : null);
            r.setEmergency(emergency);
            r.setAfterTakenBack(allTakenBack);
            saved.add(repository.save(r));
        }
        List<DayOffResponse> created = new ArrayList<>(confirmed);
        if (override) {
            // A manager or admin decided: approved now (their reserved day that week is given back).
            String note = "Given by " + user.fullName() + ".";
            for (DayOffRequest r : saved) {
                if (madeWeekEntry && emergencyHold.emergencyWaiting(employee.getId(), r.getOffDate())) {
                    // An emergency is waiting that week: no day is given without a decision. This one waits next
                    // to the emergency, so the manager or admin approves or rejects every day.
                    emergencyHold.hold(r);
                    repository.flush();
                    emergencyHold.dropSystemDaysOfAskers(employee.getId(), r.getOffDate());
                    created.add(DayOffResponse.from(r));
                } else {
                    created.add(approve(r.getId(), note));
                }
            }
            repository.flush();
            return created;
        }
        if (emergency) {
            // Emergencies are the only requests a manager or admin decides on (they can break the coverage rules).
            saved.forEach(r -> created.add(DayOffResponse.from(r)));
            // Their week is on hold: every other day off they have that week (given by the system, held for them, or
            // given by a person earlier) waits for a manager too, next to the emergency, so each day is approved or
            // rejected by a person.
            new TreeSet<>(saved.stream().map(r -> weekStart(r.getOffDate())).toList())
                    .forEach(monday -> emergencyHold.holdWholeWeek(employee.getId(), monday));
            return created;
        }
        // Everything else passed the checks above (store covered, one person per store, primaries and floaters
        // accounted for), so the system gives it straight away; their reserved day that week goes back to work.
        saved.forEach(r -> created.add(grantAutomatically(r, AUTO_NOTE)));
        return created;
    }

    /**
     * Why these days can't be given without a manager, or null if they can: only one person per store off a day (so
     * a store's primary and secondary are never both away; a colleague's day the system only reserved doesn't count,
     * it can move), and never more days off in the area than the stores can spare.
     */
    private String whyNotCovered(Employee employee, java.util.SortedSet<LocalDate> dates) {
        if (employee.getHomeStore() != null) {
            DayOffRequest real = repository.findSameStore(employee.getHomeStore().getId(), employee.getId(),
                    dates.first(), dates.last(), OPEN_STATUSES).stream()
                    .filter(r -> dates.contains(r.getOffDate()) && !movable(r))
                    .findFirst().orElse(null);
            if (real != null) {
                return real.getEmployee().getFirstName() + " already has " + dayName(real.getOffDate()) + " off at "
                        + employee.getHomeStore().getName() + ". Pick another day, or send an emergency.";
            }
        }
        for (LocalDate date : dates) {
            DayRoom room = scheduleService.dayRoom(employee, date, OPEN_STATUSES, true);
            if (room.full()) {
                return fullDayMessage(room);
            }
        }
        return null;
    }

    /**
     * Before a week is generated: requests still waiting that aren't emergencies (sent before the system gave days
     * by itself) are settled the way a new request would be: given when the stores stay covered, otherwise turned
     * down so the person gets another day. Only emergencies are left for a manager.
     *
     * @return how many were settled
     */
    @Transactional
    public int settleWaitingRequests(Long areaId, LocalDate anyDayInWeek) {
        LocalDate week = weekStart(anyDayInWeek);
        List<DayOffRequest> waiting = repository.findForArea(areaId, DayOffStatus.PENDING, week, week.plusDays(6))
                .stream().filter(r -> !r.isEmergency() && !r.isReserved())
                .sorted(java.util.Comparator.comparing(DayOffRequest::getOffDate)).toList();
        for (DayOffRequest r : waiting) {
            // Checked as if it weren't there yet, so it doesn't count against itself.
            r.setStatus(DayOffStatus.REJECTED);
            repository.flush();
            String why = whyNotCovered(r.getEmployee(), new TreeSet<>(List.of(r.getOffDate())));
            if (why == null) {
                grantAutomatically(r, AUTO_NOTE);
            } else {
                r.setReviewNote("Not given: " + why);
                r.setReviewedAt(Instant.now());
                r.setReviewedBy(DayOffRequest.SYSTEM);
                notifier.dayOffDecided(r, false, r.getReviewNote());
            }
            repository.flush();
        }
        return waiting.size();
    }

    /** "Your regular day off on Tuesday is a work day this week." for days given back, or null. */
    private static String releasedNote(List<DayOffRequest> released) {
        if (released.isEmpty()) {
            return null;
        }
        List<String> regular = released.stream().filter(DayOffRequest::isRegular)
                .map(r -> dayName(r.getOffDate())).toList();
        List<String> reserved = released.stream().filter(r -> !r.isRegular())
                .map(r -> dayName(r.getOffDate())).toList();
        List<String> parts = new ArrayList<>();
        if (!regular.isEmpty()) {
            parts.add("Your regular day off on " + String.join(" and ", regular) + " is a work day this week.");
        }
        if (!reserved.isEmpty()) {
            parts.add("Your reserved day off on " + String.join(" and ", reserved) + " is now a work day.");
        }
        return String.join(" ", parts);
    }

    /** Days the system reserved for other people in the area on this date. */
    private List<DayOffRequest> reservedOthersOn(Employee employee, LocalDate date) {
        Long area = areaOf(employee);
        if (area == null) {
            return List.of();
        }
        // Days the system picked (waiting, or given by the system at generate) can move; a day a manager or admin
        // approved by hand stays.
        return repository.findForAreaOnDate(area, date, List.of(DayOffStatus.PENDING, DayOffStatus.APPROVED)).stream()
                .filter(r -> movable(r) && !r.getEmployee().getId().equals(employee.getId()))
                .toList();
    }

    /**
     * Whether a day the system picked can still give way to someone's own request: yes while it waits, and also once
     * the system gave it at generate, unless that week is already published (see {@link DayOffRequest#isMovable}).
     */
    private boolean movable(DayOffRequest r) {
        if (!r.isMovable()) {
            return false;
        }
        return r.getStatus() == DayOffStatus.PENDING
                || !reservations.published(areaOf(r.getEmployee()), weekStart(r.getOffDate()));
    }

    /**
     * Gives days off chosen by a manager (the suggested days off): each becomes an approved request with a note,
     * the schedule is updated if the week was already made, and the person is told. Skips the request rules:
     * this is the manager deciding.
     */
    @Transactional
    public List<DayOffResponse> assignDaysOff(Long areaId, List<DayOffDtos.AssignedDay> items) {
        accessPolicy.requireManagerOf(areaId);
        List<DayOffResponse> result = new ArrayList<>();
        for (DayOffDtos.AssignedDay item : items) {
            Employee e = employeeService.getEmployee(item.employeeId());
            if (e.getArea() == null || !areaId.equals(e.getArea().getId()) || !e.isActive()) {
                throw new BusinessRuleException(e.getFullName() + " isn't active in this area.");
            }
            if (item.date().isBefore(LocalDate.now(zone))) {
                throw new BusinessRuleException("Can't give a day off in the past (" + item.date() + ").");
            }
            if (!clearRejected(e, item.date())) {
                throw new BusinessRuleException(e.getFullName() + " already has a request for " + dayName(item.date())
                        + ". Pick another day.");
            }
            DayOffRequest r = new DayOffRequest();
            r.setEmployee(e);
            r.setOffDate(item.date());
            r.setReason("Day off given by your manager");
            repository.save(r);
            int perWeek = Math.max(1, reservations.usualDaysOff(e, item.date()));
            result.add(approve(r.getId(), perWeek > 1
                    ? "You take " + perWeek + " days off a week, so your manager picked this one for you."
                    : "No day-off request came in, so your manager picked this day for you."));
        }
        return result;
    }

    /**
     * The week people can ask for right now, and its Friday deadline. Each week's requests open on the Saturday
     * nine days before it starts and close at the end of the Friday before it (company time zone).
     */
    public DayOffDtos.RequestWindow window() {
        LocalDate today = portal.today();
        LocalDate open = RequestPortal.openWeek(today);
        RequestPortalSetting setting = portal.setting();
        CurrentUser user = accessPolicy.current();
        // Admins see the company-wide switch; everyone else their area's (a Market Manager: the area they work in).
        Long areaId = user.isAdmin() ? user.areaId() : accessPolicy.restrictToArea(null);
        com.example.schedulingsoftware.area.Area area = areaId == null ? null
                : areaRepository.findById(areaId).orElse(null);
        boolean areaOwn = !user.isAdmin() && area != null && area.getRequestPortalMode() != null;
        PortalMode mode = areaOwn ? area.getRequestPortalMode() : setting.getMode();
        List<LocalDate> weeks = RequestPortal.openWeeks(mode, today);
        LocalDate until = openUntil(area);
        return new DayOffDtos.RequestWindow(requestWindow, open, open.plusDays(6), open.minusDays(3),
                open.plusDays(7).minusDays(9), oneEmergencyPerMonth,
                oneEmergencyPerMonth && emergencyUsed(user.id(), today), mode, weeks,
                areaOwn ? area.getRequestPortalChangedBy() : setting.getChangedBy(),
                areaOwn ? area.getRequestPortalChangedAt() : setting.getChangedAt(), reservations.isEnabled(),
                until, until == null ? null : area.getRequestsOpenedBy(), lastSelfServiceDate(until),
                publishedWeeks(areaId, weekStart(portal.today()).plusWeeks(8)), areaOwn,
                area == null || user.isAdmin() ? null : area.getId(), closedDatesAhead(areaId));
    }

    /** Days every store of the area is closed, from this week through the next eight. */
    private List<LocalDate> closedDatesAhead(Long areaId) {
        if (areaId == null) {
            return List.of();
        }
        List<LocalDate> closed = new ArrayList<>();
        LocalDate monday = weekStart(portal.today());
        for (int i = 0; i <= 8; i++) {
            closed.addAll(reservations.closedDates(areaId, monday.plusWeeks(i)));
        }
        return closed;
    }

    /** Admins: opens or closes the request portal for the whole company, or puts it back on the Friday cycle. */
    @Transactional
    public DayOffDtos.RequestWindow setPortal(PortalMode mode) {
        return setPortal(mode, null);
    }

    /**
     * Opens or closes day-off requests. With an area: for that area only (its manager or an admin; AUTO goes back to
     * the company setting). Without: company-wide (admins only).
     */
    @Transactional
    public DayOffDtos.RequestWindow setPortal(PortalMode mode, Long areaId) {
        CurrentUser user = accessPolicy.current();
        if (areaId == null) {
            if (!user.isAdmin()) {
                throw new AccessDeniedException("Only admins can open or close day-off requests for every area.");
            }
            portal.setMode(mode, user.fullName());
        } else {
            accessPolicy.requireManagerOf(areaId);
            com.example.schedulingsoftware.area.Area area = areaRepository.findById(areaId)
                    .orElseThrow(() -> new ResourceNotFoundException("Area", areaId));
            area.setRequestPortalMode(mode == PortalMode.AUTO ? null : mode);
            area.setRequestPortalChangedBy(mode == PortalMode.AUTO ? null : user.fullName());
            area.setRequestPortalChangedAt(mode == PortalMode.AUTO ? null : java.time.Instant.now());
            areaRepository.saveAndFlush(area);
        }
        if (mode != PortalMode.CLOSED) {
            reservations.reserveUpcoming();
        }
        return window();
    }

    /** Monday of the week open for requests: next week until Friday, the week after from Saturday. */
    static LocalDate openWeek(LocalDate today) {
        return RequestPortal.openWeek(today);
    }

    /** Managers (their own area) and admins: employees may ask up to {@code until}; null goes back to the usual window. */
    @Transactional
    public DayOffDtos.OpenUntilResponse setOpenUntil(Long areaId, LocalDate until) {
        accessPolicy.requireManagerOf(areaId);
        com.example.schedulingsoftware.area.Area area = areaRepository.findById(areaId)
                .orElseThrow(() -> new ResourceNotFoundException("Area", areaId));
        LocalDate today = portal.today();
        if (until != null) {
            if (!until.isAfter(today)) {
                throw new BusinessRuleException("Pick a date after today.");
            }
            if (until.isAfter(today.plusYears(1))) {
                throw new BusinessRuleException("Requests can be opened up to a year ahead.");
            }
        }
        area.setRequestsOpenUntil(until);
        area.setRequestsOpenedBy(until == null ? null : accessPolicy.current().fullName());
        area.setRequestsOpenedAt(until == null ? null : Instant.now());
        return new DayOffDtos.OpenUntilResponse(areaId, until, area.getRequestsOpenedBy());
    }

    /**
     * This week's schedule is already made: people asking for themselves start at next week. A manager or admin can
     * still give someone a day off this week.
     */
    private void checkNotThisWeek(java.util.Collection<LocalDate> dates, boolean selfService) {
        LocalDate nextMonday = weekStart(portal.today()).plusWeeks(1);
        for (LocalDate date : dates) {
            if (date.isBefore(nextMonday)) {
                throw new BusinessRuleException("This week is already made. " + (selfService
                                ? "Ask your manager."
                                : "Change it on the schedule (edit the schedule)."));
            }
        }
    }

    /** The date the area takes requests up to, when a manager opened them further ahead and it hasn't passed. */
    private LocalDate openUntil(com.example.schedulingsoftware.area.Area area) {
        LocalDate until = area == null ? null : area.getRequestsOpenUntil();
        return until != null && !until.isBefore(portal.today()) ? until : null;
    }

    /** The last date someone asking for themselves can pick: two weeks ahead, or further when their area is open. */
    private LocalDate lastSelfServiceDate(LocalDate openUntil) {
        LocalDate usual = weekStart(portal.today()).plusWeeks(SELF_SERVICE_WEEKS_AHEAD).plusDays(6);
        return openUntil != null && openUntil.isAfter(usual) ? openUntil : usual;
    }

    /**
     * Whether someone asking for themselves can ask for this date now: in a week taking requests, or (from next week
     * on) up to the date their manager opened requests until.
     */
    private boolean openForRequests(Employee employee, LocalDate date) {
        LocalDate today = portal.today();
        if (RequestPortal.openWeeks(portal.modeFor(employee.getArea()), today).contains(weekStart(date))) {
            return true;
        }
        LocalDate until = openUntil(employee.getArea());
        return until != null && !date.isAfter(until) && !weekStart(date).isBefore(weekStart(today).plusWeeks(1));
    }

    private void checkWindow(Employee employee, java.util.Collection<LocalDate> dates) {
        LocalDate today = portal.today();
        PortalMode mode = portal.modeFor(employee.getArea());
        LocalDate until = openUntil(employee.getArea());
        if (until != null) {
            for (LocalDate date : dates) {
                if (!openForRequests(employee, date)) {
                    throw new BusinessRuleException("Open " + shortDate(weekStart(today).plusWeeks(1)) + " until " + shortDate(until) + " only.");
                }
            }
            return;
        }
        if (mode == PortalMode.CLOSED) {
            throw new BusinessRuleException("Requests are closed right now. Send an emergency instead.");
        }
        List<LocalDate> open = RequestPortal.openWeeks(mode, today);
        for (LocalDate date : dates) {
            LocalDate week = weekStart(date);
            if (open.contains(week)) {
                continue;
            }
            LocalDate first = open.getFirst();
            LocalDate last = open.getLast();
            if (week.isBefore(first)) {
                throw new BusinessRuleException("Requests for " + shortDate(week) + " are closed. Send an emergency instead.");
            }
            throw new BusinessRuleException("Requests for " + shortDate(week) + " open on Saturday, " + shortDate(week.minusDays(9)) + ".");
        }
    }

    private void checkEmergencyLimit(Employee employee, java.util.Collection<LocalDate> dates) {
        for (LocalDate date : dates) {
            if (emergencyUsed(employee.getId(), date)) {
                throw new BusinessRuleException("You've already used your emergency request for "
                        + date.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.US) + ". Talk to your manager.");
            }
        }
    }

    /**
     * Days off a normal request can get in one week: their usual days off (1 for a 6-day worker, 2 for a 5-day
     * worker), never more than the configured weekly maximum. Anything beyond needs an emergency request.
     */
    private int normalDaysOffPerWeek(Employee employee, LocalDate anyDayInWeek) {
        int usual = 7 - employee.getWorkDaysPerWeek();
        // A day every store is closed that week (a holiday) is one of their days off already.
        int afterHolidays = reservations.usualDaysOff(employee, anyDayInWeek);
        if (afterHolidays < usual) {
            return Math.max(0, Math.min(maxPerWeek, afterHolidays));
        }
        return Math.max(1, Math.min(maxPerWeek, usual));
    }

    /** How many weeks past the current one people asking for themselves can request days off. */
    static final int SELF_SERVICE_WEEKS_AHEAD = 2;

    /** People asking for themselves can only reach the current week and the next two. */
    private void checkHorizon(Employee employee, java.util.Collection<LocalDate> dates) {
        LocalDate until = openUntil(employee.getArea());
        LocalDate lastAllowed = lastSelfServiceDate(until);
        for (LocalDate date : dates) {
            if (date.isAfter(lastAllowed)) {
                throw new BusinessRuleException(until != null && until.equals(lastAllowed)
                        ? "Open until " + shortDate(lastAllowed) + " only."
                        : "Up to " + SELF_SERVICE_WEEKS_AHEAD + " weeks ahead only.");
            }
        }
    }

    /** An emergency request is only for a week with no day left that a normal request could get. */
    /**
     * An emergency is for a day they can't get with a normal request: the day is full or a colleague at their store
     * has it, or they've already used their days off that week. A day still open is asked for normally.
     */
    private void checkEmergencyOnlyWhenFull(Employee employee, java.util.Collection<LocalDate> dates) {
        for (LocalDate date : dates) {
            // A day whose request was turned down can be asked for again as an emergency while requests are open.
            if (rejectedOn(employee, date) && openForRequests(employee, date)) {
                continue;
            }
            // The week's schedule is made: only emergencies can be sent there.
            if (scheduleService.weekMade(areaOf(employee), date)) {
                continue;
            }
            // They already have their usual days off that week (their regular day, or one given by the system) and
            // need this one too: more than 1 day for a 6-day worker, or 2 for a 5-day worker, is an emergency.
            if (hasUsualDaysOff(employee, weekStart(date), date)) {
                continue;
            }
            if (openForNormalRequest(employee, date)) {
                throw new BusinessRuleException(dayName(date) + " is still open: ask for it normally.");
            }
        }
    }

    /**
     * Whether, apart from the given day, they already have as many days off that week as a normal request can get:
     * days they asked for, days held for them, and their regular weekday even before the system has put it in.
     */
    private boolean hasUsualDaysOff(Employee employee, LocalDate monday, LocalDate except) {
        List<DayOffRequest> week = repository.findByEmployeeIdAndOffDateBetween(employee.getId(), monday,
                monday.plusDays(6));
        long have = week.stream()
                .filter(r -> !r.isEmergency() && OPEN_STATUSES.contains(r.getStatus())
                        && !r.getOffDate().equals(except))
                .count();
        for (DayOfWeek regular : employee.getRegularDaysOff()) {
            LocalDate day = monday.plusDays(regular.getValue() - 1L);
            if (!day.equals(except) && week.stream().noneMatch(r -> r.getOffDate().equals(day))) {
                have++;
            }
        }
        return have >= normalDaysOffPerWeek(employee, monday);
    }

    /**
     * Their normal days off that week: the ones they asked for (not emergencies). Days the system holds for them
     * (regular or picked) don't count: a day they choose swaps with them, on a published week too.
     */
    private long usedNormalDays(Employee employee, LocalDate monday) {
        return repository.countByEmployeeIdAndOffDateBetweenAndStatusInAndEmergencyFalseAndReservedFalse(
                employee.getId(), monday, monday.plusDays(6), OPEN_STATUSES);
    }

    /** Every date in the area's published weeks between from and to (about 8 weeks either side of today if open). */
    private List<LocalDate> publishedDays(Long areaId, LocalDate from, LocalDate to) {
        if (areaId == null) {
            return List.of();
        }
        LocalDate today = portal.today();
        LocalDate start = weekStart(from != null ? from : today.minusWeeks(8));
        LocalDate end = to != null ? to : today.plusWeeks(8);
        if (start.isBefore(end.minusWeeks(30))) {
            start = weekStart(end.minusWeeks(30));
        }
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate m = start; !m.isAfter(end); m = m.plusWeeks(1)) {
            if (reservations.published(areaId, m)) {
                m.datesUntil(m.plusDays(7)).forEach(days::add);
            }
        }
        return days;
    }

    /** Weeks (Mondays) from this week to {@code last} whose schedule is made (draft or published) in the area. */
    private List<LocalDate> publishedWeeks(Long areaId, LocalDate last) {
        if (areaId == null || last == null) {
            return List.of();
        }
        List<LocalDate> weeks = new ArrayList<>();
        for (LocalDate m = weekStart(portal.today()); !m.isAfter(last); m = m.plusWeeks(1)) {
            if (reservations.made(areaId, m)) {
                weeks.add(m);
            }
        }
        return weeks;
    }

    /**
     * Admins: people who have more days off in a week than they normally get (today on), e.g. a 6-day worker given 2
     * by an earlier version. Days a manager or admin gave directly ("Given by …") and emergencies don't count. The
     * day the schedule gave them comes first, then the oldest; the rest are extra.
     */
    @Transactional(readOnly = true)
    public List<DayOffDtos.ExtraDaysOff> extraDaysOff() {
        requireAdminUser();
        return findExtraDaysOff().stream().map(Extra::view).toList();
    }

    /**
     * Admins: moves those extra days to the emergency requests, waiting for a manager. Until someone approves them,
     * the person is back on the schedule those days (approving takes them off again). An extra day the system only
     * planned (nobody asked for it, not approved) is simply dropped: they work that day.
     */
    @Transactional
    public DayOffDtos.ExtraDaysMoved moveExtraDaysToEmergency() {
        CurrentUser user = requireAdminUser();
        List<Extra> found = findExtraDaysOff();
        int days = 0;
        for (Extra x : found) {
            for (DayOffRequest r : x.extra()) {
                if (r.isReserved() && r.getStatus() == DayOffStatus.PENDING) {
                    // Only planned by the system, nobody asked for it: it goes, and they work that day.
                    repository.delete(r);
                    repository.flush();
                    scheduleService.revokeApprovedDayOff(r.getEmployee(), r.getOffDate());
                    days++;
                    continue;
                }
                boolean wasApproved = r.getStatus() == DayOffStatus.APPROVED;
                r.setEmergency(true);
                r.setReserved(false);
                r.setRegular(false);
                r.setStatus(DayOffStatus.PENDING);
                r.setReviewedAt(null);
                r.setReviewedBy(null);
                r.setReviewNote(MOVED_NOTE + user.fullName() + ": "
                        + r.getEmployee().getFirstName() + " already had " + x.kept().size() + " day"
                        + (x.kept().size() == 1 ? "" : "s") + " off that week.");
                if (r.getReason() == null || r.getReason().isBlank()
                        || DayOffReservations.RESERVED_REASON.equals(r.getReason())
                        || DayOffReservations.REGULAR_REASON.equals(r.getReason())) {
                    r.setReason("Extra day off");
                }
                repository.flush();
                if (wasApproved) {
                    scheduleService.revokeApprovedDayOff(r.getEmployee(), r.getOffDate());
                }
                days++;
            }
        }
        org.slf4j.LoggerFactory.getLogger(DayOffService.class).info("{} moved {} extra day(s) off of {} people to emergency requests", user.email(), days, found.size());
        return new DayOffDtos.ExtraDaysMoved(found.size(), days, found.stream().map(Extra::view).toList());
    }

    /**
     * Undoes moves made by the first version of {@link #moveExtraDaysToEmergency}, which could take a day someone
     * asked for (still waiting) as extra next to a day the system had only planned: those turn back into the normal
     * request they were, still waiting for a manager. Only ones nobody has decided yet. Runs at start-up; once
     * undone they carry no marker, so it does nothing the next time.
     *
     */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    @Transactional
    public void undoMistakenEmergencyMoves() {
        int n = 0;
        for (DayOffRequest r : repository.findByEmergencyTrueAndStatusAndReviewNoteStartingWith(DayOffStatus.PENDING,
                MOVED_NOTE)) {
            r.setEmergency(false);
            r.setReviewNote(null);
            if ("Extra day off".equals(r.getReason())) {
                r.setReason(null);
            }
            n++;
        }
        if (n > 0) {
            repository.flush();
            org.slf4j.LoggerFactory.getLogger(DayOffService.class)
                    .info("Put {} day(s) moved to emergency requests back to normal requests", n);
        }
    }

    private record Extra(DayOffRequest any, LocalDate week, List<DayOffRequest> kept, List<DayOffRequest> extra) {
        DayOffDtos.ExtraDaysOff view() {
            var e = any.getEmployee();
            return new DayOffDtos.ExtraDaysOff(e.getId(), e.getFullName(),
                    e.getArea() == null ? null : e.getArea().getName(), e.getWorkDaysPerWeek(), week,
                    kept.stream().map(DayOffDtos.WeekDayOff::from).toList(),
                    extra.stream().map(DayOffDtos.WeekDayOff::from).toList());
        }
    }

    private List<Extra> findExtraDaysOff() {
        LocalDate today = portal.today();
        Map<String, List<DayOffRequest>> byPersonWeek = new java.util.TreeMap<>();
        for (DayOffRequest r : repository.findByEmergencyFalseAndStatusInAndOffDateGreaterThanEqual(OPEN_STATUSES,
                today)) {
            Employee e = r.getEmployee();
            if (!e.isActive() || givenDirectly(r)) {
                continue;
            }
            String key = e.getFullName() + "|" + e.getId() + "|" + weekStart(r.getOffDate());
            byPersonWeek.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
        }
        List<Extra> out = new ArrayList<>();
        byPersonWeek.forEach((key, list) -> {
            Employee e = list.getFirst().getEmployee();
            int usual = reservations.usualDaysOff(e, list.getFirst().getOffDate());
            // Real days off: approved ones, and days they asked for themselves. A day the system only planned and
            // nobody approved yet is a placeholder (it goes once their own day is approved), not a second day off.
            List<DayOffRequest> real = list.stream()
                    .filter(r -> r.getStatus() == DayOffStatus.APPROVED || !r.isReserved()).toList();
            List<DayOffRequest> placeholders = list.stream()
                    .filter(r -> r.getStatus() != DayOffStatus.APPROVED && r.isReserved()).toList();
            long approved = real.stream().filter(r -> r.getStatus() == DayOffStatus.APPROVED).count();
            List<DayOffRequest> sorted = real.stream().sorted(java.util.Comparator
                    // Approved first; among approved the day the schedule gave them (regular, then system), among
                    // the ones waiting the day they asked for; then the oldest.
                    .comparing((DayOffRequest r) -> r.getStatus() != DayOffStatus.APPROVED)
                    .thenComparing(r -> r.getStatus() == DayOffStatus.APPROVED ? !r.isRegular() : r.isReserved())
                    .thenComparing(r -> r.getStatus() == DayOffStatus.APPROVED ? !r.isReserved() : false)
                    .thenComparing(r -> r.getCreatedAt() == null ? Instant.EPOCH : r.getCreatedAt())
                    .thenComparing(DayOffRequest::getId)).toList();
            List<DayOffRequest> kept = new ArrayList<>(sorted.subList(0, Math.min(usual, sorted.size())));
            List<DayOffRequest> extra = new ArrayList<>(sorted.subList(kept.size(), sorted.size()));
            // Placeholders are only surplus once enough real days are approved.
            long room = Math.max(0, usual - approved);
            for (int i = 0; i < placeholders.size(); i++) {
                (i < room ? kept : extra).add(placeholders.get(i));
            }
            if (extra.isEmpty()) {
                return;
            }
            out.add(new Extra(list.getFirst(), weekStart(list.getFirst().getOffDate()), kept, extra));
        });
        return out;
    }

    /** A day a manager or admin gave directly (it skipped the usual checks on purpose). */
    private static boolean givenDirectly(DayOffRequest r) {
        String note = r.getReviewNote();
        return note != null && note.startsWith("Given by ") && !note.startsWith("Given by the system");
    }

    private CurrentUser requireAdminUser() {
        CurrentUser user = accessPolicy.current();
        if (!user.isAdmin()) {
            throw new AccessDeniedException("Only admins can do this.");
        }
        return user;
    }

    /** Whether they could get this day with a normal request right now. */
    private boolean openForNormalRequest(Employee employee, LocalDate date) {
        if (date.isBefore(portal.today()) || (requestWindow && !openForRequests(employee, date))) {
            return false;
        }
        LocalDate monday = weekStart(date);
        if (usedNormalDays(employee, monday) >= normalDaysOffPerWeek(employee, monday)) {
            return false;
        }
        boolean taken = takenDays(employee, date, date).stream().anyMatch(t -> t.date().equals(date));
        return !taken && !hasLiveRequest(employee.getId(), date);
    }

    /** The first day in the week they could still get with a normal request, or null when the week is full for them. */
    private LocalDate firstOpenDay(Employee employee, LocalDate monday) {
        LocalDate today = portal.today();
        LocalDate sunday = monday.plusDays(6);
        LocalDate from = monday.isBefore(today) ? today : monday;
        if (from.isAfter(sunday)) {
            return null;
        }
        if (usedNormalDays(employee, monday) >= normalDaysOffPerWeek(employee, monday)) {
            return null;
        }
        java.util.Set<LocalDate> taken = new java.util.HashSet<>();
        takenDays(employee, from, sunday).forEach(t -> taken.add(t.date()));
        for (LocalDate d = from; !d.isAfter(sunday); d = d.plusDays(1)) {
            if ((!requestWindow || openForRequests(employee, d)) && !taken.contains(d)
                    && !hasLiveRequest(employee.getId(), d)) {
                return d;
            }
        }
        return null;
    }

    /**
     * Makes the day free to ask for again: a request that was turned down doesn't block a new one for the same day (it
     * is replaced). Returns false when they still have a live request (waiting or approved) that day.
     */
    /** Their request for that day was turned down (and nothing newer replaced it). */
    private boolean rejectedOn(Employee employee, LocalDate date) {
        return repository.findByEmployeeIdAndOffDate(employee.getId(), date)
                .map(r -> r.getStatus() == DayOffStatus.REJECTED && !ScheduleService.setAside(r)).orElse(false);
    }

    /** Their day off that day was taken back by a manager changing the schedule (and not asked for again since). */
    private boolean takenBackOn(Employee employee, LocalDate date) {
        return repository.findByEmployeeIdAndOffDate(employee.getId(), date)
                .map(r -> ScheduleService.wasTakenBack(r) && !ScheduleService.setAside(r)).orElse(false);
    }

    private boolean clearRejected(Employee employee, LocalDate date) {
        DayOffRequest existing = repository.findByEmployeeIdAndOffDate(employee.getId(), date).orElse(null);
        if (existing == null) {
            return true;
        }
        if (existing.getStatus() != DayOffStatus.REJECTED) {
            return false;
        }
        repository.delete(existing);
        repository.flush();
        return true;
    }

    /** A request that day still waiting or given (one that was turned down doesn't count). */
    private boolean hasLiveRequest(Long employeeId, LocalDate date) {
        return repository.findByEmployeeIdAndOffDate(employeeId, date)
                .map(r -> r.getStatus() != DayOffStatus.REJECTED).orElse(false);
    }

    /** Whether they already have an emergency request (pending or approved) in the month of this date. */
    private boolean emergencyUsed(Long employeeId, LocalDate anyDayInMonth) {
        LocalDate first = anyDayInMonth.withDayOfMonth(1);
        return repository.existsByEmployeeIdAndEmergencyTrueAndAfterTakenBackFalseAndOffDateBetweenAndStatusIn(employeeId, first,
                first.plusMonths(1).minusDays(1), OPEN_STATUSES);
    }

    private static String shortDate(LocalDate d) {
        return d.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, Locale.US) + " " + d.getDayOfMonth();
    }

    /**
     * Days in the range that a colleague at the same store already has off (pending or approved). Employees can only
     * ask about themselves; managers about people in their area.
     */
    @Transactional(readOnly = true)
    public List<TakenDay> takenDays(Long employeeId, LocalDate from, LocalDate to) {
        Employee employee = employeeService.getEmployee(employeeId);
        CurrentUser user = accessPolicy.current();
        if (user.isEmployee() && !employee.getId().equals(user.id())) {
            throw new AccessDeniedException("You can only check your own days off.");
        }
        if (!user.isEmployee()) {
            accessPolicy.requireArea(areaOf(employee));
        }
        return takenDays(employee, from, to);
    }

    /** Days the employee can't ask for normally: same-store days first, then days the area has no one to spare. */
    private List<TakenDay> takenDays(Employee employee, LocalDate from, LocalDate to) {
        if (to.isBefore(from) || from.plusDays(62).isBefore(to)) {
            throw new BusinessRuleException("Pick a range of up to two months.");
        }
        List<TakenDay> result = new ArrayList<>(sameStoreDays(employee, from, to));
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            LocalDate date = d;
            if (result.stream().noneMatch(t -> t.date().equals(date))
                    && scheduleService.dayRoom(employee, date, OPEN_STATUSES, true).full()) {
                result.add(TakenDay.full(date));
            }
        }
        result.sort(java.util.Comparator.comparing(TakenDay::date));
        return result;
    }

    /** Days a colleague at the same home store is off. Floaters aren't tied to a store, so nobody blocks them. */
    private List<TakenDay> sameStoreDays(Employee employee, LocalDate from, LocalDate to) {
        if (employee.getHomeStore() == null) {
            return List.of();
        }
        // A colleague's reserved day isn't shown as taken: asking for it moves their reservation to another day.
        return repository.findSameStore(employee.getHomeStore().getId(), employee.getId(), from, to, OPEN_STATUSES)
                .stream()
                .filter(r -> !movable(r))
                .map(r -> new TakenDay(r.getOffDate(), r.getEmployee().getFirstName(), r.getStatus()))
                .toList();
    }

    private static String fullDayMessage(DayRoom room) {
        String off = room.offNames().isEmpty() ? "" : " (" + String.join(", ", room.offNames().stream().limit(3).toList())
                + (room.offNames().size() > 3 ? " +" + (room.offNames().size() - 3) : "") + " off)";
        return dayName(room.date()) + " is full" + off + ". Pick another day, or send an emergency.";
    }

    private static String dayName(LocalDate date) {
        return date.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.US) + " "
                + date.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US) + " "
                + date.getDayOfMonth();
    }

    @Transactional
    public DayOffResponse approve(Long id, String note) {
        DayOffResponse approved = review(id, DayOffStatus.APPROVED, note);
        return approved.withScheduleUpdate(grant(get(id), true));
    }

    /** Marks the request approved by the system (no manager involved) and applies it like any approval. */
    private DayOffResponse grantAutomatically(DayOffRequest r, String note) {
        if (!r.isEmergency() && emergencyHold.emergencyWaiting(r.getEmployee().getId(), r.getOffDate())) {
            // An emergency is waiting that week: nothing is given by the system, a manager decides this day too.
            emergencyHold.hold(r);
            repository.flush();
            // They asked for this day themselves: the day the system picked for them that week goes.
            emergencyHold.dropSystemDaysOfAskers(r.getEmployee().getId(), r.getOffDate());
            return DayOffResponse.from(r);
        }
        r.setStatus(DayOffStatus.APPROVED);
        r.setReviewNote(note);
        r.setReviewedBy(DayOffRequest.SYSTEM);
        r.setReviewedAt(Instant.now());
        String update = grant(r, false);
        return DayOffResponse.from(r).withScheduleUpdate(update);
    }

    /**
     * Applies an approved day off: colleagues' movable reserved days give way, the schedule (if made) takes them off
     * that day, and their own reserved days that week go back to work.
     *
     * @param notify tell the person (a manager's decision); automatic approvals show in the app straight away
     * @return what changed on an existing schedule, or null
     */
    private String grant(DayOffRequest r, boolean notify) {
        Employee e = r.getEmployee();
        LocalDate date = r.getOffDate();
        // Reserved days of others give way to an approved request: a colleague at the same store, and others in the
        // area if the stores would otherwise be short that day. They get another day reserved.
        // Once the week's schedule is made it's the manager's: colleagues' days don't move by themselves.
        boolean made = scheduleService.weekMade(areaOf(e), date);
        List<DayOffRequest> aside = new ArrayList<>();
        if (!made && e.getHomeStore() != null) {
            repository.findSameStore(e.getHomeStore().getId(), e.getId(), date, date, OPEN_STATUSES).stream()
                    .filter(this::movable).forEach(aside::add);
        }
        aside.forEach(reservations::moveAside);
        for (DayOffRequest other : made ? List.<DayOffRequest>of() : reservedOthersOn(e, date)) {
            if (!scheduleService.dayRoom(e, date, OPEN_STATUSES).full()) {
                break;
            }
            aside.add(other);
            reservations.moveAside(other);
        }
        // A manager or admin approving it on a week that's already made: that day becomes their day off there.
        String update = scheduleService.applyApprovedDayOff(e, date, notify);
        // Days held for them that week go back to work: the ones the system picked and, when they chose this day
        // themselves (not an emergency), their regular day too.
        String message = r.getReviewNote();
        // On a published week too: approving a day they chose (or their emergency) means the day the system held for
        // them goes, so they don't end up with an extra day off (an emergency leaves their regular day alone).
        String back = releasedNote(reservations.trim(e, date, !r.isEmergency(), true, notify));
        if (back != null) {
            message = message == null ? back : message + " " + back;
        }
        if (notify) {
            notifier.dayOffDecided(r, true, message);
        }
        repository.flush();
        aside.forEach(o -> reservations.refill(o.getEmployee(), o.getOffDate()));
        return update;
    }

    /**
     * Approves several pending requests in one go, earliest day first (emergencies first on the same day). Each one is
     * checked against the schedule as it stands after the ones before it, so "only if covered" never approves two
     * people off when the stores can spare one. Requests that can't be approved are left pending, with the reason.
     */
    @Transactional
    public ApproveManyResult approveMany(List<Long> ids, boolean onlyIfCovered) {
        // Work from the ids, not the loaded rows: approving one request can give back (delete and re-reserve) a
        // reserved day that is also in this batch, so each one is looked up again just before it's decided.
        List<Long> order = repository.findAllById(new java.util.LinkedHashSet<>(ids)).stream()
                .sorted(java.util.Comparator.comparing(DayOffRequest::getOffDate)
                        .thenComparing(r -> !r.isEmergency())
                        .thenComparing(DayOffRequest::getId))
                .map(DayOffRequest::getId)
                .toList();
        CurrentUser user = accessPolicy.current();
        List<DayOffResponse> approved = new ArrayList<>();
        List<SkippedRequest> skipped = new ArrayList<>();
        for (Long id : order) {
            DayOffRequest r = repository.findById(id).orElse(null);
            if (r == null) {
                // A reserved day given back because an earlier request in this batch was approved. Nothing to decide.
                continue;
            }
            Employee e = r.getEmployee();
            String why = null;
            if (r.getStatus() != DayOffStatus.PENDING) {
                why = "Already " + r.getStatus().name().toLowerCase() + ".";
            } else if (!user.manages(areaOf(e))) {
                why = "Not in your area.";
            } else if (onlyIfCovered) {
                var impact = scheduleService.dayOffImpact(r.getId());
                if (impact.level() == com.example.schedulingsoftware.schedule.ScheduleDtos.ImpactLevel.SHORT) {
                    why = impact.summary();
                }
            }
            if (why != null) {
                skipped.add(new SkippedRequest(r.getId(), e.getFullName(), r.getOffDate(), why));
            } else {
                approved.add(approve(r.getId(), null));
            }
        }
        return new ApproveManyResult(approved, skipped);
    }

    @Transactional
    public DayOffResponse reject(Long id, String note) {
        boolean held = get(id).isHeldForEmergency();
        DayOffResponse rejected = review(id, DayOffStatus.REJECTED, note);
        DayOffRequest r = get(id);
        if (held) {
            // A day the system had given, held with an emergency and now rejected: they work it (on a schedule
            // already made too). The manager decided the week, so no other day is picked for them.
            scheduleService.revokeApprovedDayOff(r.getEmployee(), r.getOffDate(), true);
            if (!r.isReserved() || r.isRegular()) {
                notifier.dayOffDecided(r, false, r.getReviewNote());
            }
            return rejected;
        }
        notifier.dayOffDecided(r, false, r.getReviewNote());
        reservations.refill(r.getEmployee(), r.getOffDate());
        return rejected;
    }

    /**
     * A manager (of the person's area) or an admin changes a decision already made: approved becomes rejected, or
     * rejected becomes approved. A reason is required; it is kept on the request and sent to the employee. The week's
     * schedule follows: a revoked day off becomes a work day again, a newly approved one is taken off.
     */
    @Transactional
    public DayOffResponse changeDecision(Long id, DayOffStatus newStatus, String reason) {
        DayOffRequest r = get(id);
        CurrentUser user = accessPolicy.current();
        accessPolicy.requireManagerOf(areaOf(r.getEmployee()));
        String why = InputRules.clean(reason);
        if (why == null) {
            throw new BusinessRuleException("Give a reason for changing the decision.");
        }
        if (newStatus == null || newStatus == DayOffStatus.PENDING) {
            throw new BusinessRuleException("A decision can only be changed to approved or rejected.");
        }
        DayOffStatus old = r.getStatus();
        if (old == DayOffStatus.PENDING) {
            throw new BusinessRuleException("This request hasn't been decided yet. Approve or reject it instead.");
        }
        if (old == newStatus) {
            throw new BusinessRuleException("This request is already " + old.name().toLowerCase() + ".");
        }
        if (r.getOffDate().isBefore(LocalDate.now())) {
            throw new BusinessRuleException(dayName(r.getOffDate()) + " has already passed, so the decision can't be "
                    + "changed.");
        }
        r.setPreviousStatus(old);
        r.setStatus(newStatus);
        r.setReviewedBy(user.fullName());
        r.setDecisionChangedBy(user.fullName());
        r.setDecisionChangeReason(why);
        r.setDecisionChangedAt(Instant.now());
        r.setReviewedAt(Instant.now());
        repository.flush();

        // A manager's decision: the made week follows it for this person's day (nobody else's day moves).
        String update = newStatus == DayOffStatus.APPROVED
                ? scheduleService.applyApprovedDayOff(r.getEmployee(), r.getOffDate(), true)
                : scheduleService.revokeApprovedDayOff(r.getEmployee(), r.getOffDate(), true);
        notifier.dayOffDecisionChanged(r, newStatus == DayOffStatus.APPROVED, why);
        if (newStatus == DayOffStatus.APPROVED) {
            reservations.trim(r.getEmployee(), r.getOffDate(), !r.isEmergency(), false, true);
        } else {
            reservations.refill(r.getEmployee(), r.getOffDate());
        }
        return DayOffResponse.from(r).withScheduleUpdate(update);
    }

    /**
     * Someone changed their mind: their normal day off moves to another day of the same week. The new day goes through
     * the same checks as a new request (store covered, one person per store, the request window), so a day that still
     * has room is given straight away, with no emergency request. If the new day can't be given, nothing changes:
     * they keep the day they had.
     */
    @Transactional
    public DayOffResponse move(Long id, LocalDate newDate) {
        DayOffRequest r = get(id);
        if (r.getEmployee().getArea() != null) {
            areaRepository.lockById(r.getEmployee().getArea().getId());
        }
        CurrentUser user = accessPolicy.current();
        Employee e = r.getEmployee();
        boolean own = e.getId().equals(user.id());
        if (!own) {
            if (user.isEmployee()) {
                throw new AccessDeniedException("You can only change your own days off.");
            }
            accessPolicy.requireManagerOf(areaOf(e));
        }
        if (newDate == null) {
            throw new BusinessRuleException("Pick the new day.");
        }
        if (r.isEmergency() || r.isReserved()) {
            throw new BusinessRuleException(r.isEmergency()
                    ? "Emergencies can't be moved. Withdraw it and ask again."
                    : "Just pick the day you want.");
        }
        if (r.getStatus() == DayOffStatus.REJECTED) {
            throw new BusinessRuleException("This request was turned down, so there's no day off to move.");
        }
        LocalDate old = r.getOffDate();
        if (old.isBefore(LocalDate.now())) {
            throw new BusinessRuleException(dayName(old) + " has already passed, so it can't be moved.");
        }
        if (newDate.equals(old)) {
            throw new BusinessRuleException("That's already your day off.");
        }
        if (!weekStart(newDate).equals(weekStart(old))) {
            throw new BusinessRuleException("A day off can only move to another day of the same week.");
        }
        // A day that's taken (a colleague at the store) or full stays that way: checked before the old day is given
        // back, so a refused move never touches the day they have.
        String why = whyNotCovered(e, new TreeSet<>(List.of(newDate)));
        if (why != null) {
            throw new BusinessRuleException(why.replace("For something urgent, send an emergency request.",
                    "Pick another day, or keep " + dayName(old) + "."));
        }
        String reason = r.getReason();
        boolean wasApproved = r.getStatus() == DayOffStatus.APPROVED;
        // Give the old day back first, so it doesn't count against the weekly limit. If the new day fails its checks,
        // the whole change is rolled back and they keep the old day.
        repository.delete(r);
        repository.flush();
        if (wasApproved) {
            scheduleService.revokeApprovedDayOff(e, old);
        }
        List<DayOffResponse> created = create(new CreateDayOffRequest(e.getId(), List.of(newDate), reason, false, null));
        return created.get(0);
    }

    /** Employees can withdraw a request while it is still pending. */
    @Transactional
    public void cancel(Long id) {
        DayOffRequest r = get(id);
        CurrentUser user = accessPolicy.current();
        boolean own = r.getEmployee().getId().equals(user.id());
        if (!own) {
            accessPolicy.requireManagerOf(areaOf(r.getEmployee()));
        }
        if (r.getEmployee().getArea() != null) {
            areaRepository.lockById(r.getEmployee().getArea().getId());
        }
        Employee e = r.getEmployee();
        LocalDate date = r.getOffDate();
        if (r.getStatus() == DayOffStatus.REJECTED) {
            throw new BusinessRuleException("This request wasn't given, so there's nothing to cancel.");
        }
        if (date.isBefore(portal.today())) {
            throw new BusinessRuleException(dayName(date) + " has already passed, so it can't be cancelled.");
        }
        if (own && r.isReserved()) {
            throw new BusinessRuleException(r.isRegular()
                    ? "It's your regular day. Pick another day instead."
                    : "Just pick the day you want.");
        }
        if (r.getStatus() == DayOffStatus.APPROVED && scheduleService.weekMade(areaOf(e), date)) {
            // The week's schedule is made: it's the manager's now, changed on the schedule itself.
            throw new BusinessRuleException(own
                    ? "Schedule already made. Ask your manager."
                    : "Schedule already made: change it there.");
        }
        if (!own && r.getStatus() == DayOffStatus.APPROVED) {
            notifier.dayOffDecided(r, false, "Cancelled by " + user.fullName() + ". You work that day.");
        }
        repository.delete(r);
        repository.flush();
        // Their regular day (or a day the system picks) comes back for that week, so they keep their days off.
        reservations.refill(e, date);
    }

    private DayOffResponse review(Long id, DayOffStatus newStatus, String note) {
        DayOffRequest r = get(id);
        // Managers decide on their own days off too (no admin needed): requireManagerOf covers their own area.
        accessPolicy.requireManagerOf(areaOf(r.getEmployee()));
        if (r.getStatus() != DayOffStatus.PENDING) {
            throw new BusinessRuleException("This request was already " + r.getStatus().name().toLowerCase() + ".");
        }
        r.setStatus(newStatus);
        r.setHeldForEmergency(false);
        r.setReviewNote(InputRules.clean(note));
        r.setReviewedBy(accessPolicy.current().fullName());
        r.setReviewedAt(Instant.now());
        return DayOffResponse.from(r);
    }

    private DayOffRequest get(Long id) {
        return repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Day-off request", id));
    }

    private static Long areaOf(Employee e) {
        return e.getArea() == null ? null : e.getArea().getId();
    }

    public static LocalDate weekStart(LocalDate date) {
        return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }
}
