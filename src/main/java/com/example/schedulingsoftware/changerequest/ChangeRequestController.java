package com.example.schedulingsoftware.changerequest;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.ChangeRequestView;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.CreateRequest;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.DecideRequest;
import com.example.schedulingsoftware.changerequest.ChangeRequestDtos.OpenCount;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** Schedule change requests from Area Managers to the area's manager / Market Manager. */
@RestController
@RequestMapping("/api/change-requests")
@RequiredArgsConstructor
public class ChangeRequestController {

    private final ChangeRequestService service;

    @GetMapping
    public List<ChangeRequestView> list(@RequestParam(required = false) Long areaId) {
        return service.list(areaId);
    }

    @GetMapping("/open-count")
    public OpenCount openCount(@RequestParam(required = false) Long areaId) {
        return new OpenCount(service.openCount(areaId));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ChangeRequestView create(@Valid @RequestBody CreateRequest request) {
        return service.create(request);
    }

    @PostMapping("/{id}/decide")
    public ChangeRequestView decide(@PathVariable Long id, @Valid @RequestBody DecideRequest request) {
        return service.decide(id, Boolean.TRUE.equals(request.done()), request.reply(),
                Boolean.TRUE.equals(request.apply()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable Long id) {
        service.cancel(id);
    }
}
