package ir.motioncam;

import android.app.*;
import android.content.*;
import android.os.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

public class ViewerAlerts extends Service {
    static volatile PanelApi session;
    static JSONObject profile;
    private static final int SERVICE_ID=8250;
    private static final String WATCH="viewer_watch", MOTION="viewer_motion";
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
    private volatile boolean active;
    private String state="";
    static String key(PanelApi client,JSONObject user){return client.origin+"|"+user.optString("username")+"|";}
    static void end(Context context){
        session=null;profile=null;context.stopService(new Intent(context,ViewerAlerts.class));
        NotificationManager manager=context.getSystemService(NotificationManager.class);
        for(android.service.notification.StatusBarNotification entry:manager.getActiveNotifications())
            if("viewer-motion".equals(entry.getTag()))manager.cancel(entry.getTag(),entry.getId());
    }
    static void start(Context context,PanelApi client,JSONObject user){
        session=client;profile=user;Intent intent=new Intent(context,ViewerAlerts.class);
        if(Build.VERSION.SDK_INT>=26)context.startForegroundService(intent);else context.startService(intent);
    }
    @Override public void onCreate(){super.onCreate();
        if(Build.VERSION.SDK_INT>=26){
            NotificationManager manager=getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(WATCH,"وضعیت پایش بیننده",NotificationManager.IMPORTANCE_LOW));
            manager.createNotificationChannel(new NotificationChannel(MOTION,"هشدار حرکت دوربین‌ها",NotificationManager.IMPORTANCE_HIGH));
        }
    }
    private Notification.Builder notice(String channel,String camera){
        Intent open=new Intent(this,PanelActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if(camera!=null)open.putExtra("alertCamera",camera);
        PendingIntent click=PendingIntent.getActivity(this,camera==null?0:camera.hashCode(),open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,channel):new Notification.Builder(this);
        return builder.setSmallIcon(R.drawable.ic_stat_camera).setContentIntent(click).setVisibility(Notification.VISIBILITY_PRIVATE);
    }
    private Notification ongoing(String text){return notice(WATCH,null).setContentTitle("پایش هشدار دوربین‌ها").setContentText(text).setOnlyAlertOnce(true).setOngoing(true).build();}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        startForeground(SERVICE_ID,ongoing("در حال اتصال به سرور…"));
        if(session==null){stopSelf();return START_NOT_STICKY;}
        if(!active){active=true;worker.execute(()->poll(0));}
        return START_NOT_STICKY;
    }
    private void poll(int failures){
        PanelApi client=session;JSONObject user=profile;if(!active||client==null||user==null)return;
        int nextFailures=0;
        try{
            JSONArray cameras=new JSONArray(client.json("/api/cameras",null));
            if(!active||session!=client)return;
            SharedPreferences prefs=getSharedPreferences("viewer-alerts",0);String account=key(client,user);
            for(int index=0;index<cameras.length();index++){
                JSONObject camera=cameras.getJSONObject(index);String id=camera.getString("id"),motion=camera.optString("motion","");
                if(camera.isNull("motion")||motion.isEmpty()||prefs.getBoolean(account+"mute:"+id,false)||motion.equals(prefs.getString(account+"seen:"+id,"")))continue;
                prefs.edit().putString(account+"seen:"+id,motion).apply();
                Notification.Builder alert=notice(MOTION,id).setContentTitle("حرکت در "+camera.optString("name"))
                    .setContentText("برای دیدن دوربین لمس کنید").setAutoCancel(true).setShowWhen(true).setWhen(System.currentTimeMillis());
                if(Build.VERSION.SDK_INT<26)alert.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_SOUND|Notification.DEFAULT_VIBRATE);
                if(active&&session==client)getSystemService(NotificationManager.class).notify("viewer-motion",id.hashCode(),alert.build());
            }
            update("متصل • در انتظار تشخیص حرکت");
        }catch(Exception error){
            if(!active||client!=session)return;
            if(error instanceof PanelApi.Failure && ((PanelApi.Failure)error).status==401){
                getSystemService(NotificationManager.class).notify("viewer-motion",0,notice(MOTION,null).setContentTitle("پایش هشدار متوقف شد").setContentText("برای ورود دوباره لمس کنید").setAutoCancel(true).build());
                session=null;profile=null;stopSelf();return;
            }
            nextFailures=Math.min(failures+1,3);update("ارتباط قطع است • تلاش برای اتصال مجدد");
        }
        int retry=nextFailures;if(active&&!worker.isShutdown())worker.schedule(()->poll(retry),4L<<retry,TimeUnit.SECONDS);
    }
    private void update(String text){if(active&&!text.equals(state)){state=text;getSystemService(NotificationManager.class).notify(SERVICE_ID,ongoing(text));}}
    @Override public void onDestroy(){active=false;worker.shutdownNow();stopForeground(true);super.onDestroy();}
    @Override public IBinder onBind(Intent intent){return null;}
}
