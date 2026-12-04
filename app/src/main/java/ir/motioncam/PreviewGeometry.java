package ir.motioncam;

/** Fit the complete camera frame without stretching or cropping. */
final class PreviewGeometry {
    static int height(int availableWidth, int imageWidth, int imageHeight, int maxHeight) {
        if (availableWidth <= 0 || imageWidth <= 0 || imageHeight <= 0) return 0;
        return Math.max(1, Math.min(maxHeight, (int) Math.round((double) availableWidth * imageHeight / imageWidth)));
    }
}
