package com.robbyzhang.notifyapp;

import android.app.*;
import android.content.*;
import android.content.pm.*;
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
            try{run(app);}
            finally{BUSY.set(false);}
        });
    }
    private static void run(Context c) {
        String stage="读取版本信息";
        File apk=null;
        HttpsURLConnection link=null;
        try {
            needsPermission=false;
            signal(c,"正在检查更新…");
            JSONObject info=Net.json(Net.RELEASE.resolve("latest/download/version.json"),null,true,32768);
            long next=info.getLong("versionCode");
            if(next<=0)throw new UpdateDiagnostics.Problem("版本号无效");

            stage="读取当前 App 版本";
            PackageManager pm=c.getPackageManager();
            PackageInfo installed=pm.getPackageInfo(c.getPackageName(),signatureFlags());
            if(next<=code(installed)){signal(c,"已是最新版本");return;}

            stage="读取版本信息";
            String tag=info.getString("tag");String expected=info.getString("sha256");
            if(!tag.matches("v[0-9]+(?:\\.[0-9]+){1,3}(?:-[A-Za-z0-9.-]{1,24})?"))
                throw new UpdateDiagnostics.Problem("发布标签格式无效");
            if(!expected.matches("[0-9a-fA-F]{64}"))
                throw new UpdateDiagnostics.Problem("SHA-256 格式无效");

            signal(c,"正在下载新版 "+info.optString("versionName",tag)+"…");
            stage="准备下载";
            apk=File.createTempFile("notify-update-", ".apk", c.getCacheDir());
            stage="下载 APK";
            link=Net.open(Net.RELEASE.resolve("download/"+tag+"/notify.apk"),null,true);
            try (InputStream in=link.getInputStream();
                 DigestOutputStream output=new DigestOutputStream(new FileOutputStream(apk),MessageDigest.getInstance("SHA-256"))) {
                Net.copy(in,output,64L*1024*1024);
                stage="校验下载文件";
                if(!hex(output.getMessageDigest().digest()).equalsIgnoreCase(expected))
                    throw new UpdateDiagnostics.Problem("APK 的 SHA-256 不匹配");
            }

            stage="校验安装包";
            PackageInfo archive=pm.getPackageArchiveInfo(apk.getAbsolutePath(),signatureFlags());
            UpdateDiagnostics.requirePackage(archive!=null, archive==null?null:archive.packageName,
                    c.getPackageName(),archive==null?-1:code(archive),next,
                    archive==null?Collections.emptySet():signers(archive),signers(installed));
            stage="检查安装权限";
            if(!pm.canRequestPackageInstalls()) {
                needsPermission=true; signal(c,"更新需要权限：请允许此 App 安装未知应用");
                return;
            }
            stage="提交给安卓安装器";
            commit(c,apk);
        } catch(Net.Http e){
            signal(c,UpdateDiagnostics.http(stage,e.code));
        } catch(org.json.JSONException e){
            signal(c,stage+"失败：version.json 无法解析或缺少必需字段");
        } catch(Exception e){
            signal(c,UpdateDiagnostics.format(stage,e));
        } finally {
            if(link!=null)link.disconnect();
            if(apk!=null)apk.delete();
        }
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
        } catch(Exception e){installPending=false;try{pi.abandonSession(id);}catch(RuntimeException ignored){}throw e;}
    }
}
