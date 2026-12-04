package ir.motioncam;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.telephony.SmsManager;
import android.telephony.SubscriptionManager;
import androidx.core.content.ContextCompat;
import java.util.*;

final class SmsAlerts {
    private final Context context;
    private final SharedPreferences settings;
    private final String action;
    private long lastAttempt = -1;
    private boolean pendingAddress;
    private long pendingSince;
    private List<String> pendingRecipients = Collections.emptyList();
    private int request;
    private int sentCount, failedCount, recipientCount, batch;

    private final BroadcastReceiver result = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (i.getIntExtra("batch", -1) != batch) return;
            if (getResultCode() == Activity.RESULT_OK) sentCount++; else failedCount++;
            report();
        }
    };

    SmsAlerts(Context context) {
        this.context = context;
        settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        action = context.getPackageName() + ".SMS_SENT";
        ContextCompat.registerReceiver(context, result, new IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    static List<String> numbers(String raw) {
        Set<String> values = new LinkedHashSet<>();
        for (String part : raw.split("[,،;\\s]+")) {
            StringBuilder normalized = new StringBuilder();
            for (char c : part.toCharArray()) {
                int digit = Character.digit(c, 10);
                if (digit >= 0) normalized.append(digit); else normalized.append(c);
            }
            String n = normalized.toString();
            if (!n.isEmpty()) {
                if (!n.matches("\\+?[0-9]{7,15}")) throw new IllegalArgumentException("شماره نامعتبر: " + part);
                values.add(n);
            }
        }
        if (values.size() > 10) throw new IllegalArgumentException("حداکثر ۱۰ شماره مجاز است");
        return new ArrayList<>(values);
    }

    void onMotion() {
        onMotion("", false);
    }

    void onMotion(String publicUrl, boolean streamEnabled) {
        if (!settings.getBoolean("sms", false)) return;
        long now = SystemClock.elapsedRealtime();
        long cooldownMs = Math.max(1, settings.getInt("smsMinutes", 5)) * 60000L;
        if (lastAttempt >= 0 && now - lastAttempt < cooldownMs) return;
        long wallNow = System.currentTimeMillis();
        long lastWall = settings.getLong("lastSmsAttempt", 0);
        if (wallNow >= lastWall && wallNow - lastWall < cooldownMs) return;

        List<String> recipients;
        try { recipients = numbers(settings.getString("numbers", "")); }
        catch (IllegalArgumentException e) { status("خطای پیامک: " + e.getMessage()); return; }
        if (recipients.isEmpty()) { status("شماره‌ای برای هشدار ثبت نشده است"); return; }

        String timeStr = android.text.format.DateFormat.format("MM/dd HH:mm", new Date()).toString();
        String body = "هشدار دوربین: حرکت شناسایی شد (" + timeStr + ")";
        if (streamEnabled) {
            if (publicUrl != null && !publicUrl.isEmpty()) {
                body += "\nپخش زنده:\n" + publicUrl;
                pendingAddress = false;
            } else {
                int port = settings.getInt("streamPort", 8443);
                body += "\nپخش زنده (پورت " + port + ")؛ آدرس IP به محض دریافت ارسال می‌شود.";
                pendingAddress = true;
                pendingSince = now;
                pendingRecipients = new ArrayList<>(recipients);
            }
        } else {
            pendingAddress = false;
        }
        if (sendBatch(body, recipients)) {
            lastAttempt = now;
            settings.edit().putLong("lastSmsAttempt", wallNow).apply();
        } else pendingAddress = false;
    }

    void onAddressReady(String publicUrl) {
        if (!pendingAddress || publicUrl == null || publicUrl.isEmpty()) return;
        pendingAddress = false;
        if (!settings.getBoolean("sms", false) || SystemClock.elapsedRealtime() - pendingSince > 5 * 60000L) return;
        try { pendingRecipients.retainAll(numbers(settings.getString("numbers", ""))); }
        catch (IllegalArgumentException e) { return; }
        if (!pendingRecipients.isEmpty()) sendBatch("آدرس پخش زنده دوربین:\n" + publicUrl, pendingRecipients);
        pendingRecipients = Collections.emptyList();
    }

    private boolean sendBatch(String body, List<String> recipients) {
        try {
            if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED)
                throw new IllegalStateException("مجوز پیامک داده نشده است");
            int sub = android.os.Build.VERSION.SDK_INT >= 24 ? SubscriptionManager.getDefaultSmsSubscriptionId() : -1;
            if (android.os.Build.VERSION.SDK_INT >= 24 && (sub < 0 || sub == Integer.MAX_VALUE))
                throw new IllegalStateException("سیم‌کارت پیش‌فرض پیامک را در تنظیمات گوشی انتخاب کنید");
            if (recipients.isEmpty())
                throw new IllegalStateException("شماره‌ای برای هشدار ثبت نشده است");

            SmsManager manager = android.os.Build.VERSION.SDK_INT >= 24 ? SmsManager.getSmsManagerForSubscriptionId(sub) : SmsManager.getDefault();
            status("در حال ارسال هشدار به " + recipients.size() + " شماره");
            ArrayList<String> parts = manager.divideMessage(body);
            sentCount = 0; failedCount = 0; recipientCount = recipients.size() * parts.size(); batch++;
            for (String number : recipients) {
                ArrayList<PendingIntent> intents = new ArrayList<>();
                for (int i = 0; i < parts.size(); i++) intents.add(PendingIntent.getBroadcast(context, ++request,
                        new Intent(action).setPackage(context.getPackageName()).putExtra("batch", batch),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
                try {
                    if (parts.size() > 1) {
                        manager.sendMultipartTextMessage(number, null, parts, intents, null);
                    } else {
                        manager.sendTextMessage(number, null, body, intents.get(0), null);
                    }
                } catch (RuntimeException e) {
                    failedCount += parts.size();
                    report();
                }
            }
            return failedCount < recipientCount;
        } catch (Exception e) {
            status("خطای پیامک: " + e.getMessage());
            return false;
        }
    }

    private void status(String text) {
        context.getSharedPreferences("state", Context.MODE_PRIVATE).edit().putString("smsStatus", text).apply();
    }

    private void report() {
        status("بخش‌های تحویل‌شده به اپراتور: " + sentCount + " از " + recipientCount + " • ناموفق: " + failedCount
                + (failedCount > 0 ? "؛ سیم‌کارت، اعتبار و آنتن را بررسی کنید" : ""));
    }

    void close() {
        try { context.unregisterReceiver(result); } catch (Exception ignored) {}
    }
}
