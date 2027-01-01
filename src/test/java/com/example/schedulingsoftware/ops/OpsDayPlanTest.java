package com.example.schedulingsoftware.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.area.AreaDtos.AreaRequest;
import com.example.schedulingsoftware.area.AreaService;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.dayoff.DayOffService;
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeRequest;
import com.example.schedulingsoftware.employee.EmployeeService;
import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.ops.OpsDtos.DayView;
import com.example.schedulingsoftware.ops.OpsDtos.SaveDayRequest;
import com.example.schedulingsoftware.ops.OpsDtos.StopRef;
import com.example.schedulingsoftware.ops.OpsDtos.TaskInput;
import com.example.schedulingsoftware.ops.OpsDtos.TaskView;
import com.example.schedulingsoftware.ops.OpsDtos.UpdateTaskRequest;
import com.example.schedulingsoftware.schedule.DayType;
import com.example.schedulingsoftware.schedule.ScheduleDtos.DayCell;
import com.example.schedulingsoftware.schedule.ScheduleDtos.ScheduleResponse;
import com.example.schedulingsoftware.schedule.ScheduleService;
import com.example.schedulingsoftware.store.StoreDtos.StoreRequest;
import com.example.schedulingsoftware.store.StoreService;
import com.example.schedulingsoftware.support.TestUsers;

/**
 * Operations people's day plan: the schedule maker gives them any number of stores in any area and a task list;
 * the person reports on each task. Tasks are for the two of them only.
 */
@SpringBootTest
@Transactional
class OpsDayPlanTest {

    @Autowired AreaService areaService;
    @Autowired StoreService storeService;
    @Autowired EmployeeService employeeService;
    @Autowired ScheduleService scheduleService;
    @Autowired OpsService opsService;

    Long area;
    Long otherArea;
    Long north;
    Long south;
    Long far;
    Long ann;
    Long ops;
    Long boss;
    @org.springframework.beans.factory.annotation.Autowired
    com.example.schedulingsoftware.notify.NotificationRepository notifications;

    private List<com.example.schedulingsoftware.notify.Notification> notificationsTo(Long employeeId) {
        return notifications.findAll().stream()
                .filter(n -> n.getEmployee() != null && n.getEmployee().getId().equals(employeeId)
                        && n.getChannel() == com.example.schedulingsoftware.notify.NotificationChannel.EMAIL)
                .toList();
    }
    final LocalDate week = DayOffService.weekStart(LocalDate.now()).plusWeeks(1);

    @BeforeEach
    void setUp() {
        TestUsers.signInAsAdmin();
        area = areaService.create(new AreaRequest("Plan Area", null, true)).id();
        otherArea = areaService.create(new AreaRequest("Far Area", null, true)).id();
        north = storeService.create(new StoreRequest(area, "North", "PN", null, 1, true, null, null)).id();
        south = storeService.create(new StoreRequest(area, "South", "PS", null, 1, true, null, null)).id();
        far = storeService.create(new StoreRequest(otherArea, "Faraway", "PF", null, 1, true, null, null)).id();
        ann = employeeService.create(person("PL-1", "Ann", Role.EMPLOYEE, area, north)).employee().id();
        employeeService.create(person("PL-2", "Ben", Role.EMPLOYEE, area, south));
        employeeService.create(person("PL-3", "Cal", Role.EMPLOYEE, otherArea, far));
        ops = employeeService.create(person("PL-4", "Olga", Role.OPERATIONS, area, null)).employee().id();
        boss = employeeService.create(person("PL-5", "Mae", Role.MANAGER, area, north)).employee().id();
    }

    @AfterEach
    void signOut() {
        TestUsers.signOut();
    }

    private EmployeeRequest person(String code, String first, Role role, Long areaId, Long store) {
        return new EmployeeRequest(code, first, "Plan", code.toLowerCase() + "@t.example", null, role, areaId, store, 6,
                true, false, null, null, null, null, null, null, null, null, null);
    }

    private static DayCell cell(ScheduleResponse s, Long employeeId, LocalDate date) {
        return s.rows().stream().filter(r -> r.employeeId().equals(employeeId)).findFirst().orElseThrow()
                .days().stream().filter(c -> c.date().equals(date)).findFirst().orElseThrow();
    }

    private LocalDate aWorkDay(ScheduleResponse s) {
        return s.rows().stream().filter(r -> r.employeeId().equals(ops)).findFirst().orElseThrow()
                .days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow().date();
    }

    private SaveDayRequest plan() {
        return new SaveDayRequest(List.of(north, far, south),
                List.of(new TaskInput(null, "  Check   price tags ", north), new TaskInput(null, "Count the cash drawer", null),
                        new TaskInput(null, "Audit displays", far)));
    }

    @Test
    void theScheduleMakerGivesAnyNumberOfStoresInAnyAreaAndATaskList() {
        ScheduleResponse s = scheduleService.generate(area, week, true);
        LocalDate day = aWorkDay(s);

        DayView saved = opsService.saveDay(ops, day, plan());
        assertThat(saved.stores()).extracting(StopRef::storeName).containsExactly("North", "Faraway", "South");
        assertThat(saved.tasks()).extracting(TaskView::title)
                .containsExactly("Check price tags", "Count the cash drawer", "Audit displays");
        assertThat(saved.tasks()).extracting(TaskView::storeName).containsExactly("North", null, "Faraway");
        assertThat(saved.tasks()).allMatch(t -> t.status() == OpsTaskStatus.TODO);

        // The schedule shows every store on their day, and (to the schedule maker only) how far the list is.
        DayCell c = cell(scheduleService.find(area, week).orElseThrow(), ops, day);
        assertThat(c.visits()).extracting(StopRef::storeName).containsExactly("North", "Faraway", "South");
        assertThat(c.visitStoreName()).isEqualTo("North");
        assertThat(c.storeId()).as("never placed at a store").isNull();
        assertThat(c.tasksDone()).isZero();
        assertThat(c.tasksTotal()).isEqualTo(3);

        // The other area's schedule shows the visit to its store.
        scheduleService.generate(otherArea, week, true);
        assertThat(scheduleService.find(otherArea, week).orElseThrow().visitors())
                .singleElement().satisfies(v -> {
                    assertThat(v.employeeId()).isEqualTo(ops);
                    assertThat(v.storeName()).isEqualTo("Faraway");
                    assertThat(v.date()).isEqualTo(day);
                });

        // Rebuilding the week keeps the plan; a day off just hides the stores.
        s = scheduleService.generate(area, week, true);
        assertThat(opsService.day(ops, day).tasks()).hasSize(3);
        DayCell again = cell(s, ops, day);
        if (again.type() == DayType.WORK) {
            assertThat(again.visits()).hasSize(3);
        }
    }

    @Test
    void tasksAreForThePersonAndTheScheduleMakerOnly() {
        ScheduleResponse s = scheduleService.generate(area, week, true);
        LocalDate day = aWorkDay(s);
        opsService.saveDay(ops, day, plan());
        Long taskId = opsService.day(ops, day).tasks().getFirst().id();

        // Their plan is theirs to see as soon as it is written, before the area's week is published: the stores and
        // the list (work or off isn't said yet), and they can already say a task is in progress.
        TestUsers.signInAs(ops, Role.OPERATIONS, area);
        DayView early = opsService.mine().stream().filter(d -> d.date().equals(day)).findFirst().orElseThrow();
        assertThat(early.working()).isNull();
        assertThat(early.tasks()).hasSize(3);
        assertThat(opsService.updateTask(taskId, new UpdateTaskRequest(OpsTaskStatus.IN_PROGRESS, "Started")).status())
                .isEqualTo(OpsTaskStatus.IN_PROGRESS);
        assertThatThrownBy(() -> opsService.board(week)).isInstanceOf(AccessDeniedException.class);

        // The schedule maker's board: Olga's week, with that day's stores, tasks and what she reported.
        TestUsers.signInAsAdmin();
        var board = opsService.board(week.plusDays(3));
        assertThat(board.weekStart()).isEqualTo(week);
        assertThat(board.dates()).hasSize(7);
        var row = board.rows().stream().filter(r -> r.employeeId().equals(ops)).findFirst().orElseThrow();
        assertThat(row.areaName()).isEqualTo("Plan Area");
        DayView onBoard = row.days().stream().filter(d -> d.date().equals(day)).findFirst().orElseThrow();
        assertThat(onBoard.stores()).hasSize(3);
        assertThat(onBoard.tasks().getFirst().status()).isEqualTo(OpsTaskStatus.IN_PROGRESS);
        assertThat(onBoard.tasks().getFirst().note()).isEqualTo("Started");
        assertThat(board.rows()).extracting(OpsDtos.BoardRow::name).doesNotContain("Ann Plan");
        scheduleService.publish(s.id());

        // A colleague sees the stores on the schedule, but nothing about the tasks.
        TestUsers.signInAs(ann, Role.EMPLOYEE, area);
        DayCell seen = cell(scheduleService.find(area, week).orElseThrow(), ops, day);
        assertThat(seen.visits()).hasSize(3);
        assertThat(seen.tasksTotal()).isNull();
        assertThat(opsService.mine()).isEmpty();
        assertThatThrownBy(() -> opsService.day(ops, day)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> opsService.updateTask(taskId, new UpdateTaskRequest(OpsTaskStatus.DONE, null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> opsService.saveDay(ops, day, plan())).isInstanceOf(AccessDeniedException.class);

        // The person sees their days and reports on each task.
        TestUsers.signInAs(ops, Role.OPERATIONS, area);
        DayView mine = opsService.mine().stream().filter(d -> d.date().equals(day)).findFirst().orElseThrow();
        assertThat(mine.working()).isTrue();
        assertThat(mine.tasks()).hasSize(3);
        TaskView done = opsService.updateTask(taskId, new UpdateTaskRequest(OpsTaskStatus.DONE, " All tags fixed "));
        assertThat(done.status()).isEqualTo(OpsTaskStatus.DONE);
        assertThat(done.note()).isEqualTo("All tags fixed");
        assertThat(done.statusAt()).isNotNull();
        Long second = mine.tasks().get(1).id();
        int before = notificationsTo(boss).size();
        opsService.updateTask(second, new UpdateTaskRequest(OpsTaskStatus.NOT_DONE, "Store manager was out"));
        // The area's manager is told at once about a task that couldn't be done, with what happened. (A plain
        // "done" or "in progress" above sent nothing: those only show on the board.)
        assertThat(notificationsTo(boss)).hasSizeGreaterThan(before)
                .anySatisfy(n -> {
                    assertThat(n.getKind()).isEqualTo(com.example.schedulingsoftware.notify.NotificationKind.ANNOUNCEMENT);
                    assertThat(n.getBody()).contains("Not done: Count the cash drawer").contains("Store manager was out");
                    assertThat(n.getSubject()).isEqualTo("Operations update from Olga Plan");
                });
        // Just a note keeps the status.
        assertThat(opsService.updateTask(second, new UpdateTaskRequest(null, "Going back tomorrow")).status())
                .isEqualTo(OpsTaskStatus.NOT_DONE);

        // They can add a store to a day they work, but the task list is the schedule maker's.
        DayView own = opsService.saveDay(ops, day, new SaveDayRequest(List.of(north, far), List.of()));
        assertThat(own.stores()).extracting(StopRef::storeName).containsExactly("North", "Faraway");
        assertThat(own.tasks()).hasSize(3);

        // The schedule maker sees the progress, and editing the list keeps what was reported.
        TestUsers.signInAsAdmin();
        DayCell c = cell(scheduleService.find(area, week).orElseThrow(), ops, day);
        assertThat(c.tasksDone()).isEqualTo(1);
        assertThat(c.tasksTotal()).isEqualTo(3);
        DayView edited = opsService.saveDay(ops, day, new SaveDayRequest(List.of(north),
                List.of(new TaskInput(taskId, "Check every price tag", north), new TaskInput(null, "New task", far))));
        assertThat(edited.tasks()).extracting(TaskView::title).containsExactly("Check every price tag", "New task");
        assertThat(edited.tasks().getFirst().status()).isEqualTo(OpsTaskStatus.DONE);
        assertThat(edited.tasks().getFirst().note()).isEqualTo("All tags fixed");
        assertThat(edited.tasks().get(1).storeId()).as("Faraway is no longer on the day").isNull();
    }

    @Test
    void anOperationsPersonCanBelongToSeveralAreasAndEachAreasManagerPlansTheirDays() {
        Long farBoss = employeeService.create(person("PL-6", "Fay", Role.MANAGER, otherArea, far)).employee().id();
        LocalDate day = week.plusDays(2);

        // Olga is in Plan Area only: the other area's manager doesn't see her or plan her days.
        TestUsers.signInAs(farBoss, Role.MANAGER, otherArea);
        assertThat(opsService.board(week).rows()).extracting(OpsDtos.BoardRow::employeeId).doesNotContain(ops);
        assertThatThrownBy(() -> opsService.day(ops, day)).isInstanceOf(AccessDeniedException.class);

        // An admin puts her in Far Area too. It gives her no manager's rights.
        TestUsers.signInAsAdmin();
        var saved = employeeService.setManagedAreas(ops, List.of(otherArea));
        assertThat(saved.managedAreaNames()).containsExactly("Far Area");
        assertThatThrownBy(() -> employeeService.setManagedAreas(ann, List.of(otherArea)))
                .isInstanceOf(com.example.schedulingsoftware.common.BusinessRuleException.class);
        TestUsers.signInAs(ops, Role.OPERATIONS, area);
        assertThatThrownBy(() -> opsService.board(week)).isInstanceOf(AccessDeniedException.class);

        // Now Far Area's manager has her on the board, with both areas, and writes her a task there.
        TestUsers.signInAs(farBoss, Role.MANAGER, otherArea);
        var row = opsService.board(week).rows().stream().filter(r -> r.employeeId().equals(ops)).findFirst().orElseThrow();
        assertThat(row.areaName()).isEqualTo("Plan Area, Far Area");
        DayView planned = opsService.saveDay(ops, day, new SaveDayRequest(List.of(far), List.of(new TaskInput(null, "Audit displays", far))));
        assertThat(planned.tasks()).hasSize(1);

        // She reports a problem: the managers of both her areas are told.
        TestUsers.signInAs(ops, Role.OPERATIONS, area);
        opsService.updateTask(planned.tasks().getFirst().id(), new UpdateTaskRequest(OpsTaskStatus.NOT_DONE, "Store closed early"));
        assertThat(notificationsTo(farBoss)).anySatisfy(n -> assertThat(n.getBody()).contains("Store closed early"));
        assertThat(notificationsTo(boss)).anySatisfy(n -> assertThat(n.getBody()).contains("Store closed early"));
    }

    @Test
    void onlyOperationsPeopleHaveADayPlan() {
        ScheduleResponse s = scheduleService.generate(area, week, true);
        LocalDate day = aWorkDay(s);
        assertThatThrownBy(() -> opsService.saveDay(ann, day, plan())).isInstanceOf(BusinessRuleException.class);
    }
}
