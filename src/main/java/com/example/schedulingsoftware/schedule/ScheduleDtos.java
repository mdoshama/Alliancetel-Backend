package com.example.schedulingsoftware.schedule;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import java.time.LocalTime;

import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.store.StoreDtos.DayHours;

import jakarta.validation.constraints.NotNull;

public final class ScheduleDtos {

    private ScheduleDtos() {
    }

    public record GenerateScheduleRequest(@NotNull Long areaId, @NotNull LocalDate weekStart, Boolean force) {

        public GenerateScheduleRequest(Long areaId, LocalDate weekStart) {
            this(areaId, weekStart, null);
        }
    }

    /** Change one day: its type, and for work days the store (null keeps the current one, or the home store). */
    public record UpdateEntryRequest(@NotNull DayType type, Long storeId) {
    }

    /**
     * Drag and drop: the two days trade places, whoever and whenever they are. With {@code storeId}, the dragged work
     * day lands at that store (a drop on a store's row).
     */
    public record ExchangeRequest(@NotNull Long fromEntryId, @NotNull Long toEntryId, Long storeId) {
    }

    /** Two people trade what they are doing on the same day (store and work/off). */
    public record SwapRequest(@NotNull Long entryIdA, @NotNull Long entryIdB) {
    }

    /**
     * "Add people where needed": put someone who already works that day at a short store. People who are off that day
     * are refused.
     */
    public record AddToStoreRequest(@NotNull Long entryId, @NotNull Long storeId) {
    }

    /** Send someone to a store for every day they work this week. */
    public record MoveForWeekRequest(@NotNull Long employeeId, @NotNull Long storeId) {
    }

    /** {@code hours} has seven entries, Monday first. */
    public record StoreRef(Long id, String name, String code, String label, int minStaffPerDay, List<DayHours> hours,
            String color, String address,
            /** The sub area the store is in (managers and admins only); null = none. */
            Long subAreaId) {
    }

    /** A sub area of the schedule's area, for the group headings. */
    public record SubAreaRef(Long id, String name) {
    }

    /** minStaffPerDay is 0 for the "no store assigned" row. */
    public record StoreCoverage(Long storeId, String storeName, String label, int minStaffPerDay,
            List<Integer> dailyHeadCount,
            /** The store's hours on each date of the week (same order as dailyHeadCount). */
            List<DayHours> dailyHours,
            /** The store's color; null for the "no store assigned" row. */
            String color) {
    }

    /** A store that has fewer people than its minimum on a day. */
    public record CoverageGap(Long storeId, String storeName, LocalDate date, int scheduled, int required) {
    }

    public record DayCell(
            Long entryId,
            LocalDate date,
            DayType type,
            Long storeId,
            String storeName,
            String storeLabel,
            /** The store's color, e.g. "#2563EB"; null without a store. */
            String storeColor,
            /** Moved away from the home store automatically to cover another store's minimum. */
            boolean autoAssigned,
            boolean manuallyEdited,
            /** The store's hours that day, i.e. the shift; null when there is no store. */
            LocalTime opensAt,
            LocalTime closesAt,
            /** The assigned store is closed that day (e.g. hours changed after it was set by hand). */
            boolean storeClosed,
            /** A pending day-off request for this day (managers only), or null. */
            WeekRequest request,
            /** On an approved day off: the request it comes from, so a manager can revoke it here (managers only). */
            Long approvedRequestId,
            /**
             * On an approved day off, where it came from: REQUESTED (they asked), REGULAR (their regular day off),
             * RESERVED (the system gave it), EMERGENCY (approved emergency) or MANAGER (given
             * by a manager); null otherwise.
             */
            String offSource,
            /** "Schedule by System": what the system had here, when a manager or admin changed it; null otherwise. */
            String systemLabel,
            /** Operations people: the store they are visiting on this work day (name and color too); null otherwise. */
            Long visitStoreId,
            String visitStoreName,
            String visitStoreColor,
            /** Away that day covering a store in another area ("Hollywood · Los Angeles"); null otherwise. */
            String lentTo,
            /**
             * Changed after the week was first published: what the day was then ("Oceanside 10am–8pm", "Off").
             * Null when unchanged. Everyone sees it, so nobody misses a change made mid-week.
             */
            String changedFrom,
            /**
             * Operations people: every store they go to on this work day, in order (any number, any area). Empty
             * for everyone else and on days off.
             */
            List<com.example.schedulingsoftware.ops.OpsDtos.StopRef> visits,
            /**
             * Operations people's task list that day: how many are done, out of how many. Only for the people who
             * make the schedule (the tasks themselves are never on it); null otherwise or when there is no task.
             */
            Integer tasksDone,
            Integer tasksTotal) {
    }

    /** Operations people: the store they visit on a work day; null clears it. */
    public record VisitRequest(Long storeId) {
    }

    /**
     * A day-off request waiting for a decision, shown on the week's schedule.
     *
     * @param canReview the signed-in user may approve it (managers can't decide their own)
     */
    public record WeekRequest(Long id, Long employeeId, String employeeName, LocalDate date, boolean emergency,
            String reason, boolean canReview,
            /** Reserved by the system (not asked for by the person); approved like any request. */
            boolean reserved,
            /** Reserved because it is one of their regular days off. */
            boolean regular) {
    }

    public record EmployeeRow(
            Long employeeId,
            String employeeCode,
            String employeeName,
            Role role,
            Long homeStoreId,
            String homeStoreName,
            /** Primary or secondary at the home store, or floater. */
            com.example.schedulingsoftware.employee.StoreRole storeRole,
            int expectedWorkDays,
            int scheduledWorkDays,
            List<DayCell> days,
            /** Stores they may float to (empty = any); managers only. */
            List<Long> floatStoreIds,
            /** In training (shown as "Trainee", listed last). */
            boolean trainee,
            /** Their sub area inside the area (managers and admins only); null = none (a floater across the area). */
            Long subAreaId,
            /** On the schedule without a store (Operations, or a manager acting as Operations): just Work or Off. */
            boolean storeless,
            /** A universal floater: can be brought to any area's stores for a day. */
            boolean universalFloater,
            /** Their phone, so schedule makers can find someone by it (managers and admins only). */
            String phone) {

        public EmployeeRow(Long employeeId, String employeeCode, String employeeName, Role role, Long homeStoreId,
                String homeStoreName, com.example.schedulingsoftware.employee.StoreRole storeRole, int expectedWorkDays,
                int scheduledWorkDays, List<DayCell> days, List<Long> floatStoreIds, boolean trainee, Long subAreaId,
                boolean storeless) {
            this(employeeId, employeeCode, employeeName, role, homeStoreId, homeStoreName, storeRole, expectedWorkDays,
                    scheduledWorkDays, days, floatStoreIds, trainee, subAreaId, storeless, false, null);
        }

        public EmployeeRow(Long employeeId, String employeeCode, String employeeName, Role role, Long homeStoreId,
                String homeStoreName, com.example.schedulingsoftware.employee.StoreRole storeRole, int expectedWorkDays,
                int scheduledWorkDays, List<DayCell> days, List<Long> floatStoreIds, boolean trainee, Long subAreaId) {
            this(employeeId, employeeCode, employeeName, role, homeStoreId, homeStoreName, storeRole, expectedWorkDays,
                    scheduledWorkDays, days, floatStoreIds, trainee, subAreaId, false);
        }

        public EmployeeRow(Long employeeId, String employeeCode, String employeeName, Role role, Long homeStoreId,
                String homeStoreName, com.example.schedulingsoftware.employee.StoreRole storeRole, int expectedWorkDays,
                int scheduledWorkDays, List<DayCell> days, List<Long> floatStoreIds, boolean trainee) {
            this(employeeId, employeeCode, employeeName, role, homeStoreId, homeStoreName, storeRole, expectedWorkDays,
                    scheduledWorkDays, days, floatStoreIds, trainee, null);
        }

        public EmployeeRow(Long employeeId, String employeeCode, String employeeName, Role role, Long homeStoreId,
                String homeStoreName, com.example.schedulingsoftware.employee.StoreRole storeRole, int expectedWorkDays,
                int scheduledWorkDays, List<DayCell> days, List<Long> floatStoreIds) {
            this(employeeId, employeeCode, employeeName, role, homeStoreId, homeStoreName, storeRole, expectedWorkDays,
                    scheduledWorkDays, days, floatStoreIds, false);
        }
    }

    /** How approving a day off would affect staffing. */
    public enum ImpactLevel {
        /** Every store still meets its minimum with people to spare. */
        OK,
        /** Every store still meets its minimum, but with nobody to spare that day. */
        TIGHT,
        /** At least one store would drop below its minimum. */
        SHORT
    }

    /** A store below its minimum on a day. */
    /**
     * Whether one more person can be off in an area on a day without leaving the stores below their minimums.
     *
     * @param needed  people the area's open stores need that day (sum of minimums)
     * @param working people who would still work if this person is off
     * @param offNames others already off or asking (first names)
     * @param full    true when this day off would leave the area short
     */
    public record DayRoom(LocalDate date, int needed, int working, List<String> offNames, boolean full,
            List<String> shortStores) {
    }

    public record Shortage(String storeName, LocalDate date, int scheduled, int required) {
    }

    public record DayOffImpact(
            Long requestId,
            String employeeName,
            LocalDate date,
            ImpactLevel level,
            /** One sentence for the reviewer. */
            String summary,
            /** People working in the area that day, before and after approving. */
            int workingBefore,
            int workingAfter,
            /** Sum of the minimums of the stores open that day. */
            int neededThatDay,
            /** Their regular day off that becomes a work day instead, so they keep their usual days; may be null. */
            LocalDate replacementWorkDay,
            /** Status of that week's schedule, or null if it has not been made yet. */
            ScheduleStatus scheduleStatus,
            /** Others already approved off that day. */
            List<String> alreadyOff,
            /** Others who also asked for that day and are still waiting. */
            List<String> alsoRequested,
            /** Colleagues at the same home store who are off (or asked to be) that day. */
            List<String> sameStoreOff,
            /** The request was sent as an emergency. */
            boolean emergency,
            /** Store-days that would fall below their minimum, or further below it (any day that week). */
            List<Shortage> newShortages,
            /** Shortages that week that exist anyway, whatever the decision. */
            int existingShortages) {
    }

    public record ScheduleResponse(
            Long id,
            Long areaId,
            String areaName,
            LocalDate weekStart,
            LocalDate weekEnd,
            ScheduleStatus status,
            Instant publishedAt,
            Instant updatedAt,
            /** Last "Save draft" checkpoint; null if the draft was never saved. */
            Instant draftSavedAt,
            /** The draft changed after its last save (always true before the first save). */
            boolean changedSinceSave,
            List<LocalDate> dates,
            List<Integer> dailyHeadCount,
            long pendingDayOffRequests,
            List<StoreRef> stores,
            /** Head count per store per day; a final row with storeId null counts work days with no store. */
            List<StoreCoverage> storeCoverage,
            /** Every store-day below its minimum, in date then store order. Empty means fully covered. */
            List<CoverageGap> coverageGaps,
            List<EmployeeRow> rows,
            /** Pending day-off requests for this week, by day (managers only; empty for employees). */
            List<WeekRequest> requests,
            /** The main schedule, or a draft a manager builds by hand. */
            ScheduleKind kind,
            /** Days still blank (drafts built by hand); 0 means everyone's week is decided. */
            int blankDays,
            /** The area's sub areas, A to Z (managers and admins only); empty when the area isn't split. */
            List<SubAreaRef> subAreas,
            /** Operations and Trainers from other areas visiting one of this area's stores this week, by day. */
            List<Visitor> visitors,
            /** People brought in from other areas to cover a store here for a day (they count at that store). */
            List<Borrowed> borrowed,
            /**
             * The rest of the week of the people in {@code borrowed}: where they work, or that they are off, on the
             * days they aren't here, so this area knows too. A day with nothing decided has no line.
             */
            List<GuestDay> guestDays) {
    }

    /**
     * One day of someone brought in from another area, away from this area: off, or working at a store of another
     * area (their own, or one more they are covering). {@code storeName} is null for work without a store.
     */
    public record GuestDay(Long employeeId, LocalDate date, boolean off, String storeName, String areaName,
            String storeColor) {
    }

    /** Someone from another area covering a store of this area for a day. */
    public record Borrowed(Long id, Long employeeId, String employeeName, String homeAreaName, LocalDate date,
            Long storeId, String storeName, String storeColor,
            /** Brought in after the week was published (shown as a change). */
            boolean addedAfterPublish,
            /** Their role, so a Market Manager brought in still leads the schedule here in their own color. */
            Role role) {
    }

    /** Bring someone from another area to a store of this schedule's area for a day. */
    public record BorrowRequest(@NotNull Long employeeId, @NotNull LocalDate date, @NotNull Long storeId) {
    }

    /**
     * Someone who could be brought in on a day: {@code day} is WORK or OFF on their own area's schedule, or null
     * when that week isn't made there yet.
     */
    public record BorrowCandidate(Long employeeId, String employeeName, String areaName, String homeStoreName,
            DayType day, boolean alreadyBorrowed,
            /** A universal floater: any manager of the area can bring them in. */
            boolean universalFloater,
            /** NTID and phone, so the schedule maker can find them by either. */
            String employeeCode, String phone,
            /** Can be brought in that day: anyone not already covering elsewhere (someone off at home can come). */
            boolean available) {
    }

    /** Someone on another area's schedule who visits a store of this area on a day. */
    public record Visitor(Long employeeId, String employeeName, Role role, String homeAreaName, LocalDate date,
            Long storeId, String storeName, String storeColor) {
    }

    /** Start (or start over) a draft built by hand: EMPTY or DAYS_OFF. */
    public record DraftRequest(@NotNull Long areaId, @NotNull LocalDate weekStart, @NotNull ScheduleKind kind) {
    }

    /** Day-off draft: fill the blank days of every primary (or every secondary) at their home store. */
    public record FillRoleRequest(@NotNull com.example.schedulingsoftware.employee.StoreRole role) {
    }

    /** "Schedule by System" for an area and week. */
    public record SystemRequest(@NotNull Long areaId, @NotNull LocalDate weekStart) {
    }

    /** One of the week's schedules, for the tabs: which exist, and how far along each is. */
    public record DraftSummary(Long id, ScheduleKind kind, ScheduleStatus status, int blankDays, Instant updatedAt,
                               boolean saved,
                               /** Published at least once (even if it is a draft again now, to be changed). */
                               boolean everPublished) {
    }
}
