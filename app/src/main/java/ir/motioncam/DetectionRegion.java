package ir.motioncam;

/** Normalized coordinates in the upright, unmirrored camera image. */
final class DetectionRegion {
    final float left, top, right, bottom;
    DetectionRegion(float l, float t, float r, float b) {
        left = Math.max(0, Math.min(.95f, Math.min(l, r)));
        top = Math.max(0, Math.min(.95f, Math.min(t, b)));
        right = Math.max(left + .05f, Math.min(1, Math.max(l, r)));
        bottom = Math.max(top + .05f, Math.min(1, Math.max(t, b)));
    }
    boolean contains(float x, float y) { return x >= left && x <= right && y >= top && y <= bottom; }
    static float[] toSensor(float x, float y, int rotation) {
        switch (rotation) {
            case 90: return new float[]{y, 1-x};
            case 180: return new float[]{1-x, 1-y};
            case 270: return new float[]{1-y, x};
            default: return new float[]{x,y};
        }
    }
}
