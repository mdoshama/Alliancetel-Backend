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
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.area.AreaDtos.AreaRequest;
import com.example.schedulingsoftware.area.AreaDtos.SubAreaRequest;
import com.example.schedulingsoftware.area.AreaService;
import com.example.schedulingsoftware.area.SubAreaService;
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

/** Sub areas: a label on people and stores inside a big area; the area still has one schedule. */
@SpringBootTest
@Transactional
class SubAreaTest {

    @Autowired AreaService areaService;
    @Autowired SubAreaService subAreaService;
    @Autowired StoreService storeService;
    @Autowired EmployeeService employeeService;
    @Autowired ScheduleService scheduleService;

    Long area;
    Long otherArea;
    Long north;
    Long south;
    Long storeNorth;
    Long storeSouth;
    final LocalDate week = com.example.schedulingsoftware.dayoff.DayOffService.weekStart(LocalDate.now()).plusWeeks(1);

    @BeforeEach
    void setUp() {
        TestUsers.signInAsAdmin();
        area = areaService.create(new AreaRequest("Big Area", null, true)).id();
        otherArea = areaService.create(new AreaRequest("Small Area", null, true)).id();
        north = subAreaService.create(area, new SubAreaRequest("North")).id();
        south = subAreaService.create(area, new SubAreaRequest("South")).id();
        storeNorth = storeService.create(new StoreRequest(area, "N Store", "BN", null, 1, true, null, null, null, north)).id();
        storeSouth = storeService.create(new StoreRequest(area, "S Store", "BS", null, 1, true, null, null, null, south)).id();
    }

    @AfterEach
    void signOut() {
        TestUsers.signOut();
    }

    private EmployeeRequest person(String code, String first, Long areaId, Long store, Long subArea) {
        return new EmployeeRequest(code, first, "Sub", code.toLowerCase() + "@t.example", null, Role.EMPLOYEE, areaId,
                store, 6, true, false, null, null, null, null, null, null, null, subArea);
    }

    @Test
    void peopleGetASubAreaOrFloatAndOldRequestsKeepIt() {
        EmployeeResponse ann = employeeService.create(person("SB-1", "Ann", area, storeNorth, north)).employee();
        EmployeeResponse flo = employeeService.create(person("SB-2", "Flo", area, null, null)).employee();
        assertThat(ann.subAreaName()).isEqualTo("North");
        assertThat(flo.subAreaId()).isNull();

        // A request without the field (an older app) keeps the sub area; 0 clears it.
        assertThat(employeeService.update(ann.id(), person("SB-1", "Ann", area, storeNorth, null)).subAreaId())
                .isEqualTo(north);
        assertThat(employeeService.update(ann.id(), person("SB-1", "Ann", area, storeNorth, south)).subAreaId())
                .isEqualTo(south);
        assertThat(employeeService.update(ann.id(), person("SB-1", "Ann", area, storeNorth, 0L)).subAreaId()).isNull();
    }

    @Test
    void aSubAreaMustBelongToThePersonsArea() {
        assertThatThrownBy(() -> employeeService.create(person("SB-3", "Out", otherArea, null, north)))
                .isInstanceOf(BusinessRuleException.class);
        assertThatThrownBy(() -> subAreaService.create(area, new SubAreaRequest("north")))
                .isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void oneScheduleForTheAreaCarriesTheSubAreas() {
        Long ann = employeeService.create(person("SB-4", "Ann", area, storeNorth, north)).employee().id();
        Long bob = employeeService.create(person("SB-5", "Bob", area, storeSouth, south)).employee().id();
        Long flo = employeeService.create(person("SB-6", "Flo", area, null, null)).employee().id();

        ScheduleResponse s = scheduleService.publish(scheduleService.generate(area, week, true).id());
        assertThat(s.subAreas()).extracting(ScheduleDtos.SubAreaRef::name).containsExactly("North", "South");
        assertThat(s.rows()).hasSize(3);
        assertThat(row(s, ann).subAreaId()).isEqualTo(north);
        assertThat(row(s, bob).subAreaId()).isEqualTo(south);
        assertThat(row(s, flo).subAreaId()).isNull();
        assertThat(s.stores()).filteredOn(st -> st.id().equals(storeNorth)).singleElement()
                .satisfies(st -> assertThat(st.subAreaId()).isEqualTo(north));

        // Employees don't see how the area is split.
        TestUsers.signInAs(ann, Role.EMPLOYEE, area);
        ScheduleResponse mine = scheduleService.find(area, week).orElseThrow();
        assertThat(mine.subAreas()).isEmpty();
        assertThat(mine.rows()).allSatisfy(r -> assertThat(r.subAreaId()).isNull());
        assertThat(subAreaService.list(area)).isEmpty();
    }

    @Test
    void removingASubAreaLeavesItsPeopleAsFloaters() {
        Long ann = employeeService.create(person("SB-7", "Ann", area, storeNorth, north)).employee().id();
        assertThat(subAreaService.list(area)).filteredOn(x -> x.id().equals(north)).singleElement()
                .satisfies(x -> {
                    assertThat(x.employeeCount()).isEqualTo(1);
                    assertThat(x.storeCount()).isEqualTo(1);
                });
        subAreaService.delete(area, north);
        assertThat(employeeService.findById(ann).subAreaId()).isNull();
        assertThat(storeService.list(area)).filteredOn(st -> st.id().equals(storeNorth)).singleElement()
                .satisfies(st -> assertThat(st.subAreaId()).isNull());
        assertThat(subAreaService.list(area)).extracting(x -> x.name()).containsExactly("South");
    }

    @Test
    void severalPeopleAndStoresMoveToASubAreaAtOnce() {
        Long ann = employeeService.create(person("SB-8", "Ann", area, storeNorth, north)).employee().id();
        Long flo = employeeService.create(person("SB-9", "Flo", area, null, null)).employee().id();
        subAreaService.assign(area, new com.example.schedulingsoftware.area.AreaDtos.SubAreaAssignRequest(south,
                List.of(ann, flo), List.of(storeNorth)));
        assertThat(employeeService.findById(ann).subAreaId()).isEqualTo(south);
        assertThat(employeeService.findById(flo).subAreaId()).isEqualTo(south);
        assertThat(areaService.findById(area).subAreas()).filteredOn(x -> x.id().equals(south)).singleElement()
                .satisfies(x -> {
                    assertThat(x.employeeCount()).isEqualTo(2);
                    assertThat(x.storeCount()).isEqualTo(2);
                });
        // Back to floaters; someone from another area is refused.
        subAreaService.assign(area, new com.example.schedulingsoftware.area.AreaDtos.SubAreaAssignRequest(0L,
                List.of(flo), null));
        assertThat(employeeService.findById(flo).subAreaId()).isNull();
        Long out = employeeService.create(person("SB-10", "Out", otherArea, null, null)).employee().id();
        assertThatThrownBy(() -> subAreaService.assign(area,
                new com.example.schedulingsoftware.area.AreaDtos.SubAreaAssignRequest(north, List.of(out), null)))
                .isInstanceOf(BusinessRuleException.class);
    }

    private static EmployeeRow row(ScheduleResponse s, Long employeeId) {
        return s.rows().stream().filter(r -> r.employeeId().equals(employeeId)).findFirst().orElseThrow();
    }
}
