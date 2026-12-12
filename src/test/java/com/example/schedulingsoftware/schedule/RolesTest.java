package com.example.schedulingsoftware.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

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
import com.example.schedulingsoftware.changerequest.ChangeRequest;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.ChangeRequestView;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.CreateRequest;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.ItemRequest;
import com.example.schedulingsoftware.changerequest.ChangeRequestService;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeRequest;
import com.example.schedulingsoftware.employee.EmployeeService;
import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.schedule.ScheduleDtos.DayCell;
import com.example.schedulingsoftware.schedule.ScheduleDtos.EmployeeRow;
import com.example.schedulingsoftware.schedule.ScheduleDtos.ScheduleResponse;
import com.example.schedulingsoftware.store.StoreDtos.StoreRequest;
import com.example.schedulingsoftware.store.StoreService;
import com.example.schedulingsoftware.support.TestUsers;

/** Trainers, Market Managers running their areas, and drafts sent by Area Managers. */
@SpringBootTest
@Transactional
class RolesTest {

    @Autowired AreaService areaService;
    @Autowired SubAreaService subAreaService;
    @Autowired StoreService storeService;
    @Autowired EmployeeService employeeService;
    @Autowired ScheduleService scheduleService;
    @Autowired ChangeRequestService changeRequests;

    Long area;
    Long otherArea;
    Long storeA;
    Long storeB;
    Long otherStore;
    Long ann;
    Long oli;
    Long manager;
    final LocalDate week = com.example.schedulingsoftware.dayoff.DayOffService.weekStart(LocalDate.now()).plusWeeks(1);

    @BeforeEach
    void setUp() {
        TestUsers.signInAsAdmin();
        area = areaService.create(new AreaRequest("RL Area", null, true)).id();
        otherArea = areaService.create(new AreaRequest("RL Other", null, true)).id();
        storeA = storeService.create(new StoreRequest(area, "RL A Store", "RA", null, 1, true, null, null, null, null)).id();
        storeB = storeService.create(new StoreRequest(area, "RL B Store", "RB", null, 1, true, null, null, null, null)).id();
        otherStore = storeService.create(new StoreRequest(otherArea, "RL O Store", "RO", null, 1, true, null, null, null, null)).id();
        ann = employeeService.create(person("RL-1", "Ann", Role.EMPLOYEE, area, storeA, null)).employee().id();
        employeeService.create(person("RL-2", "Bob", Role.EMPLOYEE, area, storeB, null));
        oli = employeeService.create(person("RL-3", "Oli", Role.EMPLOYEE, otherArea, otherStore, null)).employee().id();
        manager = employeeService.create(person("RL-4", "Max", Role.MANAGER, area, storeA, null)).employee().id();
    }

    @AfterEach
    void signOut() {
        TestUsers.signOut();
    }

    private EmployeeRequest person(String code, String first, Role role, Long areaId, Long store, Boolean onSchedule) {
        return new EmployeeRequest(code, first, "Rl", code.toLowerCase() + "@t.example", null, role, areaId,
                store, 6, true, false, null, null, null, null, onSchedule, null, null, null);
    }

    private static EmployeeRow row(ScheduleResponse s, Long id) {
        return s.rows().stream().filter(r -> r.employeeId().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void aTrainerIsOnTheScheduleWithoutAStoreAndVisitsAnyArea() {
        Long tina = employeeService.create(person("RL-5", "Tina", Role.TRAINER, area, storeA, null)).employee().id();
        ScheduleResponse s = scheduleService.generate(area, week, true);
        EmployeeRow r = row(s, tina);
        assertThat(r.storeless()).isTrue();
        assertThat(r.homeStoreId()).isNull();
        DayCell work = r.days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow();
        assertThat(work.storeId()).isNull();

        // Sent to a store in another area: that area's schedule shows the visit.
        scheduleService.setVisit(s.id(), work.entryId(), otherStore);
        scheduleService.generate(otherArea, week, true);
        ScheduleResponse there = scheduleService.find(otherArea, week).orElseThrow();
        assertThat(there.visitors()).singleElement().satisfies(v -> {
            assertThat(v.employeeId()).isEqualTo(tina);
            assertThat(v.homeAreaName()).isEqualTo("RL Area");
            assertThat(v.storeId()).isEqualTo(otherStore);
            assertThat(v.date()).isEqualTo(work.date());
        });
        assertThat(scheduleService.find(area, week).orElseThrow().visitors()).isEmpty();
        assertThat(storeService.visitOptions()).extracting(StoreService.VisitStore::id).contains(storeA, otherStore);

        // An ordinary employee isn't sent on visits.
        DayCell annWork = row(s, ann).days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow();
        assertThatThrownBy(() -> scheduleService.setVisit(s.id(), annWork.entryId(), otherStore))
                .isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void aMarketManagerOnTheScheduleIsListedFirst() {
        Long mm = employeeService.create(person("RL-6", "Zed", Role.MARKET_MANAGER, area, storeB, true)).employee().id();
        assertThat(employeeService.findById(mm).homeStoreId()).isEqualTo(storeB);
        ScheduleResponse s = scheduleService.generate(area, week, true);
        assertThat(s.rows().get(0).employeeId()).isEqualTo(mm);
        assertThat(s.rows().get(1).employeeId()).isEqualTo(manager);

        // Off the schedule again: no home area or store.
        employeeService.update(mm, person("RL-6", "Zed", Role.MARKET_MANAGER, area, storeB, false));
        assertThat(employeeService.findById(mm).areaId()).isNull();
    }

    @Test
    void aMarketManagerRunsTheirAreasButRemovesNobody() {
        Long mm = employeeService.create(person("RL-7", "Mia", Role.MARKET_MANAGER, null, null, false)).employee().id();
        employeeService.setManagedAreas(mm, List.of(area));
        TestUsers.signInAsMarketManager(mm, null, Set.of(area));

        // People: add, edit and change roles up to Manager, in their areas only.
        Long eve = employeeService.create(person("RL-8", "Eve", Role.EMPLOYEE, area, storeA, null)).employee().id();
        assertThat(employeeService.update(eve, person("RL-8", "Eve", Role.MANAGER, area, storeA, true)).role())
                .isEqualTo(Role.MANAGER);
        employeeService.resetPassword(eve);
        assertThatThrownBy(() -> employeeService.create(person("RL-9", "Out", Role.EMPLOYEE, otherArea, null, null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> employeeService.create(person("RL-10", "Adm", Role.ADMIN, area, null, null)))
                .isInstanceOf(BusinessRuleException.class);
        assertThatThrownBy(() -> employeeService.update(eve, person("RL-8", "Eve", Role.MARKET_MANAGER, area, null, null)))
                .isInstanceOf(BusinessRuleException.class);
        // Removing someone stays with admins.
        EmployeeRequest gone = new EmployeeRequest("RL-8", "Eve", "Rl", "rl-8@t.example", null, Role.MANAGER, area,
                storeA, 6, false, false, null, null, null, null, true, null, null, null);
        assertThatThrownBy(() -> employeeService.update(eve, gone)).isInstanceOf(BusinessRuleException.class);

        // Stores and sub areas of their areas.
        Long store = storeService.create(new StoreRequest(area, "RL New Store", "RN", null, 1, true, null, null, null, null)).id();
        storeService.delete(store);
        subAreaService.create(area, new SubAreaRequest("RL North"));
        assertThatThrownBy(() -> storeService.create(new StoreRequest(otherArea, "RL X", "RX", null, 1, true, null, null, null, null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> subAreaService.create(otherArea, new SubAreaRequest("RL X")))
                .isInstanceOf(AccessDeniedException.class);

        // They put themselves on the schedule; their name, NTID and email stay with admins.
        employeeService.update(mm, person("RL-7", "Mia", Role.MARKET_MANAGER, area, storeA, true));
        assertThat(employeeService.findById(mm).areaId()).isEqualTo(area);
        assertThatThrownBy(() -> employeeService.update(mm, person("RL-7", "Boss", Role.MARKET_MANAGER, area, storeA, true)))
                .isInstanceOf(BusinessRuleException.class);

        // A manager of one area gets none of this.
        TestUsers.signInAs(manager, Role.MANAGER, area);
        assertThatThrownBy(() -> employeeService.create(person("RL-11", "No", Role.EMPLOYEE, area, null, null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> storeService.create(new StoreRequest(area, "RL Y", "RY", null, 1, true, null, null, null, null)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void aMarketManagerPutsThemselvesOnAndOffTheSchedule() {
        Long mm = employeeService.create(person("RL-13", "Mo", Role.MARKET_MANAGER, null, null, false)).employee().id();
        employeeService.setManagedAreas(mm, List.of(area));
        TestUsers.signInAsMarketManager(mm, null, Set.of(area));

        var on = employeeService.setOwnSchedule(true, area, storeA);
        assertThat(on.areaId()).isEqualTo(area);
        assertThat(on.homeStoreId()).isEqualTo(storeA);
        assertThat(on.worksShifts()).isTrue();
        assertThat(on.managedAreas()).extracting(a -> a.id()).contains(area);
        // Not an area they weren't given, and not a store of another area.
        assertThatThrownBy(() -> employeeService.setOwnSchedule(true, otherArea, null))
                .isInstanceOf(BusinessRuleException.class);
        assertThatThrownBy(() -> employeeService.setOwnSchedule(true, area, otherStore))
                .isInstanceOf(BusinessRuleException.class);

        TestUsers.signInAsMarketManager(mm, area, Set.of(area));
        var off = employeeService.setOwnSchedule(false, null, null);
        assertThat(off.areaId()).isNull();
        assertThat(off.worksShifts()).isFalse();
        // They keep managing the area they stepped off.
        assertThat(off.managedAreas()).extracting(a -> a.id()).contains(area);

        // Only for Market Managers.
        TestUsers.signInAs(manager, Role.MANAGER, area);
        assertThatThrownBy(() -> employeeService.setOwnSchedule(false, null, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void aMarketManagerBringsSomeoneInFromAnotherAreaForADay() {
        Long mm = employeeService.create(person("RL-14", "Mia", Role.MARKET_MANAGER, null, null, false)).employee().id();
        employeeService.setManagedAreas(mm, List.of(area));
        ScheduleResponse here = scheduleService.generate(area, week, true);
        ScheduleResponse there = scheduleService.generate(otherArea, week, true);
        DayCell oliWork = row(there, oli).days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow();
        // Another of their days is a day off at home.
        DayCell oliOff = row(there, oli).days().stream()
                .filter(c -> c.type() == DayType.WORK && !c.date().equals(oliWork.date())).findFirst().orElseThrow();
        scheduleService.updateEntry(there.id(), oliOff.entryId(), DayType.OFF, null);
        int dayIndex = here.dates().indexOf(oliWork.date());
        int before = here.storeCoverage().stream().filter(c -> storeA.equals(c.storeId())).findFirst().orElseThrow()
                .dailyHeadCount().get(dayIndex);

        // A manager of one area can't; the area's Market Manager can.
        TestUsers.signInAs(manager, Role.MANAGER, area);
        assertThatThrownBy(() -> scheduleService.borrow(here.id(), oli, oliWork.date(), storeA))
                .isInstanceOf(AccessDeniedException.class);
        TestUsers.signInAsMarketManager(mm, null, Set.of(area));
        assertThat(scheduleService.borrowCandidates(area, oliWork.date()))
                .filteredOn(c -> c.employeeId().equals(oli)).singleElement()
                .satisfies(c -> assertThat(c.day()).isEqualTo(DayType.WORK));
        assertThatThrownBy(() -> scheduleService.borrow(here.id(), oli, oliOff.date(), storeA))
                .isInstanceOf(BusinessRuleException.class);
        assertThatThrownBy(() -> scheduleService.borrow(here.id(), ann, oliWork.date(), storeA))
                .isInstanceOf(BusinessRuleException.class);

        ScheduleResponse after = scheduleService.borrow(here.id(), oli, oliWork.date(), storeA);
        assertThat(after.borrowed()).singleElement().satisfies(b -> {
            assertThat(b.employeeId()).isEqualTo(oli);
            assertThat(b.homeAreaName()).isEqualTo("RL Other");
            assertThat(b.storeId()).isEqualTo(storeA);
        });
        // They count at the store they cover...
        assertThat(after.storeCoverage().stream().filter(c -> storeA.equals(c.storeId())).findFirst().orElseThrow()
                .dailyHeadCount().get(dayIndex)).isEqualTo(before + 1);
        assertThatThrownBy(() -> scheduleService.borrow(here.id(), oli, oliWork.date(), storeB))
                .isInstanceOf(BusinessRuleException.class);

        // ...and not at home that day, where their day says where they are.
        TestUsers.signInAsAdmin();
        ScheduleResponse home = scheduleService.find(otherArea, week).orElseThrow();
        assertThat(row(home, oli).days()).filteredOn(c -> c.date().equals(oliWork.date())).singleElement()
                .satisfies(c -> assertThat(c.lentTo()).isEqualTo("RL A Store · RL Area"));
        assertThat(home.storeCoverage().stream().filter(c -> otherStore.equals(c.storeId())).findFirst().orElseThrow()
                .dailyHeadCount().get(dayIndex)).isZero();

        // Sent back: everything is as before.
        scheduleService.unborrow(after.borrowed().get(0).id());
        assertThat(scheduleService.find(area, week).orElseThrow().borrowed()).isEmpty();
        assertThat(row(scheduleService.find(otherArea, week).orElseThrow(), oli).days())
                .allSatisfy(c -> assertThat(c.lentTo()).isNull());
    }

    @Test
    void anAreaManagerSendsADraftAndTheManagerAppliesIt() {
        Long am = employeeService.create(person("RL-12", "Ari", Role.AREA_MANAGER, area, null, null)).employee().id();
        ScheduleResponse s = scheduleService.generate(area, week, true);
        DayCell annWork = row(s, ann).days().stream()
                .filter(c -> c.type() == DayType.WORK && storeA.equals(c.storeId())).findFirst().orElseThrow();
        DayCell annOther = row(s, ann).days().stream()
                .filter(c -> c.type() == DayType.WORK && !c.date().equals(annWork.date())).findFirst().orElseThrow();

        TestUsers.signInAs(am, Role.AREA_MANAGER, area);
        ChangeRequestView draft = changeRequests.create(new CreateRequest(week, null, null, List.of(
                new ItemRequest(ann, annWork.date(), DayType.WORK, storeB),
                new ItemRequest(ann, annOther.date(), DayType.OFF, null))));
        assertThat(draft.message()).isEqualTo("2 proposed changes");
        assertThat(draft.items()).hasSize(2);
        assertThat(draft.items().get(0).fromLabel()).isEqualTo("RL A Store");
        assertThat(draft.items().get(0).toLabel()).isEqualTo("RL B Store");
        assertThat(draft.items().get(1).toLabel()).isEqualTo("Off");
        // A store of another area, or someone not on the schedule, can't be proposed.
        assertThatThrownBy(() -> changeRequests.create(new CreateRequest(week, null, null,
                List.of(new ItemRequest(ann, annWork.date(), DayType.WORK, otherStore)))))
                .isInstanceOf(BusinessRuleException.class);
        assertThatThrownBy(() -> changeRequests.create(new CreateRequest(week, null, null,
                List.of(new ItemRequest(oli, annWork.date(), DayType.OFF, null)))))
                .isInstanceOf(BusinessRuleException.class);
        // Nothing changed on the schedule by sending it.
        assertThat(row(scheduleService.find(area, week).orElseThrow(), ann).days())
                .filteredOn(c -> c.date().equals(annWork.date())).singleElement()
                .satisfies(c -> assertThat(c.storeId()).isEqualTo(storeA));

        TestUsers.signInAs(manager, Role.MANAGER, area);
        ChangeRequestView done = changeRequests.decide(draft.id(), true, null, true);
        assertThat(done.status()).isEqualTo(ChangeRequest.Status.DONE);
        EmployeeRow after = row(scheduleService.find(area, week).orElseThrow(), ann);
        assertThat(after.days()).filteredOn(c -> c.date().equals(annWork.date())).singleElement()
                .satisfies(c -> assertThat(c.storeId()).isEqualTo(storeB));
        assertThat(after.days()).filteredOn(c -> c.date().equals(annOther.date())).singleElement()
                .satisfies(c -> assertThat(c.type()).isNotEqualTo(DayType.WORK));
    }
}
