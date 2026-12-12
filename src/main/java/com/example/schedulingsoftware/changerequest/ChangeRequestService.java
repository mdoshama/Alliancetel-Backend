package com.example.schedulingsoftware.changerequest;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.area.AreaService;
import com.example.schedulingsoftware.auth.AccessPolicy;
import com.example.schedulingsoftware.auth.CurrentUser;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.ChangeRequestView;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.CreateRequest;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.common.InputRules;
import com.example.schedulingsoftware.common.ResourceNotFoundException;
import com.example.schedulingsoftware.dayoff.DayOffService;
import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.employee.EmployeeService;
import com.example.schedulingsoftware.schedule.DayType;
import com.example.schedulingsoftware.schedule.ScheduleService;
import com.example.schedulingsoftware.store.Store;
import com.example.schedulingsoftware.store.StoreService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Change requests: an Area Manager (who only views the schedule) asks; the area's manager / Market Manager, or an
 * admin, makes the change on the schedule and marks the request done, or turns it down.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChangeRequestService {

    /** Enough for a busy week; stops one account from flooding a manager. */
    static final int MAX_OPEN_PER_PERSON = 30;

    private final ChangeRequestRepository repository;
    private final AreaService areaService;
    private final EmployeeService employeeService;
    private final AccessPolicy accessPolicy;
    private final ScheduleService scheduleService;
    private final StoreService storeService;

    /** An Area Manager: their own requests. Managers: their area's. Admins: an area's, or every area's. Newest first. */
    @Transactional(readOnly = true)
    public List<ChangeRequestView> list(Long areaId) {
        CurrentUser user = accessPolicy.current();
        List<ChangeRequest> found;
        if (user.isAreaManager()) {
            found = repository.findTop200ByRequestedByIdOrderByCreatedAtDesc(user.id());
        } else {
            Long area = managedArea(user, areaId);
            found = area == null ? repository.findTop200ByOrderByCreatedAtDesc()
                    : repository.findTop200ByAreaIdOrderByCreatedAtDesc(area);
        }
        return found.stream().map(r -> view(r, user)).toList();
    }

    /** How many are waiting: for the menu badge. */
    @Transactional(readOnly = true)
    public long openCount(Long areaId) {
        CurrentUser user = accessPolicy.current();
        if (user.isAreaManager()) {
            return repository.countByRequestedByIdAndStatus(user.id(), ChangeRequest.Status.OPEN);
        }
        Long area = managedArea(user, areaId);
        return area == null ? repository.countByStatus(ChangeRequest.Status.OPEN)
                : repository.countByAreaIdAndStatus(area, ChangeRequest.Status.OPEN);
    }

    @Transactional
    public ChangeRequestView create(CreateRequest request) {
        CurrentUser user = accessPolicy.current();
        if (!user.isAreaManager()) {
            throw new AccessDeniedException("Change requests are sent by Area Managers.");
        }
        if (user.areaId() == null) {
            throw new BusinessRuleException("You aren't assigned to an area yet. Ask an admin.");
        }
        String message = InputRules.clean(request.message());
        boolean draft = request.changes() != null && !request.changes().isEmpty();
        if (message == null && !draft) {
            throw new BusinessRuleException("Say what needs changing.");
        }
        if (message == null) {
            message = request.changes().size() == 1 ? "Proposed change" : request.changes().size() + " proposed changes";
        }
        LocalDate monday = DayOffService.weekStart(request.weekStart());
        LocalDate day = request.workDate();
        if (day != null && (day.isBefore(monday) || day.isAfter(monday.plusDays(6)))) {
            throw new BusinessRuleException("That day isn't in the week you picked.");
        }
        if (monday.plusDays(6).isBefore(LocalDate.now())) {
            throw new BusinessRuleException("That week is over.");
        }
        if (repository.countByRequestedByIdAndStatus(user.id(), ChangeRequest.Status.OPEN) >= MAX_OPEN_PER_PERSON) {
            throw new BusinessRuleException("You have " + MAX_OPEN_PER_PERSON
                    + " requests waiting already. Wait for an answer, or take one back.");
        }
        ChangeRequest r = new ChangeRequest();
        r.setArea(areaService.getArea(user.areaId()));
        r.setRequestedBy(employeeService.getEmployee(user.id()));
        r.setWeekStart(monday);
        r.setWorkDate(day);
        r.setMessage(message.length() > 1000 ? message.substring(0, 1000) : message);
        r.setCreatedAt(Instant.now());
        if (draft) {
            r.getItems().addAll(items(request, user.areaId(), monday));
        }
        repository.save(r);
        log.info("{} asked for a schedule change in {} (week of {})", user.email(), r.getArea().getName(), monday);
        return view(r, user);
    }

    /** The proposed days of a draft, checked: people and stores of the area, days of that week, Work or Off. */
    private List<ChangeRequestItem> items(CreateRequest request, Long areaId, LocalDate monday) {
        List<ChangeRequestItem> items = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ChangeRequestDtos.ItemRequest c : request.changes()) {
            if (c.date().isBefore(monday) || c.date().isAfter(monday.plusDays(6))) {
                throw new BusinessRuleException("A proposed day isn't in that week.");
            }
            if (c.type() != DayType.WORK && c.type() != DayType.OFF) {
                throw new BusinessRuleException("A proposed day is Work or Off.");
            }
            if (!seen.add(c.employeeId() + "|" + c.date())) {
                throw new BusinessRuleException("The same day is proposed twice.");
            }
            Employee person = employeeService.getEmployee(c.employeeId());
            String from = scheduleService.dayLabel(areaId, c.date(), person.getId());
            if (person.getArea() == null || !areaId.equals(person.getArea().getId()) || from == null) {
                throw new BusinessRuleException(person.getFullName() + " isn't on that week's schedule.");
            }
            String to = "Off";
            Long storeId = null;
            if (c.type() == DayType.WORK) {
                to = "Work";
                if (c.storeId() != null) {
                    Store store = storeService.getStore(c.storeId());
                    // Operations and Trainers can be sent to any store; everyone else works in their own area.
                    if (!store.isActive() || !(person.isRoaming() || store.getArea().getId().equals(areaId))) {
                        throw new BusinessRuleException(store.getName() + " can't be picked for " + person.getFirstName() + ".");
                    }
                    storeId = store.getId();
                    to = person.isStoreless() ? "Visit " + store.getName() : store.getName();
                }
            }
            ChangeRequestItem item = new ChangeRequestItem();
            item.setEmployeeId(person.getId());
            item.setEmployeeName(person.getFullName());
            item.setWorkDate(c.date());
            item.setToType(c.type());
            item.setToStoreId(storeId);
            item.setFromLabel(from);
            item.setToLabel(to);
            items.add(item);
        }
        return items;
    }

    /** The area's manager / Market Manager, or an admin: the change was made, or it's turned down. */
    @Transactional
    public ChangeRequestView decide(Long id, boolean done, String reply) {
        return decide(id, done, reply, false);
    }

    /** Same; with {@code apply}, a draft's proposed days are made on the schedule first (all or nothing). */
    @Transactional
    public ChangeRequestView decide(Long id, boolean done, String reply, boolean apply) {
        ChangeRequest r = get(id);
        accessPolicy.requireManagerOf(r.getArea().getId());
        if (r.getStatus() != ChangeRequest.Status.OPEN) {
            throw new BusinessRuleException("This request has already been answered.");
        }
        if (done && apply && !r.getItems().isEmpty()) {
            scheduleService.applyProposed(r.getArea().getId(), r.getWeekStart(), r.getItems().stream()
                    .map(i -> new ScheduleService.ProposedDay(i.getEmployeeId(), i.getWorkDate(), i.getToType(),
                            i.getToStoreId()))
                    .toList());
        }
        CurrentUser user = accessPolicy.current();
        String note = InputRules.clean(reply);
        r.setStatus(done ? ChangeRequest.Status.DONE : ChangeRequest.Status.DECLINED);
        r.setReply(note == null ? null : note.length() > 500 ? note.substring(0, 500) : note);
        r.setDecidedBy(user.fullName());
        r.setDecidedAt(Instant.now());
        log.info("{} {} change request {} in {}", user.email(), done ? "completed" : "declined", id,
                r.getArea().getName());
        return view(r, user);
    }

    /** The asker takes back a request nobody has answered yet. */
    @Transactional
    public void cancel(Long id) {
        ChangeRequest r = get(id);
        CurrentUser user = accessPolicy.current();
        if (!r.getRequestedBy().getId().equals(user.id())) {
            throw new AccessDeniedException("You can only take back your own requests.");
        }
        if (r.getStatus() != ChangeRequest.Status.OPEN) {
            throw new BusinessRuleException("This request has already been answered.");
        }
        repository.delete(r);
    }

    private ChangeRequest get(Long id) {
        return repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Change request", id));
    }

    /** The area a manager or admin is looking at (null = every area, admins only). Others are refused. */
    private Long managedArea(CurrentUser user, Long areaId) {
        if (!user.isAdmin() && !user.isManager()) {
            throw new AccessDeniedException("You don't have permission to do that.");
        }
        return accessPolicy.restrictToArea(areaId);
    }

    private static ChangeRequestView view(ChangeRequest r, CurrentUser user) {
        Employee by = r.getRequestedBy();
        boolean open = r.getStatus() == ChangeRequest.Status.OPEN;
        return new ChangeRequestView(r.getId(), r.getArea().getId(), r.getArea().getName(),
                by.getSubArea() == null ? null : by.getSubArea().getName(), by.getId(), by.getFullName(),
                r.getWeekStart(), r.getWorkDate(), r.getMessage(), r.getStatus(), r.getReply(), r.getDecidedBy(),
                r.getCreatedAt(), r.getDecidedAt(), open && user.manages(r.getArea().getId()),
                open && by.getId().equals(user.id()),
                r.getItems().stream().map(i -> new ChangeRequestDtos.ItemView(i.getEmployeeId(), i.getEmployeeName(),
                        i.getWorkDate(), i.getFromLabel(), i.getToLabel())).toList());
    }
}
