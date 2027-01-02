package com.example.schedulingsoftware.timeclock;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

import org.hibernate.annotations.ColumnDefault;

import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.store.Store;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * When the camera team saw someone come in (and leave) on a day. Kept apart from {@link TimeEntry}, the person's
 * own clock-in in the stores' system (by NTID): the two are never mixed, and one never overwrites the other.
 * The late penalty is worked out from this, the camera time.
 */
@Entity
@Table(name = "camera_entries", uniqueConstraints = @UniqueConstraint(name = "uk_camera_entry_employee_date",
        columnNames = { "employee_id", "work_date" }))
@Getter
@Setter
@NoArgsConstructor
public class CameraEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "employee_id", nullable = false)
    private Employee employee;

    /** Where they were seen working. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "store_id")
    private Store store;

    @Column(name = "work_date", nullable = false)
    private LocalDate workDate;

    /** When the camera showed them coming in. */
    @Column(nullable = false)
    private LocalTime clockIn;

    /** When the camera showed them leaving (optional). */
    private LocalTime clockOut;

    /** Who entered it (back office), or "Camera sheet · name" when it came from the camera team's Excel sheet. */
    @Column(length = 120)
    private String clockedInBy;

    /** The uniform was right (true) or something was missing (false); null until it is looked at. */
    private Boolean uniformOk;

    /** What was missing from the uniform, as codes joined by commas ("JACKET,NAME_TAG"). */
    @Column(length = 80)
    private String uniformMissing;

    /** Minutes late by the camera time, by the rule in force when it was entered (0 = on time). */
    private Integer lateMinutes;

    /** What being late cost; null when nothing was charged. */
    @Column(precision = 10, scale = 2)
    private BigDecimal penalty;

    /** An admin excused the penalty: it stays on record but isn't counted. */
    @Column(nullable = false)
    @ColumnDefault("false")
    private boolean penaltyWaived;

    @Column(length = 120)
    private String penaltyWaivedBy;

    /** Why the penalty was excused. */
    @Column(length = 255)
    private String penaltyNote;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
