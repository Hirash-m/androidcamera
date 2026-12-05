package ir.motioncam;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.*;
import android.text.InputType;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import java.io.*;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static ir.motioncam.PanelApi.fields;

public class PanelActivity extends Activity {
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private UiKit ui;
    private PanelApi api;
    private LinearLayout page;
    private TextView status;
    private JSONObject user, camera;
    private int generation;
    private String view = "", voicePath;
    private boolean busy;
    private MediaRecorder recorder;
    private File recording, clip;
    private VideoView video;
    private String alertCamera;

    private interface Result<T> { void accept(T result) throws Exception; }
    private interface Form { void save(String[] values); }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        boolean dark = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("dark", true);
        ui = new UiKit(this, dark);
        alertCamera = getIntent().getStringExtra("alertCamera");
        api = ViewerAlerts.session;
        user = ViewerAlerts.profile;
        if (api != null && user != null) dashboard();
        else login();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        alertCamera = intent.getStringExtra("alertCamera");
        if (user != null) dashboard();
    }

    private void toggleAlerts() {
        if (ViewerAlerts.session == api) {
            ViewerAlerts.end(this);
            dashboard();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 52);
            return;
        }
        ViewerAlerts.start(this, api, user);
        dashboard();
    }

    private void screen(String name, String title, boolean showBack, Runnable onRefresh) {
        generation++;
        busy = false;
        handler.removeCallbacksAndMessages(null);
        view = name;
        clearMedia();

        LinearLayout root = ui.column();
        ui.styleWindow(this, root);
        setContentView(root);

        LinearLayout topBar = ui.row();
        topBar.setBackgroundColor(ui.surface);
        topBar.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        root.addView(topBar, new LinearLayout.LayoutParams(-1, -2));

        if (showBack) {
            Button back = ui.compactButton(topBar, "بازگشت", UiKit.ROLE_GHOST, this::onBackPressed);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, ui.dp(36));
            blp.setMarginEnd(ui.dp(10));
            back.setLayoutParams(blp);
        }

        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(17);
        heading.setTextColor(ui.ink);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));

        if (onRefresh != null) {
            Button refreshBtn = ui.compactButton(topBar, "تازه‌سازی", UiKit.ROLE_SECONDARY, () -> {
                if (!busy) onRefresh.run();
            });
            refreshBtn.setLayoutParams(new LinearLayout.LayoutParams(-2, ui.dp(36)));
        }

        View sep = new View(this);
        sep.setBackgroundColor(ui.border);
        root.addView(sep, new LinearLayout.LayoutParams(-1, Math.max(1, ui.dp(1))));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        page = ui.column();
        page.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(28));
        scroll.addView(page);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        status = new TextView(this);
        status.setTextSize(13);
        status.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.bottomMargin = ui.dp(12);
        page.addView(status, slp);
    }

    private void setStatus(String message, boolean error) {
        if (status == null) return;
        if (message == null || message.isEmpty()) {
            status.setText("");
            status.setVisibility(View.GONE);
            return;
        }
        status.setText(message);
        status.setTextColor(error ? ui.danger : ui.accent);
        status.setBackground(ui.roundedBg(error ? ui.dangerSoft : ui.accentSoft, error ? ui.danger : ui.accent, 10));
        status.setVisibility(View.VISIBLE);
    }

    private Button action(LinearLayout parent, String title, int role, Runnable task) {
        return ui.button(parent, title, role, () -> { if (!busy) task.run(); });
    }

    private Button rowAction(LinearLayout rowParent, String title, int role, Runnable task) {
        return ui.rowButton(rowParent, title, role, () -> { if (!busy) task.run(); });
    }

    private void form(String title, String[] names, String[] initial, int[] types, Form save) {
        LinearLayout body = ui.column();
        body.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        body.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4));
        EditText[] boxes = new EditText[names.length];
        for (int i = 0; i < names.length; i++) {
            ui.text(body, names[i], 13, true, ui.ink);
            EditText box = ui.input(body, names[i], initial[i], (types[i] & InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0);
            box.setSingleLine();
            box.setInputType(types[i]);
            boxes[i] = box;
        }
        new AlertDialog.Builder(this).setTitle(title).setView(body)
                .setNegativeButton("انصراف", null)
                .setPositiveButton("ثبت", (dialog, which) -> {
                    String[] values = new String[names.length];
                    for (int i = 0; i < names.length; i++) values[i] = boxes[i].getText().toString();
                    save.save(values);
                }).show();
    }

    private void confirm(String title, Runnable task) {
        new AlertDialog.Builder(this).setMessage(title)
                .setNegativeButton("انصراف", null)
                .setPositiveButton("تأیید", (dialog, which) -> task.run()).show();
    }

    private <T> void run(Callable<T> work, Result<T> result) {
        if (busy) return;
        busy = true;
        int current = generation;
        setStatus("در حال ارتباط با سرور…", false);
        network.execute(() -> {
            try {
                T value = work.call();
                runOnUiThread(() -> {
                    if (generation != current) return;
                    busy = false;
                    setStatus("", false);
                    try { result.accept(value); }
                    catch (Exception error) { setStatus(error.getLocalizedMessage(), true); }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (current != generation) return;
                    busy = false;
                    if (error instanceof PanelApi.Failure && ((PanelApi.Failure) error).status == 401 && user != null) {
                        login();
                        setStatus("نشست پایان یافت؛ دوباره وارد شوید.", true);
                    } else {
                        String msg = error instanceof PanelApi.Failure && ((PanelApi.Failure) error).status == 401
                                ? "نام کاربری یا رمز اشتباه است."
                                : error.getLocalizedMessage();
                        setStatus(msg, true);
                    }
                });
            }
        });
    }

    private void login() {
        if (api != null && api == ViewerAlerts.session) ViewerAlerts.end(this);
        user = null;
        api = null;
        screen("login", "پنل مرکزی دوربین حرکت", false, null);

        ui.kicker(page, "مرکز فرماندهی از راه دور");
        ui.text(page, "ورود به پنل پایش", 22, true, ui.ink);
        ui.text(page, "برای مشاهدهٔ زندهٔ دوربین‌ها، آرشیو ویدیوها و مدیریت هشدارها به سرور خود متصل شوید.", 13, false, ui.muted);

        LinearLayout card = ui.card(page, null);
        String fallback = getSharedPreferences("settings", 0).getString("relayUrl", "");
        String savedServer = getPreferences(0).getString("server", fallback);

        ui.text(card, "آدرس سرور (HTTP یا HTTPS)", 13, true, ui.ink);
        EditText url = ui.input(card, "https://your-server.example.com", savedServer, false);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        ui.text(card, "نام کاربری", 13, true, ui.ink);
        EditText name = ui.input(card, "admin", "", false);

        ui.text(card, "رمز عبور", 13, true, ui.ink);
        EditText password = ui.input(card, "••••••••", "", true);

        action(card, "ورود به سامانه", UiKit.ROLE_PRIMARY, () -> {
            final PanelApi client;
            try { client = new PanelApi(url.getText().toString()); }
            catch (Exception error) { setStatus("آدرس اصلی سرور معتبر نیست.", true); return; }
            String account = name.getText().toString().trim();
            String secret = password.getText().toString();
            if (account.isEmpty() || secret.isEmpty()) {
                setStatus("نام کاربری و رمز را وارد کنید.", true);
                return;
            }
            Runnable submit = () -> run(() -> {
                client.token();
                client.json("/api/login", fields("username", account, "password", secret));
                client.token();
                return new JSONObject(client.json("/api/me", null));
            }, profile -> {
                api = client;
                user = profile;
                password.setText("");
                getPreferences(0).edit().putString("server", client.origin).apply();
                dashboard();
            });
            if (client.origin.startsWith("http:")) {
                confirm("اتصال HTTP رمزگذاری نشده است. ورود به " + client.origin + "؟", submit);
            } else {
                submit.run();
            }
        });

        ui.divider(card);
        action(card, "بررسی سرور / راه‌اندازی اولیهٔ سوپر ادمین", UiKit.ROLE_SECONDARY, () -> {
            final PanelApi client;
            try { client = new PanelApi(url.getText().toString()); }
            catch (Exception error) { setStatus("ابتدا آدرس معتبر سرور را وارد کنید.", true); return; }
            run(client::csrfInfo, info -> {
                if (!info.optBoolean("needsAdminSetup", false)) {
                    setStatus("سرور آماده است و مدیر سامانه قبلاً ثبت شده است؛ با حساب کاربری وارد شوید.", false);
                    return;
                }
                form("ساخت حساب سوپر ادمین اولیه",
                        new String[]{"نام کاربری مدیر (حداقل ۳ کاراکتر)", "رمز عبور قوی (حداقل ۸ کاراکتر)"},
                        new String[]{"admin", ""},
                        new int[]{InputType.TYPE_CLASS_TEXT, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD},
                        values -> run(() -> {
                            client.token();
                            client.json("/api/setup/admin", fields("username", values[0].trim(), "password", values[1]));
                            client.token();
                            return new JSONObject(client.json("/api/me", null));
                        }, profile -> {
                            api = client;
                            user = profile;
                            getPreferences(0).edit().putString("server", client.origin).apply();
                            dashboard();
                        }));
            });
        });
    }

    private void post(String route, JSONObject payload, Runnable done) {
        PanelApi client = api;
        run(() -> client.json(route, payload), ignored -> done.run());
    }

    private void dashboard() {
        screen("home", "پنل " + user.optString("username"), false, this::dashboard);

        run(() -> {
            JSONArray cams = new JSONArray(api.json("/api/cameras", null));
            JSONArray evs = new JSONArray();
            try { evs = new JSONArray(api.json("/api/events?limit=20", null)); } catch (Exception ignored) {}
            return new JSONArray[]{cams, evs};
        }, bundle -> {
            JSONArray items = bundle[0];
            JSONArray recentEvents = bundle[1];

            int onlineCount = 0;
            for (int i = 0; i < items.length(); i++) {
                if (items.getJSONObject(i).optBoolean("online")) onlineCount++;
            }

            ui.metricStrip(page,
                    new String[]{"کل دوربین‌ها", "آنلاین", "رویدادها"},
                    new String[]{String.valueOf(items.length()), String.valueOf(onlineCount), String.valueOf(recentEvents.length())});

            // Background alerts banner card
            boolean alertsOn = ViewerAlerts.session == api;
            LinearLayout alertCard = ui.card(page, null);
            LinearLayout alertRow = ui.row();
            alertCard.addView(alertRow, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout alertCol = ui.column();
            ui.text(alertCol, alertsOn ? "هشدار پس‌زمینه فعال است" : "هشدار حرکت در پس‌زمینه", 14, true, alertsOn ? ui.success : ui.ink);
            ui.text(alertCol, alertsOn ? "در صورت تشخیص حرکت روی دوربین‌ها اعلان فوری دریافت می‌کنید." : "برای دریافت اعلان لحظه‌ای هنگام بسته بودن برنامه فعال کنید.", 12, false, ui.muted);
            alertRow.addView(alertCol, new LinearLayout.LayoutParams(0, -2, 1f));
            Button alertToggle = ui.compactButton(alertRow, alertsOn ? "توقف" : "فعال‌سازی",
                    alertsOn ? UiKit.ROLE_DANGER : UiKit.ROLE_PRIMARY, this::toggleAlerts);
            alertToggle.setLayoutParams(new LinearLayout.LayoutParams(-2, ui.dp(38)));

            // Quick action toolbar
            LinearLayout quickRow = ui.row();
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(-1, -2);
            qlp.bottomMargin = ui.dp(12);
            page.addView(quickRow, qlp);

            rowAction(quickRow, "+ افزودن دوربین", UiKit.ROLE_PRIMARY, () -> form("دوربین جدید",
                    new String[]{"نام دوربین"}, new String[]{""}, new int[]{InputType.TYPE_CLASS_TEXT},
                    values -> pair("/api/cameras", fields("name", values[0], "serverUrl", api.origin))));
            rowAction(quickRow, "رویدادها", UiKit.ROLE_SECONDARY, this::events);
            rowAction(quickRow, user.optBoolean("admin") ? "مدیریت سرور" : "حساب من", UiKit.ROLE_SECONDARY, this::account);

            if (items.length() == 0) {
                LinearLayout empty = ui.card(page, "هنوز دوربینی ثبت نشده است");
                ui.text(empty, "روی «+ افزودن دوربین» بزنید و QR کد ساخته‌شده را در گوشی دوربین اسکن کنید.", 13, false, ui.muted);
            } else {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.getJSONObject(i);
                    if (item.optString("id").equals(alertCamera)) {
                        alertCamera = null;
                        detail(item);
                        return;
                    }
                    renderCameraCard(item);
                }
            }
            if (alertCamera != null) {
                alertCamera = null;
                setStatus("این دوربین دیگر در حساب شما نیست.", true);
            }
        });
    }

    private void renderCameraCard(JSONObject item) {
        boolean online = item.optBoolean("online");
        boolean hasMotion = !item.isNull("motion") && !item.optString("motion", "").isEmpty();
        int clips = item.optInt("clipCount", 0);

        LinearLayout card = ui.card(page, null);
        LinearLayout top = ui.row();
        card.addView(top, new LinearLayout.LayoutParams(-1, -2));

        TextView nameTv = new TextView(this);
        nameTv.setText(item.optString("name"));
        nameTv.setTextSize(16);
        nameTv.setTextColor(ui.ink);
        nameTv.setTypeface(null, Typeface.BOLD);
        top.addView(nameTv, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView stateTv = new TextView(this);
        stateTv.setText(online ? "● آنلاین" : "○ آفلاین");
        stateTv.setTextSize(12);
        stateTv.setTypeface(null, Typeface.BOLD);
        stateTv.setTextColor(online ? ui.success : ui.muted);
        top.addView(stateTv, new LinearLayout.LayoutParams(-2, -2));

        String meta = (clips > 0 ? clips + " کلیپ در آرشیو" : "بدون کلیپ")
                + "  •  " + (item.optBoolean("allowRemote") ? "تنظیم از راه دور فعال" : "تنظیم محلی");
        ui.text(card, meta, 12, false, ui.muted);

        if (hasMotion) {
            ui.statusBanner(card, "تشخیص حرکت جدید ثبت شده است", ui.warning, ui.surfaceAlt);
        }

        LinearLayout btns = ui.row();
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = ui.dp(4);
        card.addView(btns, blp);

        rowAction(btns, "تماشای زنده", UiKit.ROLE_PRIMARY, () -> { camera = item; live(); });
        rowAction(btns, "آرشیو", UiKit.ROLE_SECONDARY, () -> { camera = item; archive(); });
        rowAction(btns, "مدیریت", UiKit.ROLE_GHOST, () -> detail(item));
    }

    private void events() {
        screen("events", "گزارش رویدادها و هشدارها", true, this::events);
        run(() -> new JSONArray(api.json("/api/events?limit=50", null)), items -> {
            if (items.length() > 0) {
                action(page, "پاک‌سازی همهٔ رویدادها", UiKit.ROLE_DANGER, () ->
                        confirm("تمام رویدادهای ثبت‌شده پاک شوند؟", () -> post("/api/events/clear", fields(), this::events)));
            }
            if (items.length() == 0) {
                LinearLayout empty = ui.card(page, "رویدادی ثبت نشده است");
                ui.text(empty, "اتصال دوربین‌ها، تشخیص حرکت، ذخیرهٔ کلیپ‌ها و ارسال پیام صوتی اینجا ثبت می‌شوند.", 13, false, ui.muted);
                return;
            }
            for (int i = 0; i < items.length(); i++) {
                JSONObject ev = items.getJSONObject(i);
                String type = ev.optString("type", "");
                String typeLabel = eventTypeLabel(type);
                int accentColor = "motion".equals(type) ? ui.warning
                        : ("online".equals(type) || "clip".equals(type) ? ui.success : ui.accent);

                LinearLayout card = ui.card(page, null);
                LinearLayout top = ui.row();
                card.addView(top, new LinearLayout.LayoutParams(-1, -2));

                TextView kind = new TextView(this);
                kind.setText(typeLabel + " • " + ev.optString("cameraName", "دوربین"));
                kind.setTextSize(14);
                kind.setTypeface(null, Typeface.BOLD);
                kind.setTextColor(accentColor);
                top.addView(kind, new LinearLayout.LayoutParams(0, -2, 1f));

                String detail = ev.optString("detail", "");
                if (!detail.isEmpty()) ui.text(card, detail, 13, false, ui.ink);

                String at = ev.optString("at", "");
                if (!at.isEmpty()) ui.text(card, at.replace('T', ' ').replace("Z", " UTC"), 11, false, ui.muted);
            }
        });
    }

    private String eventTypeLabel(String type) {
        switch (type) {
            case "motion": return "تشخیص حرکت";
            case "online": return "اتصال دوربین";
            case "clip": return "ثبت کلیپ جدید";
            case "voice": return "پیام صوتی";
            case "settings": return "تغییر تنظیمات";
            case "paired": return "ثبت دوربین";
            default: return "رویداد سیستم";
        }
    }

    private void pair(String path, JSONObject payload) {
        run(() -> new JSONObject(api.json(path, payload)), data -> {
            String config = fields("url", data.getString("serverUrl"), "name", data.getString("name"), "token", data.getString("token")).toString();
            dashboard();
            BitMatrix matrix = new MultiFormatWriter().encode(config, BarcodeFormat.QR_CODE, 480, 480);
            int[] pixels = new int[480 * 480];
            for (int r = 0; r < 480; r++) {
                for (int c = 0; c < 480; c++) pixels[r * 480 + c] = matrix.get(c, r) ? Color.BLACK : Color.WHITE;
            }
            ImageView qr = new ImageView(this);
            qr.setImageBitmap(Bitmap.createBitmap(pixels, 480, 480, Bitmap.Config.ARGB_8888));
            qr.setAdjustViewBounds(true);
            qr.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
            new AlertDialog.Builder(this).setTitle("در گوشی دوربین اسکن کنید")
                    .setView(qr)
                    .setPositiveButton("بستن", null)
                    .setNeutralButton("کپی تنظیمات", (dialog, which) ->
                            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("MotionCam", config)))
                    .show();
        });
    }

    private String path() { return "/api/cameras/" + Uri.encode(camera.optString("id")); }

    private void detail(JSONObject item) {
        camera = item;
        screen("detail", item.optString("name"), true, null);
        String route = path();
        boolean online = item.optBoolean("online");

        ui.statusBanner(page, online ? "دوربین آنلاین و آمادهٔ دریافت فرمان است" : "آخرین وضعیت: آفلاین",
                online ? ui.success : ui.muted, online ? ui.accentSoft : ui.surfaceAlt);

        LinearLayout primaryCard = ui.card(page, "پایش و پخش");
        LinearLayout topRow = ui.row();
        primaryCard.addView(topRow, new LinearLayout.LayoutParams(-1, -2));
        rowAction(topRow, "تصویر زنده", UiKit.ROLE_PRIMARY, this::live);
        rowAction(topRow, "آرشیو فیلم‌ها", UiKit.ROLE_SECONDARY, this::archive);
        action(primaryCard, "ضبط و ارسال پیام صوتی به دوربین", UiKit.ROLE_SECONDARY, () -> voice(route + "/voice"));

        LinearLayout alertCard = ui.card(page, "هشدار و کنترل از راه دور");
        SharedPreferences preferences = getSharedPreferences("viewer-alerts", 0);
        String muteKey = ViewerAlerts.key(api, user) + "mute:" + item.optString("id");
        Switch alerts = new Switch(this);
        alerts.setText("دریافت اعلان حرکت این دوربین");
        alerts.setTextColor(ui.ink);
        alerts.setTextSize(14);
        alerts.setPadding(0, ui.dp(6), 0, ui.dp(10));
        alerts.setChecked(!preferences.getBoolean(muteKey, false));
        alertCard.addView(alerts);
        alerts.setOnCheckedChangeListener((button, checked) -> preferences.edit().putBoolean(muteKey, !checked).apply());

        Button remoteBtn = action(alertCard, "تنظیم حساسیت تشخیص حرکت", UiKit.ROLE_SECONDARY, () -> form("تنظیم دوربین",
                new String[]{"آستانه (۱ تا ۲۰۰)", "ادامهٔ ضبط به ثانیه"},
                new String[]{item.optString("threshold"), item.optString("tailSeconds")},
                new int[]{InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_NUMBER},
                values -> {
                    try {
                        int threshold = Integer.parseInt(values[0]);
                        int tail = Integer.parseInt(values[1]);
                        post(route + "/settings", fields("threshold", threshold, "tailSeconds", tail), this::dashboard);
                    } catch (NumberFormatException error) { setStatus("عدد معتبر وارد کنید.", true); }
                }));
        boolean canRemote = online && item.optBoolean("allowRemote");
        remoteBtn.setEnabled(canRemote);
        remoteBtn.setAlpha(canRemote ? 1f : 0.45f);

        LinearLayout manageCard = ui.card(page, "مدیریت و امنیت دوربین");
        action(manageCard, "تغییر نام دوربین", UiKit.ROLE_SECONDARY, () -> form("نام دوربین",
                new String[]{"نام جدید"}, new String[]{item.optString("name")}, new int[]{InputType.TYPE_CLASS_TEXT},
                values -> post(route + "/rename", fields("name", values[0]), this::dashboard)));
        action(manageCard, "صدور کلید اتصال جدید (QR)", UiKit.ROLE_SECONDARY, () ->
                confirm("کلید فعلی دوربین از کار می‌افتد. ادامه می‌دهید؟", () -> pair(route + "/rotate", fields("serverUrl", api.origin))));
        action(manageCard, "حذف دوربین", UiKit.ROLE_DANGER, () ->
                confirm("دوربین «" + item.optString("name") + "» حذف شود؟", () -> post(route + "/delete", fields(), this::dashboard)));
    }

    private void live() {
        screen("live", "پخش زنده • " + camera.optString("name"), true, null);
        String route = path() + "/frame";

        FrameLayout frameBox = new FrameLayout(this);
        frameBox.setBackground(ui.roundedBg(Color.parseColor("#060A10"), ui.border, 14));
        frameBox.setClipToOutline(true);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, ui.dp(310));
        flp.bottomMargin = ui.dp(12);
        page.addView(frameBox, flp);

        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        frameBox.addView(image, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout controls = ui.row();
        page.addView(controls, new LinearLayout.LayoutParams(-1, -2));
        rowAction(controls, "چرخش ۹۰°", UiKit.ROLE_SECONDARY, () -> image.setRotation((image.getRotation() + 90) % 360));
        rowAction(controls, "بزرگ‌نمایی", UiKit.ROLE_SECONDARY, () ->
                image.setScaleType(image.getScaleType() == ImageView.ScaleType.CENTER_CROP
                        ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP));
        rowAction(controls, "پیام صوتی", UiKit.ROLE_PRIMARY, () -> voice(path() + "/voice"));

        int current = generation;
        PanelApi client = api;
        Runnable tick = new Runnable() {
            public void run() {
                if (current != generation) return;
                network.execute(() -> {
                    try {
                        byte[] bytes = client.exchange(route, null, 0, null, null);
                        Bitmap frame = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                        runOnUiThread(() -> {
                            if (current != generation) return;
                            if (frame != null) image.setImageBitmap(frame);
                            setStatus(frame == null ? "در انتظار دریافت فریم از دوربین…" : "", false);
                            handler.postDelayed(this, 400);
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> {
                            if (current == generation) {
                                setStatus(error.getLocalizedMessage(), true);
                                action(page, "تلاش دوباره برای اتصال", UiKit.ROLE_PRIMARY, PanelActivity.this::live);
                            }
                        });
                    }
                });
            }
        };
        tick.run();
    }

    private void archive() {
        screen("archive", "آرشیو • " + camera.optString("name"), true, this::archive);
        String route = path() + "/clips";
        run(() -> {
            try { return new JSONArray(api.json(route + "?meta=1", null)); }
            catch (Exception ignored) { return new JSONArray(api.json(route, null)); }
        }, items -> {
            if (items.length() == 0) {
                LinearLayout empty = ui.card(page, "فیلمی در آرشیو نیست");
                ui.text(empty, "پس از تشخیص حرکت، کلیپ‌های ارسال‌شده از دوربین اینجا نمایش داده می‌شوند.", 13, false, ui.muted);
                return;
            }
            for (int i = 0; i < items.length(); i++) {
                Object raw = items.get(i);
                final String name;
                String metaText = "فایل ویدیویی MP4";
                if (raw instanceof JSONObject) {
                    JSONObject obj = (JSONObject) raw;
                    name = obj.optString("name");
                    long size = obj.optLong("size", 0);
                    String createdAt = obj.optString("createdAt", "");
                    metaText = String.format(Locale.getDefault(), "%.2f مگابایت", size / 1048576.0)
                            + (createdAt.isEmpty() ? "" : "  •  " + createdAt.replace('T', ' ').replace("Z", ""));
                } else {
                    name = String.valueOf(raw);
                }
                String url = route + "/" + Uri.encode(name);
                LinearLayout card = ui.card(page, name);
                ui.text(card, metaText, 12, false, ui.muted);
                LinearLayout row = ui.row();
                card.addView(row, new LinearLayout.LayoutParams(-1, -2));
                rowAction(row, "پخش فیلم", UiKit.ROLE_PRIMARY, () -> play(url));
                rowAction(row, "حذف", UiKit.ROLE_DANGER, () ->
                        confirm("این فیلم از سرور حذف شود؟", () -> post(url + "/delete", fields(), this::archive)));
            }
        });
    }

    private void play(String route) {
        screen("play", "پخش فیلم از آرشیو", true, null);
        File target;
        try { target = File.createTempFile("panel-", ".mp4", getCacheDir()); }
        catch (IOException error) { setStatus(error.getMessage(), true); return; }
        clip = target;
        PanelApi client = api;
        run(() -> {
            try (OutputStream out = new FileOutputStream(target)) {
                client.exchange(route, null, 0, null, out);
            }
            return target;
        }, file -> {
            FrameLayout box = new FrameLayout(this);
            box.setBackground(ui.roundedBg(Color.parseColor("#060A10"), ui.border, 14));
            box.setClipToOutline(true);
            page.addView(box, new LinearLayout.LayoutParams(-1, ui.dp(320)));
            video = new VideoView(this);
            box.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            MediaController controls = new MediaController(this);
            video.setMediaController(controls);
            video.setVideoPath(file.getPath());
            video.start();
        });
    }

    private void voice(String route) {
        voicePath = route;
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 51);
            return;
        }
        try {
            recording = File.createTempFile("voice-", ".m4a", getCacheDir());
            recorder = new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioEncodingBitRate(32000);
            recorder.setOutputFile(recording.getPath());
            recorder.setMaxDuration(15000);
            recorder.prepare();
            recorder.start();
            AlertDialog dialog = new AlertDialog.Builder(this)
                    .setTitle("در حال ضبط پیام صوتی • حداکثر ۱۵ ثانیه")
                    .setNegativeButton("لغو", (d, w) -> clearMedia())
                    .setPositiveButton("ارسال به دوربین", (d, w) -> sendVoice(route))
                    .create();
            dialog.setOnCancelListener(d -> clearMedia());
            dialog.show();
            recorder.setOnInfoListener((r, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED && dialog.isShowing()) {
                    dialog.dismiss();
                    sendVoice(route);
                }
            });
        } catch (Exception error) {
            clearMedia();
            setStatus("ضبط صدا آغاز نشد.", true);
        }
    }

    private void sendVoice(String route) {
        if (recorder == null) return;
        try { recorder.stop(); }
        catch (RuntimeException error) { clearMedia(); setStatus("صدا ضبط نشد.", true); return; }
        recorder.release();
        recorder = null;
        File file = recording;
        recording = null;
        PanelApi client = api;
        run(() -> {
            try (InputStream in = new FileInputStream(file)) {
                return client.exchange(route, in, file.length(), "audio/mp4", null);
            } finally { file.delete(); }
        }, unused -> setStatus("پیام صوتی با موفقیت ارسال شد.", false));
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == 52 && user != null) {
            if (results.length > 0 && results[0] == 0) {
                ViewerAlerts.start(this, api, user);
                dashboard();
            } else {
                setStatus("برای دریافت هشدار، اعلان‌های برنامه را در تنظیمات گوشی فعال کنید.", true);
            }
        }
        if (code == 51 && results.length > 0 && results[0] == 0 && (view.equals("detail") || view.equals("live"))) {
            voice(voicePath);
        }
    }

    private void account() {
        screen("account", "حساب کاربری و سرور", true, null);

        LinearLayout profileCard = ui.card(page, user.optString("username"));
        ui.text(profileCard, user.optBoolean("admin") ? "نقش: سوپر ادمین سامانه" : "نقش: کاربر عادی", 13, true, ui.accent);
        ui.text(profileCard, "سرور متصل: " + api.origin, 12, false, ui.muted);
        action(profileCard, "تغییر رمز عبور من", UiKit.ROLE_SECONDARY, () -> form("تغییر رمز",
                new String[]{"رمز فعلی", "رمز جدید"}, new String[]{"", ""},
                new int[]{InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD},
                values -> post("/api/me/password", fields("currentPassword", values[0], "newPassword", values[1]),
                        () -> setStatus("رمز عبور تغییر کرد.", false))));

        if (user.optBoolean("admin")) {
            LinearLayout adminCard = ui.card(page, "مدیریت سامانه (سوپر ادمین)");
            TextView storageInfo = ui.text(adminCard, "در حال دریافت وضعیت فضای آرشیو…", 12, false, ui.muted);
            network.execute(() -> {
                try {
                    JSONObject st = new JSONObject(api.json("/api/storage", null));
                    double usedMb = st.optLong("usedBytes", 0) / 1048576.0;
                    long quotaMb = st.optLong("quotaMiB", 0);
                    int clips = st.optInt("clipCount", 0);
                    int currentGen = generation;
                    runOnUiThread(() -> {
                        if (currentGen != generation) return;
                        storageInfo.setText(String.format(Locale.getDefault(),
                                "مصرف آرشیو سرور: %.1f از %d مگابایت (%d کلیپ)", usedMb, quotaMb, clips));
                        storageInfo.setTextColor(ui.accent);
                    });
                } catch (Exception ignored) {}
            });

            action(adminCard, "مدیریت حساب‌های کاربری", UiKit.ROLE_PRIMARY, this::users);
            action(adminCard, "تنظیم ظرفیت آرشیو سرور", UiKit.ROLE_SECONDARY, () -> run(() -> api.json("/api/admin/quota", null), size ->
                    form("ظرفیت آرشیو", new String[]{"سقف ظرفیت (مگابایت)"}, new String[]{size},
                            new int[]{InputType.TYPE_CLASS_NUMBER}, values -> {
                                try {
                                    post("/api/admin/quota", fields("mib", Integer.parseInt(values[0])),
                                            () -> setStatus("ظرفیت آرشیو ذخیره شد.", false));
                                } catch (NumberFormatException error) { setStatus("عدد معتبر وارد کنید.", true); }
                            })));
            action(adminCard, "انتشار فایل نصب اندروید (APK)", UiKit.ROLE_SECONDARY, () ->
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 71));
        }

        LinearLayout logoutCard = ui.card(page, null);
        action(logoutCard, "خروج از حساب کاربری", UiKit.ROLE_DANGER, () -> post("/api/logout", fields(), this::login));
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != 71 || result != RESULT_OK || data == null || data.getData() == null || api == null) return;
        Uri uri = data.getData();
        PanelApi client = api;
        confirm("این فایل نصب برای دانلود عمومی منتشر شود؟", () -> run(() -> {
            try (android.content.res.AssetFileDescriptor descriptor = getContentResolver().openAssetFileDescriptor(uri, "r");
                 InputStream in = descriptor.createInputStream()) {
                return client.exchange("/api/admin/app-release", in, descriptor.getLength(), "application/vnd.android.package-archive", null);
            }
        }, unused -> setStatus("فایل نصب اندروید با موفقیت منتشر شد.", false)));
    }

    private void users() {
        screen("users", "مدیریت کاربران", true, this::users);
        action(page, "+ ساخت حساب کاربری جدید", UiKit.ROLE_PRIMARY, () -> form("کاربر جدید",
                new String[]{"نام کاربری", "رمز عبور"}, new String[]{"", ""},
                new int[]{InputType.TYPE_CLASS_TEXT, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD},
                values -> post("/api/admin/users", fields("username", values[0], "password", values[1]), this::users)));

        run(() -> new JSONArray(api.json("/api/admin/users", null)), items -> {
            for (int i = 0; i < items.length(); i++) {
                JSONObject member = items.getJSONObject(i);
                String name = member.optString("username");
                String route = "/api/admin/users/" + member.getLong("id");
                boolean disabled = member.optBoolean("disabled");
                boolean isAdmin = member.optBoolean("admin");

                LinearLayout card = ui.card(page, null);
                LinearLayout top = ui.row();
                card.addView(top, new LinearLayout.LayoutParams(-1, -2));

                TextView userTv = new TextView(this);
                userTv.setText(name);
                userTv.setTextSize(15);
                userTv.setTypeface(null, Typeface.BOLD);
                userTv.setTextColor(ui.ink);
                top.addView(userTv, new LinearLayout.LayoutParams(0, -2, 1f));

                TextView badge = new TextView(this);
                badge.setText(isAdmin ? "سوپر ادمین" : (disabled ? "مسدود" : "فعال"));
                badge.setTextSize(12);
                badge.setTypeface(null, Typeface.BOLD);
                badge.setTextColor(isAdmin ? ui.accent : (disabled ? ui.danger : ui.success));
                top.addView(badge, new LinearLayout.LayoutParams(-2, -2));

                ui.text(card, "دوربین‌ها: " + member.optInt("onlineCameras") + " آنلاین از " + member.optInt("cameras"), 12, false, ui.muted);

                if (!isAdmin) {
                    LinearLayout row = ui.row();
                    card.addView(row, new LinearLayout.LayoutParams(-1, -2));
                    rowAction(row, "تغییر رمز", UiKit.ROLE_SECONDARY, () -> form("تغییر رمز " + name,
                            new String[]{"رمز جدید"}, new String[]{""},
                            new int[]{InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD},
                            values -> post(route + "/password", fields("password", values[0]), this::users)));
                    rowAction(row, disabled ? "فعال‌سازی" : "مسدودسازی", UiKit.ROLE_SECONDARY, () ->
                            confirm("وضعیت حساب " + name + " تغییر کند؟", () -> post(route + "/status", fields("disabled", !disabled), this::users)));
                    rowAction(row, "حذف", UiKit.ROLE_DANGER, () ->
                            confirm("حساب " + name + " و دوربین‌هایش حذف شوند؟", () -> post(route + "/delete", fields(), this::users)));
                }
            }
        });
    }

    private void clearMedia() {
        if (video != null) { video.stopPlayback(); video = null; }
        if (clip != null) { clip.delete(); clip = null; }
        if (recorder != null) { recorder.release(); recorder = null; }
        if (recording != null) { recording.delete(); recording = null; }
    }

    @Override public void onBackPressed() {
        switch (view) {
            case "play": archive(); break;
            case "live":
            case "archive": detail(camera); break;
            case "users": account(); break;
            case "events":
            case "detail":
            case "account": dashboard(); break;
            default: super.onBackPressed();
        }
    }

    @Override protected void onStop() {
        if (view.equals("live") || view.equals("play")) detail(camera);
        if (recorder != null) clearMedia();
        super.onStop();
    }

    @Override protected void onDestroy() {
        generation++;
        handler.removeCallbacksAndMessages(null);
        clearMedia();
        network.shutdownNow();
        super.onDestroy();
    }
}
