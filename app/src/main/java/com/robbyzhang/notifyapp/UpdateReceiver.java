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
            Updater.signal(c,installerResult(status));
        }
    }
    private static String installerResult(int status){
        if(status==PackageInstaller.STATUS_SUCCESS)return "升级成功";
        String reason;
        switch(status){
            case PackageInstaller.STATUS_FAILURE_ABORTED: reason="安装被取消或中止";break;
            case PackageInstaller.STATUS_FAILURE_BLOCKED: reason="被系统安全设置或设备策略拦截";break;
            case PackageInstaller.STATUS_FAILURE_CONFLICT: reason="与已安装的 App 冲突";break;
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: reason="安装包与此设备不兼容";break;
            case PackageInstaller.STATUS_FAILURE_INVALID: reason="安装包无效";break;
            case PackageInstaller.STATUS_FAILURE_STORAGE: reason="存储空间不足或存储不可用";break;
            case PackageInstaller.STATUS_FAILURE_TIMEOUT: reason="安卓安装超时";break;
            default: reason="安卓安装器未提供明确原因";
        }
        return "安装失败："+reason+"（状态 "+status+"）";
    }
}
