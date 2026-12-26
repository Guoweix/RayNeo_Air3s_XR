package com.xrdesk;

/** One physical mode change. Only a continuous observation of the same target counts. */
final class DisplayModeWait {
    enum Result { WAITING, READY, TIMED_OUT }

    private final long deadline;
    private int candidate = -1;
    private long since;

    DisplayModeWait(long nowMs) {
        deadline = nowMs + 15_000;
    }

    Result observe(int matchingDisplayId, long nowMs) {
        if (candidate != matchingDisplayId) {
            candidate = matchingDisplayId;
            since = nowMs;
        }
        if (candidate >= 0 && nowMs - since >= 500) return Result.READY;
        return nowMs >= deadline ? Result.TIMED_OUT : Result.WAITING;
    }
}
