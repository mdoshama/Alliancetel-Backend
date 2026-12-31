package com.example.schedulingsoftware.timeclock;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * The company's late penalty rule, set by an admin: how much each minute late costs, how many minutes after the store
 * opens are forgiven, an optional most per day, and who is left out. One row only. A clock-in keeps the minutes and
 * the amount worked out by the rule in force at that moment, so changing the rule never changes what was charged before.
 */
@Entity
@Table(name = "late_penalty_settings")
@Getter
@Setter
@NoArgsConstructor
public class LatePenaltySettings {

    /** The one row. */
    public static final long ID = 1L;

    @Id
    private Long id = ID;

    /** Off: lateness is still shown, nothing is charged. */
    @Column(nullable = false)
    private boolean enabled;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal ratePerMinute = BigDecimal.ZERO;

    /** Minutes after opening that still count as on time. */
    @Column(nullable = false)
    private int graceMinutes;

    /** The most one day can cost; null = no limit. */
    @Column(precision = 10, scale = 2)
    private BigDecimal maxPerDay;

    @Column(nullable = false)
    private boolean managersExempt;

    @Column(nullable = false)
    private boolean traineesExempt;

    @Column(length = 120)
    private String updatedBy;

    private Instant updatedAt;
}
