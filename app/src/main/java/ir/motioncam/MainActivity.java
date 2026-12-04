package ir.motioncam;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.*;
import android.text.InputType;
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
    private LinearLayout content, root, navBar;
    private TextView status, storage, smsStatus, streamStatusView, streamUrlsView, fingerprintView, relayStatusView;
    private TextView cameraTitle, relayNameView;
    private Button start, stop, previewBtn;
    private RegionView region;
    private int page, ink, muted, surface, background, accent, danger;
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
            if (status != null) status.setText(state.getString("status", "پایش متوقف است"));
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
            if (storage != null) storage.setText(storageText());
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
        build();
    }

    private void build() {
        dark = settings.getBoolean("dark", true);
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        ink = Color.parseColor(dark ? "#E7EEF8" : "#172C42");
        muted = Color.parseColor(dark ? "#A7B6CB" : "#526780");
        surface = Color.parseColor(dark ? "#182638" : "#FFFFFF");
        background = Color.parseColor(dark ? "#0C1523" : "#EEF3F9");
        accent = Color.parseColor(dark ? "#42DFC0" : "#007E72");
        danger = Color.parseColor(dark ? "#FF6B6B" : "#D63031");

        root = column();
        root.setBackgroundColor(background);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        setContentView(root);

        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(surface);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets b = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(b.left, b.top, b.right, b.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        LinearLayout heading = column();
        heading.setPadding(dp(22), dp(12), dp(22), dp(8));
        root.addView(heading);
        label(heading, "دوربین حرکت", 26).setTypeface(null, Typeface.BOLD);
        String version = "";
        try { version = " • نسخهٔ " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException ignored) {}
        label(heading, "پایش هوشمند، پخش زندهٔ درخواستی و هشدار فوری" + version, 12).setTextColor(muted);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = column();
        content.setPadding(dp(18), dp(8), dp(18), dp(20));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        navBar = new LinearLayout(this);
        navBar.setPadding(dp(8), dp(6), dp(8), dp(6));
        navBar.setBackgroundColor(surface);
        root.addView(navBar);

        String[] tabs = {"خانه", "ویدیوها", "محدوده", "هشدار و زنده", "تنظیمات"};
        for (int i = 0; i < tabs.length; i++) {
            final int index = i;
            Button b = new Button(this);
            b.setText(tabs[i]);
            b.setTextSize(12);
            b.setAllCaps(false);
            b.setPadding(0, 0, 0, 0);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setStateListAnimator(null);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1);
            lp.setMargins(dp(3), 0, dp(3), 0);
            navBar.addView(b, lp);
            b.setOnClickListener(v -> showPage(index));
        }
        showPage(page);
    }

    private void showPage(int target) {
        page = target;
        status = null; storage = null; smsStatus = null; streamStatusView = null; streamUrlsView = null; fingerprintView = null; relayStatusView = null; cameraTitle = null; relayNameView = null;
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
            Button b = (Button) navBar.getChildAt(i);
            boolean selected = (i == page);
            GradientDrawable tabBg = new GradientDrawable();
            tabBg.setCornerRadius(dp(14));
            tabBg.setColor(selected ? (dark ? 0x2642DFC0 : 0x22007E72) : Color.TRANSPARENT);
            b.setBackground(tabBg);
            b.setTextColor(selected ? accent : muted);
            b.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        }

        switch (page) {
            case 0: home(); break;
            case 1: videos(); break;
            case 2: regionPage(); break;
            case 3: alerts(); break;
            default: preferences();
        }
    }

    private void home() {
        String displayName = settings.getString("cameraName", "").trim();
        LinearLayout hero = card(displayName.isEmpty() ? "مرکز پایش و پیش‌نمایش" : displayName);
        cameraTitle = (TextView) hero.getChildAt(0);
        styledButton(hero, "پنل سرور و دوربین‌های من", 1, () -> startActivity(new android.content.Intent(this, PanelActivity.class)));
        status = label(hero, getSharedPreferences("state", MODE_PRIVATE).getString("status", "پایش متوقف است"), 19);
        status.setTextColor(accent);
        status.setTypeface(null, Typeface.BOLD);

        label(hero, "تصویر زندهٔ دوربین و محدودهٔ پایش", 14).setTextColor(muted);

        region = new RegionView(this, settings);
        region.setEditable(false);
        LinearLayout.LayoutParams rParams = new LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT);
        rParams.topMargin = dp(6);
        rParams.bottomMargin = dp(10);
        hero.addView(region, rParams);

        previewBtn = styledButton(hero, "نمایش تصویر دوربین (پیش‌نمایش)", 0, () -> {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                requestingPermissions = true; requestPermissions(new String[]{Manifest.permission.CAMERA}, 12);
            } else {
                ensurePreviewService();
            }
        });
        if (MonitorService.active) previewBtn.setVisibility(View.GONE);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actParams = new LinearLayout.LayoutParams(-1, -2);
        actParams.topMargin = dp(8);
        hero.addView(actions, actParams);

        start = rowButton(actions, "شروع پایش", 1, this::requestStart);
        stop = rowButton(actions, "توقف و ذخیره", 2, () -> {
            restartPreviewAfterStop = MonitorService.monitoring;
            startService(new Intent(this, MonitorService.class).setAction(MonitorService.STOP));
        });
        start.setEnabled(!MonitorService.monitoring);
        start.setAlpha(MonitorService.monitoring ? 0.45f : 1f);
        stop.setEnabled(MonitorService.active);
        stop.setAlpha(MonitorService.active ? 1f : 0.45f);

        label(hero, "برای تعیین محدودهٔ تشخیص، تب «محدوده» را باز کنید.", 13).setTextColor(muted);
        durationInput(hero, "فرصت خروج قبل از شروع پایش (ثانیه)", "armSeconds", 0, 15, true);
        label(hero, "در زمان فرصت خروج، ضبط و پیامک شروع نمی‌شوند.", 13).setTextColor(muted);

        LinearLayout summary = card("تنظیمات فعال");
        String streamInfo = settings.getBoolean("streamEnabled", false)
                ? "پخش زنده: روشن (پورت " + settings.getInt("streamPort", 8443) + ")"
                : "پخش زنده: خاموش";
        label(summary, (settings.getBoolean("front", false) ? "دوربین جلو" : "دوربین عقب")
                + " • " + settings.getInt("fps", 15) + " فریم در ثانیه\n"
                + (settings.getBoolean("audio", true) ? "ضبط صدا روشن" : "ضبط صدا خاموش")
                + " • ادامهٔ ضبط: " + settings.getInt("tailSeconds", 10) + " ثانیه\n"
                + "فرصت خروج: " + settings.getInt("armSeconds", 15) + " ثانیه • " + streamInfo, 15);
        if (settings.getBoolean("diagnostic", false)) {
            label(summary, "حالت آزمایش فعال است؛ فیلم و پیامک تولید نمی‌شود.", 14).setTextColor(danger);
        }
        storage = label(card("فضای ذخیره‌سازی"), storageText(), 15);
    }

    private String storageText() {
        File dir = ClipStore.directory(this);
        File volume = dir.exists() ? dir : dir.getParentFile();
        if (volume == null) return "فضای ذخیره‌سازی در دسترس نیست";
        return String.format(Locale.getDefault(),
                "آزاد: %.2f از %.2f گیگابایت\nحداقل فضای آزاد: %d مگابایت • حذف قدیمی‌ها: %s",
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
        label(content, "آرشیو ویدیوها", 24).setTypeface(null, Typeface.BOLD);
        label(content, files.length + " کلیپ ذخیره‌شده", 14).setTextColor(muted);
        if (files.length == 0) {
            label(card("هنوز ویدیویی ندارید"), "پس از شروع پایش و تشخیص حرکت، کلیپ‌ها به همراه مدت زمان و حجم اینجا نمایش داده می‌شوند.", 15);
            return;
        }
        for (File f : files) {
            LinearLayout c = card(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(f.lastModified())));
            String durationText = ClipMetadata.format(ClipMetadata.duration(f));
            String sizeText = String.format(Locale.getDefault(), "%.1f مگابایت", f.length() / 1048576.0);
            TextView meta = label(c, "مدت زمان: " + durationText + "  •  حجم: " + sizeText, 14);
            meta.setTextColor(accent);
            meta.setTypeface(null, Typeface.BOLD);

            LinearLayout row = new LinearLayout(this);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.topMargin = dp(6);
            c.addView(row, rp);

            rowButton(row, "پخش", 1, () -> openClip(f, false));
            rowButton(row, "اشتراک", 0, () -> openClip(f, true));
            rowButton(row, "حذف", 2, () -> new AlertDialog.Builder(this)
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
        label(content, "محدودهٔ تشخیص حرکت", 24).setTypeface(null, Typeface.BOLD);
        label(content, "روی تصویر بکشید تا کادر سبز مشخص شود. فقط حرکت و چهره‌های داخل این کادر باعث شروع ضبط و ارسال پیامک می‌شوند.", 15);
        region = new RegionView(this, settings);
        region.setEditable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(8);
        content.addView(region, lp);
        styledButton(content, "انتخاب تمام صفحه", 0, () -> region.reset());
        if (!MonitorService.active) {
            styledButton(content, "فعال‌سازی پیش‌نمایش دوربین", 1, () -> {
                if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    requestingPermissions = true; requestPermissions(new String[]{Manifest.permission.CAMERA}, 12);
                } else {
                    ensurePreviewService();
                }
            });
        }
    }

    private void alerts() {
        LinearLayout c = card("هشدار فوری پیامکی");
        label(c, "به محض تشخیص حرکت (قبل از اتمام ضبط)، پیامک هشدار به همراه آدرس IP پابلیک و پورت پخش زنده به شماره‌های زیر ارسال می‌شود.", 14).setTextColor(muted);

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
                    requestingPermissions = true; requestPermissions(new String[]{Manifest.permission.SEND_SMS}, 20);
                    return;
                }
            }
            settings.edit().putBoolean("sms", on).apply();
        });

        label(c, "شماره‌های دریافت‌کننده (هر شماره در یک سطر)", 14);
        EditText numbers = styledInput(c, "09123456789\n+989123456789", settings.getString("numbers", ""), false);
        numbers.setMinLines(3);
        numbers.setGravity(Gravity.TOP | Gravity.LEFT);
        numbers.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);

        styledButton(c, "ذخیرهٔ فهرست شماره‌ها", 1, () -> {
            try {
                List<String> list = SmsAlerts.numbers(numbers.getText().toString());
                settings.edit().putString("numbers", android.text.TextUtils.join("\n", list)).apply();
                numbers.setText(android.text.TextUtils.join("\n", list));
                if (list.isEmpty()) {
                    enabled.setChecked(false);
                    settings.edit().putBoolean("sms", false).apply();
                }
                toast("شماره‌ها با موفقیت ذخیره شد");
            } catch (IllegalArgumentException e) { toast(e.getMessage()); }
        });

        durationInput(c, "حداقل فاصلهٔ بین دو پیامک (دقیقه)", "smsMinutes", 1, 5, false);
        smsStatus = label(c, getSharedPreferences("state", MODE_PRIVATE).getString("smsStatus", "هنوز هشداری ارسال نشده است"), 14);
        smsStatus.setTextColor(accent);

        LinearLayout cloud = card("اتصال به سرور دوربین‌ها");
        label(cloud, "در پنل سرور یک دوربین بسازید و آدرس HTTP یا HTTPS سرور و کلید اختصاصی آن را اینجا وارد کنید. در HTTP کلید و تصویر رمزگذاری نمی‌شوند. تصویر فقط هنگام تماشای مالک ارسال می‌شود.", 14).setTextColor(muted);
        relayNameView = label(cloud, "نام دوربین فقط در پنل سرور تعیین می‌شود: " + settings.getString("cameraName", "هنوز متصل نشده"), 14);
        Button scanRelay = styledButton(cloud, "اسکن QR کد اتصال", 1, () -> {
            if (MonitorService.monitoring) return;
            new com.google.zxing.integration.android.IntentIntegrator(this)
                    .setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)
                    .setPrompt("QR اتصال دوربین را از پنل سرور اسکن کنید")
                    .setBeepEnabled(false).setOrientationLocked(false).initiateScan();
        });
        scanRelay.setEnabled(!MonitorService.monitoring);
        monitoringLockedViews.add(scanRelay);
        label(cloud, "آدرس HTTP یا HTTPS سرور", 14);
        EditText relayUrl = styledInput(cloud, "https://example.com", settings.getString("relayUrl", ""), false);
        label(cloud, "کلید اختصاصی دوربین (برای حفظ کلید فعلی خالی بگذارید)", 14);
        EditText relayToken = styledInput(cloud, "کلید دریافتی از پنل", "", true);
        Button saveRelay = styledButton(cloud, "ذخیرهٔ اتصال سرور", 1, () -> {
            String url = relayUrl.getText().toString().trim(), token = relayToken.getText().toString().trim();
            while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
            try {
                java.net.URL parsed = new java.net.URL(url);
                if (!RelayClient.supportsProtocol(parsed) || parsed.getUserInfo() != null || parsed.getHost().isEmpty() || !parsed.getPath().isEmpty() || parsed.getQuery() != null || parsed.getRef() != null) throw new IllegalArgumentException();
                if ((!token.isEmpty() && !token.matches("[A-Fa-f0-9]{64}")) || (token.isEmpty() && settings.getString("relayToken", "").isEmpty())) throw new IllegalArgumentException();
            } catch (Exception e) { toast("آدرس HTTP یا HTTPS و کلید ۶۴ نویسه‌ای معتبر وارد کنید"); return; }
            SharedPreferences.Editor edit = settings.edit().putString("relayUrl", url);
            if (!token.isEmpty() || !url.equals(settings.getString("relayUrl", ""))) edit.remove("cameraName").putInt("relayAck", 0);
            if (!token.isEmpty()) edit.putString("relayToken", token.toUpperCase(Locale.ROOT));
            edit.apply(); relayToken.setText(""); toast("اتصال سرور ذخیره شد");
        });
        relayUrl.setEnabled(!MonitorService.monitoring); relayToken.setEnabled(!MonitorService.monitoring); saveRelay.setEnabled(!MonitorService.monitoring);
        monitoringLockedViews.add(relayUrl); monitoringLockedViews.add(relayToken); monitoringLockedViews.add(saveRelay);
        Switch relayEnabled = toggle(cloud, "اتصال به سرور هنگام پایش", "relayEnabled", false, true);
        relayEnabled.setOnCheckedChangeListener((b, on) -> {
            if (on && (settings.getString("relayUrl", "").isEmpty() || settings.getString("relayToken", "").isEmpty())) { relayEnabled.setChecked(false); toast("ابتدا آدرس و کلید را ذخیره کنید"); return; }
            settings.edit().putBoolean("relayEnabled", on).apply();
        });
        Switch allowRemote = toggle(cloud, "اجازهٔ تغییر حساسیت و زمان ادامهٔ ضبط از سرور", "relayAllowSettings", false, false);
        allowRemote.setOnCheckedChangeListener((b, on) -> { synchronized (RelayClient.SETTINGS_LOCK) { settings.edit().putBoolean("relayAllowSettings", on).putLong("relayConsentEpoch", settings.getLong("relayConsentEpoch", 0) + 1).apply(); } });
        relayStatusView = label(cloud, getSharedPreferences("state", MODE_PRIVATE).getString("relayStatus", "اتصال سرور متوقف است"), 14);
        relayStatusView.setTextColor(accent);

        // بخش پخش زنده (Live Stream)
        LinearLayout live = card("پخش زندهٔ درخواستی (بدون مصرف اینترنت اضافی)");
        label(live, "هر زمان که بخواهید (حتی بدون وجود حرکت)، می‌توانید با وارد کردن آدرس IP و پورت در مرورگر و زدن نام کاربری و رمز، تصویر زنده را ببینید. تا زمانی که کسی متصل نشود و دکمهٔ پخش را نزند، هیچ فریمی ارسال نمی‌شود.", 14).setTextColor(muted);
        label(live, "ابتدا پایش را شروع کنید و آدرس شبکهٔ محلی را روی دستگاهی در همان Wi-Fi با https باز کنید. گواهی محلی هشدار اعتماد دارد؛ اثر انگشت را با مقدار زیر تطبیق دهید. آدرس عمومی تنها در صورت امکان اتصال ورودی و تنظیم انتقال پورت یا VPN از اینترنت باز می‌شود؛ اینترنت سیم‌کارت یا CGNAT ممکن است این امکان را ندهد. پخش زنده فقط تصویر دارد.", 13).setTextColor(muted);

        Switch streamToggle = toggle(live, "فعال‌سازی سرور پخش زنده هنگام پایش", "streamEnabled", false, true);
        streamToggle.setOnCheckedChangeListener((b, on) -> {
            if (on && (settings.getString("streamUser", "").isEmpty() || settings.getString("streamHash", "").isEmpty())) {
                streamToggle.setChecked(false);
                toast("ابتدا نام کاربری و رمز عبور پخش زنده را در فرم زیر ذخیره کنید");
                return;
            }
            settings.edit().putBoolean("streamEnabled", on).apply();
        });

        label(live, "نام کاربری پخش زنده:", 14);
        EditText userField = styledInput(live, "مثلاً admin", settings.getString("streamUser", ""), false);

        label(live, "رمز عبور جدید (حداقل ۶ کاراکتر):", 14);
        EditText passField = styledInput(live, "رمز عبور برای ورود به استریم", "", true);

        label(live, "پورت سرور HTTPS (پیش‌فرض 8443):", 14);
        EditText portField = styledInput(live, "8443", String.valueOf(settings.getInt("streamPort", 8443)), false);
        portField.setInputType(InputType.TYPE_CLASS_NUMBER);
        userField.setEnabled(!MonitorService.monitoring);
        passField.setEnabled(!MonitorService.monitoring);
        portField.setEnabled(!MonitorService.monitoring);

        Button saveStream = styledButton(live, "ذخیرهٔ نام کاربری، رمز و پورت", 1, () -> {
            String u = userField.getText().toString().trim();
            String p = passField.getText().toString();
            String portStr = portField.getText().toString().trim();
            if (!u.matches("[A-Za-z0-9._-]{1,64}")) { toast("نام کاربری باید با حروف انگلیسی، اعداد یا . _ - و حداکثر ۶۴ کاراکتر باشد"); return; }
            int port = 8443;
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

        slider(live, "نرخ فریم پخش زنده (فریم بر ثانیه)", "streamFps", 1, 10, 3, false);
        slider(live, "حداکثر ضلع تصویر زنده (پیکسل)", "streamEdge", 320, 1280, 960, false);
        slider(live, "کیفیت تصویر زنده", "streamQuality", 30, 90, 70, false);
        label(live, "افزایش اندازه، کیفیت یا تعداد فریم به اینترنت و پردازش بیشتری نیاز دارد؛ اندازهٔ نهایی از تصویر دریافتی دوربین بزرگ‌تر نمی‌شود.", 13).setTextColor(muted);

        SharedPreferences state = getSharedPreferences("state", MODE_PRIVATE);
        streamStatusView = label(live, state.getString("streamStatus", "پخش زنده غیرفعال است"), 14);
        streamStatusView.setTextColor(accent);

        streamUrlsView = label(live, "", 14);
        streamUrlsView.setTextDirection(View.TEXT_DIRECTION_LTR);
        streamUrlsView.setTextIsSelectable(true);
        fingerprintView = label(live, "اثر انگشت گواهی SHA-256:\n" + state.getString("tlsFingerprint", "پس از شروع پایش ساخته می‌شود"), 12);
        fingerprintView.setTextIsSelectable(true);
        fingerprintView.setTextDirection(View.TEXT_DIRECTION_LTR);
    }

    private void preferences() {
        label(content, "تنظیمات", 24).setTypeface(null, Typeface.BOLD);
        if (MonitorService.monitoring) {
            label(content, "برای تغییر تنظیمات دوربین و ضبط، ابتدا پایش را متوقف کنید.", 14).setTextColor(danger);
        }
        Switch theme = toggle(card("ظاهر برنامه"), "حالت تاریک", "dark", true, false);
        theme.setOnCheckedChangeListener((b, on) -> { settings.edit().putBoolean("dark", on).apply(); recreate(); });

        LinearLayout camera = card("دوربین و ضبط");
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
        label(camera, "برای پوشش بیشتر حسگر، نسبت ۴:۳ را هم امتحان کنید؛ اندازهٔ واقعی به دوربین دستگاه بستگی دارد.", 13).setTextColor(muted);
        toggle(camera, "ضبط صدا همراه ویدیو", "audio", true, true);
        toggle(camera, "شروع ضبط با تشخیص چهره", "faces", true, true);
        toggle(camera, "حالت آزمایشی (بدون ذخیرهٔ فیلم و پیامک)", "diagnostic", false, true);
        slider(camera, "نرخ فریم ویدیوی ضبط‌شده (حداکثر)", "fps", 5, 30, 15, true);
        durationInput(camera, "ادامهٔ ضبط پس از آخرین حرکت (ثانیه)", "tailSeconds", 1, 10, true);
        durationInput(camera, "حداکثر طول هر کلیپ (ثانیه)", "maxClipSeconds", 5, 60, true);

        LinearLayout detection = card("حساسیت تشخیص حرکت");
        label(detection, "برای محیط بزرگ، مقدار کمتری انتخاب کنید؛ هر واحد برابر ۰٫۱٪ تصویر است.", 13).setTextColor(muted);
        slider(detection, "آستانهٔ حرکت (کمتر = حساس‌تر، واحد ۰٫۱٪)", "thresholdTenths", 1, 200, settings.getInt("threshold", 8) * 10, false);
        slider(detection, "تعداد بررسی تصویر در ثانیه", "analysisFps", 1, 10, 5, true);

        LinearLayout disk = card("مدیریت فضای ذخیره‌سازی");
        toggle(disk, "حذف خودکار قدیمی‌ترین ویدیوها در کمبود فضا", "cleanup", true, false);
        slider(disk, "حداقل فضای آزاد مورد نیاز (مگابایت)", "reserveMb", 200, 10240, 1024, false);
        storage = label(disk, storageText(), 14);

        styledButton(card("پخش‌کنندهٔ پیش‌فرض"), "بازنشانی پخش‌کنندهٔ ویدیو", 0, () -> {
            settings.edit().remove("player").apply();
            toast("در پخش بعدی، پخش‌کننده دوباره پرسیده می‌شود");
        });
    }

    private EditText styledInput(LinearLayout parent, String hint, String value, boolean password) {
        EditText e = new EditText(this);
        e.setTextColor(ink);
        e.setHintTextColor(muted);
        e.setHint(hint);
        e.setText(value);
        e.setTextDirection(View.TEXT_DIRECTION_LTR);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(dark ? 0xFF0F1B2B : 0xFFF1F5F9);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), dark ? 0xFF2D425A : 0xFFCBD5E1);
        e.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        parent.addView(e, lp);
        return e;
    }

    private Switch toggle(LinearLayout parent, String text, String key, boolean fallback, boolean lock) {
        Switch s = new Switch(this);
        s.setText(text);
        s.setTextColor(ink);
        s.setTextSize(15);
        s.setPadding(0, dp(10), 0, dp(10));
        s.setChecked(settings.getBoolean(key, fallback));
        s.setEnabled(!lock || !MonitorService.monitoring);
        if (lock) monitoringLockedViews.add(s);
        s.setOnCheckedChangeListener((b, on) -> settings.edit().putBoolean(key, on).apply());
        parent.addView(s);
        return s;
    }

    private void slider(LinearLayout parent, String title, String key, int min, int max, int fallback, boolean lock) {
        TextView text = label(parent, "", 14);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        int current = Math.max(min, Math.min(max, settings.getInt(key, fallback)));
        bar.setProgress(current - min);
        text.setText(title + ": " + current);
        bar.setProgressTintList(ColorStateList.valueOf(accent));
        bar.setThumbTintList(ColorStateList.valueOf(accent));
        bar.setEnabled(!lock || !MonitorService.monitoring);
        if (lock) monitoringLockedViews.add(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                text.setText(title + ": " + (p + min));
                if (user) settings.edit().putInt(key, p + min).apply();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        parent.addView(bar);
    }

    private void durationInput(LinearLayout parent, String title, String key, int min, int fallback, boolean lock) {
        label(parent, title + " (حداقل " + min + ")", 14);
        EditText value = styledInput(parent, "عدد را وارد کنید", String.valueOf(settings.getInt(key, fallback)), false);
        value.setInputType(InputType.TYPE_CLASS_NUMBER);
        Button save = styledButton(parent, "ذخیرهٔ زمان", 0, () -> {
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
                toast("عدد باید حداقل " + min + " و حداکثر " + Integer.MAX_VALUE + " باشد");
            }
        });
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
            requestingPermissions = true; requestPermissions(required.toArray(new String[0]), 10);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !settings.getBoolean("askedNotification", false)) {
            settings.edit().putBoolean("askedNotification", true).apply();
            requestingPermissions = true; requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 11);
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

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout card(String title) {
        LinearLayout c = column();
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(surface);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), dark ? 0xFF24374E : 0xFFDCE5F0);
        c.setBackground(bg);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(14);
        content.addView(c, p);
        label(c, title, 18).setTypeface(null, Typeface.BOLD);
        return c;
    }

    private TextView label(LinearLayout p, String text, int size) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(ink);
        v.setPadding(0, dp(4), 0, dp(6));
        v.setLineSpacing(dp(3), 1);
        p.addView(v);
        return v;
    }

    // role: 0 = secondary, 1 = primary (accent), 2 = danger (red)
    private Button styledButton(LinearLayout p, String text, int role, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(null, Typeface.BOLD);
        b.setStateListAnimator(null);

        int bgColor, textColor, strokeColor;
        if (role == 1) {
            bgColor = accent;
            textColor = dark ? Color.parseColor("#081B26") : Color.WHITE;
            strokeColor = accent;
        } else if (role == 2) {
            bgColor = dark ? 0x33FF6B6B : 0x1AD63031;
            textColor = danger;
            strokeColor = danger;
        } else {
            bgColor = dark ? 0xFF24384E : 0xFFE2EDF8;
            textColor = ink;
            strokeColor = dark ? 0xFF344E6B : 0xFFC5D7EA;
        }

        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(14));
        shape.setColor(bgColor);
        shape.setStroke(dp(1), strokeColor);

        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null);
        b.setBackground(ripple);
        b.setTextColor(textColor);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        b.setOnClickListener(v -> action.run());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(4);
        p.addView(b, lp);
        return b;
    }

    private Button rowButton(LinearLayout p, String text, int role, Runnable action) {
        Button b = styledButton(p, text, role, action);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        b.setLayoutParams(lp);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(6), 0, dp(6), 0);
        return b;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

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
                    || !url.getPath().isEmpty() || url.getQuery() != null || url.getRef() != null || !token.matches("[A-Fa-f0-9]{64}")) throw new IllegalArgumentException();
            final String server = base;
            new AlertDialog.Builder(this).setTitle("اتصال به سرور")
                    .setMessage("آدرس سرور را بررسی کنید:\n" + server)
                    .setNegativeButton("انصراف", null).setPositiveButton("ذخیرهٔ اتصال", (dialog, which) -> {
                        if (MonitorService.monitoring) return;
                        settings.edit().putString("relayUrl", server).putString("relayToken", token.toUpperCase(Locale.ROOT))
                                .remove("cameraName").putInt("relayAck", 0).putBoolean("relayEnabled", true)
                                .putBoolean("relayAllowSettings", false).apply();
                        showPage(page); toast("اتصال ذخیره شد؛ نام دوربین پس از اتصال از سرور دریافت می‌شود");
                    }).show();
        } catch (Exception e) { toast("QR اتصال معتبر نیست؛ آدرس سرور باید HTTP یا HTTPS باشد"); }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("page", page);
        super.onSaveInstanceState(state);
    }
}
