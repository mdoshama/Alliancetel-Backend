package com.example.schedulingsoftware.changerequest;

import java.time.LocalDate;

import com.example.schedulingsoftware.schedule.DayType;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One proposed day of a draft: this person, this day, becomes Off or Work (at a store). Names are kept as sent. */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
public class ChangeRequestItem {

    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    @Column(name = "employee_name", nullable = false, length = 130)
    private String employeeName;

    @Column(name = "work_date", nullable = false)
    private LocalDate workDate;

    /** WORK or OFF. */
    @Enumerated(EnumType.STRING)
    @Column(name = "to_type", nullable = false, length = 20)
    private DayType toType;

    /** The store to work at (or visit, for Operations and Trainers); null = Off, or Work wherever they'd be. */
    @Column(name = "to_store_id")
    private Long toStoreId;

    /** What the schedule had when the draft was sent, e.g. "Off" or a store's name. */
    @Column(name = "from_label", length = 120)
    private String fromLabel;

    @Column(name = "to_label", nullable = false, length = 120)
    private String toLabel;
}
