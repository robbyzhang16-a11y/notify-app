package com.robbyzhang.notifyapp;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class PinnedTls {
    static String normalize(String input){
        String pin=input.trim().replace(":","").toLowerCase(Locale.ROOT);
        if(!pin.isEmpty()&&!pin.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("请输入证书的 SHA-256 指纹（64 位十六进制）");
        return pin;
    }

    static X509TrustManager manager(String pin) {
        if(pin.isEmpty())throw new IllegalArgumentException("missing pin");
        return new X509TrustManager(){
            @Override public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            @Override public void checkClientTrusted(X509Certificate[] certs,String authType)throws CertificateException{
                throw new CertificateException("client certificates not accepted");
            }
            @Override public void checkServerTrusted(X509Certificate[] certs,String authType)throws CertificateException{
                if(certs==null||certs.length==0)throw new CertificateException("missing server certificate");
                certs[0].checkValidity();
                try{
                    byte[] digest=MessageDigest.getInstance("SHA-256").digest(certs[0].getEncoded());
                    byte[] expected=new byte[32];
                    for(int i=0;i<expected.length;i++)expected[i]=(byte)Integer.parseInt(pin.substring(i*2,i*2+2),16);
                    if(!MessageDigest.isEqual(digest,expected))throw new CertificateException("certificate pin mismatch");
                }catch(GeneralSecurityException e){throw new CertificateException("server certificate rejected",e);}
            }
        };
    }
    static SSLContext context(X509TrustManager manager)throws GeneralSecurityException{
        SSLContext ctx=SSLContext.getInstance("TLS");
        ctx.init(null,new TrustManager[]{manager},null);
        return ctx;
    }
}
