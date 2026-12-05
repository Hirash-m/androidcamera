package ir.motioncam;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.*;
import android.view.*;
import java.util.Locale;

final class RegionView extends View {
    private final SharedPreferences settings;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF imageBounds = new RectF();
    private final RectF viewRect = new RectF();
    private final Path clipPath = new Path();
    private DetectionRegion region;
    private float startX, startY;
    private boolean selecting;
    private boolean editable = true;
    private int frameWidth, frameHeight;

    RegionView(Context c, SharedPreferences settings) {
        super(c);
        this.settings = settings;
        region = new DetectionRegion(
                settings.getFloat("left", 0),
                settings.getFloat("top", 0),
                settings.getFloat("right", 1),
                settings.getFloat("bottom", 1));
        setContentDescription("برای انتخاب محدوده حرکت، روی تصویر بکشید");
        setMinimumHeight(dp(220));
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    void reset() {
        region = new DetectionRegion(0, 0, 1, 1);
        save();
        invalidate();
    }

    int coveragePercent() {
        float area = Math.max(0f, region.right - region.left) * Math.max(0f, region.bottom - region.top);
        return Math.max(1, Math.min(100, Math.round(area * 100f)));
    }

    void updateFrame() {
        Bitmap frame = MonitorService.preview;
        if (frame != null && (frame.getWidth() != frameWidth || frame.getHeight() != frameHeight)) {
            frameWidth = frame.getWidth();
            frameHeight = frame.getHeight();
            requestLayout();
        }
        invalidate();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int w = frameWidth > 0 ? frameWidth : 16;
        int h = frameHeight > 0 ? frameHeight : 9;
        int maxHeight = Math.max(dp(180), (int) (getResources().getDisplayMetrics().heightPixels * .55f));
        int desired = PreviewGeometry.height(width, w, h, maxHeight);
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(desired, heightMeasureSpec));
    }

    void setEditable(boolean value) {
        editable = value;
        setContentDescription(value ? "انتخاب محدوده تشخیص حرکت" : "پیش‌نمایش دوربین و محدوده تشخیص حرکت");
    }

    private void save() {
        settings.edit()
                .putFloat("left", region.left)
                .putFloat("top", region.top)
                .putFloat("right", region.right)
                .putFloat("bottom", region.bottom)
                .apply();
    }

    @Override protected void onDraw(Canvas canvas) {
        float radius = dp(14);
        viewRect.set(0, 0, getWidth(), getHeight());
        clipPath.reset();
        clipPath.addRoundRect(viewRect, radius, radius, Path.Direction.CW);

        canvas.save();
        canvas.clipPath(clipPath);
        canvas.drawColor(Color.parseColor("#060A10"));

        Bitmap bitmap = MonitorService.preview;
        if (bitmap == null) {
            drawEmptyState(canvas);
            canvas.restore();
            drawFrameBorder(canvas, radius);
            return;
        }

        float scale = Math.min(getWidth() / (float) bitmap.getWidth(), getHeight() / (float) bitmap.getHeight());
        float w = bitmap.getWidth() * scale;
        float h = bitmap.getHeight() * scale;
        imageBounds.set((getWidth() - w) / 2f, (getHeight() - h) / 2f, (getWidth() + w) / 2f, (getHeight() + h) / 2f);
        canvas.drawBitmap(bitmap, null, imageBounds, paint);

        RectF selection = new RectF(
                imageBounds.left + region.left * w,
                imageBounds.top + region.top * h,
                imageBounds.left + region.right * w,
                imageBounds.top + region.bottom * h);

        // Dim exterior outside detection zone
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x7A060A10);
        canvas.drawRect(imageBounds.left, imageBounds.top, imageBounds.right, selection.top, paint);
        canvas.drawRect(imageBounds.left, selection.bottom, imageBounds.right, imageBounds.bottom, paint);
        canvas.drawRect(imageBounds.left, selection.top, selection.left, selection.bottom, paint);
        canvas.drawRect(selection.right, selection.top, imageBounds.right, selection.bottom, paint);

        // Rule-of-thirds guide grid while dragging
        if (selecting) {
            paint.setColor(0x552DD4BF);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            float thirdW = selection.width() / 3f;
            float thirdH = selection.height() / 3f;
            canvas.drawLine(selection.left + thirdW, selection.top, selection.left + thirdW, selection.bottom, paint);
            canvas.drawLine(selection.left + 2f * thirdW, selection.top, selection.left + 2f * thirdW, selection.bottom, paint);
            canvas.drawLine(selection.left, selection.top + thirdH, selection.right, selection.top + thirdH, paint);
            canvas.drawLine(selection.left, selection.top + 2f * thirdH, selection.right, selection.top + 2f * thirdH, paint);
        }

        // Hairline selection rectangle + precision corner L-brackets
        paint.setColor(0xAA2DD4BF);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2));
        canvas.drawRect(selection, paint);

        float arm = Math.min(dp(18), Math.min(selection.width(), selection.height()) * 0.25f);
        paint.setColor(0xFF2DD4BF);
        paint.setStrokeWidth(dp(3));
        paint.setStrokeCap(Paint.Cap.ROUND);
        // Top-left
        canvas.drawLine(selection.left, selection.top, selection.left + arm, selection.top, paint);
        canvas.drawLine(selection.left, selection.top, selection.left, selection.top + arm, paint);
        // Top-right
        canvas.drawLine(selection.right, selection.top, selection.right - arm, selection.top, paint);
        canvas.drawLine(selection.right, selection.top, selection.right, selection.top + arm, paint);
        // Bottom-left
        canvas.drawLine(selection.left, selection.bottom, selection.left + arm, selection.bottom, paint);
        canvas.drawLine(selection.left, selection.bottom, selection.left, selection.bottom - arm, paint);
        // Bottom-right
        canvas.drawLine(selection.right, selection.bottom, selection.right - arm, selection.bottom, paint);
        canvas.drawLine(selection.right, selection.bottom, selection.right, selection.bottom - arm, paint);

        // Subtle coverage label at top-right over dark scrim
        String badgeText = String.format(Locale.getDefault(), "محدوده فعال: %d٪", coveragePercent());
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(dp(12));
        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        float textW = paint.measureText(badgeText);
        RectF scrim = new RectF(getWidth() - textW - dp(26), dp(10), getWidth() - dp(10), dp(34));
        paint.setColor(0xB8060A10);
        canvas.drawRoundRect(scrim, dp(8), dp(8), paint);
        paint.setColor(0xFFEEF4FA);
        canvas.drawText(badgeText, scrim.right - dp(8), scrim.bottom - dp(7), paint);

        canvas.restore();
        drawFrameBorder(canvas, radius);
    }

    private void drawEmptyState(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        int boxHalf = dp(24);
        int arm = dp(10);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0xFF2B4059);
        paint.setStrokeWidth(dp(2));
        float l = cx - boxHalf, t = cy - boxHalf - dp(12), r = cx + boxHalf, b = cy + boxHalf - dp(12);
        canvas.drawLine(l, t, l + arm, t, paint);
        canvas.drawLine(l, t, l, t + arm, paint);
        canvas.drawLine(r, t, r - arm, t, paint);
        canvas.drawLine(r, t, r, t + arm, paint);
        canvas.drawLine(l, b, l + arm, b, paint);
        canvas.drawLine(l, b, l, b - arm, paint);
        canvas.drawLine(r, b, r - arm, b, paint);
        canvas.drawLine(r, b, r, b - arm, paint);
        canvas.drawCircle(cx, cy - dp(12), dp(8), paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF8FA3B8);
        paint.setTextSize(dp(13));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.DEFAULT);
        canvas.drawText("پیش‌نمایش دوربین غیرفعال است", cx, b + dp(24), paint);
    }

    private void drawFrameBorder(Canvas canvas, float radius) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0xFF1E2E42);
        paint.setStrokeWidth(dp(1));
        canvas.drawRoundRect(viewRect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!editable) return false;
        if (MonitorService.preview == null || imageBounds.isEmpty()) return false;
        float x = Math.max(0, Math.min(1, (e.getX() - imageBounds.left) / imageBounds.width()));
        float y = Math.max(0, Math.min(1, (e.getY() - imageBounds.top) / imageBounds.height()));
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            if (!imageBounds.contains(e.getX(), e.getY())) return false;
            startX = x;
            startY = y;
            selecting = true;
            getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (!selecting) return false;
        if (e.getAction() == MotionEvent.ACTION_MOVE || e.getAction() == MotionEvent.ACTION_UP) {
            region = new DetectionRegion(startX, startY, x, y);
            invalidate();
            if (e.getAction() == MotionEvent.ACTION_UP) {
                selecting = false;
                save();
                performClick();
                getParent().requestDisallowInterceptTouchEvent(false);
            }
            return true;
        }
        if (e.getAction() == MotionEvent.ACTION_CANCEL) {
            selecting = false;
            getParent().requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }
}
