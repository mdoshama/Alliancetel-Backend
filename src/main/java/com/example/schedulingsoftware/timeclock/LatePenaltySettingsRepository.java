package com.example.schedulingsoftware.timeclock;

import org.springframework.data.jpa.repository.JpaRepository;

public interface LatePenaltySettingsRepository extends JpaRepository<LatePenaltySettings, Long> {
}
