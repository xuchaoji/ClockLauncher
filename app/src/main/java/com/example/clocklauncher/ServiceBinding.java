package com.example.clocklauncher;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.*;
import okhttp3.*;

/** An explicit local binding, never populated by dashboard JSON or exported to Studio. */
final class ServiceBinding {
    private static final String ALIAS = "clocklauncher.metrics.v1";
    final String url, fingerprint;
    private final String token;
    private final String raw;
    ServiceBinding(String json) throws Exception {
        JSONObject obj = BoardSpec.object(json);
        raw = json;
        url = obj.getString("url");
        fingerprint = obj.getString("sha256");
        token = obj.getString("token");
        if (obj.length()!=3 || !fingerprint.matches("[0-9a-f]{64}") || !token.matches("[0-9a-f]{64}") ||
                !url.matches("https://[0-9]{1,3}(\\.[0-9]{1,3}){3}:[1-9][0-9]{0,4}/v1/metrics")) throw new IOException();
        URI uri = URI.create(url);
        if (uri.getHost() == null || uri.getPort() > 65535) throw new IOException();
        InetAddress address = InetAddress.getByName(uri.getHost());
        if (!address.getHostAddress().equals(uri.getHost()) ||
                !(address.isSiteLocalAddress() || uri.getHost().equals("127.0.0.1"))) throw new IOException();
    }
    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "metrics.v1"));
    }
    private static KeyStore store() throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        return keys;
    }
    static boolean exists(Context context) { return file(context).getBaseFile().isFile(); }
    static synchronized void forget(Context context) throws Exception {
        file(context).delete();
        store().deleteEntry(ALIAS);
    }
    static synchronized ServiceBinding load(Context context) throws Exception {
        byte[] sealed = file(context).readFully();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, store().getKey(ALIAS,null), new GCMParameterSpec(128,sealed,0,12));
        return new ServiceBinding(new String(cipher.doFinal(sealed,12,sealed.length-12), StandardCharsets.UTF_8));
    }
    void save(Context context) throws Exception {
        synchronized (ServiceBinding.class) {
            Key key = store().getKey(ALIAS,null);
            if (key == null) {
                KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
                key = generator.generateKey();
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key);
            byte[] encrypted = cipher.doFinal(raw.getBytes(StandardCharsets.UTF_8));
            AtomicFile file = file(context);
            FileOutputStream stream = file.startWrite();
            try {
                stream.write(cipher.getIV()); stream.write(encrypted); file.finishWrite(stream);
            } catch (IOException e) { file.failWrite(stream); throw e; }
        }
    }
    OkHttpClient client() throws Exception {
        // Private CA of one: the exact leaf explicitly paired on the phone. OkHttp also checks the IP SAN.
        X509TrustManager trust = new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] chain,String type) throws CertificateException { throw new CertificateException(); }
            public void checkServerTrusted(X509Certificate[] chain,String type) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException();
                chain[0].checkValidity();
                try {
                    StringBuilder hex = new StringBuilder();
                    for (byte b : MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()))
                        hex.append(String.format(Locale.US,"%02x",b & 255));
                    if (!fingerprint.contentEquals(hex)) throw new CertificateException();
                } catch (NoSuchAlgorithmException e) { throw new CertificateException(e); }
            }
        };
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null,new TrustManager[]{trust},null);
        return new OkHttpClient.Builder().sslSocketFactory(tls.getSocketFactory(),trust)
                .proxy(Proxy.NO_PROXY).retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
                .callTimeout(6, TimeUnit.SECONDS).build();
    }
    Call request(OkHttpClient client) {
        return client.newCall(new Request.Builder().url(url).header("Authorization","Bearer " + token).build());
    }
}
