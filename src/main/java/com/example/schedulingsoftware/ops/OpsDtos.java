package com.example.schedulingsoftware.ops;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class OpsDtos {

    private OpsDtos() {
    }

    /** A store on someone's day. */
    public record StopRef(Long storeId, String storeName, String storeColor, Long areaId, String areaName) {
    }

    public record TaskView(Long id, String title,
            /** The store the task is for; null = not tied to a store. */
            Long storeId, String storeName, String storeColor,
            OpsTaskStatus status, String note,
            /** When it was last reported on, and by whom; null until then. */
            Instant statusAt, String statusBy) {
    }

    /**
     * One day of an Operations person: the stores they go to and their task list.
     *
     * @param working whether they work that day on their week's schedule; null when that week isn't made yet
     */
    public record DayView(Long employeeId, String employeeName, LocalDate date, Boolean working, List<StopRef> stores,
            List<TaskView> tasks) {
    }

    /** A line of the list: with {@code id} an existing task (kept, with what was reported on it), without a new one. */
    public record TaskInput(Long id, @NotBlank @Size(max = OpsTask.TITLE_MAX) String title, Long storeId) {
    }

    /**
     * The day as the schedule maker wants it: the stores in order, and the whole task list in order (a task left
     * out is removed). {@code tasks} null leaves the list as it is.
     */
    public record SaveDayRequest(@Size(max = 40) List<Long> storeIds, @Size(max = 40) @Valid List<TaskInput> tasks) {
    }

    /** The person's report on a task; a null status keeps the current one (just a note). */
    public record UpdateTaskRequest(OpsTaskStatus status, @Size(max = OpsTask.NOTE_MAX) String note) {
    }
}
