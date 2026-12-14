package com.robbyzhang.notifyapp;
import java.net.URI;
import javax.net.ssl.SSLException;
final class IpTlsSmoke {
    public static void main(String[] args) throws Exception {
        URI endpoint=URI.create(args[0]+"/api/v1/messages");
        if(!IpTls.permitted(endpoint,false,true) ||
           !IpTls.permitted(URI.create("https://[2001:db8::1]/api/v1/messages"),false,true) ||
           !IpTls.permitted(URI.create("https://198.51.100.4/api/v1/messages"),false,true) ||
           IpTls.permitted(endpoint,true,true) ||
           IpTls.permitted(endpoint,false,false) ||
           IpTls.permitted(URI.create("https://github.com/api/v1/messages"),false,true) ||
           IpTls.permitted(URI.create(args[0]+"/releases/latest"),false,true))
            throw new AssertionError("Unexpected exception scope");
        try{
            Net.json(endpoint,"test-code",false,2048,false);
            throw new AssertionError("Strict opt-out unexpectedly accepted self-signed certificate");
        }catch(SSLException expected){}
        if(!Net.json(endpoint,"test-code",false,2048,true).getBoolean("ok"))
            throw new AssertionError("IP test did not receive authenticated JSON");
        System.out.println("Self-signed HTTPS: strict rejected; IP exception allowed; non-message/hostname/release disallowed.");
    }
}
