package com.example.schedulingsoftware.timeclock;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/time-clock")
@RequiredArgsConstructor
public class TimeClockController {

    private final TimeClockService service;
    private final StoreLogService storeLogs;

    /** The day's sheet (default today); admins and back office: all areas or one; managers: their own. */
    @GetMapping
    public TimeClockDtos.Day day(@RequestParam(required = false) Long areaId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return service.day(areaId, date);
    }

    @PostMapping("/clock-in")
    @ResponseStatus(HttpStatus.CREATED)
    public TimeClockDtos.Row clockIn(@Valid @RequestBody TimeClockDtos.ClockInRequest request) {
        return service.clockIn(request);
    }

    /**
     * Uploads the stores' time clock sheet: everyone on it is clocked in at the time on the sheet, for the day given
     * (default today). Anyone not on it stays empty, to be clocked in by hand.
     */
    @PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public TimeClockDtos.ImportResult importSheet(@RequestParam("file") MultipartFile file,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date)
            throws IOException {
        return service.importSheet(date, file.getBytes());
    }

    // ---------- The daily store log (Camera) ----------

    /** Each store's log for the day (default today): opened, cleaning, inventory, uniform, deposit, closed. */
    @GetMapping("/store-logs")
    public List<StoreLogDtos.View> storeLogs(@RequestParam(required = false) Long areaId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return storeLogs.day(areaId, date);
    }

    /** Back office and admins save a store's log for a day. */
    @PutMapping("/store-logs/{storeId}/{date}")
    public StoreLogDtos.View saveStoreLog(@PathVariable Long storeId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @Valid @RequestBody StoreLogDtos.SaveRequest request) {
        return storeLogs.save(storeId, date, request);
    }

    /**
     * Reads the camera team's Excel sheet for one area and one day (default today) and says who each written name
     * most likely is. Nothing is saved: back office checks the list and confirms.
     */
    @PostMapping(path = "/camera/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public TimeClockDtos.CameraPreview cameraPreview(@RequestParam("file") MultipartFile file,
            @RequestParam Long areaId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date)
            throws IOException {
        return service.cameraPreview(areaId, date, file.getBytes());
    }

    /** Clocks in the people confirmed from the camera sheet; whoever is already clocked in is left as they were. */
    @PostMapping("/camera/confirm")
    public TimeClockDtos.CameraResult cameraConfirm(@Valid @RequestBody TimeClockDtos.CameraConfirmRequest request) {
        return service.cameraConfirm(request);
    }

    /** Back office enters (or corrects) the camera time of someone's day. Their own clock-in is a separate record. */
    @PutMapping("/camera/entry")
    public TimeClockDtos.Row cameraClock(@Valid @RequestBody TimeClockDtos.CameraClockRequest request) {
        return service.cameraClock(request);
    }

    /** Back office marks someone's uniform for the day: right, or what is missing (on their camera record). */
    @PutMapping("/camera/entry/{id}/uniform")
    public TimeClockDtos.Row cameraUniform(@PathVariable Long id, @Valid @RequestBody TimeClockDtos.UniformRequest request) {
        return service.cameraUniform(id, request);
    }

    /** Removes a camera time entered by mistake. */
    @DeleteMapping("/camera/entry/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cameraRemove(@PathVariable Long id) {
        service.cameraRemove(id);
    }

    @PostMapping("/{id}/clock-out")
    public TimeClockDtos.Row clockOut(@PathVariable Long id, @RequestBody(required = false) TimeClockDtos.ClockOutRequest body) {
        return service.clockOut(id, body == null ? null : body.time());
    }

    @PutMapping("/{id}")
    public TimeClockDtos.Row correct(@PathVariable Long id, @Valid @RequestBody TimeClockDtos.CorrectRequest request) {
        return service.correct(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        service.delete(id);
    }

    // ---------- Late penalty ----------

    /** The late penalty rule in force. */
    @GetMapping("/penalty-rule")
    public TimeClockDtos.PenaltyRule penaltyRule() {
        return service.penaltyRule();
    }

    /** Admins set the rule; it applies to clock-ins from then on. */
    @PutMapping("/penalty-rule")
    public TimeClockDtos.PenaltyRule savePenaltyRule(@Valid @RequestBody TimeClockDtos.PenaltyRuleRequest request) {
        return service.savePenaltyRule(request);
    }

    /** Admins excuse one late penalty (or charge it again). The id is the camera entry's: penalties come from it. */
    @PostMapping("/{id}/penalty")
    public TimeClockDtos.Row waivePenalty(@PathVariable Long id, @Valid @RequestBody TimeClockDtos.WaiveRequest request) {
        return service.waivePenalty(id, request);
    }

    /** The signed-in person's own late days and penalties in a month ("2026-12"; default this month). */
    @GetMapping("/mine")
    public TimeClockDtos.Lateness mine(@RequestParam(required = false) String month) {
        return service.lateness(null, month);
    }

    /** Admins and the area's managers: one person's late days and penalties in a month. */
    @GetMapping("/lateness")
    public TimeClockDtos.Lateness lateness(@RequestParam Long employeeId, @RequestParam(required = false) String month) {
        return service.lateness(employeeId, month);
    }

    /** The month's penalties, a line per person who was late. */
    @GetMapping("/penalties")
    public List<TimeClockDtos.PenaltyTotal> penalties(@RequestParam(required = false) Long areaId,
            @RequestParam(required = false) String month) {
        return service.penalties(areaId, month);
    }

    /** The month's timing statistics: on time and late, by area, store, weekday and person. */
    @GetMapping("/stats")
    public TimeClockDtos.Stats stats(@RequestParam(required = false) Long areaId,
            @RequestParam(required = false) String month) {
        return service.stats(areaId, month);
    }

    /** Someone scheduled isn't coming in (sick, emergency, no show), optionally with who covers at their store. */
    @PostMapping("/day/out")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markOut(@Valid @RequestBody TimeClockDtos.MarkOutRequest request) {
        service.markOut(request);
    }

    /** Puts someone to work at a store that day (covering, moved, or back on). */
    @PostMapping("/day/place")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void place(@Valid @RequestBody TimeClockDtos.PlaceRequest request) {
        service.place(request);
    }

    /** Who can be put to work at a store that day: store staff of every area (the store's own area first). */
    @GetMapping("/day/candidates")
    public List<TimeClockDtos.BringCandidate> bringCandidates(@RequestParam Long storeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return service.bringCandidates(storeId, date);
    }

    /**
     * Puts someone from any area to work at a store that day: the store's own people are placed on its schedule,
     * people of another area are brought in for the day (both schedules show it).
     */
    @PostMapping("/day/bring")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void bring(@Valid @RequestBody TimeClockDtos.PlaceRequest request) {
        service.bring(request);
    }

    /** Sends back someone brought in from another area for the day. */
    @DeleteMapping("/day/brought/{employeeId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sendBack(@PathVariable Long employeeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        service.sendBack(employeeId, date);
    }

    /** Sends the day's changes to the people whose days changed. */
    @PostMapping("/day/publish")
    public TimeClockDtos.PublishResult publish(@Valid @RequestBody TimeClockDtos.PublishRequest request) {
        return service.publishChanges(request);
    }
}
