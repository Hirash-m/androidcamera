package ir.motioncam;

/** Monotonic timestamps only. Independent of Android for deterministic tests. */
public final class EventWindow {
    public static final long TAIL_MS = 10_000;
    private long lastEvent = -1;
    private long tailMs = TAIL_MS;
    public void setTailSeconds(int seconds) { tailMs = Math.max(1, seconds) * 1000L; }
    public void trigger(long now) { lastEvent = now; }
    public boolean active(long now) { return lastEvent >= 0 && now - lastEvent < tailMs; }
    public void reset() { lastEvent = -1; }
}
