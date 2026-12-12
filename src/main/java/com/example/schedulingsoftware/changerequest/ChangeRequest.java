package com.example.schedulingsoftware.changerequest;

import java.time.Instant;
import java.time.LocalDate;

import com.example.schedulingsoftware.area.Area;
import com.example.schedulingsoftware.employee.Employee;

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
 * An Area Manager asking the area's manager / Market Manager to change something on a week's schedule. They can't
 * change the schedule themselves; the manager makes the change (or not) and answers here.
 */
@Entity
@Table(name = "schedule_change_requests",
        indexes = @Index(name = "ix_change_request_area_status", columnList = "area_id, status"))
@Getter
@Setter
@NoArgsConstructor
public class ChangeRequest {

    public enum Status {
        /** Waiting for the manager. */
        OPEN,
        /** The manager made the change. */
        DONE,
        /** The manager turned it down. */
        DECLINED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false)
    private Area area;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "requested_by_id", nullable = false)
    private Employee requestedBy;

    /** Monday of the week the change is about. */
    @Column(name = "week_start", nullable = false)
    private LocalDate weekStart;

    /** The day it's about, when it's about one day; null = the week in general. */
    @Column(name = "work_date")
    private LocalDate workDate;

    @Column(nullable = false, length = 1000)
    private String message;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.OPEN;

    /** The manager's answer (optional). */
    @Column(length = 500)
    private String reply;

    @Column(length = 120)
    private String decidedBy;

    /**
     * A draft: the days they propose to change, in the order they picked them. Empty for a request in words only.
     * The manager can apply them all to the schedule in one go.
     */
    @jakarta.persistence.ElementCollection(fetch = FetchType.LAZY)
    @jakarta.persistence.CollectionTable(name = "schedule_change_request_items",
            joinColumns = @JoinColumn(name = "request_id"))
    @jakarta.persistence.OrderColumn(name = "position")
    private java.util.List<ChangeRequestItem> items = new java.util.ArrayList<>();

    @Column(nullable = false)
    private Instant createdAt;

    private Instant decidedAt;
}
