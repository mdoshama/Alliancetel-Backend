package com.example.schedulingsoftware.timeclock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.ZoneId;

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
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeRequest;
import com.example.schedulingsoftware.employee.EmployeeService;
import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.schedule.ScheduleService;
import com.example.schedulingsoftware.store.StoreDtos.StoreRequest;
import com.example.schedulingsoftware.store.StoreService;
import com.example.schedulingsoftware.support.TestUsers;
import com.example.schedulingsoftware.timeclock.TimeClockDtos.OutReason;

/** Back office changes who works on the day (someone calls in sick, someone else covers) and sends the changes. */
@SpringBootTest
@Transactional
class TimeClockDayChangesTest {

    @Autowired
    AreaService areaService;
    @Autowired
    StoreService storeService;
    @Autowired
    EmployeeService employeeService;
    @Autowired
    ScheduleService scheduleService;
    @Autowired
    TimeClockService timeClock;

    LocalDate today = LocalDate.now(ZoneId.of("America/Los_Angeles"));
    Long area;
    Long storeA;
    Long storeB;
    Long ana;
    Long ben;
    Long backOffice;

    @BeforeEach
    void setUp() {
        TestUsers.signInAsAdmin();
        area = areaService.create(new AreaRequest("Cover Area", null, true)).id();
        storeA = storeService.create(new StoreRequest(area, "Cover A", "CVA", null, 1, true, null, null)).id();
        storeB = storeService.create(new StoreRequest(area, "Cover B", "CVB", null, 1, true, null, null)).id();
        ana = employeeService.create(new EmployeeRequest("CV-1", "Ana", "Cover", "cv-1@test.example", null,
                Role.EMPLOYEE, area, storeA, 7, true, null)).employee().id();
        ben = employeeService.create(new EmployeeRequest("CV-2", "Ben", "Cover", "cv-2@test.example", null,
                Role.EMPLOYEE, area, storeB, 7, true, null)).employee().id();
        backOffice = employeeService.create(new EmployeeRequest("BO-9", "Bo", "Office", "bo-9@test.example", null,
                Role.BACK_OFFICE, null, null, 5, true, null)).employee().id();
        var week = scheduleService.generate(area, today);
        scheduleService.publish(week.id());
    }

    @AfterEach
    void tearDown() {
        TestUsers.signOut();
    }

    private TimeClockDtos.Row find(java.util.List<TimeClockDtos.Row> rows, Long id) {
        return rows.stream().filter(r -> r.employeeId().equals(id)).findFirst().orElse(null);
    }

    @Test
    void sickWithACoverThenSendTheChanges() {
        TestUsers.signInAs(backOffice, Role.BACK_OFFICE, null);
        var before = timeClock.day(area, today);
        assertTrue(before.canChange());
        assertTrue(before.changeable());
        assertEquals(0, before.pendingChanges());

        timeClock.markOut(new TimeClockDtos.MarkOutRequest(ana, today, OutReason.SICK, ben, null));

        var day = timeClock.day(area, today);
        var anaOut = find(day.out(), ana);
        assertEquals("Sick", anaOut.dayNote(), "Ana is listed as out, with the reason");
        assertEquals(null, find(day.rows(), ana), "and is no longer expected to clock in");
        var benRow = find(day.rows(), ben);
        assertEquals("Cover A", benRow.storeName(), "Ben covers at Ana's store");
        assertEquals("Covering for Ana Cover", benRow.dayNote());
        assertTrue(benRow.changed());
        assertEquals(2, day.pendingChanges());

        var sent = timeClock.publishChanges(new TimeClockDtos.PublishRequest(area, today));
        assertEquals(2, sent.people());
        assertEquals(0, timeClock.day(area, today).pendingChanges());

        // Ana feels better: back on at her store.
        timeClock.place(new TimeClockDtos.PlaceRequest(ana, today, storeA));
        var after = timeClock.day(area, today);
        assertEquals("Cover A", find(after.rows(), ana).storeName());
        assertEquals(null, find(after.rows(), ana).dayNote());
        assertTrue(after.out().isEmpty());
    }

    @Test
    void onlyTodayOnAndNotForEmployees() {
        TestUsers.signInAs(backOffice, Role.BACK_OFFICE, null);
        assertThrows(BusinessRuleException.class, () -> timeClock.markOut(
                new TimeClockDtos.MarkOutRequest(ana, today.minusDays(1), OutReason.SICK, null, null)));
        assertThrows(BusinessRuleException.class, () -> timeClock.markOut(
                new TimeClockDtos.MarkOutRequest(ana, today, OutReason.SICK, ana, null)), "can't cover for yourself");

        TestUsers.signInAs(ana, Role.EMPLOYEE, area);
        assertThrows(AccessDeniedException.class, () -> timeClock.markOut(
                new TimeClockDtos.MarkOutRequest(ben, today, OutReason.NO_SHOW, null, null)));
    }

    @Test
    void allAreasLeavesOutAreasThatAreOff() {
        TestUsers.signInAs(backOffice, Role.BACK_OFFICE, null);
        assertTrue(timeClock.day(null, today).rows().stream().anyMatch(r -> r.employeeId().equals(ana)));

        TestUsers.signInAsAdmin();
        areaService.update(area, new AreaRequest("Cover Area", null, false));
        TestUsers.signInAs(backOffice, Role.BACK_OFFICE, null);
        var day = timeClock.day(null, today);
        assertTrue(day.rows().stream().noneMatch(r -> r.employeeId().equals(ana)), "an area that's off is hidden");
        assertTrue(day.others().stream().noneMatch(r -> r.employeeId().equals(ana)));
        assertTrue(day.stores().stream().noneMatch(s -> s.id().equals(storeA)));
    }
}
