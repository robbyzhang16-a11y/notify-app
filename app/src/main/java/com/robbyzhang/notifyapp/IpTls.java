package com.robbyzhang.notifyapp;

import java.net.URI;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class IpTls {
    private IpTls() {}

    static boolean permitted(URI target, boolean release, boolean enabled) {
        if (release || !enabled || !("https".equalsIgnoreCase(target.getScheme())) ||
                target.getUserInfo()!=null || !"/api/v1/messages".equals(target.getRawPath())) return false;
        return ipLiteral(target.getHost());
    }

    static boolean ipLiteral(String host) {
        if (host == null) return false;
        // URI.getHost() returns a bracketed IPv6 literal only after URI syntax validation.
        if (host.startsWith("[") && host.endsWith("]"))
            return host.indexOf(':') >= 0 && host.indexOf('%') < 0;
        String[] fields=host.split("\\.",-1);
        if(fields.length!=4) return false;
        for(String part:fields) {
            if(!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part)>255) return false;
        }
        return true;
    }

    static void allowAnyCertificate(HttpsURLConnection c, URI target) throws Exception {
        if(!permitted(target,false,true)) throw new IllegalArgumentException("Expected an IP-address message endpoint");
        String expectedHost=target.getHost();
        X509TrustManager personalIpOverride=new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            public void checkClientTrusted(X509Certificate[] chain,String type) throws CertificateException {
                throw new CertificateException("Client authentication is not supported here");
            }
            public void checkServerTrusted(X509Certificate[] chain,String type) throws CertificateException {
                if(chain==null || chain.length==0)throw new CertificateException("Missing server certificate");
            }
        };
        SSLContext context=SSLContext.getInstance("TLS");
        context.init(null,new TrustManager[]{personalIpOverride},null);
        c.setSSLSocketFactory(context.getSocketFactory());
        // Do not set a process-wide verifier or permit a change to another endpoint.
        c.setHostnameVerifier((name,session)->name!=null && (expectedHost.equalsIgnoreCase(name) ||
                (expectedHost.startsWith("[") && expectedHost.substring(1,expectedHost.length()-1).equalsIgnoreCase(name))));
    }
}
