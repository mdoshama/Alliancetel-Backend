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
    @Autowired com.example.schedulingsoftware.dayoff.DayOffService dayOffService;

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

        // Not a manager of another area; the area's own manager and its Market Manager can.
        TestUsers.signInAs(-9L, Role.MANAGER, otherArea);
        assertThatThrownBy(() -> scheduleService.borrow(here.id(), oli, oliWork.date(), storeA))
                .isInstanceOf(AccessDeniedException.class);
        TestUsers.signInAsMarketManager(mm, null, Set.of(area));
        assertThat(scheduleService.borrowCandidates(area, oliWork.date()))
                .filteredOn(c -> c.employeeId().equals(oli)).singleElement()
                .satisfies(c -> assertThat(c.day()).isEqualTo(DayType.WORK));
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
    void aManagerBringsInSomeoneEvenOnTheirDayOff() {
        ScheduleResponse here = scheduleService.generate(area, week, true);
        // The other area's week isn't made yet, but Oli already has Tuesday off there.
        LocalDate tuesday = week.plusDays(1);
        LocalDate wednesday = week.plusDays(2);
        dayOffService.create(new com.example.schedulingsoftware.dayoff.DayOffDtos.CreateDayOffRequest(oli,
                List.of(tuesday), null, false, true));

        // The area's own manager (not only a Market Manager or admin) can bring people in, someone who is off too:
        // they are listed as off, and can still be picked.
        TestUsers.signInAs(manager, Role.MANAGER, area);
        assertThat(scheduleService.borrowCandidates(area, tuesday))
                .filteredOn(c -> c.employeeId().equals(oli)).singleElement()
                .satisfies(c -> {
                    assertThat(c.day()).as("off that day").isEqualTo(DayType.OFF);
                    assertThat(c.available()).as("can still be brought in").isTrue();
                    assertThat(c.employeeCode()).isEqualTo("RL-3");
                });
        ScheduleResponse pulled = scheduleService.borrow(here.id(), oli, tuesday, storeA);
        assertThat(pulled.borrowed()).singleElement().satisfies(b -> {
            assertThat(b.employeeId()).isEqualTo(oli);
            assertThat(b.date()).isEqualTo(tuesday);
        });
        // Their own area's schedule keeps the day off, and says where they are that day.
        TestUsers.signInAsAdmin();
        ScheduleResponse home = scheduleService.generate(otherArea, week, true);
        assertThat(row(home, oli).days().get(1)).satisfies(c -> {
            assertThat(c.type()).isNotEqualTo(DayType.WORK);
            assertThat(c.lentTo()).isEqualTo("RL A Store · RL Area");
        });
        TestUsers.signInAs(manager, Role.MANAGER, area);

        assertThat(scheduleService.borrowCandidates(area, wednesday))
                .filteredOn(c -> c.employeeId().equals(oli)).singleElement()
                .satisfies(c -> assertThat(c.available()).isTrue());
        ScheduleResponse after = scheduleService.borrow(here.id(), oli, wednesday, storeA);
        assertThat(after.borrowed()).filteredOn(b -> b.date().equals(wednesday)).singleElement()
                .satisfies(b -> assertThat(b.employeeId()).isEqualTo(oli));
        // This area reads the rest of Oli's week too: nothing for the two days here (they are in "borrowed"), and
        // each other day is either off or a store of their home area.
        assertThat(after.guestDays()).filteredOn(g -> g.employeeId().equals(oli))
                .hasSize(5)
                .noneMatch(g -> g.date().equals(tuesday) || g.date().equals(wednesday))
                .allSatisfy(g -> {
                    assertThat(g.off() || g.storeName() != null).isTrue();
                    if (!g.off()) {
                        assertThat(g.areaName()).isEqualTo("RL Other");
                    }
                });
        // Already covering here: not available for another store that day.
        assertThat(scheduleService.borrowCandidates(area, wednesday))
                .filteredOn(c -> c.employeeId().equals(oli)).singleElement()
                .satisfies(c -> assertThat(c.available()).isFalse());
        // Managers see phones on the schedule (to find people by them); the row carries it.
        assertThat(row(after, ann)).isNotNull();
    }

    @Test
    void onADraftTheManagerGivesAnyNumberOfDaysOff() {
        ScheduleResponse s = scheduleService.generate(area, week, true);
        TestUsers.signInAs(manager, Role.MANAGER, area);
        // A vacation: six days off for someone who works six days a week. Every one of them stays.
        List<DayCell> days = row(s, ann).days();
        for (int i = 0; i < 6; i++) {
            scheduleService.updateEntry(s.id(), days.get(i).entryId(), DayType.OFF, null);
        }
        EmployeeRow after = row(scheduleService.find(area, week).orElseThrow(), ann);
        assertThat(after.days().subList(0, 6)).allSatisfy(c -> assertThat(c.type()).isNotEqualTo(DayType.WORK));
        // And the other way: every day a work day.
        for (DayCell c : after.days()) {
            scheduleService.updateEntry(s.id(), c.entryId(), DayType.WORK, storeA);
        }
        assertThat(row(scheduleService.find(area, week).orElseThrow(), ann).days())
                .allSatisfy(c -> assertThat(c.type()).isEqualTo(DayType.WORK));
        // It publishes as the manager left it.
        for (int i = 0; i < 6; i++) {
            scheduleService.updateEntry(s.id(), days.get(i).entryId(), DayType.OFF, null);
        }
        ScheduleResponse published = scheduleService.publish(s.id());
        assertThat(row(published, ann).days().subList(0, 6))
                .allSatisfy(c -> assertThat(c.type()).isNotEqualTo(DayType.WORK));
    }

    @Test
    void aManagerHelpsInAnotherAreaOnceGivenIt() {
        scheduleService.generate(otherArea, week, true);
        // Not before they're given the area.
        TestUsers.signInAs(manager, Role.MANAGER, area);
        assertThatThrownBy(() -> scheduleService.find(otherArea, week)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> employeeService.setManagedAreas(manager, List.of(otherArea)))
                .isInstanceOf(AccessDeniedException.class);

        // A Market Manager gives the areas they run, and no others.
        TestUsers.signInAsAdmin();
        Long mm = employeeService.create(person("RL-15", "Mia", Role.MARKET_MANAGER, null, null, false)).employee().id();
        employeeService.setManagedAreas(mm, List.of(otherArea));
        Long third = areaService.create(new AreaRequest("RL Third", null, true)).id();
        TestUsers.signInAsMarketManager(mm, null, Set.of(otherArea));
        assertThatThrownBy(() -> employeeService.setManagedAreas(manager, List.of(third)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(employeeService.setManagedAreas(manager, List.of(otherArea)).managedAreaIds()).containsExactly(otherArea);

        // Now they make that area's schedule like its manager; still not an admin of it.
        var asHelper = new com.example.schedulingsoftware.auth.CurrentUser(manager, "m@t.example", "Max Rl", Role.MANAGER,
                area, false, Set.of(area, otherArea));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(asHelper, null,
                        List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_MANAGER"))));
        ScheduleResponse theirs = scheduleService.find(otherArea, week).orElseThrow();
        DayCell oliDay = row(theirs, oli).days().get(0);
        scheduleService.updateEntry(theirs.id(), oliDay.entryId(), DayType.OFF, null);
        assertThat(areaService.findAll()).extracting(a -> a.id()).contains(area, otherArea).doesNotContain(third);
        assertThatThrownBy(() -> storeService.create(new StoreRequest(otherArea, "RL Z", "RZ", null, 1, true, null, null, null, null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> scheduleService.find(third, week)).isInstanceOf(AccessDeniedException.class);

        // An admin's list replaces it: taken away again.
        TestUsers.signInAsAdmin();
        assertThat(employeeService.setManagedAreas(manager, List.of()).managedAreaIds()).isEmpty();
    }

    @Test
    void aUniversalFloaterCanBeBroughtInByAnyAreasManager() {
        Long flo = employeeService.create(new EmployeeRequest("RL-16", "Flo", "Rl", "rl-16@t.example", null, Role.EMPLOYEE,
                otherArea, otherStore, 6, true, false, null, null, null, null, null, null, null, null, null, true))
                .employee().id();
        // A universal floater has no home store.
        assertThat(employeeService.findById(flo).universalFloater()).isTrue();
        assertThat(employeeService.findById(flo).homeStoreId()).isNull();
        ScheduleResponse here = scheduleService.generate(area, week, true);
        ScheduleResponse there = scheduleService.generate(otherArea, week, true);
        DayCell floWork = row(there, flo).days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow();
        assertThat(row(there, flo).universalFloater()).isTrue();

        // The area's manager brings people in too; universal floaters are listed first.
        TestUsers.signInAs(manager, Role.MANAGER, area);
        assertThat(scheduleService.borrowCandidates(area, floWork.date()))
                .extracting(ScheduleDtos.BorrowCandidate::employeeId).startsWith(flo).contains(oli);
        ScheduleResponse after = scheduleService.borrow(here.id(), flo, floWork.date(), storeA);
        assertThat(after.borrowed()).singleElement().satisfies(b -> assertThat(b.employeeId()).isEqualTo(flo));
        scheduleService.unborrow(after.borrowed().get(0).id());

        // Only an admin or the area's Market Manager decides who is one.
        TestUsers.signInAs(manager, Role.MANAGER, area);
        assertThatThrownBy(() -> employeeService.update(ann, new EmployeeRequest("RL-1", "Ann", "Rl", "rl-1@t.example",
                null, Role.EMPLOYEE, area, storeA, 6, true, false, null, null, null, null, null, null, null, null, null,
                true))).isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void aDayChangedAfterTheWeekWasPublishedIsMarkedForEveryone() {
        ScheduleResponse draft = scheduleService.generate(area, week, true);
        DayCell first = row(draft, ann).days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow();
        // Changes made while it's still the first draft are just the draft: nothing is marked.
        scheduleService.updateEntry(draft.id(), first.entryId(), DayType.WORK, storeB);
        ScheduleResponse out = scheduleService.publish(draft.id());
        assertThat(out.rows()).allSatisfy(r -> assertThat(r.days()).allSatisfy(c -> assertThat(c.changedFrom()).isNull()));

        // Mid-week: back to draft, one day changed, published again.
        scheduleService.revertToDraft(draft.id());
        scheduleService.updateEntry(draft.id(), first.entryId(), DayType.OFF, null);
        ScheduleResponse again = scheduleService.publish(draft.id());
        assertThat(row(again, ann).days()).filteredOn(c -> c.date().equals(first.date())).singleElement()
                .satisfies(c -> assertThat(c.changedFrom()).startsWith("RL B Store"));
        assertThat(row(again, ann).days()).filteredOn(c -> !c.date().equals(first.date()))
                .allSatisfy(c -> assertThat(c.changedFrom()).isNull());

        // The employee sees the mark too.
        TestUsers.signInAs(ann, Role.EMPLOYEE, area);
        assertThat(row(scheduleService.find(area, week).orElseThrow(), ann).days())
                .filteredOn(c -> c.date().equals(first.date())).singleElement()
                .satisfies(c -> assertThat(c.changedFrom()).isNotNull());

        // Put back as it was: no longer marked. Someone brought in after publishing is flagged as a change.
        TestUsers.signInAs(manager, Role.MANAGER, area);
        scheduleService.revertToDraft(draft.id());
        scheduleService.updateEntry(draft.id(), first.entryId(), DayType.WORK, storeB);
        ScheduleResponse back = scheduleService.publish(draft.id());
        assertThat(row(back, ann).days()).allSatisfy(c -> assertThat(c.changedFrom()).isNull());
        TestUsers.signInAsAdmin();
        ScheduleResponse there = scheduleService.generate(otherArea, week, true);
        DayCell oliWork = row(there, oli).days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow();
        TestUsers.signInAs(manager, Role.MANAGER, area);
        assertThat(scheduleService.borrow(draft.id(), oli, oliWork.date(), storeA).borrowed()).singleElement()
                .satisfies(b -> assertThat(b.addedAfterPublish()).isTrue());
    }

    @Test
    void someoneNewToTheAreaShowsOnTheWeekWithoutResettingIt() {
        ScheduleResponse made = scheduleService.generate(area, week, true);
        // The manager already changed something by hand: it must survive.
        DayCell annDay = row(made, ann).days().stream().filter(c -> c.type() == DayType.WORK).findFirst().orElseThrow();
        scheduleService.updateEntry(made.id(), annDay.entryId(), DayType.WORK, storeB);
        scheduleService.createDraft(area, week, ScheduleKind.EMPTY);

        // A new hire, and someone moved in from another area.
        Long nia = employeeService.create(person("RL-17", "Nia", Role.EMPLOYEE, area, storeA, null)).employee().id();
        employeeService.update(oli, person("RL-3", "Oli", Role.EMPLOYEE, area, null, null));

        ScheduleResponse now = scheduleService.find(area, week).orElseThrow();
        assertThat(now.id()).isEqualTo(made.id());
        assertThat(row(now, nia).days()).allSatisfy(c -> {
            assertThat(c.type()).isEqualTo(DayType.WORK);
            assertThat(c.storeId()).isEqualTo(storeA);
        });
        // A floater works with no store yet: the manager places them.
        assertThat(row(now, oli).days()).allSatisfy(c -> assertThat(c.type()).isEqualTo(DayType.WORK));
        assertThat(row(now, ann).days()).filteredOn(c -> c.date().equals(annDay.date())).singleElement()
                .satisfies(c -> assertThat(c.storeId()).isEqualTo(storeB));
        // On a draft built by hand their days are blank, for the manager to place.
        ScheduleResponse byHand = scheduleService.findDraft(area, week, ScheduleKind.EMPTY).orElseThrow();
        assertThat(row(byHand, nia).days()).allSatisfy(c -> assertThat(c.type()).isEqualTo(DayType.UNSET));
        // Loading again adds nobody twice; and the manager changes the new person's days like anyone's.
        ScheduleResponse again = scheduleService.find(area, week).orElseThrow();
        assertThat(again.rows()).filteredOn(r -> r.employeeId().equals(nia)).hasSize(1);
        scheduleService.updateEntry(made.id(), row(again, nia).days().get(0).entryId(), DayType.OFF, null);

        // A published week gets them too, and employees see them.
        scheduleService.publish(made.id());
        Long pat = employeeService.create(person("RL-18", "Pat", Role.EMPLOYEE, area, storeB, null)).employee().id();
        TestUsers.signInAs(ann, Role.EMPLOYEE, area);
        assertThat(scheduleService.find(area, week).orElseThrow().rows()).extracting(EmployeeRow::employeeId).contains(pat, nia);
    }

    @org.junit.jupiter.api.Disabled("The Area Manager role was removed")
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
