package com.example.clocklauncher;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.security.auth.x500.X500Principal;

/** A single-use, local HTTPS editor. Only an explicit action on the phone may apply a candidate. */
public final class StudioServer implements AutoCloseable {
    private static final int MAX_CONFIG = 64 * 1024;
    private static final int MAX_HEADER = 8192;
    private static final int MAX_CLIENTS = 4;
    private static final long LIFETIME = 600_000L;
    private static final String STORE = "AndroidKeyStore";
    private static final String KEY_PREFIX = "clocklauncher.studio.";
    private static final String PROCESS = KEY_PREFIX + java.util.UUID.randomUUID() + ".";
    private final String alias = PROCESS + java.util.UUID.randomUUID();
    private final Context context;
    private final ConnectivityManager connectivity;
    private final Consumer<String> publish;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SecureRandom random = new SecureRandom();
    private final ExecutorService clients = Executors.newFixedThreadPool(MAX_CLIENTS);
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);
    private final Set<SSLSocket> open = new HashSet<>();
    private String config, code, token;
    private volatile boolean closed;
    private boolean started;
    private SSLServerSocket listener;
    private Network network;
    private LinkAddress local;
    private String host, origin;
    private long deadline, nextPair, nextPublish;
    private int badCodes, badTokens;

    public StudioServer(Context context, String currentConfig, Consumer<String> onPublish) {
        this.context = context.getApplicationContext();
        connectivity = this.context.getSystemService(ConnectivityManager.class);
        config = currentConfig;
        publish = onPublish;
        timer.setRemoveOnCancelPolicy(true);
    }

    /** Call off the UI thread. Never log the return value. */
    public String start() throws Exception {
        synchronized (this) {
            if (started || closed) throw new IOException("编辑会话已结束");
            started = true;
        }
        SSLServerSocket server = null;
        try {
            chooseAddress();
            String ip = local.getAddress().getHostAddress();
            String initial;
            synchronized (this) { initial = config; }
            if (initial == null || bytes(initial).length > MAX_CONFIG) throw new IOException("配置过大或不可用");
            String normalized = new JSONObject(initial).toString();
            X509ExtendedKeyManager identity = makeIdentity(ip);
            SSLContext tls = SSLContext.getInstance("TLS");
            tls.init(new KeyManager[]{identity}, null, random);
            server = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket();
            ArrayList<String> protocols = new ArrayList<>(Arrays.asList(server.getSupportedProtocols()));
            protocols.retainAll(Arrays.asList("TLSv1.2", "TLSv1.3"));
            server.setEnabledProtocols(protocols.toArray(new String[0]));
            server.bind(new InetSocketAddress(local.getAddress(), 0), MAX_CLIENTS);
            String fingerprint = fingerprint(identity.getCertificateChain(alias)[0]);
            synchronized (this) {
                if (closed) throw new IOException("编辑会话已结束");
                listener = server;
                host = ip + ":" + server.getLocalPort();
                origin = "https://" + host;
                config = normalized;
                code = String.format(Locale.US, "%05d%05d", random.nextInt(100000), random.nextInt(100000));
                deadline = SystemClock.elapsedRealtime() + LIFETIME;
                timer.schedule(this::close, LIFETIME, TimeUnit.MILLISECONDS);
                new Thread(this::accept, "Studio HTTPS").start();
                return origin + "/#pair\n\n配对码：" + code + "\n单次配对，服务 10 分钟后关闭。\n\n"
                        + "自签名证书 SHA-256 指纹：\n" + fingerprint
                        + "\n\n请先在浏览器中核对证书指纹，完全一致后再继续并输入配对码。";
            }
        } catch (Exception e) {
            if (server != null) try { server.close(); } catch (IOException ignored) { }
            close();
            // close() may have been called before key generation completed.
            deleteIdentity();
            throw e;
        }
    }

    private void chooseAddress() throws IOException {
        Network active = connectivity.getActiveNetwork();
        ArrayList<Network> networks = new ArrayList<>();
        if (active != null) networks.add(active);
        Collections.addAll(networks, connectivity.getAllNetworks());
        for (Network n : networks) {
            NetworkCapabilities caps = connectivity.getNetworkCapabilities(n);
            if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            LinkProperties props = connectivity.getLinkProperties(n);
            if (props == null) continue;
            for (LinkAddress address : props.getLinkAddresses()) {
                InetAddress ip = address.getAddress();
                if (ip instanceof Inet4Address && ip.isSiteLocalAddress() && address.getPrefixLength() >= 8) {
                    network = n;
                    local = address;
                    return;
                }
            }
        }
        throw new IOException("请先连接具有私有 IPv4 地址的 Wi-Fi 或有线局域网");
    }

    private boolean sameSubnet(InetAddress peer) {
        if (!(peer instanceof Inet4Address) || !peer.isSiteLocalAddress()) return false;
        int mask = -1 << (32 - local.getPrefixLength());
        return (ByteBuffer.wrap(peer.getAddress()).getInt() & mask)
                == (ByteBuffer.wrap(local.getAddress().getAddress()).getInt() & mask);
    }

    private X509ExtendedKeyManager makeIdentity(String ip) throws Exception {
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        // Clean up ephemeral keys left behind by a previous process killed by Android.
        for (String name : Collections.list(store.aliases())) {
            if (name.startsWith(KEY_PREFIX) && !name.startsWith(PROCESS)) store.deleteEntry(name);
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE);
        long now = System.currentTimeMillis();
        generator.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(new java.security.spec.ECGenParameterSpec("secp256r1"))
                .setCertificateSubject(new X500Principal("CN=" + ip))
                .setCertificateSerialNumber(new BigInteger(120, random).add(BigInteger.ONE))
                .setCertificateNotBefore(new Date(now - 300_000L)).setCertificateNotAfter(new Date(now + 3600_000L))
                // Conscrypt passes the already-hashed TLS transcript to AndroidKeyStore.
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                .build());
        PrivateKey key = generator.generateKeyPair().getPrivate();
        X509Certificate cert = (X509Certificate) store.getCertificate(alias);
        cert.verify(cert.getPublicKey());
        return new X509ExtendedKeyManager() {
            @Override public String chooseServerAlias(String type, Principal[] issuers, Socket socket) {
                return "EC".equalsIgnoreCase(type) ? alias : null;
            }
            @Override public String chooseEngineServerAlias(String type, Principal[] issuers,
                                                            javax.net.ssl.SSLEngine engine) {
                return chooseServerAlias(type, issuers, null);
            }
            @Override public String[] getServerAliases(String type, Principal[] issuers) {
                return "EC".equalsIgnoreCase(type) ? new String[]{alias} : null;
            }
            @Override public X509Certificate[] getCertificateChain(String name) {
                return alias.equals(name) ? new X509Certificate[]{cert} : null;
            }
            @Override public PrivateKey getPrivateKey(String name) { return alias.equals(name) ? key : null; }
            @Override public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) { return null; }
            @Override public String[] getClientAliases(String type, Principal[] issuers) { return null; }
        };
    }

    private static String fingerprint(X509Certificate cert) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
        StringBuilder out = new StringBuilder();
        for (byte b : digest) {
            if (out.length() > 0) out.append(':');
            out.append(String.format(Locale.US, "%02X", b & 255));
        }
        return out.toString();
    }

    private boolean expired() { return closed || SystemClock.elapsedRealtime() >= deadline; }

    private void accept() {
        long window = 0;
        int count = 0;
        try {
            while (!expired()) {
                SSLSocket socket = (SSLSocket) listener.accept();
                long now = SystemClock.elapsedRealtime();
                if (now - window >= 10_000) { window = now; count = 0; }
                synchronized (this) {
                    if (expired() || !sameSubnet(socket.getInetAddress()) || open.size() >= MAX_CLIENTS || ++count > 36) {
                        stop(socket);
                        continue;
                    }
                    open.add(socket);
                }
                LinkProperties properties = connectivity.getLinkProperties(network);
                if (properties == null || !properties.getLinkAddresses().contains(local)) break;
                ScheduledFuture<?> timeout = timer.schedule(() -> stop(socket), 10, TimeUnit.SECONDS);
                clients.execute(() -> {
                    try {
                        socket.setSoTimeout(4000);
                        socket.startHandshake();
                        serve(socket);
                    } catch (IOException | RuntimeException ignored) {
                        // Do not log raw requests, credentials or private configuration.
                    } finally {
                        timeout.cancel(false);
                        stop(socket);
                        synchronized (StudioServer.this) { open.remove(socket); }
                    }
                });
            }
        } catch (IOException | RejectedExecutionException | SecurityException ignored) {
            // Closed or network lost.
        } finally { close(); }
    }

    private void serve(SSLSocket socket) throws IOException {
        InputStream input = new BufferedInputStream(socket.getInputStream());
        OutputStream output = socket.getOutputStream();
        byte[] header = new byte[MAX_HEADER];
        int n = 0;
        for (;;) {
            if (n == MAX_HEADER) { error(output, 431); return; }
            int b = input.read();
            if (b < 0) return;
            if (b != 13 && b != 10 && (b < 32 || b > 126)) { error(output, 400); return; }
            header[n++] = (byte) b;
            if (n >= 4 && header[n-4] == 13 && header[n-3] == 10 && header[n-2] == 13 && b == 10) break;
        }
        String[] lines = new String(header, 0, n - 4, StandardCharsets.US_ASCII).split("\r\n");
        String[] first = lines[0].split(" ", -1);
        if (first.length != 3 || !"HTTP/1.1".equals(first[2]) || lines.length > 64) { error(output, 400); return; }
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon < 1 || lines[i].indexOf('\r') >= 0 || lines[i].indexOf('\n') >= 0) { error(output, 400); return; }
            String key = lines[i].substring(0, colon).toLowerCase(Locale.US);
            if (!key.matches("[a-z0-9-]+") || headers.put(key, lines[i].substring(colon + 1).trim()) != null) {
                error(output, 400); return;
            }
        }
        boolean post = "POST".equals(first[0]);
        String site = headers.get("sec-fetch-site");
        if (expired() || !host.equals(headers.get("host"))
                || ((post || headers.containsKey("origin")) && !origin.equals(headers.get("origin")))
                || (site != null && !"same-origin".equals(site) && !("none".equals(site) && !post))) {
            error(output, 403); return;
        }
        String length = headers.getOrDefault("content-length", "0");
        if (headers.containsKey("transfer-encoding") || headers.containsKey("content-encoding")
                || headers.containsKey("expect") || !length.matches("[0-9]{1,7}")) { error(output, 400); return; }
        int size = Integer.parseInt(length);
        String path = first[1];
        if ("GET".equals(first[0]) && size == 0) {
            switch (path) {
                case "/": asset(output, "index.html", "text/html"); return;
                case "/app.js": asset(output, "app.js", "text/javascript"); return;
                case "/style.css": asset(output, "style.css", "text/css"); return;
                default: error(output, 404); return;
            }
        }
        boolean pair = "/pair".equals(path);
        if (!post || (!pair && !"/publish".equals(path))) { error(output, 405); return; }
        if (size <= 0 || size > (pair ? 32 : MAX_CONFIG)) { error(output, 413); return; }
        String mime = headers.getOrDefault("content-type", "").toLowerCase(Locale.US);
        if (!mime.matches((pair ? "text/plain" : "application/json") + "(?: *; *charset=utf-8)?")) {
            error(output, 415); return;
        }
        byte[] body = new byte[size];
        for (int pos = 0; pos < size;) {
            int count = input.read(body, pos, size - pos);
            if (count < 0) return;
            pos += count;
        }
        String raw = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        int status = 200;
        String response = "{}";
        boolean lock = false;
        synchronized (this) {
            long now = SystemClock.elapsedRealtime();
            if (expired() || badCodes >= 5 || badTokens >= 8) status = 403;
            else if (pair) {
                if (code == null) status = 409;
                else if (now < nextPair) status = 429;
                else if (!MessageDigest.isEqual(bytes(code), body)) {
                    nextPair = now + 1500L;
                    lock = ++badCodes >= 5;
                    status = 403;
                } else {
                    code = null;
                    byte[] secret = new byte[32];
                    random.nextBytes(secret);
                    token = Base64.encodeToString(secret, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
                    response = "{\"token\":\"" + token + "\",\"config\":" + config + "}";
                    config = null;
                }
            } else if (token == null || !MessageDigest.isEqual(bytes("Bearer " + token), bytes(headers.getOrDefault("authorization", "")))) {
                lock = ++badTokens >= 8;
                status = 401;
            } else if (now < nextPublish) status = 429;
            else {
                nextPublish = now + 2500L;
                main.post(() -> { if (!expired()) publish.accept(raw); });
                status = 202;
            }
        }
        try { send(output, status, "application/json", bytes(response)); }
        finally { if (lock) close(); }
    }

    private void asset(OutputStream output, String name, String type) throws IOException {
        try (InputStream stream = context.getAssets().open("studio/" + name)) {
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = stream.read(buffer)) != -1) {
                if (data.size() + n > 1024 * 1024) throw new IOException();
                data.write(buffer, 0, n);
            }
            send(output, 200, type, data.toByteArray());
        }
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static void error(OutputStream output, int status) throws IOException {
        send(output, status, "application/json", bytes("{}"));
    }

    private static void send(OutputStream output, int status, String type, byte[] data) throws IOException {
        String response = "HTTP/1.1 " + status + (status < 300 ? " OK" : " Error") + "\r\n"
                + "Content-Type: " + type + "; charset=utf-8\r\nContent-Length: " + data.length + "\r\n"
                + "Connection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n"
                + "X-Frame-Options: DENY\r\nX-Content-Type-Options: nosniff\r\nCross-Origin-Resource-Policy: same-origin\r\n"
                + "Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                + "img-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n\r\n";
        output.write(bytes(response));
        output.write(data);
        output.flush();
    }

    private static void stop(Socket socket) {
        try { socket.close(); } catch (IOException ignored) { }
    }

    private void deleteIdentity() {
        try {
            KeyStore store = KeyStore.getInstance(STORE);
            store.load(null);
            store.deleteEntry(alias);
        } catch (Exception ignored) { /* The next process cleans up leftover keys. */ }
    }

    @Override public void close() {
        ArrayList<SSLSocket> sockets;
        synchronized (this) {
            if (closed) return;
            closed = true;
            config = code = token = null;
            main.removeCallbacksAndMessages(null);
            sockets = new ArrayList<>(open);
            open.clear();
            if (listener != null) try { listener.close(); } catch (IOException ignored) { }
        }
        timer.shutdownNow();
        clients.shutdownNow();
        for (Socket socket : sockets) stop(socket);
        new Thread(this::deleteIdentity, "Studio key cleanup").start();
    }
}
