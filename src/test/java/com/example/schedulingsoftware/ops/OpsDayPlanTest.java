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

        // Not published yet: the person doesn't see the list.
        TestUsers.signInAs(ops, Role.OPERATIONS, area);
        assertThat(opsService.mine()).isEmpty();
        assertThatThrownBy(() -> opsService.updateTask(taskId, new UpdateTaskRequest(OpsTaskStatus.DONE, null)))
                .isInstanceOf(AccessDeniedException.class);

        TestUsers.signInAsAdmin();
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
        opsService.updateTask(second, new UpdateTaskRequest(OpsTaskStatus.NOT_DONE, "Store manager was out"));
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
    void onlyOperationsPeopleHaveADayPlan() {
        ScheduleResponse s = scheduleService.generate(area, week, true);
        LocalDate day = aWorkDay(s);
        assertThatThrownBy(() -> opsService.saveDay(ann, day, plan())).isInstanceOf(BusinessRuleException.class);
    }
}
