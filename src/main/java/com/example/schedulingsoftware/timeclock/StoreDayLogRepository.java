package com.example.schedulingsoftware.timeclock;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface StoreDayLogRepository extends JpaRepository<StoreDayLog, Long> {

    Optional<StoreDayLog> findByStoreIdAndLogDate(Long storeId, LocalDate logDate);

    /** Every store's log for one day. */
    List<StoreDayLog> findByLogDate(LocalDate logDate);
}
