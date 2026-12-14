package com.robbyzhang.notifyapp;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.Build;
import java.io.*;
import java.net.URI;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

final class Updater {
    static final ExecutorService WORK=Executors.newSingleThreadExecutor();
    static final AtomicBoolean BUSY=new AtomicBoolean(false);
    static final String EVENT="com.robbyzhang.notifyapp.UPDATE_STATE";
    static volatile String state="";
    static volatile Intent confirmation;
    static volatile boolean needsPermission, installPending;
    static void signal(Context c,String stateNow) {
        state=stateNow;
        c.sendBroadcast(new Intent(EVENT).setPackage(c.getPackageName()));
    }
    static void check(Context c) {
        Context app=c.getApplicationContext();
        if(installPending || confirmation!=null || !BUSY.compareAndSet(false,true))return;
        WORK.execute(()->{
            try {run(app);}
            catch(Net.Http e){signal(app,e.code==404?"更新源尚无发布版本":"检查更新失败（HTTP "+e.code+"）");}
            catch(Exception e){signal(app,"更新未完成："+(e instanceof SecurityException?"安装包验证失败或系统未授权":"网络或安装包异常"));}
            finally{BUSY.set(false);}
        });
    }
    private static void run(Context c)throws Exception {
        signal(c,"正在检查更新…");
        JSONObject info=Net.json(Net.RELEASE.resolve("latest/download/version.json"),null,true,32768);
        long next=info.getLong("versionCode");
        PackageManager pm=c.getPackageManager();
        PackageInfo installed=pm.getPackageInfo(c.getPackageName(),signatureFlags());
        if(next<=code(installed)){needsPermission=false;signal(c,"已是最新版本");return;}
        String tag=info.getString("tag");String expected=info.getString("sha256");
        if(!tag.matches("v[0-9]+(?:\\.[0-9]+){1,3}(?:-[A-Za-z0-9.-]{1,24})?")||!expected.matches("[0-9a-fA-F]{64}"))
            throw new IOException("无效的版本信息");
        signal(c,"正在下载新版 "+info.optString("versionName",tag)+"…");
        File apk=new File(c.getCacheDir(),"notify-pending.apk");
        HttpsURLConnection link=Net.open(Net.RELEASE.resolve("download/"+tag+"/notify.apk"),null,true);
        try (InputStream in=link.getInputStream(); FileOutputStream file=new FileOutputStream(apk);
             DigestOutputStream output=new DigestOutputStream(file,MessageDigest.getInstance("SHA-256"))) {
            Net.copy(in,output,64L*1024*1024);
            if(!hex(output.getMessageDigest().digest()).equalsIgnoreCase(expected))throw new SecurityException("SHA-256");
            PackageInfo archive=pm.getPackageArchiveInfo(apk.getAbsolutePath(),signatureFlags());
            if(archive==null || !c.getPackageName().equals(archive.packageName) || next!=code(archive)
                 || !signers(installed).equals(signers(archive)) || signers(installed).isEmpty())throw new SecurityException("package/signature");
            if(!pm.canRequestPackageInstalls()) {
                needsPermission=true; signal(c,"已验证新版；需要允许此 App 安装更新");
                return;
            }
            needsPermission=false;
            commit(c,apk);
        } finally {link.disconnect();apk.delete();}
    }
    @SuppressWarnings("deprecation")
    static int signatureFlags(){return Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;}
    @SuppressWarnings("deprecation")
    static long code(PackageInfo p){return Build.VERSION.SDK_INT>=28?p.getLongVersionCode():p.versionCode;}
    @SuppressWarnings("deprecation")
    static Set<String> signers(PackageInfo p) throws Exception {
        Set<String> result=new HashSet<>(); Signature[] signatures=Build.VERSION.SDK_INT>=28
            ?(p.signingInfo==null?null:p.signingInfo.getApkContentsSigners()):p.signatures;
        if(signatures!=null)for(Signature s:signatures)result.add(hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray())));
        return result;
    }
    static String hex(byte[] digest){
        StringBuilder s=new StringBuilder(); for(byte b:digest)s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();
    }
    private static void commit(Context c,File file) throws Exception {
        PackageInstaller pi=c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(c.getPackageName());p.setSize(file.length());
        if(Build.VERSION.SDK_INT>=31)p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id=pi.createSession(p);
        try(PackageInstaller.Session session=pi.openSession(id)){
            try(InputStream in=new FileInputStream(file);OutputStream out=session.openWrite("base.apk",0,file.length())){
                Net.copy(in,out,file.length()); session.fsync(out);
            }
            Intent intent=new Intent(c,UpdateReceiver.class).setAction(EVENT+".INSTALL_RESULT");
            PendingIntent pending=PendingIntent.getBroadcast(c,id,intent,PendingIntent.FLAG_UPDATE_CURRENT|(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0));
            signal(c,"已验证新版，正在交给安卓安装…");
            installPending=true;
            session.commit(pending.getIntentSender());
        } catch(Exception e){installPending=false;pi.abandonSession(id);throw e;}
    }
}
