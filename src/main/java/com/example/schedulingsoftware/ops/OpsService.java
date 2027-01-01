package com.example.schedulingsoftware.ops;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.auth.AccessPolicy;
import com.example.schedulingsoftware.auth.CurrentUser;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.common.ResourceNotFoundException;
import com.example.schedulingsoftware.dayoff.DayOffService;
import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.employee.EmployeeRepository;
import com.example.schedulingsoftware.ops.OpsDtos.DayView;
import com.example.schedulingsoftware.ops.OpsDtos.SaveDayRequest;
import com.example.schedulingsoftware.ops.OpsDtos.StopRef;
import com.example.schedulingsoftware.ops.OpsDtos.TaskInput;
import com.example.schedulingsoftware.ops.OpsDtos.TaskView;
import com.example.schedulingsoftware.ops.OpsDtos.UpdateTaskRequest;
import com.example.schedulingsoftware.schedule.DayType;
import com.example.schedulingsoftware.schedule.ScheduleEntry;
import com.example.schedulingsoftware.schedule.WeeklySchedule;
import com.example.schedulingsoftware.schedule.WeeklyScheduleRepository;
import com.example.schedulingsoftware.store.Store;
import com.example.schedulingsoftware.store.StoreRepository;

import lombok.RequiredArgsConstructor;

/**
 * Operations people (and Trainers, and managers acting as Operations): the stores they go to each day and the task
 * list the schedule maker writes for them. The schedule maker (the area's managers, admins) plans the day; the
 * person reports on each task from their profile. Both are kept by person and date, apart from the week's schedule.
 */
@Service
@RequiredArgsConstructor
public class OpsService {

    private final OpsStopRepository stops;
    private final OpsTaskRepository tasks;
    private final EmployeeRepository employees;
    private final StoreRepository storeRepository;
    private final WeeklyScheduleRepository schedules;
    private final AccessPolicy accessPolicy;
    private final com.example.schedulingsoftware.notify.ScheduleNotifier notifier;

    /** "employeeId|date", the key the schedule uses for a person's day. */
    public static String key(Long employeeId, LocalDate date) {
        return employeeId + "|" + date;
    }

    // ---------- For the schedule ----------

    /** Each person's stores per day between two dates, in order, keyed by {@link #key}. */
    @Transactional(readOnly = true)
    public Map<String, List<Store>> storesByDay(Collection<Long> employeeIds, LocalDate from, LocalDate to) {
        Map<String, List<Store>> byDay = new HashMap<>();
        if (employeeIds.isEmpty()) {
            return byDay;
        }
        for (OpsStop s : stops.findForPeople(employeeIds, from, to)) {
            byDay.computeIfAbsent(key(s.getEmployee().getId(), s.getWorkDate()), k -> new ArrayList<>())
                    .add(s.getStore());
        }
        return byDay;
    }

    /** Each person's tasks per day between two dates as {done, total}, keyed by {@link #key}. */
    @Transactional(readOnly = true)
    public Map<String, int[]> taskCounts(Collection<Long> employeeIds, LocalDate from, LocalDate to) {
        Map<String, int[]> counts = new HashMap<>();
        if (employeeIds.isEmpty()) {
            return counts;
        }
        for (OpsTask t : tasks.findForPeople(employeeIds, from, to)) {
            int[] c = counts.computeIfAbsent(key(t.getEmployee().getId(), t.getWorkDate()), k -> new int[2]);
            if (t.getStatus() == OpsTaskStatus.DONE) {
                c[0]++;
            }
            c[1]++;
        }
        return counts;
    }

    /** The first store of someone's day, if any (for one-line labels like "Visit Oceanside"). */
    @Transactional(readOnly = true)
    public Optional<Store> firstStore(Long employeeId, LocalDate date) {
        return stops.findDay(employeeId, date).stream().findFirst().map(OpsStop::getStore);
    }

    /** Stops at an area's stores by people from other areas, by day. */
    @Transactional(readOnly = true)
    public List<OpsStop> visitsInto(Long areaId, LocalDate from, LocalDate to) {
        return stops.findVisitsInto(areaId, from, to);
    }

    /** Adds a store to someone's day (nothing happens when it is already there). No access check: callers do it. */
    @Transactional
    public void addStop(Employee person, LocalDate date, Store store) {
        List<OpsStop> day = stops.findDay(person.getId(), date);
        if (day.stream().noneMatch(s -> s.getStore().getId().equals(store.getId()))) {
            stops.save(new OpsStop(person, date, store, day.size()));
        }
    }

    /** Sets the stores of someone's day, in order. No access check: callers do it. */
    @Transactional
    public void setStops(Employee person, LocalDate date, List<Store> wanted) {
        List<OpsStop> day = stops.findDay(person.getId(), date);
        Map<Long, OpsStop> byStore = day.stream()
                .collect(Collectors.toMap(s -> s.getStore().getId(), Function.identity(), (a, b) -> a));
        Map<Long, Store> keep = new LinkedHashMap<>();
        wanted.forEach(s -> keep.putIfAbsent(s.getId(), s));
        List<OpsStop> gone = day.stream().filter(s -> !keep.containsKey(s.getStore().getId())).toList();
        stops.deleteAll(gone);
        stops.flush();
        int position = 0;
        for (Store store : keep.values()) {
            OpsStop stop = byStore.get(store.getId());
            if (stop == null) {
                stops.save(new OpsStop(person, date, store, position));
            } else {
                stop.setPosition(position);
            }
            position++;
        }
        // A task written for a store they no longer go to that day stays on the list, without the store.
        if (!gone.isEmpty()) {
            tasks.findDay(person.getId(), date).stream()
                    .filter(t -> t.getStore() != null && !keep.containsKey(t.getStore().getId()))
                    .forEach(t -> t.setStore(null));
        }
    }

    // ---------- The schedule maker ----------

    /** Someone's day as planned: stores and tasks, with what they reported. For the people who make their schedule. */
    @Transactional(readOnly = true)
    public DayView day(Long employeeId, LocalDate date) {
        Employee person = person(employeeId);
        requireScheduleMaker(person);
        return view(person, date);
    }

    /**
     * The Operations board for a week (Monday; this week when null): every active Operations person, Trainer and
     * manager acting as Operations whose schedule the viewer makes (admins: everyone; managers: their areas), A to
     * Z, each with the week's seven days: work or off, the stores, the tasks and what was reported on them.
     */
    @Transactional(readOnly = true)
    public OpsDtos.Board board(LocalDate requestedWeek) {
        CurrentUser me = accessPolicy.current();
        if (!me.isAdmin() && !me.isManager()) {
            throw new AccessDeniedException("Only managers and admins see the Operations board.");
        }
        LocalDate monday = DayOffService.weekStart(requestedWeek == null ? LocalDate.now() : requestedWeek);
        List<LocalDate> dates = new ArrayList<>();
        for (int d = 0; d < 7; d++) {
            dates.add(monday.plusDays(d));
        }
        List<OpsDtos.BoardRow> rows = employees.findAll().stream()
                .filter(e -> e.isActive() && e.isStoreless() && isScheduleMaker(me, e))
                .sorted(java.util.Comparator.comparing(Employee::getFullName, String.CASE_INSENSITIVE_ORDER))
                .map(e -> new OpsDtos.BoardRow(e.getId(), e.getFullName(), e.getRole().name(),
                        e.getArea() == null ? null : e.getArea().getId(),
                        areaNames(e),
                        dates.stream().map(date -> view(e, date)).toList()))
                .toList();
        return new OpsDtos.Board(monday, dates, rows);
    }

    /**
     * Saves someone's day. The schedule maker sets the stores (any number, any area) and the task list. The person
     * themselves may only change the stores of a day they work on a published week.
     */
    @Transactional
    public DayView saveDay(Long employeeId, LocalDate date, SaveDayRequest request) {
        Employee person = person(employeeId);
        CurrentUser me = accessPolicy.current();
        boolean maker = isScheduleMaker(me, person);
        if (!maker) {
            if (!person.getId().equals(me.id())) {
                throw new AccessDeniedException("Only the area's manager or an admin can do this.");
            }
            if (!Boolean.TRUE.equals(workingOnPublished(person, date))) {
                throw new BusinessRuleException("You can mark store visits on the days you work, once the week is published.");
            }
        }
        if (!person.isStoreless()) {
            throw new BusinessRuleException("Store visits and tasks are for Operations and Trainers.");
        }
        if (request.storeIds() != null) {
            List<Store> wanted = new ArrayList<>();
            for (Long storeId : request.storeIds()) {
                Store store = storeRepository.findById(storeId)
                        .orElseThrow(() -> new ResourceNotFoundException("Store", storeId));
                requireVisitable(person, store);
                wanted.add(store);
            }
            setStops(person, date, wanted);
            stops.flush();
        }
        if (maker && request.tasks() != null) {
            saveTasks(person, date, request.tasks(), me);
        }
        return view(person, date);
    }

    /**
     * Operations and Trainers go to any store in any area. A manager acting as Operations: a store of their own
     * area, or of another area they manage.
     */
    public void requireVisitable(Employee person, Store store) {
        Long storeArea = store.getArea().getId();
        Long home = person.getArea() == null ? null : person.getArea().getId();
        if (!store.isActive() || !(person.isRoaming() || storeArea.equals(home)
                || person.managedAreaIds().contains(storeArea))) {
            throw new BusinessRuleException(store.getName() + " can't be visited from this schedule.");
        }
    }

    private void saveTasks(Employee person, LocalDate date, List<TaskInput> wanted, CurrentUser me) {
        List<OpsTask> current = tasks.findDay(person.getId(), date);
        Map<Long, OpsTask> byId = current.stream().collect(Collectors.toMap(OpsTask::getId, Function.identity()));
        Map<Long, Store> dayStores = new HashMap<>();
        stops.findDay(person.getId(), date).forEach(s -> dayStores.put(s.getStore().getId(), s.getStore()));
        List<OpsTask> kept = new ArrayList<>();
        int position = 0;
        for (TaskInput in : wanted) {
            String title = in.title() == null ? "" : in.title().strip().replaceAll("\\s+", " ");
            if (title.isEmpty()) {
                continue;
            }
            OpsTask task = in.id() == null ? null : byId.get(in.id());
            if (task == null) {
                task = new OpsTask();
                task.setEmployee(person);
                task.setWorkDate(date);
                task.setCreatedBy(me.fullName());
            }
            task.setTitle(title);
            // A task is for one of the day's stores, or for none.
            task.setStore(in.storeId() == null ? null : dayStores.get(in.storeId()));
            task.setPosition(position++);
            kept.add(tasks.save(task));
        }
        tasks.deleteAll(current.stream().filter(t -> !kept.contains(t)).toList());
        tasks.flush();
    }

    // ---------- The person ----------

    /**
     * The signed-in person's own days from this week's Monday for two weeks: every day that has a store or a task
     * (their plan is theirs to see as soon as it is written: it doesn't wait for the area's week to be published),
     * and the days they work on a published week. Work or off is only said for published weeks.
     */
    @Transactional(readOnly = true)
    public List<DayView> mine() {
        Employee person = person(accessPolicy.current().id());
        LocalDate from = DayOffService.weekStart(LocalDate.now());
        List<DayView> days = new ArrayList<>();
        if (!person.isStoreless()) {
            return days;
        }
        for (int d = 0; d < 14; d++) {
            LocalDate date = from.plusDays(d);
            DayView day = view(person, date);
            Boolean works = workingOnPublished(person, date);
            if (Boolean.TRUE.equals(works) || !day.stores().isEmpty() || !day.tasks().isEmpty()) {
                days.add(new DayView(day.employeeId(), day.employeeName(), day.date(), works, day.stores(),
                        day.tasks()));
            }
        }
        return days;
    }

    /**
     * Reports on a task: in progress, done, not done, and a note. The person themselves, or the people who make
     * their schedule.
     */
    @Transactional
    public TaskView updateTask(Long taskId, UpdateTaskRequest request) {
        OpsTask task = tasks.findById(taskId).orElseThrow(() -> new ResourceNotFoundException("Task", taskId));
        Employee person = task.getEmployee();
        CurrentUser me = accessPolicy.current();
        if (!isScheduleMaker(me, person) && !person.getId().equals(me.id())) {
            throw new AccessDeniedException("You can only update your own tasks.");
        }
        OpsTaskStatus statusBefore = task.getStatus();
        String noteBefore = task.getNote();
        if (request.status() != null) {
            task.setStatus(request.status());
        }
        if (request.note() != null) {
            String note = request.note().strip();
            task.setNote(note.isEmpty() ? null : note);
        }
        task.setStatusAt(Instant.now());
        task.setStatusBy(me.fullName());
        TaskView saved = taskView(tasks.save(task));
        if (person.getId().equals(me.id())) {
            tellScheduleMakers(person, task, statusBefore, noteBefore);
        }
        return saved;
    }

    /**
     * The person's own report goes to the people who make their schedule when it needs their eyes: a task that
     * could not be done, or a note saying what happened. Plain "in progress" and "done" only show on the board,
     * so a day of ticking tasks off doesn't send a message each time.
     */
    private void tellScheduleMakers(Employee person, OpsTask task, OpsTaskStatus statusBefore, String noteBefore) {
        boolean nowNotDone = task.getStatus() == OpsTaskStatus.NOT_DONE && statusBefore != OpsTaskStatus.NOT_DONE;
        boolean newNote = task.getNote() != null && !task.getNote().equals(noteBefore);
        if (!nowNotDone && !newNote) {
            return;
        }
        String what = switch (task.getStatus()) {
            case NOT_DONE -> "Not done";
            case IN_PROGRESS -> "In progress";
            case DONE -> "Done";
            case TODO -> "Note";
        };
        notifier.opsReport(person, scheduleMakersOf(person), what, task.getTitle(),
                task.getStore() == null ? null : task.getStore().getName(), task.getWorkDate(), task.getNote());
    }

    /** The managers and Market Managers of the person's areas; the admins when those areas have none. */
    private List<Employee> scheduleMakersOf(Employee person) {
        java.util.Set<Long> areaIds = areasOf(person);
        List<Employee> managers = areaIds.isEmpty() ? List.of()
                : employees.findByActiveTrueAndRoleIn(java.util.EnumSet.of(
                        com.example.schedulingsoftware.employee.Role.MANAGER,
                        com.example.schedulingsoftware.employee.Role.MARKET_MANAGER)).stream()
                        .filter(m -> m.managedAreaIds().stream().anyMatch(areaIds::contains)).toList();
        return managers.isEmpty()
                ? employees.findByActiveTrueAndRoleIn(java.util.EnumSet.of(com.example.schedulingsoftware.employee.Role.ADMIN))
                : managers;
    }

    // ---------- Helpers ----------

    private Employee person(Long employeeId) {
        return employees.findById(employeeId).orElseThrow(() -> new ResourceNotFoundException("Employee", employeeId));
    }

    /**
     * The areas whose managers plan this person's days: every area an Operations person or Trainer belongs to; the
     * home area of a manager acting as Operations.
     */
    private static java.util.Set<Long> areasOf(Employee person) {
        java.util.Set<Long> ids = new java.util.TreeSet<>(person.opsAreaIds());
        if (person.getArea() != null) {
            ids.add(person.getArea().getId());
        }
        return ids;
    }

    private static boolean isScheduleMaker(CurrentUser me, Employee person) {
        return me.isAdmin() || areasOf(person).stream().anyMatch(me::manages);
    }

    private void requireScheduleMaker(Employee person) {
        if (!isScheduleMaker(accessPolicy.current(), person)) {
            throw new AccessDeniedException("Only the area's manager or an admin can do this.");
        }
    }

    /** "LA, San Diego": the home area first, then the other areas an Operations person belongs to; null without any. */
    private static String areaNames(Employee e) {
        List<String> names = new ArrayList<>();
        if (e.getArea() != null) {
            names.add(e.getArea().getName());
        }
        if (e.isRoaming()) {
            e.getManagedAreas().stream().map(a -> a.getName()).filter(n -> !names.contains(n)).sorted()
                    .forEach(names::add);
        }
        return names.isEmpty() ? null : String.join(", ", names);
    }

    private Optional<WeeklySchedule> mainSchedule(Employee person, LocalDate weekStart) {
        return person.getArea() == null ? Optional.empty()
                : schedules.findByAreaIdAndWeekStart(person.getArea().getId(), weekStart);
    }

    /** Whether they work that day on their week's main schedule; null when the week isn't made (or they aren't on it). */
    private Boolean working(Employee person, LocalDate date, boolean publishedOnly) {
        return mainSchedule(person, DayOffService.weekStart(date))
                .filter(s -> !publishedOnly || s.getPublishedAt() != null)
                .flatMap(s -> s.getEntries().stream()
                        .filter(e -> e.getEmployee().getId().equals(person.getId()) && e.getWorkDate().equals(date))
                        .findFirst())
                .map(ScheduleEntry::getType)
                .map(type -> type == DayType.WORK)
                .orElse(null);
    }

    private Boolean workingOnPublished(Employee person, LocalDate date) {
        return working(person, date, true);
    }

    private DayView view(Employee person, LocalDate date) {
        List<StopRef> stores = stops.findDay(person.getId(), date).stream().map(s -> stopRef(s.getStore())).toList();
        List<TaskView> list = tasks.findDay(person.getId(), date).stream().map(OpsService::taskView).toList();
        return new DayView(person.getId(), person.getFullName(), date, working(person, date, false), stores, list);
    }

    public static StopRef stopRef(Store store) {
        return new StopRef(store.getId(), store.getName(), store.getDisplayColor(), store.getArea().getId(),
                store.getArea().getName());
    }

    private static TaskView taskView(OpsTask t) {
        Store store = t.getStore();
        return new TaskView(t.getId(), t.getTitle(), store == null ? null : store.getId(),
                store == null ? null : store.getName(), store == null ? null : store.getDisplayColor(), t.getStatus(),
                t.getNote(), t.getStatusAt(), t.getStatusBy());
    }
}
