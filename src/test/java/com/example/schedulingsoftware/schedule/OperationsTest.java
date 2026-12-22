package com.example.schedulingsoftware.schedule;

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
import com.example.schedulingsoftware.dayoff.DayOffDtos.CreateDayOffRequest;
import com.example.schedulingsoftware.dayoff.DayOffService;
import com.example.schedulingsoftware.dayoff.DayOffStatus;
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeRequest;
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeResponse;
import com.example.schedulingsoftware.employee.EmployeeService;
import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.schedule.ScheduleDtos.DayCell;
import com.example.schedulingsoftware.schedule.ScheduleDtos.EmployeeRow;
import com.example.schedulingsoftware.schedule.ScheduleDtos.ScheduleResponse;
import com.example.schedulingsoftware.store.StoreDtos.StoreRequest;
import com.example.schedulingsoftware.store.StoreService;
import com.example.schedulingsoftware.support.TestUsers;

/** Operations: on the schedule as Work or Off with no store, days off like employees, and store visits. */
@SpringBootTest
@Transactional
class OperationsTest {

    @Autowired AreaService areaService;
    @Autowired StoreService storeService;
    @Autowired EmployeeService employeeService;
    @Autowired ScheduleService scheduleService;
    @Autowired DayOffService dayOffService;

    Long area;
    Long north;
    Long south;
    Long ann;
    Long ben;
    Long ops;
    final LocalDate week = DayOffService.weekStart(LocalDate.now()).plusWeeks(1);

    @BeforeEach
    void setUp() {
        TestUsers.signInAsAdmin();
        area = areaService.create(new AreaRequest("Ops Area", null, true)).id();
        north = storeService.create(new StoreRequest(area, "North", "ON", null, 1, true, null, null)).id();
        south = storeService.create(new StoreRequest(area, "South", "OS", null, 1, true, null, null)).id();
        ann = employeeService.create(person("OP-1", "Ann", Role.EMPLOYEE, area, north, null)).employee().id();
        ben = employeeService.create(person("OP-2", "Ben", Role.EMPLOYEE, area, south, null)).employee().id();
        ops = employeeService.create(person("OP-3", "Olga", Role.OPERATIONS, area, north, null)).employee().id();
    }

    @AfterEach
    void signOut() {
        TestUsers.signOut();
    }

    private EmployeeRequest person(String code, String first, Role role, Long areaId, Long store, Boolean operations) {
        return new EmployeeRequest(code, first, "Ops", code.toLowerCase() + "@t.example", null, role, areaId, store, 6,
                true, false, null, null, null, null, null, null, null, null, operations);
    }

    private static EmployeeRow row(ScheduleResponse s, Long employeeId) {
        return s.rows().stream().filter(r -> r.employeeId().equals(employeeId)).findFirst().orElseThrow();
    }

    @Test
    void operationsAreOnTheScheduleAsWorkOrOffWithNoStore() {
        EmployeeResponse olga = employeeService.findById(ops);
        assertThat(olga.storeless()).isTrue();
        assertThat(olga.homeStoreId()).as("no home store, even when one was sent").isNull();

        ScheduleResponse s = scheduleService.generate(area, week, true);
        EmployeeRow r = row(s, ops);
        assertThat(r.storeless()).isTrue();
        assertThat(r.days()).hasSize(7).allSatisfy(c -> {
            assertThat(c.type()).isIn(DayType.WORK, DayType.OFF);
            assertThat(c.storeId()).isNull();
        });
        assertThat(r.days()).filteredOn(c -> c.type() == DayType.OFF).as("a 6-day worker gets 1 day off").hasSize(1);
        assertThat(row(s, ann).storeless()).isFalse();

        // They aren't store staff: not counted as working at the stores, and no "no store" row for them.
        for (int i = 0; i < 7; i++) {
            int day = i;
            long storeStaffWorking = List.of(ann, ben).stream()
                    .filter(id -> row(s, id).days().get(day).type() == DayType.WORK).count();
            assertThat(s.dailyHeadCount().get(i)).isEqualTo((int) storeStaffWorking);
        }
        assertThat(s.storeCoverage()).noneMatch(c -> c.storeId() == null);
    }

    @Test
    void theyAskForDaysOffLikeEmployeesAndNeverLeaveAStoreShort() {
        LocalDate wed = week.plusDays(2);
        // One person per store: no store employee can be spared that day, but Operations cover no store.
        TestUsers.signInAs(ann, Role.EMPLOYEE, area);
        assertThatThrownBy(() -> dayOffService.create(new CreateDayOffRequest(ann, List.of(wed), null, null)))
                .isInstanceOf(BusinessRuleException.class);
        TestUsers.signInAs(ops, Role.OPERATIONS, area);
        assertThat(dayOffService.create(new CreateDayOffRequest(ops, List.of(wed), null, null)).getFirst().status())
                .isEqualTo(DayOffStatus.APPROVED);
        // Their usual number a week, like employees: a second normal day is refused.
        assertThatThrownBy(() -> dayOffService.create(new CreateDayOffRequest(ops, List.of(wed.plusDays(1)), null, null)))
                .isInstanceOf(BusinessRuleException.class);

        TestUsers.signInAsAdmin();
        ScheduleResponse s = scheduleService.generate(area, week, true);
        List<DayCell> days = row(s, ops).days();
        assertThat(days.get(2).type()).isEqualTo(DayType.REQUESTED_OFF);
        assertThat(days).filteredOn(c -> c.type() != DayType.WORK).as("the day they asked for is their day off").hasSize(1);
    }

    @Test
    void aStoreVisitShowsOnTheirWorkDayAndNeverCountsForTheStore() {
        ScheduleResponse made = scheduleService.publish(scheduleService.generate(area, week, true).id());
        DayCell workDay = row(made, ops).days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow();
        DayCell offDay = row(made, ops).days().stream().filter(c -> c.type() == DayType.OFF).findFirst().orElseThrow();
        int index = made.dates().indexOf(workDay.date());
        int before = made.storeCoverage().stream().filter(c -> south.equals(c.storeId())).findFirst().orElseThrow()
                .dailyHeadCount().get(index);

        // They mark it themselves on the published week.
        TestUsers.signInAs(ops, Role.OPERATIONS, area);
        ScheduleResponse s = scheduleService.setVisit(made.id(), workDay.entryId(), south);
        DayCell visited = row(s, ops).days().get(index);
        assertThat(visited.visitStoreName()).isEqualTo("South");
        assertThat(visited.storeId()).isNull();
        assertThat(visited.type()).isEqualTo(DayType.WORK);
        assertThat(s.storeCoverage().stream().filter(c -> south.equals(c.storeId())).findFirst().orElseThrow()
                .dailyHeadCount().get(index)).isEqualTo(before);
        assertThatThrownBy(() -> scheduleService.setVisit(made.id(), offDay.entryId(), south))
                .isInstanceOf(BusinessRuleException.class);
        assertThat(row(scheduleService.setVisit(made.id(), workDay.entryId(), null), ops).days().get(index)
                .visitStoreId()).isNull();

        // Nobody else's day: an employee can't mark one, and store staff have no visits.
        TestUsers.signInAs(ann, Role.EMPLOYEE, area);
        assertThatThrownBy(() -> scheduleService.setVisit(made.id(), workDay.entryId(), south))
                .isInstanceOf(AccessDeniedException.class);
        TestUsers.signInAsAdmin();
        Long annDay = row(made, ann).days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow().entryId();
        assertThatThrownBy(() -> scheduleService.setVisit(made.id(), annDay, south))
                .isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void aManagerPlacesAVisitByPickingAStoreOnTheirDay() {
        ScheduleResponse s = scheduleService.generate(area, week, true);
        DayCell workDay = row(s, ops).days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow();
        int index = s.dates().indexOf(workDay.date());
        s = scheduleService.updateEntry(s.id(), workDay.entryId(), DayType.WORK, north);
        assertThat(row(s, ops).days().get(index).visitStoreName()).isEqualTo("North");
        assertThat(row(s, ops).days().get(index).storeId()).isNull();
        // Off: no stores show. Back to work: the stores planned for that day are still there.
        s = scheduleService.updateEntry(s.id(), workDay.entryId(), DayType.OFF, null);
        assertThat(row(s, ops).days().get(index).visits()).isEmpty();
        s = scheduleService.updateEntry(s.id(), workDay.entryId(), DayType.WORK, null);
        assertThat(row(s, ops).days().get(index).type()).isEqualTo(DayType.WORK);
        assertThat(row(s, ops).days().get(index).visitStoreName()).isEqualTo("North");
    }

    @Test
    void managersAndMarketManagersCanAlsoActAsOperations() {
        EmployeeResponse mgr = employeeService.create(person("OP-4", "Mia", Role.MANAGER, area, north, true)).employee();
        assertThat(mgr.operations()).isTrue();
        assertThat(mgr.storeless()).isTrue();
        assertThat(mgr.homeStoreId()).isNull();
        EmployeeResponse mm = employeeService.create(person("OP-5", "Max", Role.MARKET_MANAGER, area, null, true)).employee();
        assertThat(mm.storeless()).isTrue();
        assertThat(mm.areaId()).as("shown on this area's schedule").isEqualTo(area);
        // A Market Manager who doesn't act as Operations still has no home area and isn't scheduled.
        EmployeeResponse plain = employeeService.create(person("OP-6", "Pat", Role.MARKET_MANAGER, area, null, null)).employee();
        assertThat(plain.areaId()).isNull();
        assertThat(plain.storeless()).isFalse();

        ScheduleResponse s = scheduleService.generate(area, week, true);
        assertThat(row(s, mgr.id()).storeless()).isTrue();
        assertThat(row(s, mm.id()).days()).allSatisfy(c -> assertThat(c.storeId()).isNull());
        assertThat(s.rows()).noneMatch(r -> r.employeeId().equals(plain.id()));
        // Still a manager: they manage the week like any manager.
        TestUsers.signInAs(mgr.id(), Role.MANAGER, area);
        assertThat(scheduleService.saveDraft(s.id()).id()).isEqualTo(s.id());
    }
}
