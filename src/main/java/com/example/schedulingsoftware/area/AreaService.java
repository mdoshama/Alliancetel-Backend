package com.example.schedulingsoftware.area;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.area.AreaDtos.AreaRequest;
import com.example.schedulingsoftware.auth.AccessPolicy;
import com.example.schedulingsoftware.area.AreaDtos.AreaResponse;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.common.InputRules;
import com.example.schedulingsoftware.common.ResourceNotFoundException;
import com.example.schedulingsoftware.employee.EmployeeRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AreaService {

    private final AreaRepository areaRepository;
    private final EmployeeRepository employeeRepository;
    private final AccessPolicy accessPolicy;
    private final SubAreaRepository subAreaRepository;
    private final com.example.schedulingsoftware.store.StoreRepository storeRepository;

    @Transactional(readOnly = true)
    public List<AreaResponse> findAll() {
        Map<Long, Long> counts = employeeRepository.countActiveByArea();
        // Managers and employees only see their own area.
        var user = accessPolicy.current();
        // Market Managers see the areas they manage.
        Long onlyArea = user.isMarketManager() ? null : accessPolicy.restrictToArea(null);
        // How an area is split is for managers and admins; employees get no sub areas.
        Map<Long, List<AreaDtos.SubAreaRef>> subs = new java.util.HashMap<>();
        if (!user.seesOwnOnly()) {
            Map<Long, Long> people = employeeRepository.countActiveBySubArea();
            Map<Long, Long> stores = storeRepository.countActiveBySubArea();
            for (SubArea s : subAreaRepository.findAllByOrderByNameAsc()) {
                subs.computeIfAbsent(s.getArea().getId(), k -> new java.util.ArrayList<>())
                        .add(new AreaDtos.SubAreaRef(s.getId(), s.getName(), people.getOrDefault(s.getId(), 0L),
                                stores.getOrDefault(s.getId(), 0L)));
            }
        }
        return areaRepository.findAllByOrderByNameAsc().stream()
                .filter(a -> !user.isMarketManager() || user.manages(a.getId()))
                .filter(a -> onlyArea == null || a.getId().equals(onlyArea))
                .map(a -> toResponse(a, counts.getOrDefault(a.getId(), 0L), subs.getOrDefault(a.getId(), List.of())))
                .toList();
    }

    @Transactional(readOnly = true)
    public AreaResponse findById(Long id) {
        accessPolicy.requireArea(id);
        Area area = getArea(id);
        return toResponse(area, employeeRepository.countByAreaIdAndActiveTrue(id));
    }

    @Transactional
    public AreaResponse create(AreaRequest request) {
        String name = InputRules.clean(request.name());
        if (areaRepository.existsByNameIgnoreCase(name)) {
            throw new BusinessRuleException("An area named '" + name + "' already exists.");
        }
        Area area = new Area(name, InputRules.clean(request.description()));
        if (request.active() != null) {
            area.setActive(request.active());
        }
        return toResponse(areaRepository.save(area), 0);
    }

    @Transactional
    public AreaResponse update(Long id, AreaRequest request) {
        Area area = getArea(id);
        String name = InputRules.clean(request.name());
        if (areaRepository.existsByNameIgnoreCaseAndIdNot(name, id)) {
            throw new BusinessRuleException("An area named '" + name + "' already exists.");
        }
        area.setName(name);
        area.setDescription(InputRules.clean(request.description()));
        if (request.active() != null) {
            area.setActive(request.active());
        }
        return toResponse(area, employeeRepository.countByAreaIdAndActiveTrue(id));
    }

    @Transactional
    public void delete(Long id) {
        Area area = getArea(id);
        if (employeeRepository.existsByAreaId(id)) {
            throw new BusinessRuleException(
                    "Area '" + area.getName() + "' still has employees. Move them or deactivate the area instead.");
        }
        // Its sub areas go with it (they belong to this area only).
        for (Long subId : subAreaRepository.findByAreaIdOrderByNameAsc(id).stream().map(SubArea::getId).toList()) {
            storeRepository.clearSubArea(subId);
            subAreaRepository.deleteById(subId);
        }
        subAreaRepository.flush();
        areaRepository.deleteById(id);
    }

    public Area getArea(Long id) {
        return areaRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Area", id));
    }

    private AreaResponse toResponse(Area area, long employeeCount) {
        List<AreaDtos.SubAreaRef> subs = area.getId() == null || accessPolicy.current().seesOwnOnly() ? List.of()
                : subAreasOf(area.getId());
        return toResponse(area, employeeCount, subs);
    }

    private List<AreaDtos.SubAreaRef> subAreasOf(Long areaId) {
        List<SubArea> list = subAreaRepository.findByAreaIdOrderByNameAsc(areaId);
        if (list.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> people = employeeRepository.countActiveBySubArea();
        Map<Long, Long> stores = storeRepository.countActiveBySubArea();
        return list.stream().map(s -> new AreaDtos.SubAreaRef(s.getId(), s.getName(),
                people.getOrDefault(s.getId(), 0L), stores.getOrDefault(s.getId(), 0L))).toList();
    }

    private AreaResponse toResponse(Area area, long employeeCount, List<AreaDtos.SubAreaRef> subAreas) {
        java.time.LocalDate until = area.getRequestsOpenUntil();
        boolean current = until != null && !until.isBefore(java.time.LocalDate.now());
        return new AreaResponse(area.getId(), area.getName(), area.getDescription(), area.isActive(), employeeCount,
                current ? until : null, current ? area.getRequestsOpenedBy() : null, subAreas);
    }
}
