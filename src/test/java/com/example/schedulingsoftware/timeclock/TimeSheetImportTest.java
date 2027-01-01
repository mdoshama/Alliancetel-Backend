package com.example.schedulingsoftware.timeclock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeRequest;
import com.example.schedulingsoftware.employee.EmployeeService;
import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.schedule.ScheduleService;
import com.example.schedulingsoftware.store.StoreDtos.StoreRequest;
import com.example.schedulingsoftware.store.StoreService;
import com.example.schedulingsoftware.support.TestUsers;

/**
 * Uploading the stores' time clock sheet clocks in everyone on it (NTID and clock-in time only); anyone who isn't on
 * it stays empty, to be clocked in by hand.
 */
@SpringBootTest
@Transactional
class TimeSheetImportTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MM/dd/yyyy");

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
    Long ana;
    Long ben;
    Long cy;

    @BeforeEach
    void setUp() {
        TestUsers.signInAsAdmin();
        area = areaService.create(new AreaRequest("Sheet Area", null, true)).id();
        Long store = storeService.create(new StoreRequest(area, "Sheet Store", "SHT", null, 1, true, null, null)).id();
        ana = person("ABC12345", "Ana", store);
        ben = person("DEF67890", "Ben", store);
        cy = person("GHI11111", "Cy", store);
        var week = scheduleService.generate(area, today);
        scheduleService.publish(week.id());
    }

    @AfterEach
    void tearDown() {
        TestUsers.signOut();
    }

    private Long person(String ntid, String first, Long store) {
        return employeeService.create(new EmployeeRequest(ntid, first, "Sheet", ntid.toLowerCase() + "@test.example",
                null, Role.EMPLOYEE, area, store, 7, true, null)).employee().id();
    }

    /** One punch line as the export writes it: ten cells, the NTID first and the clock-in third. */
    private static String punch(String ntid, LocalDate day, String time) {
        String in = day.format(DAY) + " " + time;
        return "<td valign=\"top\"><font face=\"Tahoma\" size=\"1\">\n " + ntid + "            \n</font></td>"
                + "<td><font>Some Name</font></td><td><font>\n " + in + "\n</font></td>"
                + "<td><font color=\"red\"><br></font></td><td><font></font></td><td>&nbsp;</td>"
                + "<td><font>10.1.1.5</font></td><td><font>" + in + "</font></td><td><font> </font></td>"
                + "<td><font></font></td>\n</tr>\n<td colspan=\"5\">&nbsp;</td>\n</tr>\n";
    }

    private static byte[] sheet(String... punches) {
        String head = "<table border='2px'><tr bgcolor='#87AFC6'><th valign=\"top\" colspan=\"29\"><b>ATLA01-D -CHINO"
                + "</b></th></tr><th>Username</th><th>Employee Name</th><th>Clock In Time</th><th>Clock Out Time</th>"
                + "<th>Hrs Worked</th><th>&nbsp;</th><th>IP Address</th><th>Date Added</th><th>Adjusted By</th>"
                + "<th>Adjusted Date/Time</th></tr>";
        return (head + String.join("", punches) + "<td colspan=\"5\">Notes: in store 10:05</td></tr></table>")
                .getBytes(StandardCharsets.ISO_8859_1);
    }

    private LocalTime clockInOf(Long employeeId) {
        var day = timeClock.day(area, today);
        return java.util.stream.Stream.concat(day.rows().stream(), day.others().stream())
                .filter(r -> r.employeeId().equals(employeeId)).findFirst().orElseThrow().clockIn();
    }

    @Test
    void readsOnlyTheNtidAndTheClockInTime() {
        List<TimeSheetParser.Punch> punches = TimeSheetParser.parse(new String(sheet(
                punch("abc12345", LocalDate.of(2026, 12, 31), "09:58:00 AM"),
                punch("DEF67890", LocalDate.of(2026, 12, 31), "12:05:00 PM")), StandardCharsets.ISO_8859_1));
        assertEquals(2, punches.size(), "store names, headings and notes aren't punches");
        assertEquals("ABC12345", punches.get(0).ntid());
        assertEquals(LocalTime.of(9, 58), punches.get(0).clockIn().toLocalTime());
        assertEquals(LocalDate.of(2026, 12, 31), punches.get(0).clockIn().toLocalDate());
        assertEquals(LocalTime.of(12, 5), punches.get(1).clockIn().toLocalTime());
    }

    @Test
    void clocksInWhoIsOnTheSheetAndLeavesTheRestEmpty() {
        var result = timeClock.importSheet(today, sheet(
                punch("ABC12345", today, "12:20:00 AM"),
                punch("ABC12345", today, "12:05:00 AM"), // twice that day: the earliest counts
                punch("ZZZ99999", today, "12:10:00 AM"), // nobody in the app has this NTID
                punch("DEF67890", today.minusDays(1), "12:07:00 AM"))); // another day: skipped
        assertEquals(2, result.onSheet());
        assertEquals(1, result.imported());
        assertEquals(0, result.alreadyIn());
        assertEquals(1, result.otherDays());
        assertEquals(List.of("ZZZ99999"), result.unknown());

        assertEquals(LocalTime.of(0, 5), clockInOf(ana));
        assertNull(clockInOf(ben), "on the sheet for another day only: still to clock in by hand");
        assertNull(clockInOf(cy), "not on the sheet: left empty, to clock in by hand");
    }

    @Test
    void keepsWhatWasEnteredByHandAndCanBeUploadedAgain() {
        timeClock.clockIn(new TimeClockDtos.ClockInRequest(ben, today, LocalTime.of(0, 1), null, null));
        byte[] file = sheet(punch("ABC12345", today, "12:05:00 AM"), punch("DEF67890", today, "12:09:00 AM"));

        var first = timeClock.importSheet(today, file);
        assertEquals(1, first.imported());
        assertEquals(1, first.alreadyIn());
        assertEquals(LocalTime.of(0, 1), clockInOf(ben), "the time entered by hand stays");

        var again = timeClock.importSheet(today, file);
        assertEquals(0, again.imported());
        assertEquals(2, again.alreadyIn());
        assertEquals(LocalTime.of(0, 5), clockInOf(ana));
    }

    @Test
    void onlyBackOfficeAndAdminsUploadAndTheFileMustBeTheSheet() {
        assertThrows(BusinessRuleException.class,
                () -> timeClock.importSheet(today, "not the sheet".getBytes(StandardCharsets.ISO_8859_1)));
        assertThrows(BusinessRuleException.class,
                () -> timeClock.importSheet(today.plusDays(1), sheet(punch("ABC12345", today, "12:05:00 AM"))));

        TestUsers.signInAs(999L, Role.MANAGER, area);
        assertThrows(AccessDeniedException.class,
                () -> timeClock.importSheet(today, sheet(punch("ABC12345", today, "12:05:00 AM"))));
    }
}
