package com.example.schedulingsoftware.area;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A group inside a big area (e.g. "North" inside San Diego). The area still has one weekly schedule; the sub area is
 * a label on its people and stores so the schedule can be read group by group. It is not a wall: people can still be
 * sent to a store in another sub area. Someone with no sub area floats across the whole area.
 */
@Entity
@Table(name = "sub_areas",
        uniqueConstraints = @UniqueConstraint(name = "uk_sub_area_area_name", columnNames = {"area_id", "name"}))
@Getter
@Setter
@NoArgsConstructor
public class SubArea {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false)
    private Area area;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    public SubArea(Area area, String name) {
        this.area = area;
        this.name = name;
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }
}
