package ir.motioncam;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.media.MediaRecorder;
import org.json.*;
import java.io.*;
import java.util.concurrent.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import static ir.motioncam.PanelApi.fields;

public class PanelActivity extends Activity {
    private final ExecutorService network=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private PanelApi api;
    private LinearLayout page;
    private TextView status;
    private JSONObject user,camera;
    private int generation;
    private String view="", voicePath;
    private boolean busy;
    private MediaRecorder recorder;
    private File recording,clip;
    private VideoView video;
    private interface Result<T>{void accept(T result)throws Exception;}
    private interface Form{void save(String[] values);}
    private String alertCamera;
    @Override public void onCreate(Bundle saved){super.onCreate(saved);
        alertCamera=getIntent().getStringExtra("alertCamera");api=ViewerAlerts.session;user=ViewerAlerts.profile;
        if(api!=null&&user!=null)dashboard();else login();}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);
        alertCamera=intent.getStringExtra("alertCamera");if(user!=null)dashboard();}
    private void toggleAlerts(){
        if(ViewerAlerts.session==api){ViewerAlerts.end(this);dashboard();return;}
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},52);return;}
        ViewerAlerts.start(this,api,user);dashboard();
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private void screen(String name,String title){
        generation++;busy=false;handler.removeCallbacksAndMessages(null);view=name;
        clearMedia();
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        page=new LinearLayout(this);page.setOrientation(1);page.setPadding(dp(18),dp(24),dp(18),dp(32));
        if(Build.VERSION.SDK_INT>=35)scroll.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.ime());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;});
        scroll.addView(page);setContentView(scroll);
        TextView heading=label(title,24);heading.setTypeface(null,Typeface.BOLD);
        status=label("",14);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }
    private TextView label(String text,int size){TextView item=new TextView(this);item.setText(text);item.setTextSize(size);page.addView(item);return item;}
    private Button action(String title,Runnable task){Button button=new Button(this);button.setText(title);page.addView(button);button.setOnClickListener(v->{if(!busy)task.run();});return button;}
    private EditText input(LinearLayout parent,String title,String initial,int type){
        TextView caption=new TextView(this);caption.setText(title);parent.addView(caption);
        EditText box=new EditText(this);box.setSingleLine();box.setInputType(type);box.setText(initial);box.setHint(title);parent.addView(box);return box;
    }
    private void form(String title,String[] names,String[] initial,int[] types,Form save){
        LinearLayout body=new LinearLayout(this);body.setOrientation(1);body.setPadding(dp(20),dp(8),dp(20),0);
        EditText[] boxes=new EditText[names.length];for(int index=0;index<names.length;index++)boxes[index]=input(body,names[index],initial[index],types[index]);
        new AlertDialog.Builder(this).setTitle(title).setView(body).setNegativeButton("انصراف",null).setPositiveButton("ثبت",(dialog,which)->{
            String[] values=new String[names.length];for(int index=0;index<names.length;index++)values[index]=boxes[index].getText().toString();
            save.save(values);}).show();
    }
    private void confirm(String title,Runnable task){new AlertDialog.Builder(this).setMessage(title).setNegativeButton("انصراف",null).setPositiveButton("تأیید",(dialog,which)->task.run()).show();}
    private <T> void run(Callable<T> work,Result<T> result){
        if(busy)return;busy=true;int current=generation;status.setText("در حال ارتباط با سرور…");
        network.execute(()->{try{T value=work.call();runOnUiThread(()->{if(generation!=current)return;busy=false;status.setText("");
            try{result.accept(value);}catch(Exception error){status.setText(error.getLocalizedMessage());}});}
            catch(Exception error){runOnUiThread(()->{if(current!=generation)return;busy=false;
                if(error instanceof PanelApi.Failure && ((PanelApi.Failure)error).status==401 && user!=null){login();status.setText("نشست پایان یافت؛ دوباره وارد شوید.");}
                else status.setText(error instanceof PanelApi.Failure && ((PanelApi.Failure)error).status==401?"نام کاربری یا رمز اشتباه است.":error.getLocalizedMessage());});}});
    }
    private void login(){
        if(api!=null&&api==ViewerAlerts.session)ViewerAlerts.end(this);
        user=null;api=null;screen("login","ورود به پنل سرور");
        String fallback=getSharedPreferences("settings",0).getString("relayUrl","");
        EditText url=input(page,"آدرس سرور",getPreferences(0).getString("server",fallback.isEmpty()?"http://62.220.123.135:8020":fallback),17);
        EditText name=input(page,"نام کاربری","",1), password=input(page,"رمز عبور","",129);
        action("ورود",()->{
            final PanelApi client;try{client=new PanelApi(url.getText().toString());}catch(Exception error){status.setText("آدرس اصلی سرور معتبر نیست.");return;}
            String account=name.getText().toString().trim(),secret=password.getText().toString();
            if(account.isEmpty()||secret.isEmpty()){status.setText("نام کاربری و رمز را وارد کنید.");return;}
            Runnable submit=()->run(()->{client.token();client.json("/api/login",fields("username",account,"password",secret));client.token();
                return new JSONObject(client.json("/api/me",null));},profile->{api=client;user=profile;password.setText("");getPreferences(0).edit().putString("server",client.origin).apply();dashboard();});
            if(client.origin.startsWith("http:"))confirm("اتصال HTTP رمزگذاری نشده است. ورود به "+client.origin+"؟",submit);else submit.run();
        });
    }
    private void post(String route,JSONObject payload,Runnable done){PanelApi client=api;run(()->client.json(route,payload),ignored->done.run());}
    private void dashboard(){
        screen("home","دوربین‌های "+user.optString("username"));
        action(ViewerAlerts.session==api?"توقف هشدارهای پس‌زمینه":"فعال کردن هشدار حرکت در پس‌زمینه",this::toggleAlerts);
        action("افزودن دوربین",()->form("دوربین جدید",new String[]{"نام دوربین"},new String[]{""},new int[]{1},
            values->pair("/api/cameras",fields("name",values[0],"serverUrl",api.origin))));
        action("تازه‌سازی",this::dashboard);
        action("حساب کاربری"+(user.optBoolean("admin")?" و مدیریت سرور":""),this::account);
        run(()->new JSONArray(api.json("/api/cameras",null)),items->{
            if(items.length()==0)label("هنوز دوربینی به این حساب متصل نیست.",16);
            for(int index=0;index<items.length();index++){JSONObject item=items.getJSONObject(index);
                if(item.optString("id").equals(alertCamera)){alertCamera=null;detail(item);return;}
                action(item.optString("name")+"   •   "+(item.optBoolean("online")?"آنلاین":"آفلاین")+(item.isNull("motion")?"":"   •   تشخیص حرکت"),()->detail(item));}
            if(alertCamera!=null){alertCamera=null;status.setText("این دوربین دیگر در حساب شما نیست.");}
        });
    }
    private void pair(String path,JSONObject payload){
        run(()->new JSONObject(api.json(path,payload)),data->{
            String config=fields("url",data.getString("serverUrl"),"name",data.getString("name"),"token",data.getString("token")).toString();
            dashboard();
            BitMatrix matrix=new MultiFormatWriter().encode(config,BarcodeFormat.QR_CODE,480,480);
            int[] pixels=new int[480*480];for(int row=0;row<480;row++)for(int col=0;col<480;col++)pixels[row*480+col]=matrix.get(col,row)?Color.BLACK:Color.WHITE;
            ImageView qr=new ImageView(this);qr.setImageBitmap(Bitmap.createBitmap(pixels,480,480,Bitmap.Config.ARGB_8888));qr.setAdjustViewBounds(true);
            new AlertDialog.Builder(this).setTitle("در گوشی دوربین اسکن کنید").setView(qr).setPositiveButton("بستن",null).setNeutralButton("کپی تنظیمات",(dialog,which)->
                ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("MotionCam",config))).show();
        });
    }
    private String path(){return "/api/cameras/"+Uri.encode(camera.optString("id"));}
    private void detail(JSONObject item){
        camera=item;screen("detail",item.optString("name"));String route=path();
        SharedPreferences preferences=getSharedPreferences("viewer-alerts",0);
        String muteKey=ViewerAlerts.key(api,user)+"mute:"+item.optString("id");
        Switch alerts=new Switch(this);alerts.setText("دریافت هشدار حرکت این دوربین");alerts.setChecked(!preferences.getBoolean(muteKey,false));
        page.addView(alerts);alerts.setOnCheckedChangeListener((button,checked)->preferences.edit().putBoolean(muteKey,!checked).apply());
        label(item.optBoolean("online")?"دوربین آنلاین است":"آخرین وضعیت: آفلاین",16);
        action("تصویر زنده",this::live);action("فیلم‌های ضبط‌شده",this::archive);
        action("ضبط و ارسال پیام صوتی",()->voice(route+"/voice"));
        action("تنظیمات تشخیص حرکت",()->form("تنظیم دوربین",new String[]{"آستانه (۱ تا ۲۰۰)","ادامهٔ ضبط به ثانیه"},new String[]{item.optString("threshold"),item.optString("tailSeconds")},new int[]{2,2},
            values->{try{int threshold=Integer.parseInt(values[0]),tail=Integer.parseInt(values[1]);post(route+"/settings",fields("threshold",threshold,"tailSeconds",tail),this::dashboard);}catch(NumberFormatException error){status.setText("عدد معتبر وارد کنید.");}})).setEnabled(item.optBoolean("online")&&item.optBoolean("allowRemote"));
        action("تغییر نام",()->form("نام دوربین",new String[]{"نام"},new String[]{item.optString("name")},new int[]{1},values->post(route+"/rename",fields("name",values[0]),this::dashboard)));
        action("صدور کلید اتصال جدید",()->confirm("کلید فعلی دوربین از کار می‌افتد. ادامه می‌دهید؟",()->pair(route+"/rotate",fields("serverUrl",api.origin))));
        action("حذف دوربین",()->confirm("دوربین «"+item.optString("name")+"» حذف شود؟",()->post(route+"/delete",fields(),this::dashboard)));
    }
    private void live(){
        screen("live","تصویر زنده • "+camera.optString("name"));String route=path()+"/frame";
        ImageView image=new ImageView(this);page.addView(image,-1,dp(310));
        action("چرخش تصویر",()->image.setRotation((image.getRotation()+90)%360));
        action("بزرگ‌نمایی",()->image.setScaleType(image.getScaleType()==ImageView.ScaleType.CENTER_CROP?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP));
        action("بازگشت",()->detail(camera));int current=generation;PanelApi client=api;
        Runnable tick=new Runnable(){public void run(){if(current!=generation)return;
            network.execute(()->{try{byte[] bytes=client.exchange(route,null,0,null,null);Bitmap frame=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
                runOnUiThread(()->{if(current!=generation)return;if(frame!=null)image.setImageBitmap(frame);status.setText(frame==null?"در انتظار تصویر دوربین…":"");handler.postDelayed(this,400);});}
                catch(Exception error){runOnUiThread(()->{if(current==generation){status.setText(error.getLocalizedMessage());action("تلاش دوباره",PanelActivity.this::live);}});}});}};
        tick.run();
    }
    private void archive(){
        screen("archive","آرشیو • "+camera.optString("name"));String route=path()+"/clips";
        run(()->new JSONArray(api.json(route,null)),items->{if(items.length()==0)label("فیلمی در آرشیو نیست.",16);
            for(int index=0;index<items.length();index++){String name=items.getString(index),url=route+"/"+Uri.encode(name);
                action(name,()->new AlertDialog.Builder(this).setTitle(name).setItems(new String[]{"پخش فیلم","حذف فیلم"},(dialog,which)->{
                    if(which==0)play(url);else confirm("این فیلم حذف شود؟",()->post(url+"/delete",fields(),this::archive));}).show());}});
    }
    private void play(String route){
        screen("play","پخش فیلم");File target;try{target=File.createTempFile("panel-", ".mp4",getCacheDir());}catch(IOException error){status.setText(error.getMessage());return;}
        clip=target;PanelApi client=api;run(()->{try(OutputStream out=new FileOutputStream(target)){client.exchange(route,null,0,null,out);}return target;},file->{
            video=new VideoView(this);page.addView(video,-1,dp(320));MediaController controls=new MediaController(this);video.setMediaController(controls);video.setVideoPath(file.getPath());video.start();});
    }
    private void voice(String route){
        voicePath=route;
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},51);return;}
        try{recording=File.createTempFile("voice-", ".m4a",getCacheDir());recorder=new MediaRecorder();recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);recorder.setAudioEncodingBitRate(32000);
            recorder.setOutputFile(recording.getPath());recorder.setMaxDuration(15000);recorder.prepare();recorder.start();
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("در حال ضبط • حداکثر ۱۵ ثانیه").setNegativeButton("لغو",(d,w)->clearMedia()).setPositiveButton("ارسال",(d,w)->sendVoice(route)).create();
            dialog.setOnCancelListener(d->clearMedia());dialog.show();recorder.setOnInfoListener((r,what,extra)->{if(what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED && dialog.isShowing()){dialog.dismiss();sendVoice(route);}});
        }catch(Exception error){clearMedia();status.setText("ضبط صدا آغاز نشد.");}
    }
    private void sendVoice(String route){
        if(recorder==null)return;
        try{recorder.stop();}catch(RuntimeException error){clearMedia();status.setText("صدا ضبط نشد.");return;}
        recorder.release();recorder=null;File file=recording;recording=null;PanelApi client=api;
        run(()->{try(InputStream in=new FileInputStream(file)){return client.exchange(route,in,file.length(),"audio/mp4",null);}finally{file.delete();}},unused->status.setText("پیام صوتی ارسال شد."));
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){super.onRequestPermissionsResult(code,permissions,results);
        if(code==52&&user!=null){if(results.length>0&&results[0]==0){ViewerAlerts.start(this,api,user);dashboard();}
            else status.setText("برای دریافت هشدار، اعلان‌های برنامه را در تنظیمات گوشی فعال کنید.");}
        if(code==51 && results.length>0 && results[0]==0 && view.equals("detail"))voice(voicePath);}
    private void account(){
        screen("account",user.optString("username"));
        action("تغییر رمز من",()->form("تغییر رمز",new String[]{"رمز فعلی","رمز جدید"},new String[]{"",""},new int[]{129,129},
            values->post("/api/me/password",fields("currentPassword",values[0],"newPassword",values[1]),()->status.setText("رمز تغییر کرد."))));
        if(user.optBoolean("admin")){
            action("مدیریت کاربران",this::users);
            action("ظرفیت آرشیو",()->run(()->api.json("/api/admin/quota",null),size->form("ظرفیت آرشیو",new String[]{"مگابایت"},new String[]{size},new int[]{2},
                values->{try{post("/api/admin/quota",fields("mib",Integer.parseInt(values[0])),()->status.setText("ظرفیت ذخیره شد."));}catch(NumberFormatException error){status.setText("عدد معتبر وارد کنید.");}})));
            action("انتشار فایل نصب اندروید",()->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),71));
        }
        action("خروج از حساب",()->post("/api/logout",fields(),this::login));
    }
    @Override protected void onActivityResult(int code,int result,Intent data){super.onActivityResult(code,result,data);
        if(code!=71||result!=RESULT_OK||data==null||data.getData()==null||api==null)return;
        Uri uri=data.getData();PanelApi client=api;confirm("این فایل نصب برای همه منتشر شود؟",()->run(()->{
            try(android.content.res.AssetFileDescriptor descriptor=getContentResolver().openAssetFileDescriptor(uri,"r");InputStream in=descriptor.createInputStream()){
                return client.exchange("/api/admin/app-release",in,descriptor.getLength(),"application/vnd.android.package-archive",null);}},unused->status.setText("فایل نصب منتشر شد.")));}
    private void users(){
        screen("users","مدیریت کاربران");action("ساخت حساب",()->form("کاربر جدید",new String[]{"نام کاربری","رمز عبور"},new String[]{"",""},new int[]{1,129},
            values->post("/api/admin/users",fields("username",values[0],"password",values[1]),this::users)));
        run(()->new JSONArray(api.json("/api/admin/users",null)),items->{for(int index=0;index<items.length();index++){
            JSONObject member=items.getJSONObject(index);String name=member.optString("username"),route="/api/admin/users/"+member.getLong("id");boolean disabled=member.optBoolean("disabled");
            action(name+" • "+member.optInt("onlineCameras")+"/"+member.optInt("cameras")+" آنلاین"+(disabled?" • غیرفعال":""),()->
                new AlertDialog.Builder(this).setTitle(name).setItems(new String[]{"تنظیم رمز",disabled?"فعال کردن":"غیرفعال کردن","حذف کاربر"},(dialog,which)->{
                    if(which==0)form("تغییر رمز "+name,new String[]{"رمز جدید"},new String[]{""},new int[]{129},values->post(route+"/password",fields("password",values[0]),this::users));
                    else if(which==1)confirm("وضعیت "+name+" تغییر کند؟",()->post(route+"/status",fields("disabled",!disabled),this::users));
                    else confirm("حساب "+name+" و دوربین‌هایش حذف شوند؟",()->post(route+"/delete",fields(),this::users));}).show()).setEnabled(!member.optBoolean("admin"));}});
    }
    private void clearMedia(){if(video!=null){video.stopPlayback();video=null;}if(clip!=null){clip.delete();clip=null;}
        if(recorder!=null){recorder.release();recorder=null;}if(recording!=null){recording.delete();recording=null;}}
    @Override public void onBackPressed(){switch(view){case "play":archive();break;case "live":case "archive":detail(camera);break;case "users":account();break;
        case "detail":case "account":dashboard();break;default:super.onBackPressed();}}
    @Override protected void onStop(){if(view.equals("live")||view.equals("play"))detail(camera);if(recorder!=null)clearMedia();super.onStop();}
    @Override protected void onDestroy(){generation++;handler.removeCallbacksAndMessages(null);clearMedia();network.shutdownNow();super.onDestroy();}
}
