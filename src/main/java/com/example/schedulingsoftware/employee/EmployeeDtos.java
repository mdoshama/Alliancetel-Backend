package com.example.schedulingsoftware.employee;

import jakarta.validation.constraints.Pattern;
import com.example.schedulingsoftware.common.InputRules;
import java.time.Instant;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Size;

public final class EmployeeDtos {

    private EmployeeDtos() {
    }

    public record EmployeeRequest(
            @NotBlank @Size(max = 20) @Pattern(regexp = InputRules.CODE, message = InputRules.CODE_MSG) String employeeCode,
            @NotBlank @Size(max = 60) @Pattern(regexp = InputRules.PERSON_NAME, message = InputRules.PERSON_NAME_MSG) String firstName,
            @NotBlank @Size(max = 60) @Pattern(regexp = InputRules.PERSON_NAME, message = InputRules.PERSON_NAME_MSG) String lastName,
            /** Optional when there's a phone number (they can sign in with either). */
            @Size(max = 120) @Pattern(regexp = InputRules.EMAIL, message = InputRules.EMAIL_MSG) String email,
            /** Any common format; saved in international form (+16195550142). */
            @Size(max = 30) @Pattern(regexp = InputRules.PHONE_CHARS, message = InputRules.PHONE_CHARS_MSG) String phone,
            @NotNull Role role,
            Long areaId,
            Long homeStoreId,
            @NotNull @Min(1) @Max(7) Integer workDaysPerWeek,
            Boolean active,
            /** Primary at the home store (true) or secondary (false). Null keeps the current setting. */
            Boolean primaryAtStore,
            /** Agreed to WhatsApp schedule updates (needs a phone number). Null keeps the current setting. */
            Boolean whatsappOptIn,
            /** Schedule updates by email. Null keeps the current setting. */
            Boolean emailOptIn,
            /** Date of birth (optional), for birthday reminders. Null means not on file. */
            @Past(message = "must be in the past") java.time.LocalDate birthDate,
            /**
             * Stores auto-fill may send them to when they float or cover (all in their area). Empty = any store in the
             * area. Null keeps the current list.
             */
            @jakarta.validation.constraints.Size(max = 50) java.util.List<@NotNull Long> floatStoreIds,
            /** Managers: works shifts and is on the schedule (false = only manages). Null keeps it (new: true). */
            Boolean onSchedule,
            /**
             * Text-message updates. Only an admin can turn them on for someone, confirming the person agreed (needs a
             * phone number); admins and managers can turn them off. Null keeps the current setting.
             */
            Boolean smsOptIn,
            /** In training (employees only): shown as "Trainee". Null keeps the current setting (new: false). */
            Boolean trainee,
            /**
             * Their sub area inside the area (big areas only). 0 = none (a floater across the area); null keeps the
             * current one.
             */
            Long subAreaId,
            /**
             * Managers and Market Managers: also acts as Operations (on the schedule as Work or Off, no store). Null
             * keeps the current setting.
             */
            Boolean operations,
            /**
             * Employees: a universal floater, who any area's manager can bring in for a day (no home store). Null
             * keeps the current setting.
             */
            Boolean universalFloater) {

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore,
                Boolean whatsappOptIn, Boolean emailOptIn, java.time.LocalDate birthDate,
                java.util.List<Long> floatStoreIds, Boolean onSchedule, Boolean smsOptIn, Boolean trainee,
                Long subAreaId, Boolean operations) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, whatsappOptIn, emailOptIn, birthDate, floatStoreIds, onSchedule, smsOptIn, trainee,
                    subAreaId, operations, null);
        }

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore,
                Boolean whatsappOptIn, Boolean emailOptIn, java.time.LocalDate birthDate,
                java.util.List<Long> floatStoreIds, Boolean onSchedule, Boolean smsOptIn, Boolean trainee,
                Long subAreaId) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, whatsappOptIn, emailOptIn, birthDate, floatStoreIds, onSchedule, smsOptIn, trainee,
                    subAreaId, null, null);
        }

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore,
                Boolean whatsappOptIn, Boolean emailOptIn, java.time.LocalDate birthDate,
                java.util.List<Long> floatStoreIds, Boolean onSchedule, Boolean smsOptIn, Boolean trainee) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, whatsappOptIn, emailOptIn, birthDate, floatStoreIds, onSchedule, smsOptIn, trainee,
                    null);
        }

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore,
                Boolean whatsappOptIn, Boolean emailOptIn, java.time.LocalDate birthDate,
                java.util.List<Long> floatStoreIds, Boolean onSchedule, Boolean smsOptIn) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, whatsappOptIn, emailOptIn, birthDate, floatStoreIds, onSchedule, smsOptIn, null);
        }

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore,
                Boolean whatsappOptIn, Boolean emailOptIn, java.time.LocalDate birthDate,
                java.util.List<Long> floatStoreIds, Boolean onSchedule) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, whatsappOptIn, emailOptIn, birthDate, floatStoreIds, onSchedule, null);
        }

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore,
                Boolean whatsappOptIn, Boolean emailOptIn, java.time.LocalDate birthDate,
                java.util.List<Long> floatStoreIds) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, whatsappOptIn, emailOptIn, birthDate, floatStoreIds, null, null);
        }

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore,
                Boolean whatsappOptIn, Boolean emailOptIn, java.time.LocalDate birthDate) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, whatsappOptIn, emailOptIn, birthDate, null);
        }

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore,
                Boolean whatsappOptIn, Boolean emailOptIn) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, whatsappOptIn, emailOptIn, null, null);
        }

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, null, null, null, null);
        }

        public EmployeeRequest(String employeeCode, String firstName, String lastName, String email, String phone,
                Role role, Long areaId, Long homeStoreId, Integer workDaysPerWeek, Boolean active, Boolean primaryAtStore,
                Boolean whatsappOptIn) {
            this(employeeCode, firstName, lastName, email, phone, role, areaId, homeStoreId, workDaysPerWeek, active,
                    primaryAtStore, whatsappOptIn, null, null, null);
        }
    }

    /** Admins: the areas a Market Manager manages (besides their home area). */
    public record ManagedAreasRequest(@jakarta.validation.constraints.NotNull java.util.List<Long> areaIds) {
    }

    /** Quick reassignment of someone's home store; null clears it. */
    public record HomeStoreRequest(Long storeId, Boolean primary) {
    }

    public record EmployeeResponse(
            Long id,
            String employeeCode,
            String firstName,
            String lastName,
            String fullName,
            String email,
            String phone,
            Role role,
            Long areaId,
            String areaName,
            Long homeStoreId,
            String homeStoreName,
            StoreRole storeRole,
            int workDaysPerWeek,
            boolean active,
            boolean loginEnabled,
            Instant lastLoginAt,
            boolean whatsappOptIn,
            boolean emailOptIn,
            /** Agreed to text messages (only they can turn it on), and when. */
            boolean smsOptIn,
            Instant smsConsentAt,
            java.time.LocalDate birthDate,
            /** Stores they may float to (empty = any store in the area), and their names. */
            java.util.List<Long> floatStoreIds,
            java.util.List<String> floatStoreNames,
            /** Works shifts and is on the schedule (managers can be off it). */
            boolean onSchedule,
            /** The admin who recorded their agreement to texts (null if they turned texts on themselves). */
            String smsConsentBy,
            /** Days of the week they're normally off, Monday first. */
            java.util.List<java.time.DayOfWeek> regularDaysOff,
            /** In training (shown as "Trainee"). */
            boolean trainee,
            /** Market Managers: the areas they manage (besides their home area); managers: other areas they help in. */
            java.util.List<Long> managedAreaIds,
            java.util.List<String> managedAreaNames,
            /** Their sub area inside the area; null = none (a floater across the area). */
            Long subAreaId,
            String subAreaName,
            /** A manager or Market Manager who also acts as Operations. */
            boolean operations,
            /** On the schedule without a store (Operations, or a manager acting as Operations): just Work or Off. */
            boolean storeless,
            /** An employee any area's manager can bring in for a day. */
            boolean universalFloater) {

        public static EmployeeResponse from(Employee e) {
            return new EmployeeResponse(
                    e.getId(),
                    e.getEmployeeCode(),
                    e.getFirstName(),
                    e.getLastName(),
                    e.getFullName(),
                    e.getEmail(),
                    e.getPhone(),
                    e.getRole(),
                    e.getArea() == null ? null : e.getArea().getId(),
                    e.getArea() == null ? null : e.getArea().getName(),
                    e.getHomeStore() == null ? null : e.getHomeStore().getId(),
                    e.getHomeStore() == null ? null : e.getHomeStore().getName(),
                    e.getStoreRole(),
                    e.getWorkDaysPerWeek(),
                    e.isActive(),
                    e.getPasswordHash() != null,
                    e.getLastLoginAt(),
                    e.isWhatsappOptIn(),
                    e.isEmailOptIn(),
                    e.isSmsOptIn(),
                    e.getSmsConsentAt(),
                    e.getBirthDate(),
                    e.getFloatStores().stream().sorted(java.util.Comparator.comparing(
                            com.example.schedulingsoftware.store.Store::getName)).map(
                                    com.example.schedulingsoftware.store.Store::getId).toList(),
                    e.getFloatStores().stream().map(com.example.schedulingsoftware.store.Store::getName).sorted()
                            .toList(),
                    e.isOnSchedule(),
                    e.isSmsOptIn() ? e.getSmsConsentBy() : null,
                    e.getRegularDaysOff().stream().sorted().toList(),
                    e.isTrainee(),
                    e.isManagerRole() || e.isRoaming() ? e.getManagedAreas().stream()
                            .sorted(java.util.Comparator.comparing(com.example.schedulingsoftware.area.Area::getName))
                            .map(com.example.schedulingsoftware.area.Area::getId).toList() : java.util.List.of(),
                    e.isManagerRole() || e.isRoaming() ? e.getManagedAreas().stream()
                            .map(com.example.schedulingsoftware.area.Area::getName).sorted().toList()
                            : java.util.List.of(),
                    e.getSubArea() == null ? null : e.getSubArea().getId(),
                    e.getSubArea() == null ? null : e.getSubArea().getName(),
                    e.isManagerRole() && e.isOperations(),
                    e.isStoreless(),
                    e.isUniversalFloater());
        }
    }

    /** Days of the week someone is normally off (empty clears them). */
    /** How many days a week someone works (1 to 7). */
    public record WorkDaysRequest(@jakarta.validation.constraints.NotNull @Min(1) @Max(7) Integer days) {
    }

    public record RegularDaysOffRequest(@jakarta.validation.constraints.NotNull java.util.List<java.time.DayOfWeek> days) {
    }

    /** Returned once when an account is created or its password reset; the password is never stored in plain text. */
    public record CredentialsResponse(EmployeeResponse employee, String temporaryPassword,
            /** A set-password link was emailed / texted to them; note says why not, if it wasn't. */
            boolean linkEmailed, boolean linkTexted, String linkNote) {

        public CredentialsResponse(EmployeeResponse employee, String temporaryPassword) {
            this(employee, temporaryPassword, false, false, null);
        }
    }
}
