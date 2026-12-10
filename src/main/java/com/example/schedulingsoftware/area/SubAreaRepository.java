package com.example.schedulingsoftware.area;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SubAreaRepository extends JpaRepository<SubArea, Long> {

    List<SubArea> findByAreaIdOrderByNameAsc(Long areaId);

    List<SubArea> findAllByOrderByNameAsc();

    boolean existsByAreaIdAndNameIgnoreCase(Long areaId, String name);

    boolean existsByAreaIdAndNameIgnoreCaseAndIdNot(Long areaId, String name, Long id);
}
