package com.example.schedulingsoftware.area;

import jakarta.validation.constraints.Pattern;
import com.example.schedulingsoftware.common.InputRules;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class AreaDtos {

    private AreaDtos() {
    }

    public record AreaRequest(
            @NotBlank @Size(max = 100) @Pattern(regexp = InputRules.PLACE_NAME, message = InputRules.PLACE_NAME_MSG) String name,
            @Size(max = 255) @Pattern(regexp = InputRules.SAFE_TEXT, message = InputRules.SAFE_TEXT_MSG) String description,
            Boolean active) {
    }

    public record AreaResponse(
            Long id,
            String name,
            String description,
            boolean active,
            long employeeCount,
            /** Employees may ask for days off up to this date (opened further ahead); null = the usual window. */
            java.time.LocalDate requestsOpenUntil,
            String requestsOpenedBy,
            /** The area's sub areas, A to Z (managers and admins only); empty when the area isn't split. */
            java.util.List<SubAreaRef> subAreas) {

        public AreaResponse(Long id, String name, String description, boolean active, long employeeCount,
                java.time.LocalDate requestsOpenUntil, String requestsOpenedBy) {
            this(id, name, description, active, employeeCount, requestsOpenUntil, requestsOpenedBy,
                    java.util.List.of());
        }

        public AreaResponse(Long id, String name, String description, boolean active, long employeeCount) {
            this(id, name, description, active, employeeCount, null, null);
        }
    }

    /** A sub area on the areas list, with how many active people and stores it has. */
    public record SubAreaRef(Long id, String name, long employeeCount, long storeCount) {
    }

    /**
     * Puts people and stores of an area in one of its sub areas at once ({@code subAreaId} null or 0 = none: the
     * people become floaters of the area).
     */
    public record SubAreaAssignRequest(Long subAreaId,
            @Size(max = 500) java.util.List<@jakarta.validation.constraints.NotNull Long> employeeIds,
            @Size(max = 500) java.util.List<@jakarta.validation.constraints.NotNull Long> storeIds) {
    }

    /** A sub area of an area (a group inside a big area). */
    public record SubAreaRequest(
            @NotBlank @Size(max = 100) @Pattern(regexp = InputRules.PLACE_NAME, message = InputRules.PLACE_NAME_MSG) String name) {
    }

    public record SubAreaResponse(Long id, Long areaId, String name, long employeeCount, long storeCount) {
    }

    /** Opens day-off requests for an area up to a date, or back to the usual window with {@code until = null}. */
    public record RequestsOpenUntilRequest(java.time.LocalDate until) {
    }
}
