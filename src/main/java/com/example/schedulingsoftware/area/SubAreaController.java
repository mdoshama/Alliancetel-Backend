package com.example.schedulingsoftware.area;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.schedulingsoftware.area.AreaDtos.SubAreaRequest;
import com.example.schedulingsoftware.area.AreaDtos.SubAreaResponse;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** Sub areas of an area. Reading: anyone signed in who can see the area; changes: admins only. */
@RestController
@RequestMapping("/api/areas/{areaId}/sub-areas")
@RequiredArgsConstructor
public class SubAreaController {

    private final SubAreaService subAreaService;

    @GetMapping
    public List<SubAreaResponse> list(@PathVariable Long areaId) {
        return subAreaService.list(areaId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SubAreaResponse create(@PathVariable Long areaId, @Valid @RequestBody SubAreaRequest request) {
        return subAreaService.create(areaId, request);
    }

    /** Admins: put several people and stores in one sub area (or in none) at once. */
    @PostMapping("/assign")
    public List<SubAreaResponse> assign(@PathVariable Long areaId,
            @Valid @RequestBody AreaDtos.SubAreaAssignRequest request) {
        return subAreaService.assign(areaId, request);
    }

    @PutMapping("/{id}")
    public SubAreaResponse rename(@PathVariable Long areaId, @PathVariable Long id,
            @Valid @RequestBody SubAreaRequest request) {
        return subAreaService.rename(areaId, id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long areaId, @PathVariable Long id) {
        subAreaService.delete(areaId, id);
    }
}
