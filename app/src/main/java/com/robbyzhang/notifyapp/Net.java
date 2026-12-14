package com.robbyzhang.notifyapp;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import java.security.cert.CertificateException;
import java.net.URI;
import java.net.URL;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

final class Net {
    static final URI RELEASE=URI.create("https://github.com/robbyzhang16-a11y/notify-app/releases/");
    static class Http extends IOException { final int code; Http(int code){super("HTTP "+code);this.code=code;} }
    static boolean trusted(URI u) {
        String h=u.getHost();
        return "https".equalsIgnoreCase(u.getScheme()) && u.getUserInfo()==null && u.getPort()==-1 &&
             ("github.com".equalsIgnoreCase(h) || "release-assets.githubusercontent.com".equalsIgnoreCase(h)
              || "objects.githubusercontent.com".equalsIgnoreCase(h) || "github-releases.githubusercontent.com".equalsIgnoreCase(h));
    }
    static HttpsURLConnection open(URI u,String code,boolean release) throws Exception {
        return open(u,code,release,false,"");
    }
    private static HttpsURLConnection open(URI u,String code,boolean release,boolean allowIpTestCertificate,String pin) throws Exception {
        boolean trustException=false;
        for(int i=0;i<6;i++){
            if(!"https".equalsIgnoreCase(u.getScheme()) || (release && !trusted(u)))throw new IOException("不受信任的地址");
            HttpsURLConnection c=(HttpsURLConnection)new URL(u.toASCIIString()).openConnection();
            if(!release && !pin.isEmpty())c.setSSLSocketFactory(PinnedTls.context(PinnedTls.manager(pin)).getSocketFactory());
            else if(trustException) IpTls.allowAnyCertificate(c,u);
            c.setInstanceFollowRedirects(false); c.setConnectTimeout(8000);c.setReadTimeout(12000);
            c.setRequestProperty("Accept","application/json, application/octet-stream");c.setRequestProperty("Cache-Control","no-cache");
            if(code!=null && !code.isEmpty())c.setRequestProperty("X-Access-Code",code);
            int status;
            try {status=c.getResponseCode();}
            catch(Exception e){
                c.disconnect();
                if(pin.isEmpty() && !trustException && IpTls.permitted(u,release,allowIpTestCertificate) && certificateFailure(e)){
                    trustException=true;
                    continue; // TLS failed before the HTTP request could be sent.
                }
                throw e;
            }
            if(status==200)return c;
            String redirect=c.getHeaderField("Location");c.disconnect();
            if(release && status>=300 && status<400 && redirect!=null){u=u.resolve(redirect);continue;}
            throw new Http(status);
        }
        throw new IOException("重定向过多");
    }
    private static boolean certificateFailure(Exception e){
        if(e instanceof SSLPeerUnverifiedException)return true;
        if(!(e instanceof SSLHandshakeException))return false;
        for(Throwable t=e;t!=null;t=t.getCause()) if(t instanceof CertificateException)return true;
        return false;
    }
    static JSONObject json(URI url,String code,boolean release,int cap) throws Exception {
        return json(url,code,release,cap,false);
    }
    static JSONObject json(URI url,String code,boolean release,int cap,boolean allowIpTestCertificate) throws Exception {
        return json(url,code,release,cap,allowIpTestCertificate,"");
    }
    static JSONObject json(URI url,String code,boolean release,int cap,boolean allowIpTestCertificate,String pin) throws Exception {
        HttpsURLConnection c=open(url,code,release,allowIpTestCertificate,pin);
        try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
            copy(in,out,cap);return new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
        }finally{c.disconnect();}
    }
    static long copy(InputStream in,OutputStream out,long cap) throws IOException {
        byte[] buf=new byte[32768]; long total=0;int n;
        while((n=in.read(buf))!=-1){total+=n;if(total>cap)throw new IOException("响应超出大小限制");out.write(buf,0,n);}return total;
    }
}
