package com.example.schedulingsoftware.ops;

import java.time.LocalDate;

import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.store.Store;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A store an Operations person (or Trainer) goes to on a day: as many a day as the schedule maker likes, in any
 * area. Kept by person and date, not by schedule, so it stays put when the week is rebuilt and reads the same on
 * every tab. It only shows on days they work, and never counts for the store's staffing.
 */
@Entity
@Table(name = "ops_stops",
        uniqueConstraints = @UniqueConstraint(name = "uk_ops_stop_person_day_store",
                columnNames = {"employee_id", "work_date", "store_id"}),
        indexes = @Index(name = "ix_ops_stop_day", columnList = "work_date"))
@Getter
@Setter
@NoArgsConstructor
public class OpsStop {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "employee_id", nullable = false)
    private Employee employee;

    @Column(name = "work_date", nullable = false)
    private LocalDate workDate;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "store_id", nullable = false)
    private Store store;

    /** Order of the day's stores, first stop first. */
    @Column(nullable = false)
    private int position;

    public OpsStop(Employee employee, LocalDate workDate, Store store, int position) {
        this.employee = employee;
        this.workDate = workDate;
        this.store = store;
        this.position = position;
    }
}
