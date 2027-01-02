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
import com.example.schedulingsoftware.store.Store;
import com.example.schedulingsoftware.store.StoreDayHours;
import com.example.schedulingsoftware.store.StoreRepository;

/**
 * The daily store log (Time Clock › Camera): what back office sees on each store's cameras, filled in the app in
 * place of the camera team's Excel sheet. Back office and admins fill it; managers can read their own area's.
 */
@Service
public class StoreLogService {

    private final StoreDayLogRepository logs;
    private final StoreRepository stores;
    private final AccessPolicy accessPolicy;
    private final ZoneId zone;

    public StoreLogService(StoreDayLogRepository logs, StoreRepository stores, AccessPolicy accessPolicy,
            @Value("${alliancetel.scheduling.zone:America/Los_Angeles}") String zone) {
        this.logs = logs;
        this.stores = stores;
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
        line.setOpenedAt(minute(request.openedAt()));
        line.setClosedAt(minute(request.closedAt()));
        // "Not done" and a time can't both stand: not done wins, as it is the later tap.
        line.setCleaningNotDone(request.cleaningNotDone());
        line.setCleaningAt(request.cleaningNotDone() ? null : minute(request.cleaningAt()));
        line.setInventoryNotDone(request.inventoryNotDone());
        line.setInventoryAt(request.inventoryNotDone() ? null : minute(request.inventoryAt()));
        line.setDepositNotDone(request.depositNotDone());
        line.setDepositAt(request.depositNotDone() ? null : minute(request.depositAt()));
        line.setUniformOk(request.uniformOk());
        line.setUniformNote(InputRules.clean(request.uniformNote()));
        line.setCameraOffline(request.cameraOffline());
        line.setNote(InputRules.clean(request.note()));
        line.setUpdatedBy(user.fullName());
        return view(store, date, logs.save(line));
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
                    opens, closes, date, null, null, null, false, null, false, null, false, null, null, false, null,
                    0, null, null);
        }
        int done = (l.getOpenedAt() != null ? 1 : 0) + (l.getClosedAt() != null ? 1 : 0)
                + (l.getCleaningAt() != null || l.isCleaningNotDone() ? 1 : 0)
                + (l.getInventoryAt() != null || l.isInventoryNotDone() ? 1 : 0)
                + (l.getDepositAt() != null || l.isDepositNotDone() ? 1 : 0) + (l.getUniformOk() != null ? 1 : 0);
        return new StoreLogDtos.View(st.getId(), st.getName(), st.getDisplayColor(), areaId, areaName, open, opens,
                closes, date, l.getOpenedAt(), l.getClosedAt(), l.getCleaningAt(), l.isCleaningNotDone(),
                l.getInventoryAt(), l.isInventoryNotDone(), l.getDepositAt(), l.isDepositNotDone(), l.getUniformOk(),
                l.getUniformNote(), l.isCameraOffline(), l.getNote(), done, l.getUpdatedBy(), l.getUpdatedAt());
    }
}
