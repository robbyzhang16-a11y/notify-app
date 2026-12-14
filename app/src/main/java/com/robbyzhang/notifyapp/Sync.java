package com.robbyzhang.notifyapp;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import java.net.*;
import java.time.Instant;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.json.*;

final class Sync {
    static final String CHANNEL="inbox";
    static final ExecutorService WORK=Executors.newSingleThreadExecutor();
    static final AtomicLong GENERATION=new AtomicLong();
    private static final java.time.format.DateTimeFormatter TIME=new DateTimeFormatterBuilder().appendInstant(6).toFormatter();
    static String timestamp(String s) { Instant t=Instant.parse(s); if(t.getNano()%1000!=0 || !s.endsWith("Z"))throw new IllegalArgumentException("UTC microseconds required");return TIME.format(t); }
    static void channel(Context c) {
        NotificationChannel channel = new NotificationChannel(CHANNEL,"新消息",NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("收到新的通知时提醒，可在系统设置中调整横幅、声音和震动");
        channel.enableVibration(true);
        channel.setShowBadge(true);
        c.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }
    static String pull(Context c) {
        long gen=GENERATION.get(); String url=Store.endpoint(c);
        if(url.isEmpty())return "示例模式 · 未连接后台";
        if(Store.paused(c))return "验证码不正确，修改设置后重试";
        int count=0; Store.Entry newest=null; Store db=new Store(c);
        try {
            String code=Store.accessCode(c), after=db.checkpoint(url);
            String last=after==null?"":after;
            for(int page=0;page<40;page++){
                String q="?limit=50"+(last.isEmpty()?"":"&after="+Uri.encode(last));
                JSONObject result=Net.json(URI.create(url+q),code,false,24*1024*1024,Store.acceptIpCertificates(c),Store.certificatePin(c,url));
                if(gen!=GENERATION.get()||!url.equals(Store.endpoint(c)))return "设置已更改";
                JSONArray rows=result.getJSONArray("messages");
                boolean more=result.getBoolean("hasMore");
                if(rows.length()>50 || (more&&rows.length()==0))throw new JSONException("invalid page");
                ArrayList<Store.Entry> list=new ArrayList<>();
                for(int i=0;i<rows.length();i++){
                    JSONObject item=rows.getJSONObject(i);String at=timestamp(item.getString("createdAt"));
                    if(at.compareTo(last)<=0)throw new JSONException("timestamps not ordered");
                    String body=item.getString("body"); if(body.length()>65536)throw new JSONException("body too long");
                    list.add(new Store.Entry(at,body,false)); last=at;
                }
                db.savePage(url,list,last,false);
                count+=list.size();
                if(!list.isEmpty())newest=list.get(list.size()-1);
                if(!more) {
                    if(gen==GENERATION.get() && url.equals(Store.endpoint(c)))
                        Store.markSuccessfulSync(c,url,System.currentTimeMillis());
                    return count>0 ? "已同步 "+count+" 条消息" : "已同步 · 暂无新消息";
                }
            }
            return "已同步 "+count+" 条消息 · 下轮继续";
        } catch(Net.Http ex) {
            if(ex.code==401||ex.code==403){
                if(gen==GENERATION.get()) Store.prefs(c).edit().putBoolean("paused",true).apply();
                return "验证码不正确，修改设置后重试";
            }
            return "同步失败（HTTP "+ex.code+"），稍后重试";
        } catch(Exception ex){return "同步失败，检查后台地址或网络后重试";}
        finally{
            db.close();
            if(newest!=null && gen==GENERATION.get() && url.equals(Store.endpoint(c))){
                // A revoked notification permission must not turn a successful sync into a failure.
                try{notifyNew(c,url,newest,count);}catch(SecurityException ignored){}
            }
        }
    }
    static void notifyNew(Context c,String url,Store.Entry e,int count) {
        if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=android.content.pm.PackageManager.PERMISSION_GRANTED)return;
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        if(!manager.areNotificationsEnabled())return;
        channel(c);
        Intent intent=new Intent(c,MainActivity.class).putExtra("source",url).putExtra("message",e.time).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.setData(new Uri.Builder().scheme("notify").authority("message").appendPath(url).appendPath(e.time).build());
        PendingIntent tap=PendingIntent.getActivity(c,0,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        String preview=Markdown.preview(e.body);
        Notification redacted=new Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_notify)
          .setContentTitle("通知收件箱").setContentText("有新消息").build();
        Notification n=new Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_notify).setContentTitle(count>1?count+" 条新消息":"新消息")
          .setContentText(preview).setStyle(new Notification.BigTextStyle().bigText(preview)).setContentIntent(tap).setAutoCancel(true).setOnlyAlertOnce(true)
          .setCategory(Notification.CATEGORY_MESSAGE).setNumber(count).setVisibility(Notification.VISIBILITY_PRIVATE)
          .setPublicVersion(redacted).build();
        manager.notify(tag(url,e.time),1,n);
    }
    static String tag(String url,String timestamp){return url+"|"+timestamp;}
    static void dismiss(Context c,String url,String at){
        c.getSystemService(NotificationManager.class).cancel(tag(url,at),1);
    }
}
