package com.catfish.battery;

/** One bounded authorization check per opening. Connection recovery continues independently in the channel. */
final class EvccAuthorizationCheck {
    enum Action { NONE, RETRY, SHOW }
    static final long RETRY_DELAY_MS = 2_000;
    static final long OPENING_WINDOW_MS = 30_000;
    final long openedAt, successesAtOpen;
    int phase; // 0: checking, 1: retry delay, 2: awaiting retry result, 3: finished
    long retryAt;

    EvccAuthorizationCheck(long now, long successes) {
        openedAt = now;
        successesAtOpen = successes;
    }

    Action next(long now, boolean evccMode, boolean connected, long successes, boolean denied) {
        if (phase == 3) return Action.NONE;
        if (!evccMode || connected || successes > successesAtOpen || now - openedAt >= OPENING_WINDOW_MS) {
            phase = 3;
            return Action.NONE;
        }
        if (!denied) return Action.NONE; // timeouts, service startup and missing telemetry are not denials
        if (phase == 0) {
            phase = 1;
            retryAt = now + RETRY_DELAY_MS;
        } else if (phase == 1 && now >= retryAt) {
            phase = 2;
            return Action.RETRY;
        } else if (phase == 2) {
            phase = 3;
            return Action.SHOW;
        }
        return Action.NONE;
    }
}
