package com.example.schedulingsoftware.ops;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OpsTaskRepository extends JpaRepository<OpsTask, Long> {

    boolean existsByStoreId(Long storeId);

    @Query("select t from OpsTask t left join fetch t.store "
            + "where t.employee.id = :employeeId and t.workDate = :date order by t.position, t.id")
    List<OpsTask> findDay(@Param("employeeId") Long employeeId, @Param("date") LocalDate date);

    @Query("select t from OpsTask t left join fetch t.store "
            + "where t.employee.id in :employeeIds and t.workDate between :from and :to order by t.position, t.id")
    List<OpsTask> findForPeople(@Param("employeeIds") Collection<Long> employeeIds, @Param("from") LocalDate from,
            @Param("to") LocalDate to);
}
