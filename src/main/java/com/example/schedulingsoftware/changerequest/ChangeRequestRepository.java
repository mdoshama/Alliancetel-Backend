package com.example.schedulingsoftware.changerequest;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ChangeRequestRepository extends JpaRepository<ChangeRequest, Long> {

    List<ChangeRequest> findTop200ByRequestedByIdOrderByCreatedAtDesc(Long employeeId);

    List<ChangeRequest> findTop200ByAreaIdOrderByCreatedAtDesc(Long areaId);

    List<ChangeRequest> findTop200ByOrderByCreatedAtDesc();

    long countByRequestedByIdAndStatus(Long employeeId, ChangeRequest.Status status);

    long countByAreaIdAndStatus(Long areaId, ChangeRequest.Status status);

    long countByStatus(ChangeRequest.Status status);
}
