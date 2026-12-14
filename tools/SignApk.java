import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;

class SignApk {
    public static void main(String[] a) throws Exception {
        char[] pass=Files.readString(Path.of(a[3])).strip().toCharArray();
        KeyStore ks=KeyStore.getInstance("PKCS12");
        try(InputStream in=Files.newInputStream(Path.of(a[2]))){ks.load(in,pass);}
        var certs=Arrays.stream(ks.getCertificateChain("notify")).map(X509Certificate.class::cast).toList();
        var config=new ApkSigner.SignerConfig.Builder("Notify",(PrivateKey)ks.getKey("notify",pass),certs).build();
        new ApkSigner.Builder(List.of(config)).setInputApk(new File(a[0])).setOutputApk(new File(a[1]))
            .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(true).setV4SigningEnabled(false).build().sign();
        var verified=new ApkVerifier.Builder(new File(a[1])).build().verify();
        if(!verified.isVerified())throw new IllegalStateException(verified.getAllErrors().toString());
        System.out.println("Signer SHA-256: "+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(verified.getSignerCertificates().get(0).getEncoded())));
    }
}
