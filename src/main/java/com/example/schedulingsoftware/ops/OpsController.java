package com.example.schedulingsoftware.ops;

import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.schedulingsoftware.ops.OpsDtos.DayView;
import com.example.schedulingsoftware.ops.OpsDtos.SaveDayRequest;
import com.example.schedulingsoftware.ops.OpsDtos.TaskView;
import com.example.schedulingsoftware.ops.OpsDtos.UpdateTaskRequest;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** Operations people: the stores they go to each day and their task lists. Who may do what is checked in {@link OpsService}. */
@RestController
@RequestMapping("/api/ops")
@RequiredArgsConstructor
public class OpsController {

    private final OpsService opsService;

    /** The signed-in person's own days (stores and tasks), this week and next, once published. */
    @GetMapping("/mine")
    public List<DayView> mine() {
        return opsService.mine();
    }

    /** Schedule makers: the Operations board, everyone's week (default this week) with stores, tasks and reports. */
    @GetMapping("/board")
    public OpsDtos.Board board(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate weekStart) {
        return opsService.board(weekStart);
    }

    /** Schedule makers: someone's day as planned, with what they reported on each task. */
    @GetMapping("/days/{employeeId}/{date}")
    public DayView day(@PathVariable Long employeeId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return opsService.day(employeeId, date);
    }

    /** Schedule makers: set the day's stores and task list. The person themselves: the stores of a day they work. */
    @PutMapping("/days/{employeeId}/{date}")
    public DayView saveDay(@PathVariable Long employeeId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @Valid @RequestBody SaveDayRequest request) {
        return opsService.saveDay(employeeId, date, request);
    }

    /** Report on a task: done, not done, a note. */
    @PatchMapping("/tasks/{taskId}")
    public TaskView updateTask(@PathVariable Long taskId, @Valid @RequestBody UpdateTaskRequest request) {
        return opsService.updateTask(taskId, request);
    }
}
