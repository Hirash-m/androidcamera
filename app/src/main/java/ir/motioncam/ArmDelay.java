package ir.motioncam;

/** Uses monotonic time; camera preview never arms detection. */
final class ArmDelay {
    private long deadline = Long.MAX_VALUE;
    void start(long now, int seconds) { deadline = now + Math.max(0, seconds) * 1000L; }
    void cancel() { deadline = Long.MAX_VALUE; }
    boolean allows(long eventTime) { return deadline != Long.MAX_VALUE && eventTime >= deadline; }
    long remainingSeconds(long now) { return deadline == Long.MAX_VALUE ? 0 : Math.max(0, (deadline-now+999)/1000); }
}
