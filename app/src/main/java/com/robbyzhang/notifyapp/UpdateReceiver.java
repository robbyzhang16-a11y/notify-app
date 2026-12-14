package com.robbyzhang.notifyapp;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInstaller;

public final class UpdateReceiver extends BroadcastReceiver {
    @SuppressWarnings("deprecation")
    public void onReceive(Context c,Intent i){
        if(!(Updater.EVENT+".INSTALL_RESULT").equals(i.getAction()))return;
        int status=i.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            Intent next=i.getParcelableExtra(Intent.EXTRA_INTENT);
            if(next==null){Updater.installPending=false;Updater.signal(c,"系统未提供安装确认页面");return;}
            Updater.confirmation=next;
            Updater.signal(c,"系统要求确认安装");
            if(!PollJob.foreground) {
                try {
                    Sync.channel(c);
                    PendingIntent tap=PendingIntent.getActivity(c,2,new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
                    Notification n=new Notification.Builder(c,Sync.CHANNEL).setSmallIcon(R.drawable.ic_notify)
                      .setContentTitle("新版已下载").setContentText("打开 App 完成安卓安装确认").setContentIntent(tap).setAutoCancel(true).build();
                    c.getSystemService(NotificationManager.class).notify("update",2,n);
                }catch(SecurityException ignored){}
            }
        }else{
            Updater.confirmation=null; Updater.installPending=false;
            Updater.signal(c,status==PackageInstaller.STATUS_SUCCESS?"升级成功":
                status==PackageInstaller.STATUS_FAILURE_ABORTED?"未完成安装，可稍后重试":"安卓未安装新版（"+status+"）");
        }
    }
}
