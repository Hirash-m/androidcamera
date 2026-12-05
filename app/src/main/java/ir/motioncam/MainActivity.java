package ir.motioncam;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.*;
import android.text.InputType;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import java.io.File;
import java.text.DateFormat;
import java.util.*;

public final class MainActivity extends Activity {
    private SharedPreferences settings;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private UiKit ui;
    private LinearLayout content, root, navBar;
    private LinearLayout statusBox;
    private View statusDot, storageBarFill;
    private TextView status, storage, smsStatus, streamStatusView, streamUrlsView, fingerprintView, relayStatusView;
    private TextView cameraTitle, relayNameView;
    private Button start, stop, previewBtn;
    private RegionView region;
    private int page, alertTab;
    private boolean dark;
    private boolean requestingPermissions;
    private boolean resumed;
    private boolean wasMonitoring, restartPreviewAfterStop;
    private final List<View> monitoringLockedViews = new ArrayList<>();
    private String signature = "";

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if ((wasMonitoring || restartPreviewAfterStop) && !MonitorService.monitoring && !MonitorService.active) {
                restartPreviewAfterStop = false;
                if (resumed && (page == 0 || page == 2)) ensurePreviewService();
            }
            wasMonitoring = MonitorService.monitoring;
            for (View view : monitoringLockedViews) view.setEnabled(!MonitorService.monitoring);
            SharedPreferences state = getSharedPreferences("state", MODE_PRIVATE);
            if (status != null) {
                status.setText(state.getString("status", "پایش متوقف است"));
                updateStatusVisual();
            }
            if (start != null) {
                start.setEnabled(!MonitorService.monitoring);
                start.setAlpha(MonitorService.monitoring ? 0.45f : 1f);
            }
            if (stop != null) {
                stop.setEnabled(MonitorService.active);
                stop.setAlpha(MonitorService.active ? 1f : 0.45f);
            }
            if (previewBtn != null) {
                previewBtn.setVisibility(MonitorService.active ? View.GONE : View.VISIBLE);
            }
            if (storage != null) {
                storage.setText(storageText());
                updateStorageBar();
            }
            if (smsStatus != null) smsStatus.setText(state.getString("smsStatus", "هنوز هشداری ارسال نشده است"));
            if (streamStatusView != null) streamStatusView.setText(state.getString("streamStatus", "پخش زنده غیرفعال است"));
            if (relayStatusView != null) relayStatusView.setText(state.getString("relayStatus", "اتصال سرور متوقف است"));
            String cameraName = settings.getString("cameraName", "").trim();
            if (cameraTitle != null) cameraTitle.setText(cameraName.isEmpty() ? "مرکز پایش و پیش‌نمایش" : cameraName);
            if (relayNameView != null) relayNameView.setText("نام دوربین در سرور: " + (cameraName.isEmpty() ? "در انتظار اتصال" : cameraName));
            if (fingerprintView != null) fingerprintView.setText("اثر انگشت گواهی SHA-256:\n" + state.getString("tlsFingerprint", "پس از شروع پایش ساخته می‌شود"));
            if (streamUrlsView != null) {
                String pub = state.getString("publicUrl", "");
                String loc = state.getString("localUrls", "");
                StringBuilder sb = new StringBuilder();
                sb.append("آدرس اینترنتی (Public IP):\n").append(pub.isEmpty() ? "در انتظار شروع پایش / استعلام IP..." : pub);
                if (!loc.isEmpty()) sb.append("\n\nآدرس شبکه محلی (Wi-Fi):\n").append(loc);
                streamUrlsView.setText(sb.toString());
            }
            if (region != null) region.updateFrame();
            if (page == 1 && !clipSignature().equals(signature)) showPage(1);
            handler.postDelayed(this, 500);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        settings = getSharedPreferences("settings", MODE_PRIVATE);
        page = state == null ? 0 : state.getInt("page", 0);
        alertTab = state == null ? 0 : state.getInt("alertTab", 0);
        build();
    }

    private void build() {
        dark = settings.getBoolean("dark", true);
        ui = new UiKit(this, dark);

        root = ui.column();
        ui.styleWindow(this, root);
        setContentView(root);

        // Compact brand top bar
        LinearLayout topBar = ui.row();
        topBar.setBackgroundColor(ui.surface);
        topBar.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        root.addView(topBar, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout brandCol = ui.column();
        TextView appTitle = new TextView(this);
        appTitle.setText("دوربین حرکت");
        appTitle.setTextSize(18);
        appTitle.setTextColor(ui.ink);
        appTitle.setTypeface(null, Typeface.BOLD);
        brandCol.addView(appTitle);

        String version = "";
        try { version = "نسخهٔ " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException ignored) {}
        TextView appSub = new TextView(this);
        appSub.setText(version.isEmpty() ? "پایش هوشمند و پخش زنده" : "پایش هوشمند • " + version);
        appSub.setTextSize(11);
        appSub.setTextColor(ui.muted);
        brandCol.addView(appSub);
        topBar.addView(brandCol, new LinearLayout.LayoutParams(0, -2, 1f));

        Button themeBtn = ui.compactButton(topBar, dark ? "روشن" : "تاریک", UiKit.ROLE_GHOST, () -> {
            settings.edit().putBoolean("dark", !dark).apply();
            recreate();
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, ui.dp(36));
        tlp.setMarginEnd(ui.dp(8));
        themeBtn.setLayoutParams(tlp);

        Button panelBtn = ui.compactButton(topBar, "پنل سرور", UiKit.ROLE_PRIMARY,
                () -> startActivity(new Intent(this, PanelActivity.class)));
        panelBtn.setLayoutParams(new LinearLayout.LayoutParams(-2, ui.dp(36)));

        View topBorder = new View(this);
        topBorder.setBackgroundColor(ui.border);
        root.addView(topBorder, new LinearLayout.LayoutParams(-1, Math.max(1, ui.dp(1))));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = ui.column();
        content.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(22));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        View navBorder = new View(this);
        navBorder.setBackgroundColor(ui.border);
        root.addView(navBorder, new LinearLayout.LayoutParams(-1, Math.max(1, ui.dp(1))));

        navBar = ui.row();
        navBar.setBackgroundColor(ui.surface);
        navBar.setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(4));
        root.addView(navBar, new LinearLayout.LayoutParams(-1, -2));

        String[] tabs = {"خانه", "ویدیوها", "محدوده", "اتصال و هشدار", "تنظیمات"};
        for (int i = 0; i < tabs.length; i++) {
            final int index = i;
            LinearLayout tabItem = ui.column();
            tabItem.setGravity(Gravity.CENTER_HORIZONTAL);
            tabItem.setMinimumHeight(ui.dp(52));
            tabItem.setClickable(true);
            tabItem.setFocusable(true);

            View indicator = new View(this);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(28), ui.dp(3));
            ilp.bottomMargin = ui.dp(8);
            tabItem.addView(indicator, ilp);

            TextView tabLabel = new TextView(this);
            tabLabel.setText(tabs[i]);
            tabLabel.setTextSize(11);
            tabLabel.setSingleLine(true);
            tabLabel.setEllipsize(TextUtils.TruncateAt.END);
            tabLabel.setGravity(Gravity.CENTER);
            tabLabel.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(8));
            tabItem.addView(tabLabel, new LinearLayout.LayoutParams(-1, -2));

            tabItem.setOnClickListener(v -> showPage(index));
            navBar.addView(tabItem, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        showPage(page);
    }

    private void showPage(int target) {
        page = target;
        statusBox = null; statusDot = null; storageBarFill = null;
        status = null; storage = null; smsStatus = null; streamStatusView = null;
        streamUrlsView = null; fingerprintView = null; relayStatusView = null;
        cameraTitle = null; relayNameView = null;
        start = null; stop = null; previewBtn = null; region = null;
        monitoringLockedViews.clear();

        boolean needsCameraPreview = (page == 0 || page == 2);
        MonitorService.previewRequested = needsCameraPreview;
        if (needsCameraPreview) {
            ensurePreviewService();
        } else {
            MonitorService.preview = null;
            if (MonitorService.active && !MonitorService.monitoring) {
                startService(new Intent(this, MonitorService.class).setAction(MonitorService.STOP_PREVIEW));
            }
        }

        content.removeAllViews();
        for (int i = 0; i < navBar.getChildCount(); i++) {
            LinearLayout tabItem = (LinearLayout) navBar.getChildAt(i);
            View indicator = tabItem.getChildAt(0);
            TextView tabLabel = (TextView) tabItem.getChildAt(1);
            boolean selected = (i == page);
            indicator.setBackground(ui.roundedBg(selected ? ui.accent : Color.TRANSPARENT, 0, 2));
            tabLabel.setTextColor(selected ? ui.accent : ui.muted);
            tabLabel.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        }

        switch (page) {
            case 0: home(); break;
            case 1: videos(); break;
            case 2: regionPage(); break;
            case 3: alerts(); break;
            default: preferences();
        }
    }

    private void updateStatusVisual() {
        if (statusBox == null || statusDot == null) return;
        int tint = MonitorService.monitoring ? ui.success : (MonitorService.active ? ui.warning : ui.muted);
        int fill = MonitorService.monitoring ? ui.accentSoft : ui.surfaceAlt;
        statusBox.setBackground(ui.roundedBg(fill, tint, 12));
        statusDot.setBackground(ui.roundedBg(tint, 0, 5));
    }

    private void home() {
        SharedPreferences state = getSharedPreferences("state", MODE_PRIVATE);
        String currentStatus = state.getString("status", "پایش متوقف است");
        statusBox = ui.statusBanner(content, currentStatus,
                MonitorService.monitoring ? ui.success : (MonitorService.active ? ui.warning : ui.muted),
                MonitorService.monitoring ? ui.accentSoft : ui.surfaceAlt);
        statusDot = statusBox.getChildAt(0);
        status = (TextView) statusBox.getChildAt(1);

        String displayName = settings.getString("cameraName", "").trim();
        LinearLayout hero = ui.card(content, displayName.isEmpty() ? "مرکز پایش و پیش‌نمایش" : displayName);
        cameraTitle = (TextView) hero.getChildAt(0);

        region = new RegionView(this, settings);
        region.setEditable(false);
        LinearLayout.LayoutParams rParams = new LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT);
        rParams.topMargin = ui.dp(2);
        rParams.bottomMargin = ui.dp(10);
        hero.addView(region, rParams);

        previewBtn = ui.button(hero, "نمایش تصویر دوربین (پیش‌نمایش)", UiKit.ROLE_SECONDARY, () -> {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                requestingPermissions = true;
                requestPermissions(new String[]{Manifest.permission.CAMERA}, 12);
            } else {
                ensurePreviewService();
            }
        });
        if (MonitorService.active) previewBtn.setVisibility(View.GONE);

        LinearLayout actions = ui.row();
        LinearLayout.LayoutParams actParams = new LinearLayout.LayoutParams(-1, -2);
        actParams.topMargin = ui.dp(2);
        hero.addView(actions, actParams);

        start = ui.rowButton(actions, "شروع پایش", UiKit.ROLE_PRIMARY, this::requestStart);
        stop = ui.rowButton(actions, "توقف و ذخیره", UiKit.ROLE_DANGER, () -> {
            restartPreviewAfterStop = MonitorService.monitoring;
            startService(new Intent(this, MonitorService.class).setAction(MonitorService.STOP));
        });
        start.setEnabled(!MonitorService.monitoring);
        start.setAlpha(MonitorService.monitoring ? 0.45f : 1f);
        stop.setEnabled(MonitorService.active);
        stop.setAlpha(MonitorService.active ? 1f : 0.45f);

        ui.divider(hero);
        inlineDurationInput(hero, "فرصت خروج قبل از شروع پایش (ثانیه)", "armSeconds", 0, 15, true);
        ui.text(hero, "در زمان فرصت خروج، ضبط و پیامک شروع نمی‌شوند. برای تغییر ناحیهٔ فعال به تب «محدوده» بروید.", 12, false, ui.muted);

        // 4-metric telemetry strip
        boolean relayReady = settings.getBoolean("relayEnabled", false) && !settings.getString("relayUrl", "").isEmpty();
        ui.metricStrip(content,
                new String[]{"دوربین", "نرخ فریم", "صدا", "سرور"},
                new String[]{
                        settings.getBoolean("front", false) ? "جلو" : "عقب",
                        settings.getInt("fps", 15) + " fps",
                        settings.getBoolean("audio", true) ? "روشن" : "خاموش",
                        relayReady ? "فعال" : "خاموش"
                });

        if (settings.getBoolean("diagnostic", false)) {
            ui.statusBanner(content, "حالت آزمایشی فعال است؛ فیلم و پیامک ذخیره و ارسال نمی‌شود.", ui.danger, ui.dangerSoft);
        }

        // Storage card with live usage progress bar
        LinearLayout storageCard = ui.card(content, "فضای ذخیره‌سازی");
        addStorageMeter(storageCard);
    }

    private void addStorageMeter(LinearLayout card) {
        FrameLayout track = new FrameLayout(this);
        track.setBackground(ui.roundedBg(ui.surfaceAlt, ui.border, 6));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, ui.dp(10));
        tlp.bottomMargin = ui.dp(10);
        card.addView(track, tlp);

        storageBarFill = new View(this);
        storageBarFill.setBackground(ui.roundedBg(ui.accent, 0, 6));
        track.addView(storageBarFill, new FrameLayout.LayoutParams(0, -1));

        storage = ui.text(card, storageText(), 13, false, ui.muted);
        track.post(this::updateStorageBar);
    }

    private void updateStorageBar() {
        if (storageBarFill == null || !(storageBarFill.getParent() instanceof View)) return;
        View track = (View) storageBarFill.getParent();
        int width = track.getWidth();
        if (width <= 0) return;
        File dir = ClipStore.directory(this);
        File volume = dir.exists() ? dir : dir.getParentFile();
        if (volume == null || volume.getTotalSpace() <= 0) return;
        long total = volume.getTotalSpace();
        long free = volume.getUsableSpace();
        float usedRatio = Math.max(0.03f, Math.min(1f, (float) (total - free) / (float) total));
        ViewGroup.LayoutParams lp = storageBarFill.getLayoutParams();
        lp.width = Math.max(ui.dp(8), Math.round(width * usedRatio));
        storageBarFill.setLayoutParams(lp);
        long freeMb = free / 1048576L;
        int reserveMb = settings.getInt("reserveMb", 1024);
        int barColor = freeMb < reserveMb ? ui.danger : (usedRatio > 0.85f ? ui.warning : ui.accent);
        storageBarFill.setBackground(ui.roundedBg(barColor, 0, 6));
    }

    private String storageText() {
        File dir = ClipStore.directory(this);
        File volume = dir.exists() ? dir : dir.getParentFile();
        if (volume == null) return "فضای ذخیره‌سازی در دسترس نیست";
        return String.format(Locale.getDefault(),
                "آزاد: %.2f از %.2f گیگابایت  •  حداقل فضای آزاد: %d مگابایت  •  پاک‌سازی خودکار: %s",
                volume.getUsableSpace() / 1073741824.0,
                volume.getTotalSpace() / 1073741824.0,
                settings.getInt("reserveMb", 1024),
                settings.getBoolean("cleanup", true) ? "روشن" : "خاموش");
    }

    private String clipSignature() {
        StringBuilder s = new StringBuilder();
        for (File f : ClipStore.list(this)) s.append(f.getName()).append(f.length());
        return s.toString();
    }

    private void videos() {
        signature = clipSignature();
        File[] files = ClipStore.list(this);
        long totalBytes = 0;
        for (File f : files) totalBytes += f.length();

        LinearLayout headerRow = ui.row();
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.bottomMargin = ui.dp(12);
        content.addView(headerRow, hlp);

        LinearLayout titleCol = ui.column();
        TextView heading = ui.text(titleCol, "آرشیو ویدیوها", 20, true, ui.ink);
        ((LinearLayout.LayoutParams) heading.getLayoutParams()).bottomMargin = ui.dp(2);
        ui.text(titleCol, String.format(Locale.getDefault(), "%d کلیپ • %.1f مگابایت", files.length, totalBytes / 1048576.0), 12, false, ui.muted);
        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        if (files.length > 0) {
            ui.compactButton(headerRow, "حذف همه", UiKit.ROLE_DANGER, () -> new AlertDialog.Builder(this)
                    .setTitle("حذف همهٔ کلیپ‌ها؟")
                    .setMessage("تمام " + files.length + " ویدیوی ذخیره‌شده روی گوشی برای همیشه حذف می‌شوند.")
                    .setNegativeButton("انصراف", null)
                    .setPositiveButton("حذف همه", (d, w) -> {
                        int failed = 0;
                        for (File f : ClipStore.list(this)) {
                            if (!f.delete()) failed++;
                        }
                        if (failed > 0) toast("حذف " + failed + " فایل ممکن نشد");
                        showPage(1);
                    }).show());
        }

        if (files.length == 0) {
            LinearLayout empty = ui.card(content, "هنوز ویدیویی ضبط نشده است");
            ui.text(empty, "پس از شروع پایش و تشخیص حرکت یا چهره، کلیپ‌های ضبط‌شده به همراه مدت زمان و حجم اینجا نمایش داده می‌شوند.", 14, false, ui.muted);
            return;
        }

        for (File f : files) {
            String dateLabel = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(f.lastModified()));
            LinearLayout c = ui.card(content, dateLabel);
            String durationText = ClipMetadata.format(ClipMetadata.duration(f));
            String sizeText = String.format(Locale.getDefault(), "%.1f مگابایت", f.length() / 1048576.0);
            ui.text(c, "مدت: " + durationText + "   •   حجم: " + sizeText, 13, true, ui.accent);

            LinearLayout row = ui.row();
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.topMargin = ui.dp(6);
            c.addView(row, rp);

            ui.rowButton(row, "پخش", UiKit.ROLE_PRIMARY, () -> openClip(f, false));
            ui.rowButton(row, "اشتراک", UiKit.ROLE_SECONDARY, () -> openClip(f, true));
            ui.rowButton(row, "حذف", UiKit.ROLE_DANGER, () -> new AlertDialog.Builder(this)
                    .setTitle("حذف ویدیو؟")
                    .setMessage("این کلیپ برای همیشه پاک می‌شود.")
                    .setNegativeButton("انصراف", null)
                    .setPositiveButton("حذف", (d, w) -> {
                        if (!f.delete()) toast("حذف فایل ممکن نشد");
                        showPage(1);
                    }).show());
        }
    }

    private Intent clipIntent(File f, boolean share) {
        android.net.Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
        Intent i = new Intent(share ? Intent.ACTION_SEND : Intent.ACTION_VIEW);
        if (share) {
            i.setType("video/mp4");
            i.putExtra(Intent.EXTRA_STREAM, uri);
        } else {
            i.setDataAndType(uri, "video/mp4");
        }
        i.setClipData(ClipData.newRawUri("video", uri));
        return i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private void openClip(File f, boolean share) {
        if (!f.exists()) { toast("این کلیپ دیگر موجود نیست"); showPage(1); return; }
        Intent intent = clipIntent(f, share);
        if (share) {
            try { startActivity(Intent.createChooser(intent, "اشتراک‌گذاری ویدیو")); }
            catch (ActivityNotFoundException e) { toast("برنامه‌ای برای اشتراک پیدا نشد"); }
            return;
        }
        String saved = settings.getString("player", "");
        if (!saved.isEmpty()) {
            try { startActivity(intent.setComponent(ComponentName.unflattenFromString(saved))); return; }
            catch (ActivityNotFoundException | SecurityException e) {
                settings.edit().remove("player").apply();
                intent.setComponent(null);
            }
        }
        List<ResolveInfo> players = getPackageManager().queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (players.isEmpty()) { toast("یک پخش‌کنندهٔ ویدیو نصب کنید"); return; }
        String[] names = new String[players.size()];
        for (int j = 0; j < players.size(); j++) names[j] = players.get(j).loadLabel(getPackageManager()).toString();
        new AlertDialog.Builder(this).setTitle("پخش‌کنندهٔ پیش‌فرض را انتخاب کنید").setItems(names, (d, index) -> {
            ActivityInfo info = players.get(index).activityInfo;
            ComponentName component = new ComponentName(info.packageName, info.name);
            try {
                startActivity(intent.setComponent(component));
                settings.edit().putString("player", component.flattenToString()).apply();
            } catch (ActivityNotFoundException | SecurityException e) { toast("پخش‌کننده در دسترس نیست"); }
        }).setNegativeButton("انصراف", null).show();
    }

    private void regionPage() {
        ui.kicker(content, "تنظیم ناحیهٔ حساس");
        ui.text(content, "محدودهٔ تشخیص حرکت", 20, true, ui.ink);
        ui.text(content, "انگشت خود را روی تصویر بکشید تا ناحیهٔ فعال مشخص شود. فقط حرکت و چهره‌های داخل این کادر باعث ضبط و هشدار می‌شوند.", 13, false, ui.muted);

        LinearLayout box = ui.card(content, null);
        region = new RegionView(this, settings);
        region.setEditable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = ui.dp(10);
        box.addView(region, lp);

        LinearLayout row = ui.row();
        box.addView(row, new LinearLayout.LayoutParams(-1, -2));
        ui.rowButton(row, "انتخاب تمام صفحه", UiKit.ROLE_SECONDARY, () -> region.reset());
        if (!MonitorService.active) {
            previewBtn = ui.rowButton(row, "فعال‌سازی پیش‌نمایش", UiKit.ROLE_PRIMARY, () -> {
                if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    requestingPermissions = true;
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, 12);
                } else {
                    ensurePreviewService();
                }
            });
        }
    }

    private void alerts() {
        ui.kicker(content, "ارتباطات و هشداردهی");
        ui.text(content, "اتصال سرور، پیامک و پخش زنده", 20, true, ui.ink);

        ui.segmentedTabs(content,
                new String[]{"اتصال سرور", "پیامک و آژیر", "پخش زنده محلی"},
                alertTab,
                idx -> {
                    alertTab = idx;
                    showPage(3);
                });

        if (alertTab == 0) {
            alertsRelayTab();
        } else if (alertTab == 1) {
            alertsSmsTab();
        } else {
            alertsLocalStreamTab();
        }
    }

    private void alertsRelayTab() {
        LinearLayout cloud = ui.card(content, "اتصال به سرور دوربین‌ها");
        ui.text(cloud, "در پنل سرور دوربین جدید بسازید و QR آن را اسکن کنید یا آدرس و کلید ۶۴ کاراکتری آن را وارد نمایید. تصویر فقط هنگام تماشای زنده ارسال می‌شود.", 13, false, ui.muted);

        relayNameView = ui.text(cloud, "نام دوربین در سرور: " + settings.getString("cameraName", "در انتظار اتصال"), 13, true, ui.ink);

        Button scanRelay = ui.button(cloud, "اسکن QR کد اتصال", UiKit.ROLE_PRIMARY, () -> {
            if (MonitorService.monitoring) return;
            new com.google.zxing.integration.android.IntentIntegrator(this)
                    .setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)
                    .setPrompt("QR اتصال دوربین را از پنل سرور اسکن کنید")
                    .setBeepEnabled(false).setOrientationLocked(false).initiateScan();
        });
        scanRelay.setEnabled(!MonitorService.monitoring);
        monitoringLockedViews.add(scanRelay);

        ui.divider(cloud);

        ui.text(cloud, "آدرس HTTP یا HTTPS سرور", 13, true, ui.ink);
        EditText relayUrl = ui.input(cloud, "https://example.com", settings.getString("relayUrl", ""), false);

        ui.text(cloud, "کلید اختصاصی دوربین (برای حفظ کلید فعلی خالی بگذارید)", 13, true, ui.ink);
        EditText relayToken = ui.input(cloud, "کلید ۶۴ کاراکتری دریافتی از پنل", "", true);

        Button saveRelay = ui.button(cloud, "ذخیرهٔ اتصال سرور", UiKit.ROLE_SECONDARY, () -> {
            String url = relayUrl.getText().toString().trim(), token = relayToken.getText().toString().trim();
            while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
            try {
                java.net.URL parsed = new java.net.URL(url);
                if (!RelayClient.supportsProtocol(parsed) || parsed.getUserInfo() != null || parsed.getHost().isEmpty()
                        || !parsed.getPath().isEmpty() || parsed.getQuery() != null || parsed.getRef() != null)
                    throw new IllegalArgumentException();
                if ((!token.isEmpty() && !token.matches("[A-Fa-f0-9]{64}"))
                        || (token.isEmpty() && settings.getString("relayToken", "").isEmpty()))
                    throw new IllegalArgumentException();
            } catch (Exception e) { toast("آدرس HTTP یا HTTPS و کلید ۶۴ نویسه‌ای معتبر وارد کنید"); return; }
            SharedPreferences.Editor edit = settings.edit().putString("relayUrl", url);
            if (!token.isEmpty() || !url.equals(settings.getString("relayUrl", ""))) edit.remove("cameraName").putInt("relayAck", 0);
            if (!token.isEmpty()) edit.putString("relayToken", token.toUpperCase(Locale.ROOT));
            edit.apply();
            relayToken.setText("");
            toast("اتصال سرور ذخیره شد");
        });
        relayUrl.setEnabled(!MonitorService.monitoring);
        relayToken.setEnabled(!MonitorService.monitoring);
        saveRelay.setEnabled(!MonitorService.monitoring);
        monitoringLockedViews.add(relayUrl);
        monitoringLockedViews.add(relayToken);
        monitoringLockedViews.add(saveRelay);

        ui.divider(cloud);

        Switch relayEnabled = toggle(cloud, "اتصال خودکار به سرور هنگام پایش", "relayEnabled", false, true);
        relayEnabled.setOnCheckedChangeListener((b, on) -> {
            if (on && (settings.getString("relayUrl", "").isEmpty() || settings.getString("relayToken", "").isEmpty())) {
                relayEnabled.setChecked(false);
                toast("ابتدا آدرس و کلید را ذخیره کنید");
                return;
            }
            settings.edit().putBoolean("relayEnabled", on).apply();
        });

        Switch allowRemote = toggle(cloud, "اجازهٔ تغییر حساسیت و ادامهٔ ضبط از سرور", "relayAllowSettings", false, false);
        allowRemote.setOnCheckedChangeListener((b, on) -> {
            synchronized (RelayClient.SETTINGS_LOCK) {
                settings.edit().putBoolean("relayAllowSettings", on)
                        .putLong("relayConsentEpoch", settings.getLong("relayConsentEpoch", 0) + 1).apply();
            }
        });

        relayStatusView = ui.text(cloud, getSharedPreferences("state", MODE_PRIVATE).getString("relayStatus", "اتصال سرور متوقف است"), 13, true, ui.accent);
    }

    private void alertsSmsTab() {
        LinearLayout c = ui.card(content, "هشدار فوری پیامکی و آژیر");
        ui.text(c, "به محض تشخیص حرکت، آژیر دستگاه یا پیامک هشدار به شماره‌های زیر ارسال می‌شود.", 13, false, ui.muted);

        toggle(c, "پخش آژیر هنگام تشخیص حرکت", "siren", false, false);
        Switch enabled = toggle(c, "ارسال پیامک به محض تشخیص حرکت", "sms", false, false);
        enabled.setOnCheckedChangeListener((b, on) -> {
            if (on) {
                try {
                    if (SmsAlerts.numbers(settings.getString("numbers", "")).isEmpty())
                        throw new IllegalArgumentException("ابتدا حداقل یک شماره را ذخیره کنید");
                } catch (IllegalArgumentException e) {
                    enabled.setChecked(false);
                    toast(e.getMessage());
                    return;
                }
                if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                    enabled.setChecked(false);
                    requestingPermissions = true;
                    requestPermissions(new String[]{Manifest.permission.SEND_SMS}, 20);
                    return;
                }
            }
            settings.edit().putBoolean("sms", on).apply();
        });

        ui.divider(c);
        ui.text(c, "شماره‌های دریافت‌کننده (هر شماره در یک سطر)", 13, true, ui.ink);
        EditText numbers = ui.input(c, "09123456789\n+989123456789", settings.getString("numbers", ""), false);
        numbers.setMinLines(3);
        numbers.setGravity(Gravity.TOP | Gravity.LEFT);
        numbers.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);

        ui.button(c, "ذخیرهٔ فهرست شماره‌ها", UiKit.ROLE_PRIMARY, () -> {
            try {
                List<String> list = SmsAlerts.numbers(numbers.getText().toString());
                settings.edit().putString("numbers", TextUtils.join("\n", list)).apply();
                numbers.setText(TextUtils.join("\n", list));
                if (list.isEmpty()) {
                    enabled.setChecked(false);
                    settings.edit().putBoolean("sms", false).apply();
                }
                toast("شماره‌ها با موفقیت ذخیره شد");
            } catch (IllegalArgumentException e) { toast(e.getMessage()); }
        });

        ui.divider(c);
        inlineDurationInput(c, "حداقل فاصلهٔ بین دو پیامک (دقیقه)", "smsMinutes", 1, 5, false);
        smsStatus = ui.text(c, getSharedPreferences("state", MODE_PRIVATE).getString("smsStatus", "هنوز هشداری ارسال نشده است"), 13, true, ui.accent);
    }

    private void alertsLocalStreamTab() {
        LinearLayout live = ui.card(content, "پخش زندهٔ مستقیم (HTTPS محلی)");
        ui.text(live, "در همان شبکهٔ Wi-Fi با باز کردن آدرس HTTPS و ورود با نام کاربری و رمز زیر، تصویر زنده را بدون واسطه ببینید. تا زمان اتصال بیننده، هیچ فریمی ارسال نمی‌شود.", 13, false, ui.muted);

        Switch streamToggle = toggle(live, "فعال‌سازی سرور پخش زنده هنگام پایش", "streamEnabled", false, true);
        streamToggle.setOnCheckedChangeListener((b, on) -> {
            if (on && (settings.getString("streamUser", "").isEmpty() || settings.getString("streamHash", "").isEmpty())) {
                streamToggle.setChecked(false);
                toast("ابتدا نام کاربری و رمز عبور پخش زنده را در فرم زیر ذخیره کنید");
                return;
            }
            settings.edit().putBoolean("streamEnabled", on).apply();
        });

        ui.divider(live);
        ui.text(live, "نام کاربری پخش زنده", 13, true, ui.ink);
        EditText userField = ui.input(live, "مثلاً admin", settings.getString("streamUser", ""), false);

        ui.text(live, "رمز عبور جدید (حداقل ۶ کاراکتر)", 13, true, ui.ink);
        EditText passField = ui.input(live, "رمز عبور برای ورود به استریم", "", true);

        ui.text(live, "پورت سرور HTTPS (پیش‌فرض 8443)", 13, true, ui.ink);
        EditText portField = ui.input(live, "8443", String.valueOf(settings.getInt("streamPort", 8443)), false);
        portField.setInputType(InputType.TYPE_CLASS_NUMBER);

        userField.setEnabled(!MonitorService.monitoring);
        passField.setEnabled(!MonitorService.monitoring);
        portField.setEnabled(!MonitorService.monitoring);
        monitoringLockedViews.add(userField);
        monitoringLockedViews.add(passField);
        monitoringLockedViews.add(portField);

        Button saveStream = ui.button(live, "ذخیرهٔ تنظیمات امنیتی استریم", UiKit.ROLE_PRIMARY, () -> {
            String u = userField.getText().toString().trim();
            String p = passField.getText().toString();
            String portStr = portField.getText().toString().trim();
            if (!u.matches("[A-Za-z0-9._-]{1,64}")) {
                toast("نام کاربری باید با حروف انگلیسی، اعداد یا . _ - و حداکثر ۶۴ کاراکتر باشد");
                return;
            }
            int port;
            try {
                port = Integer.parseInt(portStr);
                if (port < 1024 || port > 65535) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                toast("پورت باید عددی بین 1024 تا 65535 باشد");
                return;
            }
            SharedPreferences.Editor ed = settings.edit().putString("streamUser", u).putInt("streamPort", port);
            if (!p.isEmpty()) {
                if (p.length() < 6) { toast("رمز عبور باید حداقل ۶ کاراکتر باشد"); return; }
                try {
                    String salt = StreamAuth.salt();
                    String hash = StreamAuth.hash(p, salt);
                    ed.putString("streamSalt", salt).putString("streamHash", hash);
                } catch (Exception e) {
                    toast("خطا در رمزنگاری: " + e.getMessage());
                    return;
                }
            } else if (settings.getString("streamHash", "").isEmpty()) {
                toast("برای اولین بار حتماً رمز عبور را وارد کنید");
                return;
            }
            ed.apply();
            passField.setText("");
            toast("تنظیمات امنیتی پخش زنده ذخیره شد");
        });
        saveStream.setEnabled(!MonitorService.monitoring);
        monitoringLockedViews.add(saveStream);

        ui.divider(live);
        slider(live, "نرخ فریم پخش زنده (fps)", "streamFps", 1, 10, 3, false);
        slider(live, "حداکثر ضلع تصویر زنده (px)", "streamEdge", 320, 1280, 960, false);
        slider(live, "کیفیت فشرده‌سازی JPEG", "streamQuality", 30, 90, 70, false);

        SharedPreferences state = getSharedPreferences("state", MODE_PRIVATE);
        streamStatusView = ui.text(live, state.getString("streamStatus", "پخش زنده غیرفعال است"), 13, true, ui.accent);

        streamUrlsView = ui.text(live, "", 12, false, ui.ink);
        streamUrlsView.setTextDirection(View.TEXT_DIRECTION_LTR);
        streamUrlsView.setTextIsSelectable(true);

        fingerprintView = ui.text(live, "اثر انگشت گواهی SHA-256:\n" + state.getString("tlsFingerprint", "پس از شروع پایش ساخته می‌شود"), 11, false, ui.muted);
        fingerprintView.setTextIsSelectable(true);
        fingerprintView.setTextDirection(View.TEXT_DIRECTION_LTR);
    }

    private void preferences() {
        ui.kicker(content, "پیکربندی دستگاه");
        ui.text(content, "تنظیمات دوربین و ضبط", 20, true, ui.ink);
        if (MonitorService.monitoring) {
            ui.statusBanner(content, "برای تغییر تنظیمات دوربین و ضبط، ابتدا پایش را متوقف کنید.", ui.danger, ui.dangerSoft);
        }

        LinearLayout camera = ui.card(content, "دوربین و ضبط ویدیو");
        Switch front = toggle(camera, "استفاده از دوربین جلو", "front", false, true);
        front.setOnCheckedChangeListener((b, on) -> {
            settings.edit().putBoolean("front", on).remove("left").remove("top").remove("right").remove("bottom").apply();
            if (MonitorService.active && !MonitorService.monitoring) {
                startService(new Intent(this, MonitorService.class).setAction(MonitorService.STOP));
                handler.postDelayed(this::ensurePreviewService, 400);
            }
        });
        Switch wide = toggle(camera, "تصویر عریض ۱۶:۹ (خاموش: ۴:۳)", "wideCamera", true, true);
        wide.setOnCheckedChangeListener((b, on) -> settings.edit().putBoolean("wideCamera", on)
                .remove("left").remove("top").remove("right").remove("bottom").apply());
        toggle(camera, "ضبط صدا همراه ویدیو", "audio", true, true);
        toggle(camera, "شروع ضبط با تشخیص چهره", "faces", true, true);
        toggle(camera, "حالت آزمایشی (بدون ذخیرهٔ فیلم و پیامک)", "diagnostic", false, true);
        ui.divider(camera);
        slider(camera, "نرخ فریم ویدیوی ضبط‌شده (حداکثر)", "fps", 5, 30, 15, true);
        inlineDurationInput(camera, "ادامهٔ ضبط پس از آخرین حرکت (ثانیه)", "tailSeconds", 1, 10, true);
        inlineDurationInput(camera, "حداکثر طول هر کلیپ (ثانیه)", "maxClipSeconds", 5, 60, true);

        LinearLayout detection = ui.card(content, "حساسیت تشخیص حرکت");
        ui.text(detection, "برای محیط بزرگ، مقدار کمتری انتخاب کنید؛ هر واحد برابر ۰٫۱٪ سطح تصویر است.", 12, false, ui.muted);
        slider(detection, "آستانهٔ حرکت (کمتر = حساس‌تر)", "thresholdTenths", 1, 200, settings.getInt("threshold", 8) * 10, false);
        slider(detection, "تعداد بررسی تصویر در ثانیه", "analysisFps", 1, 10, 5, true);

        LinearLayout disk = ui.card(content, "مدیریت فضای ذخیره‌سازی");
        toggle(disk, "حذف خودکار قدیمی‌ترین ویدیوها در کمبود فضا", "cleanup", true, false);
        slider(disk, "حداقل فضای آزاد مورد نیاز (مگابایت)", "reserveMb", 200, 10240, 1024, false);
        addStorageMeter(disk);

        LinearLayout appearance = ui.card(content, "ظاهر و پخش‌کننده");
        Switch theme = toggle(appearance, "حالت تاریک (Obsidian)", "dark", true, false);
        theme.setOnCheckedChangeListener((b, on) -> {
            settings.edit().putBoolean("dark", on).apply();
            recreate();
        });
        ui.button(appearance, "بازنشانی پخش‌کنندهٔ پیش‌فرض ویدیو", UiKit.ROLE_SECONDARY, () -> {
            settings.edit().remove("player").apply();
            toast("در پخش بعدی، پخش‌کننده دوباره پرسیده می‌شود");
        });
    }

    private Switch toggle(LinearLayout parent, String text, String key, boolean fallback, boolean lock) {
        Switch s = new Switch(this);
        s.setText(text);
        s.setTextColor(ui.ink);
        s.setTextSize(14);
        s.setPadding(0, ui.dp(9), 0, ui.dp(9));
        s.setChecked(settings.getBoolean(key, fallback));
        s.setEnabled(!lock || !MonitorService.monitoring);
        if (lock) monitoringLockedViews.add(s);
        s.setOnCheckedChangeListener((b, on) -> settings.edit().putBoolean(key, on).apply());
        parent.addView(s, new LinearLayout.LayoutParams(-1, -2));
        return s;
    }

    private void slider(LinearLayout parent, String title, String key, int min, int max, int fallback, boolean lock) {
        LinearLayout row = ui.row();
        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(13);
        titleView.setTextColor(ui.ink);
        row.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        int current = Math.max(min, Math.min(max, settings.getInt(key, fallback)));
        TextView valueView = new TextView(this);
        valueView.setText(String.valueOf(current));
        valueView.setTextSize(13);
        valueView.setTextColor(ui.accent);
        valueView.setTypeface(null, Typeface.BOLD);
        row.addView(valueView, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = ui.dp(6);
        parent.addView(row, rlp);

        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(current - min);
        bar.setProgressTintList(ColorStateList.valueOf(ui.accent));
        bar.setThumbTintList(ColorStateList.valueOf(ui.accent));
        bar.setEnabled(!lock || !MonitorService.monitoring);
        if (lock) monitoringLockedViews.add(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                valueView.setText(String.valueOf(p + min));
                if (user) settings.edit().putInt(key, p + min).apply();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.bottomMargin = ui.dp(8);
        parent.addView(bar, blp);
    }

    private void inlineDurationInput(LinearLayout parent, String title, String key, int min, int fallback, boolean lock) {
        ui.text(parent, title + " (حداقل " + min + ")", 13, true, ui.ink);
        LinearLayout row = ui.row();
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.bottomMargin = ui.dp(8);
        parent.addView(row, rlp);

        EditText value = new EditText(this);
        value.setTextColor(ui.ink);
        value.setHintTextColor(ui.muted);
        value.setHint(String.valueOf(fallback));
        value.setText(String.valueOf(settings.getInt(key, fallback)));
        value.setTextSize(14);
        value.setTextDirection(View.TEXT_DIRECTION_LTR);
        value.setInputType(InputType.TYPE_CLASS_NUMBER);
        value.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        value.setBackground(ui.roundedBg(ui.surfaceAlt, ui.border, 10));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0, ui.dp(44), 1f);
        vlp.setMarginEnd(ui.dp(8));
        row.addView(value, vlp);

        Button save = ui.compactButton(row, "ذخیره", UiKit.ROLE_SECONDARY, () -> {
            String raw = value.getText().toString().trim();
            StringBuilder digits = new StringBuilder();
            for (int i = 0; i < raw.length(); i++) {
                int digit = Character.digit(raw.charAt(i), 10);
                if (digit < 0) { toast("زمان باید یک عدد صحیح باشد"); return; }
                digits.append((char) ('0' + digit));
            }
            try {
                long number = Long.parseLong(digits.toString());
                if (number < min || number > Integer.MAX_VALUE) throw new NumberFormatException();
                settings.edit().putInt(key, (int) number).apply();
                value.setText(String.valueOf(number));
                toast("زمان ذخیره شد");
            } catch (NumberFormatException e) {
                toast("عدد باید حداقل " + min + " باشد");
            }
        });
        save.setLayoutParams(new LinearLayout.LayoutParams(-2, ui.dp(44)));

        if (lock) {
            value.setEnabled(!MonitorService.monitoring);
            save.setEnabled(!MonitorService.monitoring);
            monitoringLockedViews.add(value);
            monitoringLockedViews.add(save);
        }
    }

    private void ensurePreviewService() {
        if (MonitorService.active) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            ContextCompat.startForegroundService(this, new Intent(this, MonitorService.class).setAction(MonitorService.PREVIEW));
        } catch (Exception ignored) {}
    }

    private void requestStart() {
        if (MonitorService.monitoring) return;
        List<String> required = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            required.add(Manifest.permission.CAMERA);
        if (settings.getBoolean("audio", true) && !settings.getBoolean("diagnostic", false)
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            required.add(Manifest.permission.RECORD_AUDIO);
        if (!required.isEmpty()) {
            requestingPermissions = true;
            requestPermissions(required.toArray(new String[0]), 10);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !settings.getBoolean("askedNotification", false)) {
            settings.edit().putBoolean("askedNotification", true).apply();
            requestingPermissions = true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 11);
            return;
        }
        try {
            ContextCompat.startForegroundService(this, new Intent(this, MonitorService.class).setAction("START_MONITOR"));
            if (start != null) start.setEnabled(false);
        } catch (Exception e) {
            toast("شروع ممکن نشد: " + e.getMessage());
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        requestingPermissions = false;
        if (code == 10) {
            if (grants.length == 0) return;
            for (int result : grants) {
                if (result != PackageManager.PERMISSION_GRANTED) {
                    toast("مجوز دوربین و میکروفن برای شروع پایش لازم است.");
                    return;
                }
            }
            requestStart();
        } else if (code == 11) {
            requestStart();
        } else if (code == 12) {
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) ensurePreviewService();
        } else if (code == 20) {
            boolean ok = grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED;
            settings.edit().putBoolean("sms", ok).apply();
            if (!ok) toast("مجوز پیامک داده نشد؛ هشدار خاموش ماند");
            if (page == 3) showPage(3);
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        boolean needsPreview = (page == 0 || page == 2);
        MonitorService.previewRequested = needsPreview;
        if (needsPreview) {
            ensurePreviewService();
            handler.postDelayed(() -> { if (resumed && (page == 0 || page == 2)) ensurePreviewService(); }, 750);
        }
        handler.post(refresh);
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(refresh);
        MonitorService.previewRequested = false;
        MonitorService.preview = null;
        if (!requestingPermissions && MonitorService.active && !MonitorService.monitoring) {
            startService(new Intent(this, MonitorService.class).setAction(MonitorService.STOP_PREVIEW));
        }
        super.onPause();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        com.google.zxing.integration.android.IntentResult scan = com.google.zxing.integration.android.IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (scan == null || scan.getContents() == null || MonitorService.monitoring) return;
        try {
            if (scan.getContents().length() > 4096) throw new IllegalArgumentException();
            org.json.JSONObject json = new org.json.JSONObject(scan.getContents());
            String base = json.getString("url").trim();
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            java.net.URL url = new java.net.URL(base);
            String token = json.getString("token").trim();
            if (!RelayClient.supportsProtocol(url) || url.getUserInfo() != null || url.getHost().isEmpty()
                    || !url.getPath().isEmpty() || url.getQuery() != null || url.getRef() != null || !token.matches("[A-Fa-f0-9]{64}"))
                throw new IllegalArgumentException();
            final String server = base;
            new AlertDialog.Builder(this).setTitle("اتصال به سرور")
                    .setMessage("آدرس سرور را بررسی کنید:\n" + server)
                    .setNegativeButton("انصراف", null)
                    .setPositiveButton("ذخیرهٔ اتصال", (dialog, which) -> {
                        if (MonitorService.monitoring) return;
                        settings.edit().putString("relayUrl", server).putString("relayToken", token.toUpperCase(Locale.ROOT))
                                .remove("cameraName").putInt("relayAck", 0).putBoolean("relayEnabled", true)
                                .putBoolean("relayAllowSettings", false).apply();
                        showPage(page);
                        toast("اتصال ذخیره شد؛ نام دوربین پس از اتصال از سرور دریافت می‌شود");
                    }).show();
        } catch (Exception e) { toast("QR اتصال معتبر نیست؛ آدرس سرور باید HTTP یا HTTPS باشد"); }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("page", page);
        state.putInt("alertTab", alertTab);
        super.onSaveInstanceState(state);
    }
}
