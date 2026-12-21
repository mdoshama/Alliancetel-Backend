package com.example.schedulingsoftware.dayoff;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DayOffRequestRepository
        extends JpaRepository<DayOffRequest, Long>, JpaSpecificationExecutor<DayOffRequest> {

    boolean existsByEmployeeIdAndOffDate(Long employeeId, LocalDate offDate);

    /** Erases the free-text reasons someone gave, e.g. when they delete their account (the dates stay). */
    @org.springframework.data.jpa.repository.Modifying
    @Query("update DayOffRequest r set r.reason = null where r.employee.id = :employeeId")
    int clearReasonsFor(@Param("employeeId") Long employeeId);

    boolean existsByEmployeeIdAndEmergencyTrueAndAfterTakenBackFalseAndOffDateBetweenAndStatusIn(Long employeeId,
            LocalDate from, LocalDate to, java.util.Collection<DayOffStatus> statuses);

    boolean existsByEmployeeIdAndEmergencyTrueAndOffDateBetweenAndStatusIn(Long employeeId, LocalDate from,
            LocalDate to, java.util.Collection<DayOffStatus> statuses);

    boolean existsByEmployeeIdAndOffDateAndStatus(Long employeeId, LocalDate offDate, DayOffStatus status);

    @Query("""
            select r from DayOffRequest r join fetch r.employee e
            where e.area.id = :areaId and r.offDate = :date and r.status in :statuses
            order by r.id
            """)
    List<DayOffRequest> findForAreaOnDate(@Param("areaId") Long areaId, @Param("date") LocalDate date,
            @Param("statuses") Collection<DayOffStatus> statuses);

    /** Like the count above, but leaving out emergency requests (they don't use up the weekly limit). */
    /** Reserved days in a range, latest first (the one given back first when they ask for another day). */
    List<DayOffRequest> findByEmployeeIdInAndOffDateBetween(java.util.Collection<Long> employeeIds, LocalDate from,
            LocalDate to);

    List<DayOffRequest> findByEmployeeIdAndReservedTrueAndOffDateBetweenOrderByOffDateDesc(Long employeeId,
            LocalDate from, LocalDate to);

    java.util.Optional<DayOffRequest> findByEmployeeIdAndOffDate(Long employeeId, LocalDate offDate);

    long countByEmployeeIdAndOffDateBetweenAndStatusInAndReservedFalse(Long employeeId, LocalDate from, LocalDate to,
            java.util.Collection<DayOffStatus> statuses);

    long countByEmployeeIdAndOffDateBetweenAndStatusInAndEmergencyFalseAndReservedFalse(Long employeeId, LocalDate from, LocalDate to,
            Collection<DayOffStatus> statuses);

    /** Days off (in the given statuses) of other active people based at the same store, in a date range. */
    @Query("""
            select r from DayOffRequest r join fetch r.employee e
            where e.homeStore.id = :storeId and e.active = true and e.id <> :employeeId
              and r.offDate between :from and :to and r.status in :statuses
            order by r.offDate, r.id
            """)
    List<DayOffRequest> findSameStore(@Param("storeId") Long storeId, @Param("employeeId") Long employeeId,
            @Param("from") LocalDate from, @Param("to") LocalDate to,
            @Param("statuses") Collection<DayOffStatus> statuses);

    /** Days whose decision the person hasn't been told yet (the week wasn't published when it was decided). */
    @Query("""
            select r from DayOffRequest r join fetch r.employee e
            where e.area.id = :areaId and r.decisionUnsent = true and r.offDate between :from and :to
            order by r.offDate
            """)
    List<DayOffRequest> findUnsentDecisions(@Param("areaId") Long areaId, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    @Query("""
            select r from DayOffRequest r join fetch r.employee e
            where e.area.id = :areaId and r.status = :status and r.offDate between :from and :to
            """)
    List<DayOffRequest> findForArea(@Param("areaId") Long areaId, @Param("status") DayOffStatus status,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    @Query("""
            select count(r) from DayOffRequest r
            where r.employee.area.id = :areaId and r.status = :status and r.offDate between :from and :to
            """)
    long countForArea(@Param("areaId") Long areaId, @Param("status") DayOffStatus status,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    List<DayOffRequest> findByEmergencyTrueAndStatusAndReviewNoteStartingWith(DayOffStatus status, String prefix);

    List<DayOffRequest> findByEmergencyFalseAndStatusInAndOffDateGreaterThanEqual(
            java.util.Collection<DayOffStatus> statuses, LocalDate from);

    List<DayOffRequest> findByReservedTrueAndStatusAndOffDateGreaterThanEqual(DayOffStatus status, LocalDate from);

    boolean existsByEmployeeIdAndEmergencyTrueAndStatusAndOffDateBetween(Long employeeId, DayOffStatus status,
            java.time.LocalDate from, java.time.LocalDate to);

    java.util.List<DayOffRequest> findByEmployeeIdAndOffDateBetween(Long employeeId, java.time.LocalDate from,
            java.time.LocalDate to);

    java.util.List<DayOffRequest> findByEmergencyTrueAndStatusAndOffDateGreaterThanEqual(DayOffStatus status,
            java.time.LocalDate from);
}
