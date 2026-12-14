package com.robbyzhang.notifyapp;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLException;
import javax.net.ssl.X509TrustManager;
import okhttp3.*;
import okio.BufferedSource;

public final class LiveService extends Service {
    static final String EVENT="com.robbyzhang.notifyapp.LIVE_STATE";
    static final String STOP=EVENT+".STOP";
    private static final String CHANNEL="live_connection";
    private static final int NOTICE=809;
    static volatile boolean running;
    static volatile String state="";
    private volatile boolean active;
    private volatile boolean connected;
    private volatile Call stream;
    private Thread worker;
    private final AtomicBoolean pulling=new AtomicBoolean();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable fallback=new Runnable(){
        @Override public void run(){
            if(!active)return;
            if(!connected&&!Store.paused(LiveService.this))requestPull();
            handler.postDelayed(this,Math.max(1000,Store.delay(LiveService.this)));
        }
    };
    private void state(String value){
        state=value;
        broadcast(null);
    }
    private void broadcast(String sync){
        Intent i=new Intent(EVENT).setPackage(getPackageName());
        if(sync!=null)i.putExtra("sync",sync);
        sendBroadcast(i);
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null || STOP.equals(i.getAction())){stopSelf();return START_NOT_STICKY;}
        if(active)return START_NOT_STICKY;
        String endpoint=Store.endpoint(this);
        if(endpoint.isEmpty()){
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager m=getSystemService(NotificationManager.class);
        NotificationChannel channel=new NotificationChannel(CHANNEL,"实时监听状态",NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        m.createNotificationChannel(channel);
        PendingIntent home=PendingIntent.getActivity(this,3,new Intent(this,MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop=PendingIntent.getService(this,4,new Intent(this,LiveService.class)
                .setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
        Notification n=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("通知收件箱 · 实时监听").setContentText("尝试保持连接，点停止可关闭")
                .setContentIntent(home).addAction(new Notification.Action.Builder(
                    (android.graphics.drawable.Icon)null,"停止",stop).build())
                .setOngoing(true).setOnlyAlertOnce(true).build();
        try{
            if(Build.VERSION.SDK_INT>=29) startForeground(NOTICE,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTICE,n);
        }catch(RuntimeException e){
            state("无法开启实时监听："+e.getClass().getSimpleName());stopSelf();return START_NOT_STICKY;
        }
        running=true;active=true;
        state("实时监听 · 正在连接");
        handler.postDelayed(fallback,Math.max(1000,Store.delay(this)));
        worker=new Thread(()->connectLoop(endpoint),"notify-http2");
        worker.start();
        return START_NOT_STICKY;
    }
    private void requestPull(){
        if(!active||Store.paused(this)||!pulling.compareAndSet(false,true))return;
        Sync.WORK.execute(()->{
            try{if(active)broadcast(Sync.pull(this));}
            finally{pulling.set(false);}
        });
    }
    private void connectLoop(String endpoint){
        OkHttpClient client=null;
        long delay=1500;
        try{
            OkHttpClient.Builder builder=new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                    .retryOnConnectionFailure(false).connectTimeout(10,TimeUnit.SECONDS)
                    .readTimeout(45,TimeUnit.SECONDS).pingInterval(20,TimeUnit.SECONDS);
            String pin=Store.certificatePin(this,endpoint);
            if(!pin.isEmpty()){
                X509TrustManager manager=PinnedTls.manager(pin);
                builder.sslSocketFactory(PinnedTls.context(manager).getSocketFactory(),manager);
            }
            client=builder.build();
            String target=endpoint.substring(0,endpoint.lastIndexOf('/')+1)+"events";
            while(active && endpoint.equals(Store.endpoint(this))){
                if(Store.paused(this)){
                    state("实时监听暂停 · 请检查验证码");
                    break;
                }
                try{
                    Request.Builder req=new Request.Builder().url(target)
                            .header("Accept","text/event-stream").header("Cache-Control","no-cache");
                    String access=Store.accessCode(this);
                    if(!access.isEmpty())req.header("X-Access-Code",access);
                    stream=client.newCall(req.build());
                    if(!active){stream.cancel();break;}
                    try(Response response=stream.execute()){
                        if(response.code()==401||response.code()==403){
                            state("实时监听未通过验证 · 请检查验证码");
                            break;
                        }
                        if(!response.isSuccessful())throw new LiveError("HTTP "+response.code());
                        if(response.protocol()!=Protocol.HTTP_2)throw new LiveError("后端未协商 HTTP/2");
                        ResponseBody body=response.body();
                        String contentType=response.header("Content-Type","");
                        if(body==null||!contentType.toLowerCase(java.util.Locale.ROOT).startsWith("text/event-stream"))
                            throw new LiveError("后端没有返回事件流");
                        BufferedSource source=body.source();
                        connected=true;delay=1500;state("实时监听 · HTTP/2 已连接");
                        requestPull();
                        String event="";
                        while(active&&!source.exhausted()){
                            String line=source.readUtf8LineStrict(512);
                            if(line.isEmpty()){
                                if("ready".equals(event))requestPull();
                                if("unavailable".equals(event))throw new LiveError("Redis 暂不可用");
                                event="";
                            }else if(line.startsWith("event:"))event=line.substring(6).trim();
                        }
                        if(active)throw new LiveError("连接已断开");
                    }
                }catch(SSLException e){
                    if(active)state("实时监听 · 证书验证失败，检查指纹后重试");
                    break;
                }catch(Exception e){
                    if(active)state("实时监听 · "+(e instanceof LiveError?e.getMessage():e.getClass().getSimpleName())+"，将重连");
                }finally{connected=false;stream=null;}
                if(!active)break;
                try{Thread.sleep(delay);}catch(InterruptedException e){break;}
                delay=Math.min(delay*2,30000);
            }
        }catch(Exception e){
            if(active)state("实时监听初始化失败："+e.getClass().getSimpleName());
        }finally{
            if(client!=null)client.connectionPool().evictAll();
            if(active)handler.post(this::stopSelf);
        }
    }
    private static final class LiveError extends IOException {
        LiveError(String message){super(message);}
    }
    @Override public void onTimeout(int startId,int fgsType){
        state("实时监听已暂停 · 达到 Android 后台时限");
        stopSelf();
    }
    @Override public void onDestroy(){
        active=false;connected=false;running=false;
        Call c=stream;if(c!=null)c.cancel();
        if(worker!=null)worker.interrupt();
        handler.removeCallbacksAndMessages(null);stopForeground(STOP_FOREGROUND_REMOVE);
        if(state.startsWith("实时监听 · HTTP/2"))state="";
        broadcast(null);
        super.onDestroy();
    }
}
