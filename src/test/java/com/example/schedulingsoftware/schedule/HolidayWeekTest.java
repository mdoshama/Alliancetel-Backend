package com.example.schedulingsoftware.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import com.example.schedulingsoftware.area.AreaDtos.AreaRequest;
import com.example.schedulingsoftware.area.AreaService;
import com.example.schedulingsoftware.dayoff.DayOffDtos.CreateDayOffRequest;
import com.example.schedulingsoftware.dayoff.DayOffRequest;
import com.example.schedulingsoftware.dayoff.DayOffRequestRepository;
import com.example.schedulingsoftware.dayoff.DayOffService;
import com.example.schedulingsoftware.dayoff.DayOffStatus;
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeRequest;
import com.example.schedulingsoftware.employee.EmployeeService;
import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.schedule.ScheduleDtos.EmployeeRow;
import com.example.schedulingsoftware.schedule.ScheduleDtos.GenerateScheduleRequest;
import com.example.schedulingsoftware.schedule.ScheduleDtos.ScheduleResponse;
import com.example.schedulingsoftware.store.StoreDtos.StoreRequest;
import com.example.schedulingsoftware.store.StoreService;
import com.example.schedulingsoftware.support.TestUsers;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.example.schedulingsoftware.common.BusinessRuleException;

/**
 * A day every store is closed (a holiday) is one of everyone's days off: a 5-day worker still works 5 days that week
 * and gets one more day off, not two.
 */
@SpringBootTest(properties = { "alliancetel.scheduling.reserve-days-off=false",
        "alliancetel.scheduling.require-requests-before-generate=true" })
@Transactional
class HolidayWeekTest {

    @Autowired
    ScheduleController controller;
    @Autowired
    AreaService areaService;
    @Autowired
    StoreService storeService;
    @Autowired
    EmployeeService employeeService;
    @Autowired
    DayOffService dayOffService;
    @Autowired
    WeekRequests weekRequests;

    Long area;
    Long north;
    Long south;
    LocalDate monday = DayOffService.weekStart(LocalDate.now()).plusWeeks(1);
    LocalDate holiday = monday.plusDays(4);

    @BeforeEach
    void setUp() {
        TestUsers.signInAsAdmin();
        area = areaService.create(new AreaRequest("Holiday Area", null, true)).id();
        north = storeService.create(new StoreRequest(area, "North", "HN", null, 1, true, null, null)).id();
        south = storeService.create(new StoreRequest(area, "South", "HS", null, 1, true, null, null)).id();
    }

    @AfterEach
    void tearDown() {
        TestUsers.signOut();
    }

    private Long employee(String code, String first, Long store, int days) {
        return employeeService.create(new EmployeeRequest(code, first, "Hol", code.toLowerCase() + "@test.example",
                null, Role.EMPLOYEE, area, store, days, true, null)).employee().id();
    }

    private static ScheduleDtos.EmployeeRow row(ScheduleResponse s, Long id) {
        return s.rows().stream().filter(r -> r.employeeId().equals(id)).findFirst().orElseThrow();
    }

    private void closeEveryStore() {
        storeService.close(new com.example.schedulingsoftware.store.StoreDtos.ClosureRequest(area, holiday, "Christmas", null));
    }

    @Test
    void theHolidayIsOneOfTheirDaysOff() {
        Long five = employee("HL-1", "Fay", north, 5);
        Long six = employee("HL-2", "Sid", north, 6);
        Long regular = employee("HL-3", "Reg", south, 5);
        Long asked = employee("HL-4", "Ana", south, 5);
        employeeService.setRegularDaysOff(regular, List.of(java.time.DayOfWeek.MONDAY, java.time.DayOfWeek.WEDNESDAY));
        closeEveryStore();
        assertEquals(java.util.Set.of(holiday), weekRequests.closedDates(area, monday));
        assertEquals(1, weekRequests.usualDaysOff(employeeService.getEmployee(five), monday));
        assertEquals(0, weekRequests.usualDaysOff(employeeService.getEmployee(six), monday));
        // She asks for one day herself: with the holiday that's her two. Nothing to ask for on the holiday itself.
        dayOffService.create(new CreateDayOffRequest(asked, List.of(monday.plusDays(5)), null, null));
        assertThrows(BusinessRuleException.class, () -> dayOffService.create(
                new CreateDayOffRequest(five, List.of(holiday), null, null)));

        ScheduleResponse s = controller.generate(new GenerateScheduleRequest(area, monday));

        // Everyone is off on the holiday and works their usual number of days.
        for (Long id : List.of(five, six, regular, asked)) {
            assertTrue(row(s, id).days().get(4).type() != DayType.WORK, "off on the holiday");
        }
        assertEquals(5, row(s, five).scheduledWorkDays(), "5-day worker: the holiday and one more day off");
        assertEquals(5, row(s, five).expectedWorkDays());
        assertEquals(6, row(s, six).scheduledWorkDays(), "6-day worker: the holiday is their day off");
        assertEquals(6, row(s, six).expectedWorkDays());
        // Two regular days and a holiday: the first regular day stays, the other is worked.
        assertEquals(5, row(s, regular).scheduledWorkDays());
        assertTrue(row(s, regular).days().get(0).type() != DayType.WORK, "regular Monday kept");
        assertEquals(DayType.WORK, row(s, regular).days().get(2).type(), "regular Wednesday worked this week");
        assertEquals(5, row(s, asked).scheduledWorkDays(), "her own day and the holiday");
        assertTrue(row(s, asked).days().get(5).type() != DayType.WORK);
    }

    @Test
    void aWeekWithoutAHolidayIsAsBefore() {
        Long five = employee("HL-5", "Fay", north, 5);
        Long six = employee("HL-6", "Sid", south, 6);
        employee("HL-7", "Tom", north, 6);
        employee("HL-8", "Uma", south, 6);
        assertEquals(2, weekRequests.usualDaysOff(employeeService.getEmployee(five), monday));
        ScheduleResponse s = controller.generate(new GenerateScheduleRequest(area, monday));
        assertEquals(5, row(s, five).scheduledWorkDays());
        assertEquals(6, row(s, six).scheduledWorkDays());
    }
}
