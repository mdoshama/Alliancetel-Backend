package com.example.schedulingsoftware.timeclock;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.auth.AccessPolicy;
import com.example.schedulingsoftware.auth.CurrentUser;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.common.InputRules;
import com.example.schedulingsoftware.common.ResourceNotFoundException;
import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.employee.EmployeeRepository;
import com.example.schedulingsoftware.store.Store;
import com.example.schedulingsoftware.store.StoreDayHours;
import com.example.schedulingsoftware.store.StoreRepository;

/**
 * The daily store log (Time Clock › Camera): what back office sees on each store's cameras, filled in the app in
 * place of the camera team's Excel sheet. Back office and admins fill it; managers can read their own area's.
 */
@Service
public class StoreLogService {

    /** The kinds of cleaning back office can tick, in the order they are shown. */
    public static final List<String> CLEANING = List.of("SWEEP", "MOP", "DUST", "TRASH", "DEEP_CLEAN");

    private final StoreDayLogRepository logs;
    private final StoreRepository stores;
    private final EmployeeRepository employees;
    private final AccessPolicy accessPolicy;
    private final ZoneId zone;

    public StoreLogService(StoreDayLogRepository logs, StoreRepository stores, EmployeeRepository employees,
            AccessPolicy accessPolicy,
            @Value("${alliancetel.scheduling.zone:America/Los_Angeles}") String zone) {
        this.logs = logs;
        this.stores = stores;
        this.employees = employees;
        this.accessPolicy = accessPolicy;
        this.zone = ZoneId.of(zone);
    }

    /** Every active store's log for the day (default today), A to Z: one area, or all the areas that are on. */
    @Transactional(readOnly = true)
    public List<StoreLogDtos.View> day(Long requestedAreaId, LocalDate requestedDate) {
        Long areaId = accessPolicy.restrictToArea(requestedAreaId);
        LocalDate date = requestedDate != null ? requestedDate : LocalDate.now(zone);
        Map<Long, StoreDayLog> byStore = new HashMap<>();
        logs.findByLogDate(date).forEach(l -> byStore.put(l.getStore().getId(), l));
        List<Store> list = areaId == null ? stores.findAllByOrderByNameAsc() : stores.findByAreaIdOrderByNameAsc(areaId);
        return list.stream().filter(Store::isActive)
                .filter(st -> areaId != null || st.getArea() == null || st.getArea().isActive())
                .sorted(Comparator.comparing(Store::getName, String.CASE_INSENSITIVE_ORDER))
                .map(st -> view(st, date, byStore.get(st.getId())))
                .toList();
    }

    /** Saves a store's log for a day (today or earlier). The whole line is replaced by what is sent. */
    @Transactional
    public StoreLogDtos.View save(Long storeId, LocalDate date, StoreLogDtos.SaveRequest request) {
        CurrentUser user = accessPolicy.current();
        if (!user.isAdmin() && !user.isBackOffice()) {
            throw new AccessDeniedException("Only back office and admins fill the store log.");
        }
        if (date.isAfter(LocalDate.now(zone))) {
            throw new BusinessRuleException("You can't fill the log for a day that hasn't come yet.");
        }
        Store store = stores.findById(storeId).orElseThrow(() -> new ResourceNotFoundException("Store", storeId));
        StoreDayLog line = logs.findByStoreIdAndLogDate(storeId, date).orElseGet(() -> {
            StoreDayLog created = new StoreDayLog();
            created.setStore(store);
            created.setLogDate(date);
            return created;
        });
        // "Not done" and a time can't both stand: not done wins, as it is the later tap.
        line.setCleaningNotDone(request.cleaningNotDone());
        line.setCleaningAt(request.cleaningNotDone() ? null : minute(request.cleaningAt()));
        // Only the kinds on the list are kept, in the list's order.
        List<String> kinds = request.cleaningNotDone() || request.cleaningTypes() == null ? List.of()
                : CLEANING.stream().filter(request.cleaningTypes()::contains).toList();
        line.setCleaningTypes(kinds.isEmpty() ? null : String.join(",", kinds));
        line.setCleaningBy(request.cleaningNotDone() ? null : person(request.cleaningById()));
        line.setInventoryNotDone(request.inventoryNotDone());
        line.setInventoryAt(request.inventoryNotDone() ? null : minute(request.inventoryAt()));
        line.setDepositNotDone(request.depositNotDone());
        line.setDepositAt(request.depositNotDone() ? null : minute(request.depositAt()));
        line.setDepositBy(request.depositNotDone() ? null : person(request.depositById()));
        line.setCameraOffline(request.cameraOffline());
        line.setNote(InputRules.clean(request.note()));
        line.setUpdatedBy(user.fullName());
        return view(store, date, logs.save(line));
    }

    /** The person a "by whom" names; null when nobody is picked. */
    private Employee person(Long employeeId) {
        return employeeId == null ? null : employees.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee", employeeId));
    }

    private static LocalTime minute(LocalTime time) {
        return time == null ? null : time.truncatedTo(ChronoUnit.MINUTES);
    }

    private static StoreLogDtos.View view(Store st, LocalDate date, StoreDayLog l) {
        boolean open = st.isOpenOn(date);
        StoreDayHours h = st.hoursOn(date);
        LocalTime opens = open && h != null ? h.getOpensAt() : null;
        LocalTime closes = open && h != null ? h.getClosesAt() : null;
        Long areaId = st.getArea() == null ? null : st.getArea().getId();
        String areaName = st.getArea() == null ? null : st.getArea().getName();
        if (l == null) {
            return new StoreLogDtos.View(st.getId(), st.getName(), st.getDisplayColor(), areaId, areaName, open,
                    opens, closes, date, null, false, List.of(), null, null, null, false, null, false, null, null,
                    false, null, 0, null, null);
        }
        int done = (l.getCleaningAt() != null || l.isCleaningNotDone() ? 1 : 0)
                + (l.getInventoryAt() != null || l.isInventoryNotDone() ? 1 : 0)
                + (l.getDepositAt() != null || l.isDepositNotDone() ? 1 : 0);
        List<String> kinds = l.getCleaningTypes() == null || l.getCleaningTypes().isBlank() ? List.of()
                : List.of(l.getCleaningTypes().split(","));
        Employee cleaner = l.getCleaningBy();
        Employee by = l.getDepositBy();
        return new StoreLogDtos.View(st.getId(), st.getName(), st.getDisplayColor(), areaId, areaName, open, opens,
                closes, date, l.getCleaningAt(), l.isCleaningNotDone(), kinds,
                cleaner == null ? null : cleaner.getId(), cleaner == null ? null : cleaner.getFullName(),
                l.getInventoryAt(), l.isInventoryNotDone(), l.getDepositAt(), l.isDepositNotDone(),
                by == null ? null : by.getId(), by == null ? null : by.getFullName(), l.isCameraOffline(),
                l.getNote(), done, l.getUpdatedBy(), l.getUpdatedAt());
    }
}
