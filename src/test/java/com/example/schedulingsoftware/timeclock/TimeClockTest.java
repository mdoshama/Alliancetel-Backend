package com.example.schedulingsoftware.timeclock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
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

/** Back office clocks store staff in (required) and out (optional); managers can look. */
@SpringBootTest
@Transactional
class TimeClockTest {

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
    Long store;
    Long ana;
    Long backOffice;

    @BeforeEach
    void setUp() {
        TestUsers.signInAsAdmin();
        area = areaService.create(new AreaRequest("Clock Area", null, true)).id();
        store = storeService.create(new StoreRequest(area, "Clock Store", "CLK", null, 1, true, null, null)).id();
        ana = employeeService.create(new EmployeeRequest("CK-1", "Ana", "Clock", "ck-1@test.example", null,
                Role.EMPLOYEE, area, store, 7, true, null)).employee().id();
        backOffice = employeeService.create(new EmployeeRequest("BO-1", "Bo", "Office", "bo-1@test.example", null,
                Role.BACK_OFFICE, null, null, 5, true, null)).employee().id();
        var week = scheduleService.generate(area, today);
        scheduleService.publish(week.id());
    }

    @AfterEach
    void tearDown() {
        TestUsers.signOut();
    }

    private TimeClockDtos.Row anaRow() {
        return timeClock.day(area, today).rows().stream().filter(r -> r.employeeId().equals(ana)).findFirst()
                .orElseThrow();
    }

    @Test
    void backOfficeClocksInAndOptionallyOut() {
        TestUsers.signInAs(backOffice, Role.BACK_OFFICE, null);
        var day = timeClock.day(area, today);
        assertTrue(day.canEdit());
        assertTrue(anaRow().scheduled(), "Ana works every day, so she's on today's sheet");
        assertEquals(null, anaRow().clockIn());

        var in = timeClock.clockIn(new TimeClockDtos.ClockInRequest(ana, today, LocalTime.of(0, 0), null, "Seen on camera"));
        assertEquals(LocalTime.MIDNIGHT, in.clockIn());
        assertEquals("Clock Store", in.storeName(), "the store she's scheduled at");
        assertEquals("Test User", in.clockedInBy());
        assertThrows(BusinessRuleException.class, () -> timeClock.clockIn(
                new TimeClockDtos.ClockInRequest(ana, today, LocalTime.of(0, 0), null, null)), "only once a day");

        // Clocking out is optional; when done, hours are worked out.
        assertEquals(null, anaRow().clockOut());
        var out = timeClock.clockOut(in.entryId(), LocalTime.of(0, 30));
        assertEquals(0.5, out.hoursWorked());
        assertFalse(anaRow().missing());
    }

    @Test
    void notInTheFutureAndOnlyBackOfficeOrAdminsEdit() {
        TestUsers.signInAs(backOffice, Role.BACK_OFFICE, null);
        assertThrows(BusinessRuleException.class, () -> timeClock.clockIn(
                new TimeClockDtos.ClockInRequest(ana, today.plusDays(1), LocalTime.NOON, null, null)));

        TestUsers.signInAs(999L, Role.MANAGER, area);
        assertFalse(timeClock.day(null, today).canEdit());
        assertNotNull(anaRow());
        assertThrows(AccessDeniedException.class, () -> timeClock.clockIn(
                new TimeClockDtos.ClockInRequest(ana, today, LocalTime.MIDNIGHT, null, null)));
    }

    @Test
    void anAdminSetsTheLatePenaltyAndItShowsOnTheSheetAndTheProfile() {
        // Until an admin sets a rule nothing is charged.
        assertFalse(timeClock.penaltyRule().enabled());
        var rule = timeClock.savePenaltyRule(new TimeClockDtos.PenaltyRuleRequest(true, new java.math.BigDecimal("0.50"),
                5, new java.math.BigDecimal("20"), false, false));
        assertTrue(rule.enabled());
        assertEquals(5, timeClock.day(area, today).graceMinutes());

        // The pure sums: inside the grace period is on time; past it every minute since opening counts, up to the cap.
        assertEquals(0, TimeClockService.minutesLate(LocalTime.of(10, 0), LocalTime.of(10, 5), 5));
        assertEquals(14, TimeClockService.minutesLate(LocalTime.of(10, 0), LocalTime.of(10, 14), 5));
        assertEquals(0, TimeClockService.minutesLate(null, LocalTime.of(10, 14), 5));

        // The penalty comes from the camera time, never from her own clock-in (by NTID): the two are kept apart.
        LocalTime opens = anaRow().opensAt();
        org.junit.jupiter.api.Assumptions.assumeTrue(opens != null && opens.isBefore(LocalTime.of(23, 0)));
        TestUsers.signInAs(backOffice, Role.BACK_OFFICE, null);
        var own = timeClock.clockIn(new TimeClockDtos.ClockInRequest(ana, today, LocalTime.MIDNIGHT, null, null));
        assertEquals(null, own.penalty(), "her own clock-in is never charged");
        assertEquals(null, own.cameraIn());

        // The camera shows her coming in 30 minutes after her store opens.
        var in = timeClock.cameraClock(new TimeClockDtos.CameraClockRequest(ana, today, opens.plusMinutes(30), null));
        assertEquals(opens.plusMinutes(30), in.cameraIn());
        assertEquals(30, in.cameraLate());
        assertEquals(0, new java.math.BigDecimal("15.00").compareTo(in.penalty()));
        assertEquals(LocalTime.MIDNIGHT, in.clockIn(), "her own clock-in stays as it was");
        assertEquals(in.cameraIn(), anaRow().cameraIn(), "and the day's sheet shows both");
        assertThrows(AccessDeniedException.class, () -> timeClock.waivePenalty(in.cameraEntryId(),
                new TimeClockDtos.WaiveRequest(true, "Bus broke down")), "only admins excuse");
        assertThrows(AccessDeniedException.class, () -> timeClock.savePenaltyRule(
                new TimeClockDtos.PenaltyRuleRequest(false, java.math.BigDecimal.ONE, 0, null, false, false)));

        // Her own profile shows the day and the total.
        TestUsers.signInAs(ana, Role.EMPLOYEE, area);
        var mine = timeClock.lateness(null, null);
        assertEquals(1, mine.lateDays());
        assertEquals(30, mine.minutes());
        assertEquals(0, new java.math.BigDecimal("15.00").compareTo(mine.total()));
        assertThrows(AccessDeniedException.class, () -> timeClock.lateness(backOffice, null), "not someone else's");

        // An admin excuses it: still on record, no longer counted. A later rule change doesn't touch what was charged.
        TestUsers.signInAsAdmin();
        assertTrue(timeClock.waivePenalty(in.cameraEntryId(), new TimeClockDtos.WaiveRequest(true, "Bus broke down")).penaltyWaived());
        assertEquals(0, timeClock.lateness(ana, null).total().signum());
        assertEquals(1, timeClock.penalties(area, null).size());
        // The month's statistics count every camera time: one, late, on the right weekday and at her store.
        var stats = timeClock.stats(area, null);
        assertEquals(1, stats.clockIns());
        assertEquals(1, stats.late());
        assertEquals(30, stats.minutes());
        assertEquals(7, stats.weekdays().size());
        assertEquals(1, stats.weekdays().get(today.getDayOfWeek().getValue() - 1).late());
        assertEquals("Clock Store", stats.stores().get(0).name());
        assertEquals("Ana Clock", stats.people().get(0).name());
        timeClock.waivePenalty(in.cameraEntryId(), new TimeClockDtos.WaiveRequest(false, null));
        timeClock.savePenaltyRule(new TimeClockDtos.PenaltyRuleRequest(true, new java.math.BigDecimal("2.00"), 5, null, false, false));
        assertEquals(0, new java.math.BigDecimal("15.00").compareTo(timeClock.lateness(ana, null).total()));
        // Entering the camera time again charges it by the rule in force now; on time costs nothing.
        assertEquals(null, timeClock.cameraClock(new TimeClockDtos.CameraClockRequest(ana, today, opens, null)).penalty());
        // Taking the camera time away leaves her own clock-in alone.
        timeClock.cameraRemove(in.cameraEntryId());
        assertEquals(null, anaRow().cameraIn());
        assertEquals(LocalTime.MIDNIGHT, anaRow().clockIn());
    }

    @Test
    void backOfficeOnlyReachesTheTimeClock() {
        assertTrue(com.example.schedulingsoftware.auth.BackOfficeFilterAccess.allowed("GET", "/api/time-clock"));
        assertTrue(com.example.schedulingsoftware.auth.BackOfficeFilterAccess.allowed("POST", "/api/time-clock/clock-in"));
        assertTrue(com.example.schedulingsoftware.auth.BackOfficeFilterAccess.allowed("GET", "/api/stores"));
        assertFalse(com.example.schedulingsoftware.auth.BackOfficeFilterAccess.allowed("GET", "/api/employees"));
        assertFalse(com.example.schedulingsoftware.auth.BackOfficeFilterAccess.allowed("POST", "/api/day-off-requests"));
        assertFalse(com.example.schedulingsoftware.auth.BackOfficeFilterAccess.allowed("POST", "/api/stores"));
        assertTrue(List.of(Role.values()).contains(Role.BACK_OFFICE));
    }
}
