package com.robbyzhang.notifyapp;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.InputType;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;

public final class MainActivity extends Activity {
    private static final int BG=0xfff2f7f5, INK=0xff153830, TEAL=0xff11675f, MUTED=0xff4d6b64, WHITE=0xffFFFFFF;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private LinearLayout root,list;
    private TextView sync,update,liveStatus;
    private Button install,notifications,liveButton;
    private boolean lastLive;
    private boolean running=false, visible=false;
    private long failureDelay;
    private String currentSync=""; private Store store;
    private final Runnable tick=()->pull(false);
    private final BroadcastReceiver updateListener=new BroadcastReceiver() {
        public void onReceive(Context c,Intent i){
            if(LiveService.EVENT.equals(i.getAction())){
                String status=i.getStringExtra("sync");
                if(status!=null){currentSync=status;showRows();}
                boolean wasLive=lastLive;
                updateLiveUi();
                if(wasLive&&!lastLive&&visible)pull(false);
            }else{updateUi();maybeConfirm();}
        }
    };
    private boolean waitedPermission=false;
    private final Runnable ensureVisible=()->{if(visible){showRows();maybeConfirm();}};

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        store=new Store(this); store.demo(); Sync.channel(this);
        createScreen();PollJob.configure(this);
        IntentFilter events=new IntentFilter(Updater.EVENT);events.addAction(LiveService.EVENT);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(updateListener,events,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(updateListener,events);
        openFromIntent(getIntent());
    }
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);openFromIntent(i);}
    @Override protected void onStart(){
        super.onStart(); visible=true;PollJob.foreground=true;
        if(Updater.confirmation==null) Updater.check(this);
        updateLiveUi();handler.post(ensureVisible);pull(false);
    }
    @Override protected void onResume(){
        super.onResume();
        if(waitedPermission && getPackageManager().canRequestPackageInstalls()){waitedPermission=false;Updater.check(this);}
        updateNotificationButton();maybeConfirm();
    }
    @Override protected void onStop(){
        visible=false;PollJob.foreground=false;
        handler.removeCallbacks(tick);handler.removeCallbacks(ensureVisible);super.onStop();
    }
    @Override protected void onDestroy(){unregisterReceiver(updateListener);handler.removeCallbacksAndMessages(null);store.close();super.onDestroy();}

    int dp(float scale){return (int)(getResources().getDisplayMetrics().density*scale+0.5f);}
    TextView text(String text,int size,int color,boolean bold){
        TextView v=new TextView(this);v.setText(text);v.setTextSize(size);v.setTextColor(color);
        if(bold)v.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return v;
    }
    LinearLayout column(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);return v;}
    GradientDrawable shape(int color,int radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;
    }
    Button button(String label,Runnable action){
        Button b=new Button(this);b.setAllCaps(false);b.setText(label);b.setTextColor(TEAL);
        b.setBackgroundTintList(ColorStateList.valueOf(0xffdfede7));
        b.setOnClickListener(v->action.run());return b;
    }
    void createScreen(){
        root=column(); root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,i)->{
            if(Build.VERSION.SDK_INT>=30){
                android.graphics.Insets x=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                v.setPadding(dp(18)+x.left,dp(12)+x.top,dp(18)+x.right,dp(8)+x.bottom);
            }else v.setPadding(dp(18),dp(12),dp(18),dp(8));
            return i;
        });
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels=column();labels.addView(text("NOTIFY  /  INBOX",11,TEAL,true));labels.addView(text("通知收件箱",28,INK,true));
        top.addView(labels,new LinearLayout.LayoutParams(0,-2,1));top.addView(button("设置",this::settings));
        root.addView(top);
        sync=text("",13,MUTED,false);sync.setPadding(0,dp(10),0,dp(2));root.addView(sync);
        update=text("",12,MUTED,false);update.setTextIsSelectable(true);root.addView(update);
        install=button("继续安装",this::authorizeInstall);root.addView(install);
        LinearLayout actions=new LinearLayout(this);actions.addView(button("立即刷新",()->pull(true)));
        notifications=button("通知设置",this::configureNotifications);
        actions.addView(notifications);updateNotificationButton();
        root.addView(actions);
        liveStatus=text("",12,MUTED,false);
        root.addView(liveStatus);
        liveButton=button("开启实时监听",this::toggleLive);
        root.addView(liveButton,new LinearLayout.LayoutParams(-2,-2));
        updateLiveUi();
        ScrollView scroll=new ScrollView(this) {
            private float startY;
            private boolean atTop;
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                if(event.getActionMasked()==MotionEvent.ACTION_DOWN){atTop=getScrollY()==0;startY=event.getY();}
                if(event.getActionMasked()==MotionEvent.ACTION_UP && atTop && getScrollY()==0 && event.getY()-startY>=dp(72)){
                    MotionEvent cancel=MotionEvent.obtain(event);cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);cancel.recycle();pull(true);return true;
                }
                return super.dispatchTouchEvent(event);
            }
        }; list=column();scroll.addView(list);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        showRows();updateUi();
    }
    private void updateNotificationButton(){
        boolean enabled=getSystemService(NotificationManager.class).areNotificationsEnabled();
        notifications.setText(enabled?"通知设置":"开启通知");
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==4)updateNotificationButton();
    }
    private void configureNotifications(){
        NotificationManager manager=getSystemService(NotificationManager.class);
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED
                && (!Store.prefs(this).getBoolean("asked_notification_permission",false)
                    || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))){
            Store.prefs(this).edit().putBoolean("asked_notification_permission",true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},4);
            return;
        }
        Intent settings=new Intent(manager.areNotificationsEnabled()?Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS:Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName());
        if(manager.areNotificationsEnabled())settings.putExtra(Settings.EXTRA_CHANNEL_ID,Sync.CHANNEL);
        try{startActivity(settings);}
        catch(ActivityNotFoundException ignored){Toast.makeText(this,"请在系统设置中开启通知",Toast.LENGTH_LONG).show();}
    }
    private void updateLiveUi(){
        lastLive=LiveService.running;
        liveButton.setText(lastLive?"停止实时监听":"开启实时监听");
        liveStatus.setText(LiveService.state);
        liveStatus.setVisibility(LiveService.state.isEmpty()?View.GONE:View.VISIBLE);
    }
    private void toggleLive(){
        Intent service=new Intent(this,LiveService.class);
        if(LiveService.running){stopService(service);return;}
        String url=Store.endpoint(this);
        if(url.isEmpty()){Toast.makeText(this,"请先设置 HTTPS 消息后台",Toast.LENGTH_LONG).show();return;}
        if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){
            configureNotifications();
            return;
        }
        LinearLayout col=column();col.setPadding(dp(22),dp(8),dp(22),0);
        col.addView(text("自签 HTTPS 请填服务器证书 SHA-256 指纹；公开受信证书可留空。监听时会显示常驻通知，锁屏不保证一直在线。",14,INK,false));
        EditText pin=new EditText(this);pin.setSingleLine(true);pin.setHint("服务器证书 SHA-256 指纹");
        pin.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        pin.setText(Store.certificatePin(this,url));col.addView(pin);
        AlertDialog d=new AlertDialog.Builder(this).setTitle("启用 HTTP/2 实时监听").setView(col)
                .setPositiveButton("开启",null).setNegativeButton("取消",null).create();
        d.setOnShowListener(v->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b->{
            try{
                String value=PinnedTls.normalize(pin.getText().toString());
                Store.prefs(this).edit().putString("certificate_pin:"+url,value).apply();
                Sync.GENERATION.incrementAndGet();
                startForegroundService(service);d.dismiss();
            }catch(IllegalArgumentException ex){pin.setError(ex.getMessage());}
            catch(RuntimeException ex){pin.setError("系统未允许开启实时监听");}
        }));
        d.show();
    }
    void updateUi() {
        update.setText(Updater.state.isEmpty()?"":Updater.state);
        install.setVisibility(Updater.needsPermission||Updater.confirmation!=null?View.VISIBLE:View.GONE);
        install.setText(Updater.needsPermission?"允许安装更新":"继续安装");
    }
    void maybeConfirm(){
        if(!visible || Updater.confirmation==null)return;
        Intent next=Updater.confirmation;Updater.confirmation=null;
        try{startActivity(next);}catch(Exception ignored){Updater.installPending=false;Updater.signal(this,"无法打开安卓安装确认，可重新检查版本");}
        updateUi();
    }
    void authorizeInstall(){
        if(Updater.confirmation!=null){maybeConfirm();return;}
        if(!Updater.needsPermission){Updater.check(this);return;}
        try{
            waitedPermission=true;
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName())));
        }catch(ActivityNotFoundException e){waitedPermission=false;Updater.signal(this,"该设备不允许从此 App 安装更新");}
    }
    void pull(boolean manual){
        handler.removeCallbacks(tick);
        if(!visible || running || (!manual&&LiveService.running))return;
        if(Store.endpoint(this).isEmpty()){
            currentSync="本地示例 · 尚未配置消息后台";showRows();return;
        }
        if(Store.paused(this)){currentSync="验证码不正确，修改设置后重试";showRows();return;}
        running=true;if(manual){sync.setText("正在刷新…");failureDelay=0;}
        Context app=getApplicationContext();
        Sync.WORK.execute(()->{
            String status=Sync.pull(app);
            handler.post(()->{
                running=false;
                if(isDestroyed())return;
                currentSync=status;
                if(status.startsWith("同步失败"))failureDelay=Math.min(60000,Math.max(1500,failureDelay*2));
                else failureDelay=0;
                if(visible){showRows();if(!Store.paused(this)&&!LiveService.running)handler.postDelayed(tick,Math.max(Store.delay(this),failureDelay));}
            });
        });
    }
    void showRows(){
        String source=Store.source(this);
        List<Store.Entry> rows=store.list(source);
        long lastSync=Store.lastSuccessfulSync(this,Store.endpoint(this));
        String status=currentSync.isEmpty()?(source.equals(Store.DEMO)?"本地示例 · 尚未配置消息后台":lastSync>0?"已同步":"等待同步"):currentSync;
        if(lastSync>0){
            String lastTime=prettyTime(Instant.ofEpochMilli(lastSync).toString());
            status+=(status.startsWith("已同步")?" · ":" · 上次成功 ")+lastTime;
        }
        sync.setText(status);
        list.removeAllViews();
        if(rows.isEmpty()){
            TextView empty=text("还没有消息",17,MUTED,false);empty.setPadding(0,dp(22),0,0);list.addView(empty);return;
        }
        for(Store.Entry e:rows){
            LinearLayout card=column();card.setPadding(dp(16),dp(13),dp(16),dp(14));card.setBackground(shape(WHITE,14));
            TextView time=text((e.read?"":"●  ")+prettyTime(e.time),12,TEAL,true);
            TextView body=text(Markdown.preview(e.body),16,INK,!e.read);body.setMaxLines(3);body.setPadding(0,dp(5),0,0);
            card.addView(time);card.addView(body);
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(9);list.addView(card,p);
            card.setOnClickListener(v->detail(source,e));
        }
    }
    String prettyTime(String raw){
        try{return DateTimeFormatter.ofPattern("MM-dd  HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.parse(raw));}
        catch(Exception ignored){return raw;}
    }
    private void openFromIntent(Intent i){
        String at=i.getStringExtra("message"),source=i.getStringExtra("source");
        if(at!=null && source!=null && source.equals(Store.source(this))){
            Store.Entry e=store.get(source,at);if(e!=null)handler.post(()->{if(!isDestroyed())detail(source,e);});
            i.removeExtra("message");i.removeExtra("source");
        }
    }
    void detail(String source,Store.Entry e){
        store.read(source,e.time);Sync.dismiss(this,source,e.time);showRows();
        WebView web=new WebView(this);
        web.getSettings().setJavaScriptEnabled(false);web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);web.getSettings().setBlockNetworkLoads(true);
        web.getSettings().setLoadsImagesAutomatically(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest req){
                Uri url=req.getUrl();String s=url.getScheme();
                if(req.isForMainFrame() && req.hasGesture() && ("https".equals(s)||"http".equals(s))){
                    try{startActivity(new Intent(Intent.ACTION_VIEW,url));}catch(ActivityNotFoundException ignored){}
                }
                return true;
            }
        });
        web.loadDataWithBaseURL(null,Markdown.page(e.body),"text/html","UTF-8",null);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(prettyTime(e.time)).setView(web).setPositiveButton("关闭",null).create();
        dialog.setOnDismissListener(d->web.destroy());dialog.show();
        if(dialog.getWindow()!=null)dialog.getWindow().setLayout(-1,Math.min(getResources().getDisplayMetrics().heightPixels-dp(70),dp(630)));
    }
    void settings(){
        LinearLayout col=column(); col.setPadding(dp(22),dp(6),dp(22),0);
        EditText address=new EditText(this);address.setSingleLine(true);address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("https://你的后台");address.setText(Store.endpoint(this));
        EditText code=new EditText(this);code.setSingleLine(true);code.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        code.setHint(Store.prefs(this).contains("code")?"留空保留已保存的验证码":"X-Access-Code");
        EditText seconds=new EditText(this);seconds.setSingleLine(true);seconds.setInputType(InputType.TYPE_CLASS_NUMBER);
        seconds.setText(Long.toString(Store.delay(this)/1000));
        TextView version=text("",12,MUTED,false);
        try{version.setText("版本 "+getPackageManager().getPackageInfo(getPackageName(),0).versionName);}catch(Exception ignored){}
        col.addView(text("消息后台地址",14,INK,true));col.addView(address);
        col.addView(text("接口验证码",14,INK,true));col.addView(code);
        col.addView(text("前台拉取间隔（秒，最短 1 秒）",14,INK,true));col.addView(seconds);
        Switch ipCert=new Switch(this);
        ipCert.setText("IP 地址接受任意证书");
        ipCert.setChecked(Store.acceptIpCertificates(this));
        col.addView(ipCert);
        col.addView(text("仅用于消息接口，不影响 GitHub 更新。开启后无法确认服务器身份，请只用于你信任的网络。",12,MUTED,false));
        col.addView(version);
        ScrollView scroll=new ScrollView(this);scroll.addView(col);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("设置").setView(scroll).setPositiveButton("保存",null)
                .setNegativeButton("取消",null).setNeutralButton("检查版本",(d,x)->Updater.check(this)).create();
        dialog.setOnShowListener(x->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b->{
            try{
                long interval=Long.parseLong(seconds.getText().toString());
                if(interval<1||interval>86400){seconds.setError("请输入 1 到 86400 秒");return;}
                String raw=address.getText().toString().trim(), url=raw.isEmpty()?"":Store.normalize(raw);
                String value=code.getText().toString().trim();
                if(value.isEmpty()&&!url.isEmpty()&&url.equals(Store.endpoint(this)))value=Store.accessCode(this);
                if(value.length()>256||!value.matches("[!-~]*")){code.setError("请使用不含空格的 ASCII 字符，最多 256 个");return;}
                if(LiveService.running)stopService(new Intent(this,LiveService.class));
                Sync.GENERATION.incrementAndGet();Store.save(this,url,url.isEmpty()?"":value,interval,ipCert.isChecked());
                dialog.dismiss();currentSync=""; failureDelay=0;
                PollJob.configure(this);showRows();pull(true);
            }catch(NumberFormatException ex){seconds.setError("请输入 1 到 86400 秒");}
            catch(IllegalArgumentException|java.net.URISyntaxException ex){address.setError("请输入有效的 HTTPS 后台地址");}
            catch(Exception ex){code.setError("无法保存设置，请重新填写验证码");}
        }));
        dialog.show();
    }
}
