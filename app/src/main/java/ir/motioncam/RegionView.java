package ir.motioncam;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.*;
import android.view.*;

final class RegionView extends View {

    private final SharedPreferences settings;
    private final Paint paint = new Paint(3);
    private final RectF imageBounds = new RectF();
    private DetectionRegion region;
    private float startX, startY;
    private boolean selecting;
    private boolean editable = true;
    private int frameWidth, frameHeight;
    RegionView(Context c, SharedPreferences settings) {

        super(c); this.settings = settings;
        region = new DetectionRegion(settings.getFloat("left",0), settings.getFloat("top",0),settings.getFloat("right",1),settings.getFloat("bottom",1));
        setContentDescription("برای انتخاب محدوده حرکت، روی تصویر بکشید");
        setMinimumHeight(dp(260));
    }
    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
    void reset() { region = new DetectionRegion(0,0,1,1); save(); invalidate(); }
    void updateFrame() {
        Bitmap frame = MonitorService.preview;
        if (frame != null && (frame.getWidth() != frameWidth || frame.getHeight() != frameHeight)) {
            frameWidth = frame.getWidth(); frameHeight = frame.getHeight(); requestLayout();
        }
        invalidate();
    }
    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int w = frameWidth > 0 ? frameWidth : 16;
        int h = frameHeight > 0 ? frameHeight : 9;
        int maxHeight = Math.max(dp(160), (int)(getResources().getDisplayMetrics().heightPixels * .65f));
        int desired = PreviewGeometry.height(width, w, h, maxHeight);
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(desired, heightMeasureSpec));
    }
    void setEditable(boolean value) { editable = value; setContentDescription(value ? "انتخاب محدوده تشخیص حرکت" : "پیش‌نمایش دوربین و محدوده تشخیص حرکت"); }
    private void save() { settings.edit().putFloat("left",region.left).putFloat("top",region.top).putFloat("right",region.right).putFloat("bottom",region.bottom).apply(); }
    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(Color.rgb(12,20,31));
        Bitmap bitmap = MonitorService.preview;
        if (bitmap == null) {
            paint.setColor(Color.WHITE); paint.setTextSize(30); paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("پیش‌نمایش دوربین را فعال کنید",getWidth()/2f,getHeight()/2f,paint); return;
        }
        float scale = Math.min(getWidth()/(float)bitmap.getWidth(),getHeight()/(float)bitmap.getHeight());
        float w = bitmap.getWidth()*scale,h=bitmap.getHeight()*scale;
        imageBounds.set((getWidth()-w)/2,(getHeight()-h)/2,(getWidth()+w)/2,(getHeight()+h)/2);
        canvas.drawBitmap(bitmap,null,imageBounds,paint);
        RectF selection = new RectF(imageBounds.left+region.left*w,imageBounds.top+region.top*h,imageBounds.left+region.right*w,imageBounds.top+region.bottom*h);
        paint.setColor(0x66000000);
        canvas.drawRect(imageBounds.left,imageBounds.top,imageBounds.right,selection.top,paint);
        canvas.drawRect(imageBounds.left,selection.bottom,imageBounds.right,imageBounds.bottom,paint);
        canvas.drawRect(imageBounds.left,selection.top,selection.left,selection.bottom,paint);
        canvas.drawRect(selection.right,selection.top,imageBounds.right,selection.bottom,paint);
        paint.setColor(0xff39dfc4); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(4);
        canvas.drawRect(selection,paint); paint.setStyle(Paint.Style.FILL);
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!editable) return false;
        if (MonitorService.preview == null || imageBounds.isEmpty()) return false;
        float x = Math.max(0,Math.min(1,(e.getX()-imageBounds.left)/imageBounds.width()));
        float y = Math.max(0,Math.min(1,(e.getY()-imageBounds.top)/imageBounds.height()));
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            if (!imageBounds.contains(e.getX(),e.getY())) return false;
            startX=x; startY=y; selecting=true; getParent().requestDisallowInterceptTouchEvent(true); return true;
        }
        if (!selecting) return false;
        if (e.getAction() == MotionEvent.ACTION_MOVE || e.getAction() == MotionEvent.ACTION_UP) {
            region = new DetectionRegion(startX,startY,x,y); invalidate();
            if (e.getAction() == MotionEvent.ACTION_UP) { selecting=false; save(); performClick(); getParent().requestDisallowInterceptTouchEvent(false); }
            return true;
        }
        if (e.getAction() == MotionEvent.ACTION_CANCEL) { selecting=false; getParent().requestDisallowInterceptTouchEvent(false); }
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
}
