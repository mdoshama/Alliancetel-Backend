package com.example.schedulingsoftware.timeclock;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import com.example.schedulingsoftware.common.InputRules;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class StoreLogDtos {

    private StoreLogDtos() {
    }

    /**
     * A store's log for one day, with the store's own details. Every log field is empty until back office fills it.
     *
     * @param open          the store is open that day (not closed for a holiday)
     * @param opensAt       when it should open and {@code closesAt} close, by its hours
     * @param cleaningTypes what the cleaning was ("SWEEP", "MOP", "DUST", "TRASH", "DEEP_CLEAN")
     * @param cleaningById  who did the cleaning
     * @param depositById   who made the deposit
     * @param done          how many of the three checks are filled (cleaning, inventory, deposit)
     */
    public record View(Long storeId, String storeName, String storeColor, Long areaId, String areaName, boolean open,
            LocalTime opensAt, LocalTime closesAt, LocalDate date, LocalTime cleaningAt, boolean cleaningNotDone,
            List<String> cleaningTypes, Long cleaningById, String cleaningByName, LocalTime inventoryAt,
            boolean inventoryNotDone, LocalTime depositAt, boolean depositNotDone, Long depositById,
            String depositByName, boolean cameraOffline, String note, int done, String updatedBy,
            Instant updatedAt) {
    }

    /** The store's log as back office leaves it: the whole line is saved each time. */
    public record SaveRequest(LocalTime cleaningAt, boolean cleaningNotDone, @Size(max = 10) List<String> cleaningTypes,
            Long cleaningById, LocalTime inventoryAt, boolean inventoryNotDone, LocalTime depositAt, boolean depositNotDone,
            Long depositById, boolean cameraOffline,
            @Size(max = 255) @Pattern(regexp = InputRules.SAFE_TEXT, message = InputRules.SAFE_TEXT_MSG) String note) {
    }
}
