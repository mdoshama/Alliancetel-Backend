package com.example.schedulingsoftware.changerequest;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class ChangeRequestDtos {

    private ChangeRequestDtos() {
    }

    /** {@code weekStart}: any day of the week it's about; {@code workDate}: the day, when it's about one day. */
    public record CreateRequest(@NotNull LocalDate weekStart, LocalDate workDate,
            /** Needed unless days are proposed. */
            @Size(max = 1000) String message,
            /** A draft: days they propose to change (optional). */
            @Size(max = 100) List<@NotNull @jakarta.validation.Valid ItemRequest> changes) {

        public CreateRequest(LocalDate weekStart, LocalDate workDate, String message) {
            this(weekStart, workDate, message, null);
        }
    }

    /** One proposed day: {@code type} WORK or OFF; {@code storeId} the store to work at (optional). */
    public record ItemRequest(@NotNull Long employeeId, @NotNull LocalDate date,
            @NotNull com.example.schedulingsoftware.schedule.DayType type, Long storeId) {
    }

    public record ItemView(Long employeeId, String employeeName, LocalDate date, String fromLabel, String toLabel) {
    }

    /** {@code done}: true = the change was made, false = turned down. */
    public record DecideRequest(@NotNull Boolean done, @Size(max = 500) String reply,
            /** With {@code done}: also make the draft's proposed days on the schedule. */
            Boolean apply) {

        public DecideRequest(Boolean done, String reply) {
            this(done, reply, null);
        }
    }

    public record OpenCount(long open) {
    }

    public record ChangeRequestView(Long id, Long areaId, String areaName,
            /** The sub area the asker looks after; null = the whole area. */
            String subAreaName,
            Long requestedById, String requestedByName, LocalDate weekStart, LocalDate workDate, String message,
            ChangeRequest.Status status, String reply, String decidedBy, Instant createdAt, Instant decidedAt,
            /** The signed-in user may answer it (the area's managers and admins, while it's open). */
            boolean canDecide,
            /** The signed-in user may take it back (the asker, while it's open). */
            boolean canCancel,
            /** The proposed days of a draft; empty for a request in words only. */
            List<ItemView> items) {
    }
}
