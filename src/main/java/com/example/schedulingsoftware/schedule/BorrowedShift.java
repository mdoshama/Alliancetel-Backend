package com.example.schedulingsoftware.schedule;

import java.time.Instant;
import java.time.LocalDate;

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
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Someone brought in from another area for a day, to cover a store that is short (rare; a Market Manager or admin
 * does it). They stay on their own area's schedule and team; for that one day they count at this store instead of
 * at home, and both schedules say so.
 */
@Entity
@Table(name = "borrowed_shifts",
        uniqueConstraints = @UniqueConstraint(name = "uk_borrowed_employee_day", columnNames = {"employee_id", "work_date"}))
@Getter
@Setter
@NoArgsConstructor
public class BorrowedShift {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "employee_id", nullable = false)
    private Employee employee;

    /** The store they cover (in another area than their own). */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "store_id", nullable = false)
    private Store store;

    @Column(name = "work_date", nullable = false)
    private LocalDate workDate;

    @Column(length = 120)
    private String createdBy;

    @Column(nullable = false)
    private Instant createdAt;
}
