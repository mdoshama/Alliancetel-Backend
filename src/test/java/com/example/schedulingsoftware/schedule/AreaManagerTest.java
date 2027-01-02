package com.example.schedulingsoftware.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.area.AreaDtos.AreaRequest;
import com.example.schedulingsoftware.area.AreaDtos.SubAreaRequest;
import com.example.schedulingsoftware.area.AreaService;
import com.example.schedulingsoftware.area.SubAreaService;
import com.example.schedulingsoftware.auth.AreaManagerFilterAccess;
import com.example.schedulingsoftware.changerequest.ChangeRequest;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.ChangeRequestView;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.CreateRequest;
import com.example.schedulingsoftware.changerequest.ChangeRequestService;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeRequest;
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeResponse;
import com.example.schedulingsoftware.employee.EmployeeService;
import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.schedule.ScheduleDtos.EmployeeRow;
import com.example.schedulingsoftware.schedule.ScheduleDtos.ScheduleResponse;
import com.example.schedulingsoftware.store.StoreDtos.StoreRequest;
import com.example.schedulingsoftware.store.StoreService;
import com.example.schedulingsoftware.support.TestUsers;

/**
 * Area Managers only view their area (or sub area) and send change requests to its manager.
 * Switched off: the Area Manager role was removed (nobody can be given it any more).
 */
@org.junit.jupiter.api.Disabled("The Area Manager role was removed")
@SpringBootTest
@Transactional
class AreaManagerTest {

    @Autowired AreaService areaService;
    @Autowired SubAreaService subAreaService;
    @Autowired StoreService storeService;
    @Autowired EmployeeService employeeService;
    @Autowired ScheduleService scheduleService;
    @Autowired ChangeRequestService changeRequests;

    Long area;
    Long otherArea;
    Long north;
    Long south;
    Long storeNorth;
    Long storeSouth;
    Long ann;
    Long bob;
    Long manager;
    final LocalDate week = com.example.schedulingsoftware.dayoff.DayOffService.weekStart(LocalDate.now()).plusWeeks(1);

    @BeforeEach
    void setUp() {
        TestUsers.signInAsAdmin();
        area = areaService.create(new AreaRequest("AM Big Area", null, true)).id();
        otherArea = areaService.create(new AreaRequest("AM Other Area", null, true)).id();
        north = subAreaService.create(area, new SubAreaRequest("North")).id();
        south = subAreaService.create(area, new SubAreaRequest("South")).id();
        storeNorth = storeService.create(new StoreRequest(area, "AM N Store", "AN", null, 1, true, null, null, null, north)).id();
        storeSouth = storeService.create(new StoreRequest(area, "AM S Store", "AS", null, 1, true, null, null, null, south)).id();
        ann = employeeService.create(person("AM-1", "Ann", Role.EMPLOYEE, area, storeNorth, north)).employee().id();
        bob = employeeService.create(person("AM-2", "Bob", Role.EMPLOYEE, area, storeSouth, south)).employee().id();
        manager = employeeService.create(person("AM-3", "Max", Role.MANAGER, area, null, null)).employee().id();
    }

    @AfterEach
    void signOut() {
        TestUsers.signOut();
    }

    private EmployeeRequest person(String code, String first, Role role, Long areaId, Long store, Long subArea) {
        return new EmployeeRequest(code, first, "Am", code.toLowerCase() + "@t.example", null, role, areaId,
                store, 6, true, false, null, null, null, null, null, null, null, subArea);
    }

    private Long areaManager(String code, Long subArea) {
        return employeeService.create(person(code, "Ari", Role.AREA_MANAGER, area, storeNorth, subArea)).employee().id();
    }

    @Test
    void anAreaManagerNeedsAnAreaAndWorksInAStoreLikeAnEmployee() {
        assertThatThrownBy(() -> employeeService.create(person("AM-9", "No", Role.AREA_MANAGER, null, null, null)))
                .isInstanceOf(BusinessRuleException.class);
        Long am = areaManager("AM-4", north);
        EmployeeResponse saved = employeeService.findById(am);
        assertThat(saved.homeStoreId()).isEqualTo(storeNorth);
        assertThat(saved.subAreaId()).isEqualTo(north);

        // On the schedule at their store, listed after the manager and before the employees.
        ScheduleResponse s = scheduleService.generate(area, week, true);
        assertThat(s.rows()).extracting(EmployeeRow::employeeId).containsSubsequence(manager, am, ann);
        assertThat(s.rows()).filteredOn(r -> r.employeeId().equals(am)).singleElement()
                .satisfies(r -> assertThat(r.days()).anySatisfy(c -> assertThat(c.storeId()).isEqualTo(storeNorth)));
    }

    @Test
    void withASubAreaTheySeeOnlyThatPartOfTheWeek() {
        Long am = areaManager("AM-5", north);
        scheduleService.generate(area, week, true);

        TestUsers.signInAs(am, Role.AREA_MANAGER, area);
        ScheduleResponse mine = scheduleService.find(area, week).orElseThrow();
        assertThat(mine.rows()).extracting(EmployeeRow::employeeId).contains(ann, am).doesNotContain(bob);
        // They see the draft, and who is primary: more than an employee does.
        assertThat(mine.status()).isEqualTo(ScheduleStatus.DRAFT);
        assertThat(mine.rows()).anySatisfy(r -> assertThat(r.storeRole()).isNotNull());
        assertThat(mine.stores()).extracting(ScheduleDtos.StoreRef::id).containsExactly(storeNorth);
        assertThat(mine.areaName()).endsWith("North");
        // Nothing to approve or revoke from their view.
        assertThat(mine.rows()).allSatisfy(r -> assertThat(r.days())
                .allSatisfy(c -> assertThat(c.approvedRequestId()).isNull()));

        // Another area's schedule, and anything that changes a schedule, is refused.
        assertThatThrownBy(() -> scheduleService.find(otherArea, week)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> scheduleService.publish(mine.id())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> scheduleService.drafts(area, week)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void withoutASubAreaTheySeeTheWholeArea() {
        Long am = areaManager("AM-6", null);
        scheduleService.generate(area, week, true);

        TestUsers.signInAs(am, Role.AREA_MANAGER, area);
        ScheduleResponse mine = scheduleService.find(area, week).orElseThrow();
        assertThat(mine.rows()).extracting(EmployeeRow::employeeId).contains(ann, bob);
        assertThat(mine.subAreas()).hasSize(2);
    }

    @Test
    void theyAskAndTheManagerAnswers() {
        Long am = areaManager("AM-7", north);

        TestUsers.signInAs(am, Role.AREA_MANAGER, area);
        ChangeRequestView asked = changeRequests.create(new CreateRequest(week.plusDays(2), week.plusDays(2),
                "  Please move Ann to   Thursday off. "));
        assertThat(asked.weekStart()).isEqualTo(week);
        assertThat(asked.message()).isEqualTo("Please move Ann to Thursday off.");
        assertThat(asked.subAreaName()).isEqualTo("North");
        assertThat(asked.canCancel()).isTrue();
        assertThat(asked.canDecide()).isFalse();
        assertThat(changeRequests.openCount(null)).isEqualTo(1);
        // They can't answer their own request, or ask about a day outside the week.
        assertThatThrownBy(() -> changeRequests.decide(asked.id(), true, null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> changeRequests.create(new CreateRequest(week, week.plusDays(9), "x")))
                .isInstanceOf(BusinessRuleException.class);

        // Employees have nothing to do with change requests.
        TestUsers.signInAs(ann, Role.EMPLOYEE, area);
        assertThatThrownBy(() -> changeRequests.list(null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> changeRequests.create(new CreateRequest(week, null, "x")))
                .isInstanceOf(AccessDeniedException.class);

        // A manager of another area doesn't see or answer it.
        TestUsers.signInAs(-5L, Role.MANAGER, otherArea);
        assertThat(changeRequests.list(null)).isEmpty();
        assertThatThrownBy(() -> changeRequests.decide(asked.id(), true, null)).isInstanceOf(AccessDeniedException.class);

        // The area's manager does; so does a Market Manager given the area.
        TestUsers.signInAs(manager, Role.MANAGER, area);
        assertThat(changeRequests.list(null)).singleElement().satisfies(r -> assertThat(r.canDecide()).isTrue());
        TestUsers.signInAsMarketManager(-6L, null, java.util.Set.of(area));
        assertThat(changeRequests.openCount(area)).isEqualTo(1);
        ChangeRequestView done = changeRequests.decide(asked.id(), true, "Done, Ann is off Thursday.");
        assertThat(done.status()).isEqualTo(ChangeRequest.Status.DONE);
        assertThat(done.decidedBy()).isNotBlank();
        assertThatThrownBy(() -> changeRequests.decide(asked.id(), false, null)).isInstanceOf(BusinessRuleException.class);

        // Answered: the asker sees the reply and can no longer take it back.
        TestUsers.signInAs(am, Role.AREA_MANAGER, area);
        assertThat(changeRequests.list(null)).singleElement()
                .satisfies(r -> assertThat(r.reply()).isEqualTo("Done, Ann is off Thursday."));
        assertThatThrownBy(() -> changeRequests.cancel(asked.id())).isInstanceOf(BusinessRuleException.class);
        ChangeRequestView second = changeRequests.create(new CreateRequest(week, null, "Need one more at the north store."));
        changeRequests.cancel(second.id());
        assertThat(changeRequests.openCount(null)).isZero();
    }

    @Test
    void theAccountOnlyReachesTheScheduleAndItsRequests() {
        assertThat(AreaManagerFilterAccess.allowed("GET", "/api/schedules")).isTrue();
        assertThat(AreaManagerFilterAccess.allowed("GET", "/api/areas")).isTrue();
        assertThat(AreaManagerFilterAccess.allowed("GET", "/api/stores")).isTrue();
        assertThat(AreaManagerFilterAccess.allowed("GET", "/api/auth/me")).isTrue();
        assertThat(AreaManagerFilterAccess.allowed("POST", "/api/change-requests")).isTrue();
        assertThat(AreaManagerFilterAccess.allowed("DELETE", "/api/change-requests/4")).isTrue();
        assertThat(AreaManagerFilterAccess.allowed("POST", "/api/change-requests/4/decide")).isFalse();
        assertThat(AreaManagerFilterAccess.allowed("POST", "/api/schedules/generate")).isFalse();
        assertThat(AreaManagerFilterAccess.allowed("PATCH", "/api/schedules/1/entries/2")).isFalse();
        assertThat(AreaManagerFilterAccess.allowed("PUT", "/api/schedules/1/entries/2/visit")).isFalse();
        assertThat(AreaManagerFilterAccess.allowed("GET", "/api/schedules/drafts")).isFalse();
        assertThat(AreaManagerFilterAccess.allowed("GET", "/api/employees")).isFalse();
        // Their own days off, like an employee.
        assertThat(AreaManagerFilterAccess.allowed("POST", "/api/day-off-requests")).isTrue();
        assertThat(AreaManagerFilterAccess.allowed("GET", "/api/day-off-requests/window")).isTrue();
        assertThat(AreaManagerFilterAccess.allowed("POST", "/api/notifications/announce")).isFalse();
        assertThat(AreaManagerFilterAccess.allowed("POST", "/api/stores")).isFalse();
        assertThat(AreaManagerFilterAccess.allowed("GET", "/api/time-clock/day")).isFalse();
    }
}
