package com.example.schedulingsoftware.ops;

/** Where a task stands, as the person doing it reports. */
public enum OpsTaskStatus {
    /** Not reported yet. */
    TODO,
    /** Finished. */
    DONE,
    /** Could not be finished (the note says why). */
    NOT_DONE
}
