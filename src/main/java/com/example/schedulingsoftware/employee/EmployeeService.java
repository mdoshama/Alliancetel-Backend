package com.example.schedulingsoftware.employee;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.security.crypto.password.PasswordEncoder;

import com.example.schedulingsoftware.area.AreaService;
import com.example.schedulingsoftware.auth.AccessPolicy;
import com.example.schedulingsoftware.auth.PasswordPolicy;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.common.PhoneNumbers;
import com.example.schedulingsoftware.common.InputRules;
import com.example.schedulingsoftware.common.PageResponse;
import com.example.schedulingsoftware.common.ResourceNotFoundException;
import com.example.schedulingsoftware.employee.EmployeeDtos.CredentialsResponse;
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeRequest;
import com.example.schedulingsoftware.employee.EmployeeDtos.EmployeeResponse;
import com.example.schedulingsoftware.store.StoreService;

import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmployeeService {

    private final EmployeeRepository employeeRepository;
    private final AreaService areaService;
    private final AccessPolicy accessPolicy;
    private final PasswordEncoder passwordEncoder;
    private final StoreService storeService;
    private final com.example.schedulingsoftware.dayoff.DayOffRequestRepository dayOffRepository;
    private final com.example.schedulingsoftware.auth.PasswordSetupService passwordSetup;
    private final com.example.schedulingsoftware.notify.ScheduleNotifier notifier;
    private final com.example.schedulingsoftware.area.SubAreaService subAreaService;

    @Transactional(readOnly = true)
    public List<EmployeeResponse> search(Long requestedAreaId, Role role, Boolean active, String query) {
        Long areaId = accessPolicy.restrictToArea(requestedAreaId);
        return employeeRepository.findAll(filter(areaId, role, active, null, null, query), sortBy(null)).stream()
                .map(EmployeeResponse::from)
                .toList();
    }

    /**
     * One page of employees, for the staff list. Same filters as {@link #search} plus home store and
     * primary / secondary / floater; managers only ever see their own area.
     *
     * @param sort "name" (default), "code" or "role"
     */
    @Transactional(readOnly = true)
    public PageResponse<EmployeeResponse> page(Long requestedAreaId, Role role, Boolean active, Long storeId,
            StoreRole storeRole, String query, Integer page, Integer size, String sort) {
        return page(requestedAreaId, role, active, storeId, storeRole, query, page, size, sort, null);
    }

    /** Same, also by sub area ({@code subAreaId} 0 = people with none, the area's floaters). */
    @Transactional(readOnly = true)
    public PageResponse<EmployeeResponse> page(Long requestedAreaId, Role role, Boolean active, Long storeId,
            StoreRole storeRole, String query, Integer page, Integer size, String sort, Long subAreaId) {
        Long areaId = accessPolicy.restrictToArea(requestedAreaId);
        Specification<Employee> spec = filter(areaId, role, active, storeId, storeRole, query);
        if (subAreaId != null) {
            spec = spec.and((root, cq, cb) -> subAreaId == 0L ? cb.isNull(root.get("subArea"))
                    : cb.equal(root.get("subArea").get("id"), subAreaId));
        }
        return PageResponse.from(employeeRepository.findAll(spec, PageResponse.request(page, size, sortBy(sort))),
                EmployeeResponse::from);
    }

    private static Sort sortBy(String sort) {
        // A to Z by the name as shown ("First Last").
        Sort byName = Sort.by("firstName", "lastName", "id");
        if ("code".equalsIgnoreCase(sort)) {
            return Sort.by("employeeCode", "id");
        }
        if ("role".equalsIgnoreCase(sort)) {
            return Sort.by("role").and(byName);
        }
        return byName;
    }

    private static Specification<Employee> filter(Long areaId, Role role, Boolean active, Long storeId,
            StoreRole storeRole, String query) {
        return (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (areaId != null) {
                predicates.add(cb.equal(root.get("area").get("id"), areaId));
            }
            if (role != null) {
                predicates.add(cb.equal(root.get("role"), role));
            }
            if (active != null) {
                predicates.add(cb.equal(root.get("active"), active));
            }
            if (storeId != null) {
                predicates.add(cb.equal(root.get("homeStore").get("id"), storeId));
            }
            if (storeRole != null) {
                switch (storeRole) {
                    case FLOATER -> predicates.add(cb.isNull(root.get("homeStore")));
                    case PRIMARY -> predicates.add(cb.and(cb.isNotNull(root.get("homeStore")),
                            cb.isTrue(root.get("primaryAtStore"))));
                    case SECONDARY -> predicates.add(cb.and(cb.isNotNull(root.get("homeStore")),
                            cb.isFalse(root.get("primaryAtStore"))));
                }
            }
            if (query != null && !query.isBlank()) {
                String like = "%" + escapeLike(shorten(query).toLowerCase(Locale.ROOT)) + "%";
                // "ana lopez" also matches first + last name together.
                List<Predicate> matches = new ArrayList<>(List.of(
                        cb.like(cb.lower(root.get("firstName")), like, '\\'),
                        cb.like(cb.lower(root.get("lastName")), like, '\\'),
                        cb.like(cb.lower(cb.concat(cb.concat(root.get("firstName"), " "), root.get("lastName"))), like, '\\'),
                        cb.like(cb.lower(root.get("email")), like, '\\'),
                        cb.like(cb.lower(root.get("employeeCode")), like, '\\')));
                // A phone number, however it's typed: "(619) 555-0142", "619.555.0142" or just "0142".
                String digits = phoneDigits(query);
                if (digits != null) {
                    matches.add(cb.like(root.get("phone"), "%" + digits + "%"));
                }
                predicates.add(cb.or(matches.toArray(new Predicate[0])));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * The digits of a search that looks like a phone number (only digits, spaces and + ( ) - . with at least three
     * digits), to match against the saved form (+16195550142); null for anything else.
     */
    static String phoneDigits(String query) {
        String q = query.trim();
        if (!q.matches("[0-9+() .-]+")) {
            return null;
        }
        String digits = q.replaceAll("\\D", "");
        return digits.length() >= 3 && digits.length() <= 15 ? digits : null;
    }

    /** A search term trimmed and cut to 100 characters. */
    public static String shorten(String query) {
        String q = query.trim();
        return q.length() > 100 ? q.substring(0, 100) : q;
    }

    /** Makes % and _ in a search match themselves. */
    public static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    @Transactional(readOnly = true)
    public EmployeeResponse findById(Long id) {
        Employee e = getEmployee(id);
        accessPolicy.requireArea(e.getArea() == null ? null : e.getArea().getId());
        return EmployeeResponse.from(e);
    }

    @Transactional
    public CredentialsResponse create(EmployeeRequest request) {
        return create(request, false);
    }

    /** The email in lower case, or null when none was given. */
    private static String emailOf(EmployeeRequest request) {
        String email = request.email() == null ? "" : request.email().trim().toLowerCase(Locale.ROOT);
        return email.isEmpty() ? null : email;
    }

    /** Someone signs in with their email or their phone number: one of them is needed. @return the phone, normalized */
    private static String signInDetails(EmployeeRequest request, String email) {
        String phone = PhoneNumbers.normalize(request.phone());
        if (email == null && phone == null) {
            throw new BusinessRuleException("Add an email or a phone number.");
        }
        return phone;
    }

    /**
     * Creates the account with a temporary password and emails them a link to choose their own (also by text when
     * {@code textLink}: the admin confirms they agreed to get it by text).
     */
    @Transactional
    public CredentialsResponse create(EmployeeRequest request, boolean textLink) {
        String code = request.employeeCode().trim().toUpperCase(Locale.ROOT);
        String email = emailOf(request);
        String phone = signInDetails(request, email);
        if (employeeRepository.existsByEmployeeCodeIgnoreCase(code)) {
            throw new BusinessRuleException("NTID '" + code + "' is already in use.");
        }
        if (email != null && employeeRepository.existsByEmailIgnoreCase(email)) {
            throw new BusinessRuleException("Email '" + email + "' is already in use.");
        }
        if (phone != null && employeeRepository.existsByPhone(phone)) {
            throw new BusinessRuleException("That phone number is already used.");
        }
        requireCanCreate(request);
        Employee employee = new Employee();
        apply(employee, request, code, email);
        String temporary = PasswordPolicy.generateTemporary();
        employee.setPassword(passwordEncoder.encode(temporary), true);
        Employee saved = employeeRepository.save(employee);
        if (saved.isSmsOptIn()) {
            notifier.smsOptInConfirmation(saved.getId());
        }
        var link = passwordSetup.send(saved, true, textLink);
        return new CredentialsResponse(EmployeeResponse.from(saved), temporary, link.emailed(), link.texted(),
                link.note());
    }

    @Transactional
    public EmployeeResponse update(Long id, EmployeeRequest request) {
        Employee employee = getEmployee(id);
        requireNotDeleted(employee);
        requireCanEdit(employee, request);
        String code = request.employeeCode().trim().toUpperCase(Locale.ROOT);
        String email = emailOf(request);
        String phone = signInDetails(request, email);
        if (employeeRepository.existsByEmployeeCodeIgnoreCaseAndIdNot(code, id)) {
            throw new BusinessRuleException("NTID '" + code + "' is already in use.");
        }
        if (email != null && employeeRepository.existsByEmailIgnoreCaseAndIdNot(email, id)) {
            throw new BusinessRuleException("Email '" + email + "' is already in use.");
        }
        // Checked only when the number changes, so older records that share one can still be edited.
        if (phone != null && !phone.equals(employee.getPhone()) && employeeRepository.existsByPhoneAndIdNot(phone, id)) {
            throw new BusinessRuleException("That phone number is already used.");
        }
        boolean textsBefore = employee.isSmsOptIn();
        apply(employee, request, code, email);
        if (!textsBefore && employee.isSmsOptIn()) {
            employeeRepository.flush();
            notifier.smsOptInConfirmation(employee.getId());
        }
        return EmployeeResponse.from(employee);
    }

    /**
     * Admins edit anyone. Managers edit the employees and trainees of the areas they manage: not themselves (that's
     * their profile), not other managers, admins or back office; no role change (only employee ↔ trainee), no move
     * to an area they don't manage, and no deactivating or reactivating.
     */
    private void requireCanEdit(Employee employee, EmployeeRequest request) {
        var by = accessPolicy.current();
        if (by.isAdmin()) {
            return;
        }
        if (by.isMarketManager()) {
            requireMarketManagerCanEdit(by, employee, request);
            return;
        }
        if (employee.getId().equals(by.id())) {
            throw new BusinessRuleException("Update your own details on your profile page.");
        }
        if (employee.getRole() != Role.EMPLOYEE) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Only an admin can edit managers, admins and back office staff.");
        }
        accessPolicy.requireManagerOf(employee.getArea() == null ? null : employee.getArea().getId());
        if (request.role() != Role.EMPLOYEE) {
            throw new BusinessRuleException("Only an admin can change roles.");
        }
        accessPolicy.requireManagerOf(request.areaId());
        if (request.active() != null && request.active() != employee.isActive()) {
            throw new BusinessRuleException("Only an admin can deactivate or reactivate someone.");
        }
    }

    /** Roles a Market Manager can give in their areas: everything below their own. */
    private static final java.util.Set<Role> MARKET_MANAGER_GIVES = java.util.EnumSet.of(Role.MANAGER,
            Role.AREA_MANAGER, Role.TRAINER, Role.OPERATIONS, Role.EMPLOYEE);

    /** Admins add anyone. Market Managers add people (up to Manager) to the areas they were given. */
    private void requireCanCreate(EmployeeRequest request) {
        var by = accessPolicy.current();
        if (by.isAdmin()) {
            return;
        }
        if (!by.isMarketManager()) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Only an admin or a Market Manager can add people.");
        }
        if (!MARKET_MANAGER_GIVES.contains(request.role())) {
            throw new BusinessRuleException("Only an admin can add admins, Market Managers and back office staff.");
        }
        if (request.areaId() == null || !by.manages(request.areaId())) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "You can only add people to the areas you manage.");
        }
    }

    /**
     * A Market Manager runs their areas like an admin, except removing people: they edit anyone there up to Manager
     * (role changes included), and themselves as long as they stay a Market Manager (e.g. to go on the schedule).
     * Not admins, other Market Managers or back office; no move out of their areas; no deactivating or reactivating.
     */
    private void requireMarketManagerCanEdit(com.example.schedulingsoftware.auth.CurrentUser by, Employee employee,
            EmployeeRequest request) {
        if (request.active() != null && request.active() != employee.isActive()) {
            throw new BusinessRuleException("Only an admin can deactivate or reactivate someone.");
        }
        if (employee.getId().equals(by.id())) {
            if (request.role() != Role.MARKET_MANAGER) {
                throw new BusinessRuleException("Only an admin can change your role.");
            }
            // Their own name, NTID and email are kept by admins (as on the profile page).
            String mail = request.email() == null ? "" : request.email().trim();
            if (!employee.getEmployeeCode().equalsIgnoreCase(request.employeeCode().trim())
                    || !employee.getFirstName().equalsIgnoreCase(String.valueOf(InputRules.clean(request.firstName())))
                    || !employee.getLastName().equalsIgnoreCase(String.valueOf(InputRules.clean(request.lastName())))
                    || !mail.equalsIgnoreCase(employee.getEmail() == null ? "" : employee.getEmail())) {
                throw new BusinessRuleException("Only an admin can change your name, NTID or email.");
            }
            if (request.areaId() != null && !by.manages(request.areaId())
                    && !employee.getManagedAreas().stream().anyMatch(a -> a.getId().equals(request.areaId()))) {
                throw new BusinessRuleException("Pick one of the areas you manage.");
            }
            return;
        }
        if (!MARKET_MANAGER_GIVES.contains(employee.getRole())) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Only an admin can edit admins, Market Managers and back office staff.");
        }
        if (!MARKET_MANAGER_GIVES.contains(request.role())) {
            throw new BusinessRuleException("Only an admin can make someone an admin, Market Manager or back office.");
        }
        Long current = employee.getArea() == null ? null : employee.getArea().getId();
        if (current == null || !by.manages(current) || request.areaId() == null || !by.manages(request.areaId())) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "You can only edit people in the areas you manage.");
        }
    }

    /**
     * A Market Manager chooses for themselves whether they work shifts. On: they're on one of their areas' schedules
     * like a manager, at the store picked (or wherever they're placed). Off: no home area or store; they keep
     * managing that area.
     */
    @Transactional
    public com.example.schedulingsoftware.auth.AuthDtos.Me setOwnSchedule(boolean onSchedule, Long areaId,
            Long homeStoreId) {
        var by = accessPolicy.current();
        Employee me = getEmployee(by.id());
        if (me.getRole() != Role.MARKET_MANAGER) {
            throw new org.springframework.security.access.AccessDeniedException("This is for Market Managers.");
        }
        if (me.isOperations()) {
            throw new BusinessRuleException("You're on the schedule as Operations already. Ask an admin to change it.");
        }
        if (onSchedule) {
            if (areaId == null || !by.manages(areaId)) {
                throw new BusinessRuleException("Pick one of the areas you manage.");
            }
            if (me.getArea() != null && !me.getArea().getId().equals(areaId)) {
                // Moving to another of their areas: they keep managing the one they leave.
                me.getManagedAreas().add(me.getArea());
                me.getFloatStores().clear();
            }
            me.setArea(areaService.getArea(areaId));
            me.getManagedAreas().removeIf(a -> a.getId().equals(areaId));
            me.setHomeStore(homeStoreId == null ? null : storeService.requireAssignable(homeStoreId, areaId));
            if (me.getHomeStore() == null) {
                me.setPrimaryAtStore(false);
            }
            if (me.getSubArea() != null && !areaId.equals(me.getSubArea().getArea().getId())) {
                me.setSubArea(null);
            }
            me.setOnSchedule(true);
        } else {
            if (me.getArea() != null) {
                me.getManagedAreas().add(me.getArea());
            }
            me.setArea(null);
            me.setSubArea(null);
            me.setHomeStore(null);
            me.setPrimaryAtStore(false);
            me.getFloatStores().clear();
            me.setOnSchedule(false);
        }
        employeeRepository.flush();
        log.info("Market Manager {} is now {} the schedule", me.getEmployeeCode(), onSchedule ? "on" : "off");
        return com.example.schedulingsoftware.auth.AuthDtos.Me.from(me);
    }

    /** Employees are deactivated rather than deleted so their schedule history stays intact. */
    @Transactional
    public void deactivate(Long id) {
        if (id.equals(accessPolicy.current().id())) {
            throw new BusinessRuleException("You cannot deactivate your own account.");
        }
        Employee employee = getEmployee(id);
        employee.setActive(false);
        employee.endAllSessions();
        log.info("Deactivated {} (by {})", employee.getEmail(), accessPolicy.current().email());
    }

    /**
     * Moves someone to another store in their area (or clears it). Managers can do this for their own area,
     * which is how day-to-day rotations between stores are handled.
     */
    /** Days of the week someone is normally off; no more than their usual number of days off. */
    @Transactional
    public void setRegularDaysOff(Long id, java.util.List<java.time.DayOfWeek> days) {
        setRegularDaysOff(id, days, (e, set) -> { });
    }

    /**
     * Same, with an extra check run once access and the count are confirmed (the staffing check, which lives with
     * the day-off rules).
     */
    @Transactional
    public void setRegularDaysOff(Long id, java.util.List<java.time.DayOfWeek> days,
            java.util.function.BiConsumer<Employee, java.util.Set<java.time.DayOfWeek>> check) {
        Employee employee = getEmployee(id);
        accessPolicy.requireManagerOf(employee.getArea() == null ? null : employee.getArea().getId());
        java.util.Set<java.time.DayOfWeek> set = new java.util.TreeSet<>();
        if (days != null) {
            days.stream().filter(java.util.Objects::nonNull).forEach(set::add);
        }
        int usual = Math.max(0, 7 - employee.getWorkDaysPerWeek());
        if (set.size() > usual) {
            throw new BusinessRuleException(employee.getFirstName() + " works " + employee.getWorkDaysPerWeek()
                    + " days a week, so they can have " + (usual == 0 ? "no regular day off"
                            : usual == 1 ? "1 regular day off" : usual + " regular days off")
                    + ".");
        }
        check.accept(employee, set);
        employee.getRegularDaysOff().clear();
        employee.getRegularDaysOff().addAll(set);
        employeeRepository.flush();
    }

    /**
     * The areas someone manages besides their home area (which they always manage). For a Market Manager: the areas
     * they run, set by an admin. For a manager: other areas they help make the schedule in, set by an admin, or by a
     * Market Manager for the areas that Market Manager runs (areas outside those stay as they were). It applies on
     * their next request (the signed-in user is loaded fresh each time). For an Operations person or Trainer: the
     * other areas they belong to (the managers there plan their days too), set the same way as a manager's; it gives
     * them no manager's rights.
     */
    @Transactional
    public EmployeeResponse setManagedAreas(Long id, java.util.List<Long> areaIds) {
        var by = accessPolicy.current();
        Employee employee = getEmployee(id);
        if (!employee.isManagerRole() && !employee.isRoaming()) {
            throw new BusinessRuleException(employee.getFullName() + " isn't a manager or an Operations person.");
        }
        boolean helper = employee.getRole() == Role.MANAGER || employee.isRoaming();
        if (!by.isAdmin() && !(helper && by.isMarketManager())) {
            throw new org.springframework.security.access.AccessDeniedException(helper
                    ? "Only an admin or a Market Manager can give someone other areas."
                    : "Only an admin can assign areas.");
        }
        java.util.Set<com.example.schedulingsoftware.area.Area> areas = new java.util.HashSet<>();
        if (!by.isAdmin()) {
            // A Market Manager decides for the areas they run; what the manager has elsewhere isn't theirs to change.
            employee.getManagedAreas().stream().filter(a -> !by.manages(a.getId())).forEach(areas::add);
        }
        for (Long areaId : new java.util.LinkedHashSet<>(areaIds)) {
            if (employee.getArea() != null && employee.getArea().getId().equals(areaId)) {
                continue;
            }
            if (!by.isAdmin() && !by.manages(areaId)) {
                throw new org.springframework.security.access.AccessDeniedException(
                        "You can only give access to the areas you manage.");
            }
            areas.add(areaService.getArea(areaId));
        }
        employee.getManagedAreas().clear();
        employee.getManagedAreas().addAll(areas);
        employeeRepository.flush();
        log.info("{} now manages {} area(s) besides their own", employee.getEmail(), areas.size());
        return EmployeeResponse.from(employee);
    }

    /**
     * Sets how many days a week someone works (admins, and managers for the people in their area). Regular days off
     * beyond what the new number allows are dropped, latest in the week first.
     */
    @Transactional
    public void setWorkDaysPerWeek(Long id, int days) {
        Employee employee = getEmployee(id);
        accessPolicy.requireManagerOf(employee.getArea() == null ? null : employee.getArea().getId());
        var by = accessPolicy.current();
        if (!by.isAdmin() && (employee.getId().equals(by.id()) || employee.getRole() == Role.ADMIN)) {
            throw new BusinessRuleException("Only an admin can change this for "
                    + (employee.getId().equals(by.id()) ? "you." : "an admin."));
        }
        if (days < 1 || days > 7) {
            throw new BusinessRuleException("Days a week must be between 1 and 7.");
        }
        int usual = 7 - days;
        java.util.List<java.time.DayOfWeek> regular = new java.util.ArrayList<>(
                new java.util.TreeSet<>(employee.getRegularDaysOff()));
        if (regular.size() > usual) {
            employee.getRegularDaysOff().removeAll(regular.subList(usual, regular.size()));
        }
        employee.setWorkDaysPerWeek(days);
        employeeRepository.flush();
        log.info("{} now works {} days a week (set by {})", employee.getEmail(), days, by.email());
    }

    @Transactional
    public EmployeeResponse changeHomeStore(Long id, Long storeId) {
        return changeHomeStore(id, storeId, null);
    }

    /** Same, also setting primary (true) or secondary (false); null keeps the current choice. */
    @Transactional
    public EmployeeResponse changeHomeStore(Long id, Long storeId, Boolean primary) {
        Employee employee = getEmployee(id);
        Long areaId = employee.getArea() == null ? null : employee.getArea().getId();
        accessPolicy.requireManagerOf(areaId);
        if (storeId != null && employee.isStoreless()) {
            throw new BusinessRuleException(employee.getFirstName() + " is Operations: no home store.");
        }
        Long before = employee.getHomeStore() == null ? null : employee.getHomeStore().getId();
        boolean wasPrimary = employee.isPrimaryAtStore();
        employee.setHomeStore(storeId == null ? null : storeService.requireAssignable(storeId, areaId));
        if (primary != null) {
            employee.setPrimaryAtStore(primary);
        } else if (employee.isPrimaryAtStore() && storeId != null && !storeId.equals(before)
                && otherPrimary(employee) != null) {
            // Moved to a store that already has its primary: they join it as a secondary.
            employee.setPrimaryAtStore(false);
        }
        if (employee.getHomeStore() == null) {
            employee.setPrimaryAtStore(false); // Floaters are never primary.
        }
        if (!(wasPrimary && java.util.Objects.equals(before, storeId))) {
            requireOnePrimary(employee);
        }
        return EmployeeResponse.from(employee);
    }

    /** Issues a new temporary password; the employee must change it at next sign-in. */
    @Transactional
    public CredentialsResponse resetPassword(Long id) {
        return resetPassword(id, false);
    }

    /** Same, also emailing (and texting, if they agreed to texts or {@code textLink}) a link to choose a new one. */
    @Transactional
    public CredentialsResponse resetPassword(Long id, boolean textLink) {
        Employee employee = getEmployee(id);
        requireNotDeleted(employee);
        var by = accessPolicy.current();
        if (!by.isAdmin()) {
            // Market Managers: people up to Manager in their areas.
            Long area = employee.getArea() == null ? null : employee.getArea().getId();
            if (!by.isMarketManager() || area == null || !by.manages(area)
                    || !MARKET_MANAGER_GIVES.contains(employee.getRole())) {
                throw new org.springframework.security.access.AccessDeniedException(
                        "Only an admin can reset this person's password.");
            }
        }
        if (!employee.isActive()) {
            throw new BusinessRuleException(employee.getFullName() + " is inactive. Reactivate them first.");
        }
        String temporary = PasswordPolicy.generateTemporary();
        // Also signs them out everywhere, in case the reset is because someone else knew the old password.
        employee.setPassword(passwordEncoder.encode(temporary), true);
        log.info("Password reset for {} (by {})", employee.getEmail(), accessPolicy.current().email());
        var link = passwordSetup.send(employee, false, textLink);
        return new CredentialsResponse(EmployeeResponse.from(employee), temporary, link.emailed(), link.texted(),
                link.note());
    }

    /** An account its owner deleted stays deleted: it can't be reactivated or given a new password. */
    private static void requireNotDeleted(Employee employee) {
        if (employee.getDeletedAt() != null) {
            throw new BusinessRuleException("This account was deleted. Add them again if needed.");
        }
    }

    public Employee getEmployee(Long id) {
        return employeeRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Employee", id));
    }

    /** Youngest and oldest ages accepted for a birth date, to catch typos like a wrong year. */
    static final int MIN_AGE = 14;
    static final int MAX_AGE = 100;

    /** Checks a birth date (null = none on file); also used when people edit their own profile. */
    public static java.time.LocalDate checkBirthDate(java.time.LocalDate birthDate) {
        if (birthDate == null) {
            return null;
        }
        java.time.LocalDate today = java.time.LocalDate.now();
        if (birthDate.isAfter(today.minusYears(MIN_AGE))) {
            throw new BusinessRuleException("Birth date must be at least " + MIN_AGE + " years ago. Check the year.");
        }
        if (birthDate.isBefore(today.minusYears(MAX_AGE))) {
            throw new BusinessRuleException("Birth date is more than " + MAX_AGE + " years ago. Check the year.");
        }
        return birthDate;
    }

    private void apply(Employee employee, EmployeeRequest request, String code, String email) {
        // Someone who already is the active primary here stays so (older data may have two; editing other details
        // shouldn't fail because of that).
        boolean alreadyPrimaryHere = employee.getId() != null && employee.isActive() && employee.isPrimaryAtStore()
                && employee.getHomeStore() != null && employee.getHomeStore().getId().equals(request.homeStoreId());
        if ((request.role() == Role.MANAGER || request.role() == Role.EMPLOYEE || request.role() == Role.OPERATIONS
                || request.role() == Role.TRAINER) && request.areaId() == null) {
            throw new BusinessRuleException("Managers, operations, trainers and employees must be assigned to an area.");
        }
        // An Area Manager works in a store of the area they look after, like an employee.
        if (request.role() == Role.AREA_MANAGER && request.areaId() == null) {
            throw new BusinessRuleException("Pick the area this Area Manager works in.");
        }
        // A Market Manager has no home area (or store): they manage the areas an admin assigns and aren't scheduled.
        boolean market = request.role() == Role.MARKET_MANAGER;
        // A manager or Market Manager can also act as Operations: on the schedule as Work or Off, with no store.
        boolean actsAsOps = (request.role() == Role.MANAGER || market)
                && (request.operations() != null ? request.operations() : employee.isOperations());
        boolean storeless = request.role() == Role.OPERATIONS || request.role() == Role.TRAINER || actsAsOps;
        // A Market Manager can choose to work shifts: then they're on one area's schedule like a manager, at any of
        // its stores. Otherwise they have no home area or store.
        boolean marketOnSchedule = market && !actsAsOps
                && (request.onSchedule() != null ? request.onSchedule()
                        : employee.isOnSchedule() && employee.getArea() != null);
        if (market && (actsAsOps || marketOnSchedule) && request.areaId() == null) {
            // Schedules are made per area, so a Market Manager on the schedule is shown on one of them.
            throw new BusinessRuleException("Pick the area whose schedule shows them.");
        }
        Long areaId = market && !actsAsOps && !marketOnSchedule ? null : request.areaId();
        Long homeStoreId = (market && !marketOnSchedule) || storeless ? null : request.homeStoreId();
        if (employee.getId() != null && employee.getId().equals(accessPolicy.current().id())
                && accessPolicy.current().isAdmin()
                && (request.role() != Role.ADMIN || Boolean.FALSE.equals(request.active()))) {
            throw new BusinessRuleException("You cannot remove your own admin access.");
        }
        // A change of role, email or access ends their current sessions, so it takes effect everywhere at once.
        boolean endSessions = employee.getId() != null && (employee.getRole() != request.role()
                || !java.util.Objects.equals(email, employee.getEmail())
                || (employee.getPhone() != null && !java.util.Objects.equals(PhoneNumbers.normalize(request.phone()),
                        employee.getPhone()))
                || (Boolean.FALSE.equals(request.active()) && employee.isActive()));
        employee.setEmployeeCode(code);
        // Names always start with a capital, however they were typed.
        employee.setFirstName(InputRules.personName(request.firstName()));
        employee.setLastName(InputRules.personName(request.lastName()));
        employee.setEmail(email);
        String phone = PhoneNumbers.normalize(request.phone());
        if (!java.util.Objects.equals(phone, employee.getPhone())) {
            // Agreement to texts is for a number: a new number needs the person to agree again.
            employee.setSmsOptIn(false);
        }
        employee.setPhone(phone);
        if (request.smsOptIn() != null && request.smsOptIn() != employee.isSmsOptIn()) {
            var by = accessPolicy.current();
            if (request.smsOptIn()) {
                // Texting needs the person's agreement: an admin records that they gave it.
                if (!by.isAdmin() && !by.isMarketManager()) {
                    throw new BusinessRuleException("Only an admin can turn on texts.");
                }
                if (phone == null) {
                    throw new BusinessRuleException("Add a mobile number before turning on text messages.");
                }
                employee.setSmsOptIn(true);
                employee.setSmsConsentAt(java.time.Instant.now());
                employee.setSmsConsentBy(by.fullName());
                log.info("Text-message consent for {} recorded by {}", email, by.email());
            } else {
                employee.setSmsOptIn(false);
            }
        }
        employee.setRole(request.role());
        employee.setOperations(actsAsOps);
        if (request.role() != Role.MARKET_MANAGER && request.role() != Role.MANAGER
                && request.role() != Role.OPERATIONS && request.role() != Role.TRAINER) {
            // Only Market Managers, managers helping elsewhere, and Operations people and Trainers have areas
            // besides their own.
            employee.getManagedAreas().clear();
        }
        employee.setArea(areaId == null ? null : areaService.getArea(areaId));
        if (areaId == null || (request.subAreaId() != null && request.subAreaId() == 0L)) {
            employee.setSubArea(null);
        } else if (request.subAreaId() != null) {
            employee.setSubArea(subAreaService.requireInArea(request.subAreaId(), areaId));
        } else if (employee.getSubArea() != null && !areaId.equals(employee.getSubArea().getArea().getId())) {
            // Moved to another area: the old area's sub area no longer applies.
            employee.setSubArea(null);
        }
        employee.setHomeStore(homeStoreId == null ? null : storeService.requireAssignable(homeStoreId, areaId));
        if (request.primaryAtStore() != null) {
            employee.setPrimaryAtStore(request.primaryAtStore());
        }
        if (employee.getHomeStore() == null) {
            employee.setPrimaryAtStore(false);
        }
        employee.setWorkDaysPerWeek(request.workDaysPerWeek());
        // Only managers can be off the schedule (managing without working shifts); everyone else works.
        boolean wasOnSchedule = employee.isOnSchedule();
        if (storeless) {
            // Operations (and managers acting as Operations) are always on the schedule.
            employee.setOnSchedule(true);
        } else if (market) {
            employee.setOnSchedule(marketOnSchedule);
        } else if (request.role() != Role.MANAGER) {
            employee.setOnSchedule(true);
        } else if (request.onSchedule() != null) {
            employee.setOnSchedule(request.onSchedule());
        }
        // Only employees can be universal floaters (set by an admin or a Market Manager); they have no home store.
        if (request.role() != Role.EMPLOYEE) {
            employee.setUniversalFloater(false);
        } else if (request.universalFloater() != null && request.universalFloater() != employee.isUniversalFloater()) {
            if (!accessPolicy.isAreaAdmin(areaId)) {
                throw new BusinessRuleException("Only an admin or a Market Manager can change who is a universal floater.");
            }
            employee.setUniversalFloater(request.universalFloater());
        }
        if (employee.isUniversalFloater()) {
            employee.setHomeStore(null);
            employee.setPrimaryAtStore(false);
        }
        // Only employees can be trainees.
        if (request.role() != Role.EMPLOYEE) {
            employee.setTrainee(false);
        } else if (request.trainee() != null) {
            employee.setTrainee(request.trainee());
        }
        if (wasOnSchedule && !employee.isOnSchedule() && employee.getId() != null) {
            // Their days the system reserved from today on are no longer needed.
            dayOffRepository.deleteAll(dayOffRepository.findByEmployeeIdAndReservedTrueAndOffDateBetweenOrderByOffDateDesc(
                    employee.getId(), java.time.LocalDate.now(), java.time.LocalDate.now().plusYears(1)).stream()
                    .filter(r -> r.getStatus() == com.example.schedulingsoftware.dayoff.DayOffStatus.PENDING).toList());
        }
        if ((market && !marketOnSchedule) || storeless) {
            employee.getFloatStores().clear();
        } else if (request.floatStoreIds() != null) {
            java.util.Set<com.example.schedulingsoftware.store.Store> stores = new java.util.HashSet<>();
            for (Long storeId : new java.util.LinkedHashSet<>(request.floatStoreIds())) {
                stores.add(storeService.requireAssignable(storeId, areaId));
            }
            employee.getFloatStores().clear();
            employee.getFloatStores().addAll(stores);
        } else if (employee.getArea() != null && !employee.getFloatStores().isEmpty()) {
            // Moved to another area: stores from the old area no longer apply.
            Long area = employee.getArea().getId();
            employee.getFloatStores().removeIf(st -> st.getArea() == null || !area.equals(st.getArea().getId()));
        }
        employee.setBirthDate(checkBirthDate(request.birthDate()));
        if (request.whatsappOptIn() != null) {
            if (request.whatsappOptIn() && employee.getPhone() == null) {
                throw new BusinessRuleException("Add a phone number to send WhatsApp schedule updates.");
            }
            employee.setWhatsappOptIn(request.whatsappOptIn());
        }
        if (employee.getPhone() == null) {
            employee.setWhatsappOptIn(false);
        }
        if (request.emailOptIn() != null) {
            employee.setEmailOptIn(request.emailOptIn());
        }
        if (request.active() != null) {
            employee.setActive(request.active());
        }
        if (!alreadyPrimaryHere) {
            requireOnePrimary(employee);
        }
        if (endSessions) {
            employee.endAllSessions();
        }
    }

    /** The other active primary at this person's home store, or null. */
    private Employee otherPrimary(Employee employee) {
        if (employee.getHomeStore() == null) {
            return null;
        }
        return employeeRepository.findFirstByHomeStoreIdAndPrimaryAtStoreTrueAndActiveTrueAndIdNot(
                employee.getHomeStore().getId(), employee.getId() == null ? -1L : employee.getId()).orElse(null);
    }

    /** Each store has one primary at most: making a second one is refused (make the current one secondary first). */
    private void requireOnePrimary(Employee employee) {
        if (!employee.isActive() || !employee.isPrimaryAtStore()) {
            return;
        }
        Employee other = otherPrimary(employee);
        if (other != null) {
            throw new BusinessRuleException(other.getFullName() + " is already the primary at "
                    + employee.getHomeStore().getName() + ".");
        }
    }
}
