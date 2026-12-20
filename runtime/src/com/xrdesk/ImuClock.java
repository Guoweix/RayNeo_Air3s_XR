package com.xrdesk;

/** RayNeo tick is an unsigned 10 kHz counter. Host time is only a fallback and gap guard. */
final class ImuClock {
    private long previous = -1, arrival, tickSum, windowStart;
    private boolean hardware;
    boolean hardware() { return hardware; }

    double step(long tick, long now) {
        long delta = (tick - previous) & 0xffffffffL;
        long elapsed = now - arrival;
        if (previous < 0 || elapsed >= 100_000_000L || elapsed <= 0 || (hardware && delta >= 1000)) {
            previous = tick;
            windowStart = arrival = now;
            tickSum = 0;
            hardware = false;
            return -1;
        }
        previous = tick;
        if (hardware && delta == 0 && elapsed < 20_000_000L) return 0;
        arrival = now;
        tickSum += delta;
        if (now - windowStart >= 250_000_000L) {
            double ratio = tickSum * 100000.0 / (now - windowStart);
            hardware = Math.abs(ratio - 1) < .05;
            tickSum = 0;
            windowStart = now;
        }
        return hardware && delta > 0 ? delta * .0001 : elapsed * 1e-9;
    }
}
