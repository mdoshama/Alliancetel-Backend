package com.example.schedulingsoftware.timeclock;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import com.example.schedulingsoftware.common.InputRules;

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
     */
    public record Row(Long employeeId, String name, String employeeCode, String areaName, Long storeId,
            String storeName, String storeColor, boolean scheduled, LocalTime opensAt, Long entryId, LocalTime clockIn,
            LocalTime clockOut, String clockedInBy, String clockedOutBy, String note, int minutesLate,
            boolean missing, Double hoursWorked, String role, boolean trainee, Long areaId, Long homeStoreId,
            String dayNote, boolean changed) {
    }

    /**
     * @param canChange    may change who works (mark someone out, send a cover, add someone) on this day
     * @param changeable   the day can still be changed (today or later, on a published schedule)
     * @param pendingChanges people whose day changed and who haven't been told yet
     * @param out          people taken off the schedule this day (sick, no show...), with the reason
     * @param stores       the stores in view, with how many work there against their minimum
     */
    public record Day(LocalDate date, boolean today, int scheduled, int clockedIn, int missing, int late,
            boolean canEdit, int graceMinutes, List<Row> rows, List<Row> others, boolean canChange,
            boolean changeable, int pendingChanges, List<Row> out, List<StoreDay> stores) {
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

    /** Clocking out (optional); time defaults to now. */
    public record ClockOutRequest(LocalTime time) {
    }

    /** Correcting an entry: clock-out may be cleared (null). */
    public record CorrectRequest(@NotNull LocalTime clockIn, LocalTime clockOut,
            @Size(max = 255) @Pattern(regexp = InputRules.SAFE_TEXT, message = InputRules.SAFE_TEXT_MSG) String note) {
    }
}
