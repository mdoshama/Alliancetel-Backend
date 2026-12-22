package com.example.schedulingsoftware.ops;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OpsStopRepository extends JpaRepository<OpsStop, Long> {

    boolean existsByStoreId(Long storeId);

    @Query("select o from OpsStop o join fetch o.store st join fetch st.area "
            + "where o.employee.id = :employeeId and o.workDate = :date order by o.position, o.id")
    List<OpsStop> findDay(@Param("employeeId") Long employeeId, @Param("date") LocalDate date);

    @Query("select o from OpsStop o join fetch o.store st join fetch st.area "
            + "where o.employee.id in :employeeIds and o.workDate between :from and :to order by o.position, o.id")
    List<OpsStop> findForPeople(@Param("employeeIds") Collection<Long> employeeIds, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** Stops at one of an area's stores by people whose own area is another one (or none). */
    @Query("select o from OpsStop o join fetch o.store st join fetch o.employee e left join fetch e.area "
            + "where st.area.id = :areaId and (e.area is null or e.area.id <> :areaId) "
            + "and o.workDate between :from and :to order by o.workDate, o.position, o.id")
    List<OpsStop> findVisitsInto(@Param("areaId") Long areaId, @Param("from") LocalDate from,
            @Param("to") LocalDate to);
}
