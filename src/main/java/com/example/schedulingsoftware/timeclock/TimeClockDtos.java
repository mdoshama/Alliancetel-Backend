package com.example.schedulingsoftware.timeclock;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import com.example.schedulingsoftware.common.InputRules;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class TimeClockDtos {

    private TimeClockDtos() {
    }

    /**
     * One person on the day's sheet.
     *
     * @param scheduled  on the published schedule to work that day
     * @param opensAt    when their store opens that day (for "late")
     * @param minutesLate minutes after opening (plus grace) they were clocked in; 0 when on time
     * @param missing    scheduled, the store has been open past the grace period, and nobody clocked them in
     * @param hoursWorked when clocked out: hours between clock in and out
     * @param role        MANAGER, MARKET_MANAGER or EMPLOYEE
     * @param trainee     still in training
     * @param areaId      their area (a cover comes from the same area)
     * @param homeStoreId their home store (where "Back on schedule" puts them by default)
     * @param dayNote     why their day was changed today ("Sick", "Covering for Ana Lopez"); null otherwise
     * @param changed     their day was changed and the team hasn't been sent the change yet
     * @param penalty     what being late cost, by the camera time (never by the clock-in); null when nothing was
     *                    charged
     * @param cameraEntryId the camera team's record of the day (its id is what a penalty is excused by); null when
     *                    the camera team entered nothing
     * @param cameraIn    when the camera showed them coming in; kept apart from {@code clockIn}, their own clock-in
     * @param cameraOut   when the camera showed them leaving
     * @param cameraLate  minutes late by the camera time
     * @param uniformOk   their uniform was right (true) or something was missing (false); null until looked at
     * @param uniformMissing what was missing: "SHIRT", "JACKET", "PANT", "SHOES", "NAME_TAG"
     * @param penaltyWaived an admin excused the penalty (it isn't counted)
     * @param penaltyNote why it was excused
     */
    public record Row(Long employeeId, String name, String employeeCode, String areaName, Long storeId,
            String storeName, String storeColor, boolean scheduled, LocalTime opensAt, Long entryId, LocalTime clockIn,
            LocalTime clockOut, String clockedInBy, String clockedOutBy, String note, int minutesLate,
            boolean missing, Double hoursWorked, String role, boolean trainee, Long areaId, Long homeStoreId,
            String dayNote, boolean changed, BigDecimal penalty, boolean penaltyWaived, String penaltyNote,
            Long cameraEntryId, LocalTime cameraIn, LocalTime cameraOut, int cameraLate, Boolean uniformOk,
            List<String> uniformMissing) {
    }

    /**
     * @param canChange    may change who works (mark someone out, send a cover, add someone) on this day
     * @param changeable   the day can still be changed (today or later, on a published schedule)
     * @param pendingChanges people whose day changed and who haven't been told yet
     * @param out          people taken off the schedule this day (sick, no show...), with the reason
     * @param stores       the stores in view, with how many work there against their minimum
     * @param penaltyRule  the late penalty rule in force
     * @param canSetPenalty may change the rule and excuse a penalty (admins)
     * @param totalPenalty the day's penalties in view, without the excused ones
     */
    public record Day(LocalDate date, boolean today, int scheduled, int clockedIn, int missing, int late,
            boolean canEdit, int graceMinutes, List<Row> rows, List<Row> others, boolean canChange,
            boolean changeable, int pendingChanges, List<Row> out, List<StoreDay> stores, PenaltyRule penaltyRule,
            boolean canSetPenalty, BigDecimal totalPenalty) {
    }

    /**
     * The late penalty rule.
     *
     * @param enabled        off: lateness is shown, nothing is charged
     * @param ratePerMinute  what each minute late costs
     * @param graceMinutes   minutes after opening that still count as on time
     * @param maxPerDay      the most one day can cost; null = no limit
     */
    public record PenaltyRule(boolean enabled, BigDecimal ratePerMinute, int graceMinutes, BigDecimal maxPerDay,
            boolean managersExempt, boolean traineesExempt, String updatedBy, Instant updatedAt) {
    }

    /** An admin sets the late penalty rule. */
    public record PenaltyRuleRequest(boolean enabled,
            @NotNull @DecimalMin("0.00") @DecimalMax("1000.00") BigDecimal ratePerMinute,
            @Min(0) @Max(120) int graceMinutes,
            @DecimalMin("0.00") @DecimalMax("100000.00") BigDecimal maxPerDay,
            boolean managersExempt, boolean traineesExempt) {
    }

    /** Excuses a late penalty (or charges it again). */
    public record WaiveRequest(boolean waived,
            @Size(max = 255) @Pattern(regexp = InputRules.SAFE_TEXT, message = InputRules.SAFE_TEXT_MSG) String note) {
    }

    /** One day someone was late ({@code entryId}: the clock-in, to excuse its penalty). */
    public record LateDay(LocalDate date, String storeName, LocalTime opensAt, LocalTime clockIn, int minutesLate,
            BigDecimal penalty, boolean waived, String note, Long entryId) {
    }

    /**
     * One person's lateness in a month, for their profile.
     *
     * @param month   "2026-12"
     * @param total   what the month's late days cost, without the excused ones
     */
    public record Lateness(Long employeeId, String name, String month, int lateDays, int minutes, BigDecimal total,
            List<LateDay> days, PenaltyRule rule) {
    }

    /**
     * One line of the month's timing statistics: a person, an area, a store or a weekday.
     *
     * @param sub      a second label: the person's NTID, the store's area; null otherwise
     * @param clockIns days clocked in
     * @param late     of those, days late
     * @param minutes  minutes late in all
     * @param total    penalties charged (without the excused ones)
     */
    public record StatGroup(Long id, String name, String sub, int clockIns, int late, int minutes, BigDecimal total) {
    }

    /**
     * The month's timing in an area (or every area in view): the totals, then the same numbers by area, by store,
     * by weekday (Monday first, always seven) and by person.
     */
    public record Stats(String month, int clockIns, int late, int minutes, BigDecimal total, BigDecimal waived,
            List<StatGroup> areas, List<StatGroup> stores, List<StatGroup> weekdays, List<StatGroup> people) {
    }

    /** One person's line in the month's penalties. */
    public record PenaltyTotal(Long employeeId, String name, String employeeCode, String areaName, int lateDays,
            int minutes, BigDecimal total, BigDecimal waived) {
    }

    /** A store on the day: open or closed, its hours, and how many work there against its minimum. */
    public record StoreDay(Long id, String name, String color, Long areaId, String areaName, String address,
            boolean open, LocalTime opensAt, LocalTime closesAt, int working, int minimum) {
    }

    /** Why someone scheduled isn't coming in. */
    public enum OutReason {
        SICK("Sick"), EMERGENCY("Emergency"), NO_SHOW("No show"), OTHER("Out");

        private final String label;

        OutReason(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * Takes someone scheduled off the day (they become off), optionally with who comes in instead at the same store.
     */
    public record MarkOutRequest(@NotNull Long employeeId, @NotNull LocalDate date, @NotNull OutReason reason,
            Long coverEmployeeId,
            @Size(max = 60) @Pattern(regexp = InputRules.SAFE_TEXT, message = InputRules.SAFE_TEXT_MSG) String note) {
    }

    /** Puts someone to work at a store on the day (came in to cover, moved to another store, or back on). */
    public record PlaceRequest(@NotNull Long employeeId, @NotNull LocalDate date, @NotNull Long storeId) {
    }

    /**
     * Someone who can be put to work at a store on a day: store staff of every area that is on.
     *
     * @param sameArea they belong to the store's own area (the others are brought in for the day)
     * @param working  they work that day; {@code where} is the store (their own, or the one they cover)
     * @param away     already brought into another area that day, so they can't be taken
     */
    public record BringCandidate(Long employeeId, String name, String employeeCode, Long areaId, String areaName,
            boolean sameArea, boolean working, String where, boolean away, boolean universalFloater) {
    }

    /** Sends the day's changes to the people whose days changed. */
    public record PublishRequest(Long areaId, @NotNull LocalDate date) {
    }

    /** @param people how many people were told their day changed */
    public record PublishResult(int people) {
    }

    /** Clocking someone in; time defaults to now, store to where they're scheduled. */
    public record ClockInRequest(@NotNull Long employeeId, @NotNull LocalDate date, LocalTime time, Long storeId,
            @Size(max = 255) @Pattern(regexp = InputRules.SAFE_TEXT, message = InputRules.SAFE_TEXT_MSG) String note) {
    }

    /**
     * What uploading the stores' time clock sheet did for one day. People who aren't on the sheet are left as they
     * were, to be clocked in by hand.
     *
     * @param onSheet   people on the sheet with a clock-in that day
     * @param imported  of those, clocked in from the sheet
     * @param alreadyIn of those, already clocked in (by hand or an earlier upload): left as they were
     * @param otherDays lines on the sheet for another day: skipped
     * @param unknown   NTIDs on the sheet that nobody in the app has
     * @param notStaff  people on the sheet who aren't clocked in here (not active, or not store staff): "NTID Name"
     */
    public record ImportResult(LocalDate date, int onSheet, int imported, int alreadyIn, int otherDays,
            List<String> unknown, List<String> notStaff) {
    }

    /**
     * One person written on the camera team's sheet for the day, with who it most likely is.
     *
     * @param id         the line's number in this preview
     * @param storeText  the store as the sheet writes it ("Rosmeade")
     * @param storeName  the store it is in the app; null when it couldn't be told
     * @param nameText   the name as the sheet writes it ("Balbhav")
     * @param time       when they were seen; null when the sheet gives none
     * @param sharedTime the sheet gives one time for several people ("Sarib &amp; Shristi 10:03")
     * @param employeeId who it is, when only one person fits; null otherwise
     * @param candidates everyone it could be, the best first
     */
    public record CameraLine(int id, String storeText, Long storeId, String storeName, String nameText,
            LocalTime time, boolean sharedTime, Long employeeId, List<Long> candidates) {
    }

    /**
     * Someone a camera line can be: the area's store staff and whoever is on its published schedule that day.
     *
     * @param storeName  where they are scheduled that day; null when they aren't
     * @param clockIn    already clocked in that day at this time; null when not yet
     * @param clockedInBy who (or what) clocked them in
     */
    public record CameraPerson(Long employeeId, String name, String employeeCode, String storeName,
            boolean scheduled, LocalTime clockIn, String clockedInBy) {
    }

    /**
     * The camera sheet's lines for one day in one area, matched to people: nothing is saved until confirmed.
     *
     * @param storeRows how many store rows the sheet has for that day (0: the day isn't on the sheet)
     */
    public record CameraPreview(LocalDate date, Long areaId, String areaName, int storeRows, List<CameraLine> lines,
            List<CameraPerson> people) {
    }

    /** The camera time of someone's day: when they came in and (optional) when they left. */
    public record CameraClockRequest(@NotNull Long employeeId, @NotNull LocalDate date, @NotNull LocalTime clockIn,
            LocalTime clockOut) {
    }

    /**
     * Someone's uniform as the camera shows it: right, or what is missing. Both empty clears it (not looked at).
     */
    public record UniformRequest(Boolean ok, @Size(max = 10) List<String> missing) {
    }

    /** One confirmed line: this person was seen at this time. */
    public record CameraEntry(@NotNull Long employeeId, @NotNull LocalTime time) {
    }

    /** The lines back office confirmed for the day. */
    public record CameraConfirmRequest(@NotNull LocalDate date,
            @NotNull @Size(min = 1, max = 500) @jakarta.validation.Valid List<CameraEntry> entries) {
    }

    /** @param saved clocked in from the camera sheet; @param alreadyIn left as they were */
    public record CameraResult(LocalDate date, int saved, int alreadyIn) {
    }

    /** Clocking out (optional); time defaults to now. */
    public record ClockOutRequest(LocalTime time) {
    }

    /** Correcting an entry: clock-out may be cleared (null). */
    public record CorrectRequest(@NotNull LocalTime clockIn, LocalTime clockOut,
            @Size(max = 255) @Pattern(regexp = InputRules.SAFE_TEXT, message = InputRules.SAFE_TEXT_MSG) String note) {
    }
}
