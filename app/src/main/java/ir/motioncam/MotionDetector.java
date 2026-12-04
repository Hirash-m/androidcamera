package ir.motioncam;

/** Luma differencing with global exposure compensation and two-frame debounce. */
public final class MotionDetector {
    private int[] previous;
    private int streak;
    private final double fraction;
    private byte[] last;
    private byte[] row;
    private int[] above;
    private int lastWidth;
    boolean updatePlane(java.nio.ByteBuffer plane, int base, int stride, int step, int width, int height) {
        boolean first = last == null || lastWidth != width || last.length != width * height;
        if (first) {
            lastWidth = width; last = new byte[width * height];
            row = new byte[(width - 1) * step + 1]; above = new int[width]; streak = 0;
        }
        long delta = 0, noise = 0;
        int samples = 0;
        for (int y = 0; y < height; y += 13) for (int x = 0; x < width; x += 13) {
            delta += (plane.get(base + y * stride + x * step) & 255) - (last[y * width + x] & 255); samples++;
        }
        int shift = (int)(delta / samples);
        for (int y = 0; y < height; y += 13) for (int x = 0; x < width; x += 13)
            noise += Math.abs((plane.get(base + y * stride + x * step) & 255) - (last[y * width + x] & 255) - shift);
        int limit = (int)(6 + fraction * 80 + 4 * noise / samples);
        int required = Math.max(3, (int)Math.ceil(fraction * 2000));
        boolean local = false;
        int changed = 0;
        java.util.Arrays.fill(above, 0);
        for (int y = 0; y < height; y++) {
            plane.position(base + y * stride); plane.get(row);
            int run = 0;
            for (int x = 0, pos = y * width; x < width; x++, pos++) {
                byte value = row[x * step];
                int diff = (value & 255) - (last[pos] & 255) - shift;
                last[pos] = value;
                if (Math.abs(diff) >= limit) {
                    changed++; run++; above[x]++;
                    if (run + above[x] - 1 >= required) local = true;
                } else { run = 0; above[x] = 0; }
            }
        }
        streak = !first && (local || changed >= Math.max(3, width * height * fraction)) ? streak + 1 : 0;
        return streak >= 2;
    }
    public MotionDetector(double fraction) { this.fraction = fraction; }
    public boolean update(int[] current) {
        if (previous == null || previous.length != current.length || current.length == 0) {
            previous = current.clone(); streak = 0; return false;
        }
        double shift = 0;
        for (int i = 0; i < current.length; i++) shift += current[i] - previous[i];
        shift /= current.length;
        int changed = 0;
        for (int i = 0; i < current.length; i++) {
            if (Math.abs(current[i] - previous[i] - shift) >= 18) changed++;
        }
        previous = current.clone();
        streak = (double) changed / current.length >= fraction ? streak + 1 : 0;
        return streak >= 2;
    }
}
