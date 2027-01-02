package com.example.schedulingsoftware.timeclock;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

import org.hibernate.annotations.ColumnDefault;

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
 * What back office saw on a store's cameras on one day: when it opened and closed, when it was cleaned, when the
 * inventory and the deposit were done, and whether the uniform was right. One line per store per day (it replaces
 * the camera team's Excel log). Who clocked in and out is kept apart, on {@link TimeEntry}.
 */
@Entity
@Table(name = "store_day_logs", uniqueConstraints = @UniqueConstraint(name = "uk_store_day_log_store_date",
        columnNames = { "store_id", "log_date" }))
@Getter
@Setter
@NoArgsConstructor
public class StoreDayLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "store_id", nullable = false)
    private Store store;

    @Column(name = "log_date", nullable = false)
    private LocalDate logDate;

    private LocalTime openedAt;

    private LocalTime closedAt;

    /** When the store was cleaned; empty with {@link #cleaningNotDone} when it wasn't. */
    private LocalTime cleaningAt;

    @Column(nullable = false)
    @ColumnDefault("false")
    private boolean cleaningNotDone;

    private LocalTime inventoryAt;

    @Column(nullable = false)
    @ColumnDefault("false")
    private boolean inventoryNotDone;

    private LocalTime depositAt;

    @Column(nullable = false)
    @ColumnDefault("false")
    private boolean depositNotDone;

    /** The uniform was right (true) or not (false); null until it is looked at. */
    private Boolean uniformOk;

    /** What was wrong with the uniform, or who it was about. */
    @Column(length = 120)
    private String uniformNote;

    /** The store's cameras couldn't be watched that day. */
    @Column(nullable = false)
    @ColumnDefault("false")
    private boolean cameraOffline;

    /** Anything else seen (when the manager came in, a visitor...). */
    @Column(length = 255)
    private String note;

    @Column(length = 120)
    private String updatedBy;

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
