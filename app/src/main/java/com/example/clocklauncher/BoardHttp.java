package com.example.clocklauncher;

import org.json.JSONObject;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** Read-only v1 transport. Validate the actual DNS answers consumed by the socket. */
final class BoardHttp {
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).proxy(Proxy.NO_PROXY)
            .protocols(java.util.Collections.singletonList(Protocol.HTTP_1_1))
            .dns(BoardHttp::resolve).retryOnConnectionFailure(false)
            .callTimeout(8, TimeUnit.SECONDS).build();

    private static List<InetAddress> resolve(String host) throws UnknownHostException {
        List<InetAddress> addresses = Dns.SYSTEM.lookup(host);
        for (InetAddress ip : addresses) {
            byte[] b = ip.getAddress();
            int a = b[0] & 255, n = b[1] & 255;
            if (ip.isAnyLocalAddress() || ip.isSiteLocalAddress() || ip.isLoopbackAddress() ||
                    ip.isLinkLocalAddress() || ip.isMulticastAddress() ||
                    (b.length == 4 ? a == 0 || a >= 224 || (a == 100 && n >= 64 && n < 128) ||
                            (a == 198 && (n == 18 || n == 19)) || (a == 192 && n == 0) :
                            (a & 224) != 32 || (a == 32 && (n == 2 || n == 1 && b[2] == 0))))
                throw new UnknownHostException("仅允许公网地址");
        }
        return addresses;
    }

    static Call request(String url) {
        BoardSpec.url(url);
        return CLIENT.newCall(new Request.Builder().url(url).header("Accept", "application/json").build());
    }

    static String read(Call call) throws Exception {
        try (Response response = call.execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null || body.contentLength() > BoardSpec.LIMIT)
                throw new IOException("请求失败或内容过大");
            return BoardSpec.read(body.byteStream());
        }
    }

    static Object value(JSONObject root, String path) {
        Object current = root;
        for (String segment : path.substring(2).split("\\.")) {
            if (!(current instanceof JSONObject)) return null;
            current = ((JSONObject)current).opt(segment);
        }
        if (current instanceof String && ((String)current).length() <= 120 || current instanceof Boolean) return current;
        if (current instanceof Number && Double.isFinite(((Number)current).doubleValue())) return current;
        return null;
    }
}
