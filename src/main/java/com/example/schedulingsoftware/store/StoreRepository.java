package com.example.schedulingsoftware.store;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface StoreRepository extends JpaRepository<Store, Long> {

    List<Store> findAllByOrderByNameAsc();

    List<Store> findByAreaIdOrderByNameAsc(Long areaId);

    @org.springframework.data.jpa.repository.Query(
            "select s.subArea.id, count(s) from Store s where s.active = true and s.subArea is not null group by s.subArea.id")
    List<Object[]> countActiveGroupedBySubArea();

    default java.util.Map<Long, Long> countActiveBySubArea() {
        return countActiveGroupedBySubArea().stream()
                .collect(java.util.stream.Collectors.toMap(row -> (Long) row[0], row -> (Long) row[1]));
    }

    /** A removed sub area: its stores lose the label. */
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update Store s set s.subArea = null where s.subArea.id = :subAreaId")
    int clearSubArea(@org.springframework.data.repository.query.Param("subAreaId") Long subAreaId);

    boolean existsByAreaIdAndNameIgnoreCase(Long areaId, String name);

    boolean existsByAreaIdAndNameIgnoreCaseAndIdNot(Long areaId, String name, Long id);

}
