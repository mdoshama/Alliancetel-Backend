package com.example.schedulingsoftware.area;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.area.AreaDtos.SubAreaRequest;
import com.example.schedulingsoftware.area.AreaDtos.SubAreaResponse;
import com.example.schedulingsoftware.auth.AccessPolicy;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.common.InputRules;
import com.example.schedulingsoftware.common.ResourceNotFoundException;
import com.example.schedulingsoftware.employee.EmployeeRepository;
import com.example.schedulingsoftware.store.StoreRepository;

import lombok.RequiredArgsConstructor;

/** Sub areas of an area. Only admins create, rename or remove them (see SecurityConfig: /api/areas/**). */
@Service
@RequiredArgsConstructor
public class SubAreaService {

    private final SubAreaRepository subAreaRepository;
    private final AreaRepository areaRepository;
    private final EmployeeRepository employeeRepository;
    private final StoreRepository storeRepository;
    private final AccessPolicy accessPolicy;

    /** An area's sub areas, A to Z. Employees get none: how an area is split is for managers and admins. */
    @Transactional(readOnly = true)
    public List<SubAreaResponse> list(Long areaId) {
        accessPolicy.requireArea(areaId);
        if (accessPolicy.current().seesOwnOnly()) {
            return List.of();
        }
        Map<Long, Long> people = employeeRepository.countActiveBySubArea();
        Map<Long, Long> stores = storeRepository.countActiveBySubArea();
        return subAreaRepository.findByAreaIdOrderByNameAsc(areaId).stream()
                .map(s -> toResponse(s, people.getOrDefault(s.getId(), 0L), stores.getOrDefault(s.getId(), 0L)))
                .toList();
    }

    @Transactional
    public SubAreaResponse create(Long areaId, SubAreaRequest request) {
        accessPolicy.requireAreaAdmin(areaId);
        Area area = areaRepository.findById(areaId).orElseThrow(() -> new ResourceNotFoundException("Area", areaId));
        String name = InputRules.clean(request.name());
        if (subAreaRepository.existsByAreaIdAndNameIgnoreCase(areaId, name)) {
            throw new BusinessRuleException(area.getName() + " already has a sub area named '" + name + "'.");
        }
        return toResponse(subAreaRepository.save(new SubArea(area, name)), 0, 0);
    }

    @Transactional
    public SubAreaResponse rename(Long areaId, Long id, SubAreaRequest request) {
        accessPolicy.requireAreaAdmin(areaId);
        SubArea sub = get(areaId, id);
        String name = InputRules.clean(request.name());
        if (subAreaRepository.existsByAreaIdAndNameIgnoreCaseAndIdNot(areaId, name, id)) {
            throw new BusinessRuleException(sub.getArea().getName() + " already has a sub area named '" + name + "'.");
        }
        sub.setName(name);
        return toResponse(sub, employeeRepository.countActiveBySubArea().getOrDefault(id, 0L),
                storeRepository.countActiveBySubArea().getOrDefault(id, 0L));
    }

    /** Removes the sub area. Its people become floaters of the area and its stores lose the label; nothing else changes. */
    @Transactional
    public void delete(Long areaId, Long id) {
        accessPolicy.requireAreaAdmin(areaId);
        get(areaId, id);
        employeeRepository.clearSubArea(id);
        storeRepository.clearSubArea(id);
        subAreaRepository.deleteById(id);
        subAreaRepository.flush();
    }

    /**
     * Puts people and stores of the area in one sub area at once (or in none: the people become floaters). Everyone
     * and every store must belong to the area.
     */
    @Transactional
    public List<SubAreaResponse> assign(Long areaId, AreaDtos.SubAreaAssignRequest request) {
        accessPolicy.requireAreaAdmin(areaId);
        Area area = areaRepository.findById(areaId).orElseThrow(() -> new ResourceNotFoundException("Area", areaId));
        SubArea target = request.subAreaId() == null || request.subAreaId() == 0L ? null
                : requireInArea(request.subAreaId(), areaId);
        if (request.employeeIds() != null) {
            for (var e : employeeRepository.findAllById(new java.util.LinkedHashSet<>(request.employeeIds()))) {
                if (e.getArea() == null || !e.getArea().getId().equals(areaId)) {
                    throw new BusinessRuleException(e.getFullName() + " is not in " + area.getName() + ".");
                }
                e.setSubArea(target);
            }
        }
        if (request.storeIds() != null) {
            for (var s : storeRepository.findAllById(new java.util.LinkedHashSet<>(request.storeIds()))) {
                if (!s.getArea().getId().equals(areaId)) {
                    throw new BusinessRuleException(s.getName() + " is not in " + area.getName() + ".");
                }
                s.setSubArea(target);
            }
        }
        employeeRepository.flush();
        storeRepository.flush();
        return list(areaId);
    }

    /** The sub area someone or a store is put in: it must belong to that area. */
    public SubArea requireInArea(Long id, Long areaId) {
        SubArea sub = subAreaRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Sub area", id));
        if (areaId == null || !sub.getArea().getId().equals(areaId)) {
            throw new BusinessRuleException("Sub area '" + sub.getName() + "' is not in this area.");
        }
        return sub;
    }

    private SubArea get(Long areaId, Long id) {
        SubArea sub = subAreaRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Sub area", id));
        if (!sub.getArea().getId().equals(areaId)) {
            throw new ResourceNotFoundException("Sub area", id);
        }
        return sub;
    }

    private static SubAreaResponse toResponse(SubArea s, long employees, long stores) {
        return new SubAreaResponse(s.getId(), s.getArea().getId(), s.getName(), employees, stores);
    }
}
