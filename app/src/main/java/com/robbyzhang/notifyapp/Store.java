package com.robbyzhang.notifyapp;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.security.keystore.*;
import android.util.Base64;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

final class Store extends SQLiteOpenHelper {
    static final String DEMO = "demo";
    static final String KEY = "notify_read_code";
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("settings",0); }
    static String endpoint(Context c) { return prefs(c).getString("endpoint",""); }
    static String source(Context c) { String url=endpoint(c); return url.isEmpty()?DEMO:url; }
    static long delay(Context c) { return prefs(c).getLong("seconds",5)*1000; }
    static boolean acceptIpCertificates(Context c) {return prefs(c).getBoolean("accept_ip_certificates",true);}
    static long lastSuccessfulSync(Context c,String endpoint) {
        return endpoint.isEmpty()?0:prefs(c).getLong("last_sync:"+endpoint,0);
    }
    static void markSuccessfulSync(Context c,String endpoint,long epochMillis) {
        prefs(c).edit().putLong("last_sync:"+endpoint,epochMillis).apply();
    }
    static String certificatePin(Context c,String url){return prefs(c).getString("certificate_pin:"+url,"");}
    static boolean paused(Context c) { return prefs(c).getBoolean("paused",false); }
    static String normalize(String s) throws Exception {
        URI u=new URI(s.trim());
        String path=u.getRawPath();
        if(!"https".equalsIgnoreCase(u.getScheme()) || u.getHost()==null || u.getUserInfo()!=null || u.getRawQuery()!=null ||
            u.getFragment()!=null || (path!=null && !path.isEmpty() && !"/".equals(path) && !"/api/v1/messages".equals(path)))
            throw new IllegalArgumentException("请输入 HTTPS 后台地址，或完整的 /api/v1/messages 地址");
        return new URI("https",null,u.getHost().toLowerCase(Locale.ROOT),u.getPort(),"/api/v1/messages",null,null).toASCIIString();
    }
    private static KeyStore keyStore() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore"); ks.load(null); return ks;
    }
    private static javax.crypto.SecretKey key(boolean create) throws Exception {
        KeyStore ks=keyStore(); java.security.Key existing=ks.getKey(KEY,null);
        if(existing!=null) return (javax.crypto.SecretKey)existing;
        if(!create) throw new IllegalStateException("验证码需要重新输入");
        KeyGenerator generator=KeyGenerator.getInstance("AES","AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
    static void save(Context c,String url,String code,long delay,boolean acceptIpCertificates) throws Exception {
        SharedPreferences.Editor p=prefs(c).edit().putString("endpoint",url).putLong("seconds",delay).putBoolean("accept_ip_certificates",acceptIpCertificates).putBoolean("paused",false);
        if(code.isEmpty()) p.remove("code").remove("iv");
        else {
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE,key(true));
            p.putString("code",Base64.encodeToString(cipher.doFinal(code.getBytes(StandardCharsets.US_ASCII)),Base64.NO_WRAP))
                    .putString("iv",Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP));
        }
        if(!p.commit()) throw new IllegalStateException("无法保存设置");
    }
    static String accessCode(Context c) throws Exception {
        SharedPreferences p=prefs(c);
        String value=p.getString("code",null);
        if(value==null) return "";
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,Base64.decode(p.getString("iv",""),Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(value,Base64.NO_WRAP)),StandardCharsets.US_ASCII);
    }
    static final class Entry {
        final String time, body;
        final boolean read;
        Entry(String time,String body,boolean read){this.time=time;this.body=body;this.read=read;}
    }
    Store(Context c){ super(c.getApplicationContext(),"inbox.db",null,1); }
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE inbox(source TEXT NOT NULL, time TEXT NOT NULL, body TEXT NOT NULL, seen INTEGER NOT NULL, PRIMARY KEY(source,time)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE checkpoint(source TEXT PRIMARY KEY, time TEXT NOT NULL) WITHOUT ROWID");
    }
    public void onUpgrade(SQLiteDatabase db,int old,int next){}
    String checkpoint(String source) {
        try(Cursor q=getReadableDatabase().rawQuery("SELECT time FROM checkpoint WHERE source=?",new String[]{source})) {
            return q.moveToFirst()?q.getString(0):null;
        }
    }
    void savePage(String source,List<Entry> page,String checkpoint,boolean first) {
        SQLiteDatabase db=getWritableDatabase(); db.beginTransaction();
        try {
            for(Entry e:page) {
                ContentValues v=new ContentValues();v.put("source",source);v.put("time",e.time);v.put("body",e.body);v.put("seen",first?1:0);
                db.insertWithOnConflict("inbox",null,v,SQLiteDatabase.CONFLICT_IGNORE);
            }
            ContentValues v=new ContentValues();v.put("source",source);v.put("time",checkpoint);
            if(db.insertWithOnConflict("checkpoint",null,v,SQLiteDatabase.CONFLICT_REPLACE)<0) throw new IllegalStateException("checkpoint");
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }
    List<Entry> list(String source) {
        ArrayList<Entry> result=new ArrayList<>();
        try(Cursor q=getReadableDatabase().rawQuery("SELECT time,body,seen FROM inbox WHERE source=? ORDER BY time DESC LIMIT 250",new String[]{source})) {
            while(q.moveToNext()) result.add(new Entry(q.getString(0),q.getString(1),q.getInt(2)!=0));
        }
        return result;
    }
    Entry get(String source,String at) {
        try(Cursor q=getReadableDatabase().rawQuery("SELECT body,seen FROM inbox WHERE source=? AND time=?",new String[]{source,at})) {
            return q.moveToFirst()?new Entry(at,q.getString(0),q.getInt(1)!=0):null;
        }
    }
    void read(String source,String at) {
        ContentValues v=new ContentValues();v.put("seen",1);
        getWritableDatabase().update("inbox",v,"source=? AND time=?",new String[]{source,at});
    }
    void demo() {
        if(checkpoint(DEMO)!=null)return;
        String time=Sync.timestamp(java.time.Instant.now().toString());
        savePage(DEMO,Collections.singletonList(new Entry(time,
            "# 欢迎使用通知收件箱\n\n这是一条**本地示例**，还没有连接后台。\n\n- 点「设置」配置 HTTPS 地址和验证码\n- 消息支持 Markdown、[链接](https://www.markdownguide.org/)和代码块\n\n```text\n接口就绪后，消息会自动同步。\n```",false)),time,false);
    }
}
