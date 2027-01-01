package com.example.schedulingsoftware.ops;

/** Where a task stands, as the person doing it reports. */
public enum OpsTaskStatus {
    /** Not reported yet. */
    TODO,
    /** Started, not finished yet (the note says where it stands). */
    IN_PROGRESS,
    /** Finished. */
    DONE,
    /** Could not be finished (the note says why). */
    NOT_DONE
}
