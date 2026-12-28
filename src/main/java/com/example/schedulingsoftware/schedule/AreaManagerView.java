package com.example.schedulingsoftware.schedule;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import com.example.schedulingsoftware.area.SubArea;
import com.example.schedulingsoftware.schedule.ScheduleDtos.CoverageGap;
import com.example.schedulingsoftware.schedule.ScheduleDtos.DayCell;
import com.example.schedulingsoftware.schedule.ScheduleDtos.EmployeeRow;
import com.example.schedulingsoftware.schedule.ScheduleDtos.ScheduleResponse;
import com.example.schedulingsoftware.schedule.ScheduleDtos.StoreCoverage;
import com.example.schedulingsoftware.schedule.ScheduleDtos.StoreRef;
import com.example.schedulingsoftware.schedule.ScheduleDtos.WeekRequest;

/**
 * What an Area Manager sees of a week. With a sub area, it's that part only: its stores, its people, and anyone from
 * elsewhere who works a day at one of its stores. Without one, it's the whole area.
 */
final class AreaManagerView {

    private AreaManagerView() {
    }

    static ScheduleResponse narrow(ScheduleResponse r, SubArea subArea) {
        if (subArea == null) {
            return r;
        }
        Long sub = subArea.getId();
        Set<Long> storeIds = r.stores().stream().filter(s -> sub.equals(s.subAreaId())).map(StoreRef::id)
                .collect(Collectors.toSet());
        List<EmployeeRow> rows = r.rows().stream()
                .filter(row -> sub.equals(row.subAreaId()) || row.days().stream().anyMatch(c -> worksAt(c, storeIds)))
                .toList();
        Set<Long> people = rows.stream().map(EmployeeRow::employeeId).collect(Collectors.toSet());
        List<StoreRef> stores = r.stores().stream().filter(s -> storeIds.contains(s.id())).toList();
        List<StoreCoverage> coverage = r.storeCoverage().stream()
                .filter(c -> c.storeId() != null && storeIds.contains(c.storeId())).toList();
        List<CoverageGap> gaps = r.coverageGaps().stream().filter(g -> storeIds.contains(g.storeId())).toList();
        List<WeekRequest> requests = r.requests().stream().filter(q -> people.contains(q.employeeId())).toList();
        // People working at this sub area's stores each day (its own people, when no store is in it yet).
        List<Integer> headCount = new ArrayList<>();
        for (int day = 0; day < r.dates().size(); day++) {
            int d = day;
            headCount.add((int) rows.stream()
                    .filter(row -> !row.storeless() && d < row.days().size())
                    .map(row -> row.days().get(d))
                    .filter(c -> storeIds.isEmpty() ? c.type() == DayType.WORK : worksAt(c, storeIds))
                    .count());
        }
        return new ScheduleResponse(r.id(), r.areaId(), r.areaName() + " · " + subArea.getName(), r.weekStart(),
                r.weekEnd(), r.status(), r.publishedAt(), r.updatedAt(), r.draftSavedAt(), r.changedSinceSave(),
                r.dates(), headCount, requests.size(), stores, coverage, gaps, rows, requests, r.kind(), r.blankDays(),
                // One group: no sub area headings or filters to show.
                List.of(), r.visitors().stream().filter(v -> storeIds.contains(v.storeId())).toList(),
                r.borrowed().stream().filter(v -> storeIds.contains(v.storeId())).toList(),
                // Only of the people brought into this group's stores.
                r.guestDays().stream()
                        .filter(g -> r.borrowed().stream()
                                .anyMatch(v -> storeIds.contains(v.storeId()) && v.employeeId().equals(g.employeeId())))
                        .toList());
    }

    private static boolean worksAt(DayCell c, Set<Long> storeIds) {
        return c.type() == DayType.WORK && c.storeId() != null && storeIds.contains(Objects.requireNonNull(c.storeId()));
    }
}
