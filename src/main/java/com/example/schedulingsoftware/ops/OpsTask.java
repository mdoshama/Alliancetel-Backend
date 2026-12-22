package com.example.schedulingsoftware.ops;

import java.time.Instant;
import java.time.LocalDate;

import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.store.Store;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * One line of an Operations person's task list for a day, written by the schedule maker. The person reports on it
 * (done, not done, a note). Only they and the people who make their schedule see it: it is never on the schedule
 * itself or its PDF.
 */
@Entity
@Table(name = "ops_tasks", indexes = @Index(name = "ix_ops_task_person_day", columnList = "employee_id, work_date"))
@Getter
@Setter
@NoArgsConstructor
public class OpsTask {

    public static final int TITLE_MAX = 200;
    public static final int NOTE_MAX = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "employee_id", nullable = false)
    private Employee employee;

    @Column(name = "work_date", nullable = false)
    private LocalDate workDate;

    /** The store the task is for; null for a task that isn't tied to one store. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "store_id")
    private Store store;

    @Column(nullable = false, length = TITLE_MAX)
    private String title;

    /** Order in the day's list. */
    @Column(nullable = false)
    private int position;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OpsTaskStatus status = OpsTaskStatus.TODO;

    /** What the person wrote about it ("waiting on the store manager", "done, photos sent"). */
    @Column(length = NOTE_MAX)
    private String note;

    /** Who wrote the task. */
    @Column(length = 120)
    private String createdBy;

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    /** When the status or note was last reported, and by whom. */
    private Instant statusAt;

    @Column(length = 120)
    private String statusBy;
}
