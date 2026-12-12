package com.example.schedulingsoftware.employee;

public enum Role {
    /** Manages areas and employees across the company. */
    ADMIN,
    /** Builds and publishes weekly schedules, approves day-off requests for an area. */
    MANAGER,
    /**
     * Market Manager: a manager of several areas. An admin assigns the areas; they manage each one like that area's
     * manager (and their own home area). They can also work shifts in their home area.
     */
    MARKET_MANAGER,
    /** Works shifts and requests days off. */
    EMPLOYEE,
    /**
     * Operations: on the weekly schedule like an employee (and asks for days off like one), but never placed at a
     * store: each day is just Work or Off. On a work day they can mark a store they are visiting.
     */
    OPERATIONS,
    /**
     * Area Manager: looks after an area (or one sub area of a big area) without running it. They only view the
     * schedule there, and send change requests to the area's manager / Market Manager. Never on the schedule.
     */
    AREA_MANAGER,
    /**
     * Trainer: trains staff at the stores. On the schedule like Operations (Work or Off, no store of their own), and
     * can be sent to visit any store in any area.
     */
    TRAINER,
    /** Office staff who clock store staff in and out (watching the store cameras). Only sees the Time Clock. */
    BACK_OFFICE
}
