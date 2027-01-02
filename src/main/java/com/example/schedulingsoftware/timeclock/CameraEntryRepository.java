package com.example.schedulingsoftware.timeclock;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CameraEntryRepository extends JpaRepository<CameraEntry, Long> {

    Optional<CameraEntry> findByEmployeeIdAndWorkDate(Long employeeId, LocalDate workDate);

    /** One person's camera times between two dates, oldest first. */
    List<CameraEntry> findByEmployeeIdAndWorkDateBetweenOrderByWorkDateAsc(Long employeeId, LocalDate from,
            LocalDate to);

    @Query("select c from CameraEntry c join fetch c.employee e left join fetch c.store "
            + "where c.workDate between :from and :to and (:areaId is null or e.area.id = :areaId)")
    List<CameraEntry> findForArea(@Param("areaId") Long areaId, @Param("from") LocalDate from,
            @Param("to") LocalDate to);
}
