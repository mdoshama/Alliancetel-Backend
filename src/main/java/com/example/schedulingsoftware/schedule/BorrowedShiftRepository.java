package com.example.schedulingsoftware.schedule;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BorrowedShiftRepository extends JpaRepository<BorrowedShift, Long> {

    /** People brought into this area's stores between two dates. */
    @Query("select b from BorrowedShift b join fetch b.employee e join fetch b.store s left join fetch e.area "
            + "where s.area.id = :areaId and b.workDate between :from and :to and e.active = true")
    List<BorrowedShift> findInto(@Param("areaId") Long areaId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** This area's people who are away covering a store in another area between two dates. */
    @Query("select b from BorrowedShift b join fetch b.employee e join fetch b.store s join fetch s.area "
            + "where e.area.id = :areaId and b.workDate between :from and :to")
    List<BorrowedShift> findOutOf(@Param("areaId") Long areaId, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    boolean existsByEmployeeIdAndWorkDate(Long employeeId, LocalDate workDate);

    /** Where someone is covering on a day, if they were brought into another area. */
    java.util.Optional<BorrowedShift> findByEmployeeIdAndWorkDate(Long employeeId, LocalDate workDate);

    List<BorrowedShift> findByWorkDateBetween(LocalDate from, LocalDate to);
}
