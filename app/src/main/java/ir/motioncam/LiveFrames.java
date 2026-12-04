package ir.motioncam;

/** One frame of bounded memory, regardless of the speed or number of viewers. */
final class LiveFrames {
    static final class Frame {
        final byte[] jpeg;
        final long sequence;
        Frame(byte[] j, long s) { jpeg = j; sequence = s; }
    }

    private int viewers;
    private long sequence;
    private Frame latest;

    synchronized int viewers() { return viewers; }

    synchronized void join() {
        viewers++;
        notifyAll();
    }

    synchronized void leave() {
        viewers = Math.max(0, viewers - 1);
        if (viewers == 0) latest = null;
        notifyAll();
    }

    synchronized void publish(byte[] jpeg) {
        if (viewers > 0) {
            latest = new Frame(jpeg, ++sequence);
            notifyAll();
        }
    }

    synchronized Frame latestFrame() {
        return latest;
    }

    synchronized Frame await(long after) throws InterruptedException {
        if (latest == null || latest.sequence <= after) wait(1000);
        return latest != null && latest.sequence > after ? latest : null;
    }
}