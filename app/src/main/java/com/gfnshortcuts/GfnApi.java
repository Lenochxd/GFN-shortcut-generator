package com.gfnshortcuts;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** GeForce NOW endpoints: device login, the public game list, and the catalog (UUID) lookup. */
public class GfnApi {
    // OpenNOW's Steam Deck client id and the default NVIDIA idp, used for the device flow.
    public static final String CLIENT_ID = "q61ddeJrVt7O90Nl-P-N7I36yctih4Ml6FyXLrb6j-U";
    public static final String IDP_ID = "PDiAhv2kJTFeQ7WOPqiQ2tRZ7lGhR2X11dXvM4TZSxg";
    public static final String LCARS_CLIENT_ID = "ec7e38d4-03af-4b58-b131-cfb0495903ab";
    public static final String SCOPE = "openid consent email tk_client age";

    public static final String PUBLIC_LIST_URL =
            "https://static.nvidiagrid.net/supported-public-game-list/locales/gfnpc-en-US.json";
    public static final String GRAPHQL_URL = "https://apps.gxn.nvidia.com/graphql";
    public static final String SERVER_INFO_URL = "https://prod.cloudmatchbeta.nvidiagrid.net/v2/serverInfo";

    private static final String DEVICE_AUTHORIZE = "https://login.nvidia.com/device/authorize";
    private static final String TOKEN_URL = "https://login.nvidia.com/token";
    private static final String UA =
            "Mozilla/5.0 (X11; Linux x86_64; Steam Deck) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36";

    // ----- HTTP helpers -----

    /** Small cache of host -> IP resolved via public DNS, for the fallback path. */
    private static final Map<String, InetAddress> dnsCache = new HashMap<>();

    /**
     * Performs a request with up to 3 retries and, if system DNS can't resolve the
     * host, falls back to a public DNS resolver (8.8.8.8 / 1.1.1.1) and connects to
     * the resolved IP with SNI preserved.
     */
    private static String request(String method, String url, Map<String, String> headers, String body,
                                  String contentType) throws Exception {
        IOException lastIo = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return requestOnce(method, url, headers, body, contentType, false);
            } catch (UnknownHostException e) {
                lastIo = e;
                break; // system DNS failed; use the public-DNS fallback directly
            } catch (IOException e) {
                lastIo = e;
                if (attempt < 3) {
                    try { Thread.sleep(1000L * attempt); } catch (InterruptedException ignored) { }
                }
            }
        }
        try {
            return requestOnce(method, url, headers, body, contentType, true);
        } catch (Exception e) {
            if (lastIo != null) throw lastIo;
            throw e;
        }
    }

    private static String requestOnce(String method, String url, Map<String, String> headers, String body,
                                      String contentType, boolean dnsFallback) throws Exception {
        URL target = new URL(url);
        HttpURLConnection c;
        if (dnsFallback) {
            String host = target.getHost();
            InetAddress ip = resolveViaPublicDns(host);
            if (ip == null) throw new UnknownHostException(host);
            URL byIp = new URL(target.getProtocol(), ip.getHostAddress(), target.getPort(), target.getFile());
            c = (HttpURLConnection) byIp.openConnection();
            if (c instanceof HttpsURLConnection) {
                HttpsURLConnection https = (HttpsURLConnection) c;
                https.setSSLSocketFactory(new SniSocketFactory(ip, host));
                https.setHostnameVerifier((hostname, session) ->
                        HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session));
            }
        } else {
            c = (HttpURLConnection) target.openConnection();
        }
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", UA);
        if (contentType != null) c.setRequestProperty("Content-Type", contentType);
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
        }
        if (body != null) {
            c.setDoOutput(true);
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes(StandardCharsets.UTF_8));
            os.close();
        }
        int code = c.getResponseCode();
        InputStream is = (code >= 400) ? c.getErrorStream() : c.getInputStream();
        if (is == null) is = c.getInputStream();
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        String line;
        while ((line = r.readLine()) != null) sb.append(line).append('\n');
        r.close();
        return sb.toString();
    }

    // ----- Public-DNS fallback -----

    private static InetAddress resolveViaPublicDns(String host) {
        InetAddress cached = dnsCache.get(host);
        if (cached != null) return cached;
        for (String dns : new String[]{"8.8.8.8", "1.1.1.1"}) {
            try {
                DatagramSocket sock = new DatagramSocket();
                sock.setSoTimeout(4000);
                byte[] query = buildDnsQuery(host);
                sock.send(new DatagramPacket(query, query.length, InetAddress.getByName(dns), 53));
                byte[] buf = new byte[1024];
                DatagramPacket resp = new DatagramPacket(buf, buf.length);
                sock.receive(resp);
                sock.close();
                InetAddress ip = parseDnsAResponse(buf, resp.getLength());
                if (ip != null) {
                    dnsCache.put(host, ip);
                    return ip;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** Minimal DNS A-record query packet. */
    private static byte[] buildDnsQuery(String host) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
        for (String label : host.split("\\.")) {
            byte[] b = label.getBytes(StandardCharsets.UTF_8);
            out.write(b.length);
            out.write(b);
        }
        out.write(0);
        out.write(new byte[]{0x00, 0x01, 0x00, 0x01});
        return out.toByteArray();
    }

    /** Extracts the first A record from a DNS response. */
    private static InetAddress parseDnsAResponse(byte[] buf, int len) throws Exception {
        int ancount = ((buf[6] & 0xFF) << 8) | (buf[7] & 0xFF);
        int pos = 12;
        while (pos < len && buf[pos] != 0) {
            if ((buf[pos] & 0xC0) == 0xC0) { pos += 2; break; }
            pos += 1 + (buf[pos] & 0xFF);
        }
        pos += 5; // null byte + QTYPE + QCLASS
        for (int i = 0; i < ancount && pos + 12 <= len; i++) {
            if ((buf[pos] & 0xC0) == 0xC0) {
                pos += 2;
            } else {
                while (pos < len && buf[pos] != 0) {
                    if ((buf[pos] & 0xC0) == 0xC0) { pos += 2; break; }
                    pos += 1 + (buf[pos] & 0xFF);
                }
                if (pos < len && buf[pos] == 0) pos++;
            }
            if (pos + 10 > len) break;
            int type = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            int rdlen = ((buf[pos + 8] & 0xFF) << 8) | (buf[pos + 9] & 0xFF);
            pos += 10;
            if (type == 1 && rdlen == 4 && pos + 4 <= len) {
                byte[] ip = new byte[4];
                System.arraycopy(buf, pos, ip, 0, 4);
                return InetAddress.getByAddress(ip);
            }
            pos += rdlen;
        }
        return null;
    }

    /** SSLSocketFactory that connects to a resolved IP but keeps SNI/hostname intact. */
    private static final class SniSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory base = (SSLSocketFactory) SSLSocketFactory.getDefault();
        private final InetAddress ip;
        private final String host;

        SniSocketFactory(InetAddress ip, String host) {
            this.ip = ip;
            this.host = host;
        }

        private Socket connect(Socket s) throws IOException {
            SSLSocket ssl = (SSLSocket) s;
            try {
                SSLParameters params = ssl.getSSLParameters();
                params.setServerNames(Collections.singletonList(new SNIHostName(host)));
                ssl.setSSLParameters(params);
            } catch (Exception ignored) {
            }
            ssl.connect(new InetSocketAddress(ip, 443), 15000);
            return ssl;
        }

        @Override public Socket createSocket(String h, int port) throws IOException {
            return connect(base.createSocket());
        }
        @Override public Socket createSocket(String h, int port, InetAddress localHost, int localPort) throws IOException {
            return connect(base.createSocket());
        }
        @Override public Socket createSocket(InetAddress h, int port) throws IOException {
            return connect(base.createSocket());
        }
        @Override public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return connect(base.createSocket());
        }
        @Override public Socket createSocket(Socket s, String h, int port, boolean autoClose) throws IOException {
            return connect(base.createSocket());
        }
        @Override public String[] getDefaultCipherSuites() { return base.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return base.getSupportedCipherSuites(); }
    }

    private static String postJson(String url, Map<String, String> headers, String body) throws Exception {
        return request("POST", url, headers, body, "application/json");
    }

    private static String postForm(String url, Map<String, String> headers, String form) throws Exception {
        return request("POST", url, headers, form, "application/x-www-form-urlencoded; charset=UTF-8");
    }

    private static String get(String url) throws Exception {
        return request("GET", url, null, null, null);
    }

    private static String getWithHeaders(String url, Map<String, String> headers) throws Exception {
        return request("GET", url, headers, null, null);
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    // ----- Device authorization flow -----

    public static class DeviceCode {
        public String userCode;
        public String deviceCode;
        public String verificationUriComplete;
        public int interval = 5;
    }

    public static DeviceCode startAuth(String deviceId) throws Exception {
        Map<String, String> h = new HashMap<>();
        h.put("Origin", "https://play.geforcenow.com");
        h.put("Referer", "https://play.geforcenow.com/");
        h.put("User-Agent", UA);
        h.put("x-device-id", deviceId);
        h.put("nv-client-id", CLIENT_ID);
        String form = "client_id=" + enc(CLIENT_ID)
                + "&scope=" + enc(SCOPE)
                + "&device_id=" + enc(deviceId)
                + "&display_name=GFN%20Shortcuts"
                + "&idp_id=" + enc(IDP_ID);
        JSONObject o = new JSONObject(postForm(DEVICE_AUTHORIZE, h, form));
        DeviceCode d = new DeviceCode();
        d.userCode = o.getString("user_code");
        d.deviceCode = o.getString("device_code");
        d.verificationUriComplete = o.optString("verification_uri_complete",
                o.getString("verification_uri"));
        d.interval = o.optInt("interval", 5);
        return d;
    }

    public static class Tokens {
        public String accessToken;
        public String idToken;
    }

    /** Returns null while the user has not approved yet; throws on a real error. */
    public static Tokens pollToken(String deviceCode) throws Exception {
        String form = "grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code")
                + "&device_code=" + enc(deviceCode)
                + "&client_id=" + enc(CLIENT_ID);
        String resp = postForm(TOKEN_URL, new HashMap<String, String>(), form);
        JSONObject o = new JSONObject(resp);
        if (o.has("error")) {
            String e = o.getString("error");
            if ("authorization_pending".equals(e) || "slow_down".equals(e)) return null;
            throw new Exception("sign-in failed: " + e);
        }
        Tokens t = new Tokens();
        t.accessToken = o.getString("access_token");
        t.idToken = o.optString("id_token", t.accessToken);
        return t;
    }

    // ----- Catalog: resolve numeric CMS ids to game UUIDs -----

    public static Map<Long, String> resolveUuids(String idToken, List<Long> cmsIds) throws Exception {
        Map<Long, String> out = new HashMap<>();
        int batch = 100;
        for (int i = 0; i < cmsIds.size(); i += batch) {
            List<Long> sub = cmsIds.subList(i, Math.min(i + batch, cmsIds.size()));
            out.putAll(resolveUuidsBatch(idToken, sub));
        }
        return out;
    }

    private static Map<Long, String> resolveUuidsBatch(String idToken, List<Long> cmsIds) throws Exception {
        JSONArray arr = new JSONArray();
        for (long id : cmsIds) arr.put(id);
        JSONObject vars = new JSONObject();
        vars.put("locale", "en_US");
        vars.put("cmsIds", arr);
        JSONObject body = new JSONObject();
        body.put("query", "query($locale:String!,$cmsIds:[Int]!){ apps(language:$locale, variantIds:$cmsIds){ items{ id variants{ id } } } }");
        body.put("variables", vars);

        String resp = postJson(GRAPHQL_URL, lcarsHeaders(idToken), body.toString());
        JSONObject root = new JSONObject(resp);
        if (root.has("errors")) throw new Exception("catalog error: " + root.getJSONArray("errors"));

        Map<Long, String> out = new HashMap<>();
        JSONArray items = root.getJSONObject("data").getJSONObject("apps").getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            String uuid = item.getString("id");
            JSONArray variants = item.getJSONArray("variants");
            for (int j = 0; j < variants.length(); j++) {
                long cmsId = Long.parseLong(variants.getJSONObject(j).getString("id"));
                out.put(cmsId, uuid);
            }
        }
        return out;
    }

    private static Map<String, String> lcarsHeaders(String idToken) {
        Map<String, String> h = new HashMap<>();
        h.put("Authorization", "GFNJWT " + idToken);
        h.put("Accept", "application/json, text/plain, */*");
        h.put("nv-client-id", LCARS_CLIENT_ID);
        h.put("nv-client-type", "NATIVE");
        h.put("nv-client-version", "2.0.87.131");
        h.put("nv-client-streamer", "NVIDIA-CLASSIC");
        h.put("nv-device-os", "LINUX");
        h.put("nv-device-type", "DESKTOP");
        h.put("nv-device-make", "GENERIC");
        h.put("nv-device-model", "PC");
        h.put("x-nv-client-identity", "GFN-PC");
        h.put("User-Agent", UA);
        return h;
    }

    // ----- Public game list (no sign-in needed) -----

    public static List<Game> fetchPublicList() throws Exception {
        String resp = get(PUBLIC_LIST_URL);
        JSONArray arr = new JSONArray(resp);
        List<Game> games = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            games.add(new Game(o.optLong("id"), o.optString("title"), o.optString("store")));
        }
        return games;
    }

    // ----- Full catalog (needs sign-in): includes games the account owns -----

    /** Resolves the account's region vpcId from the provider server-info endpoint. */
    public static String getVpcId(String idToken) throws Exception {
        String resp = getWithHeaders(SERVER_INFO_URL, lcarsHeaders(idToken));
        JSONObject o = new JSONObject(resp);
        return o.getJSONObject("requestStatus").getString("serverId");
    }

    /**
     * Fetches every game in the catalog (paginated) with its app UUID and title.
     * Unlike the public list, this includes games the signed-in account owns.
     */
    public static List<Game> fetchCatalog(String idToken, String vpcId) throws Exception {
        final String query =
                "query($vpcId:String!,$locale:String!,$first:Int!,$after:String!,$filters:AppFilterFields!)"
                        + "{ apps(vpcId:$vpcId, language:$locale, first:$first, after:$after, filters:$filters)"
                        + " { pageInfo { hasNextPage endCursor totalCount }"
                        + " items { id title variants { id appStore } } } }";

        List<Game> games = new ArrayList<>();
        String cursor = "";
        while (true) {
            JSONObject vars = new JSONObject();
            vars.put("vpcId", vpcId);
            vars.put("locale", "en_US");
            vars.put("first", 200);
            vars.put("after", cursor);
            vars.put("filters", new JSONObject());

            JSONObject body = new JSONObject();
            body.put("query", query);
            body.put("variables", vars);

            String resp = postJson(GRAPHQL_URL, lcarsHeaders(idToken), body.toString());
            JSONObject root = new JSONObject(resp);
            if (root.has("errors")) throw new Exception("catalog: " + root.getJSONArray("errors"));

            JSONObject apps = root.getJSONObject("data").getJSONObject("apps");
            JSONArray items = apps.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                String uuid = it.optString("id");
                String title = it.optString("title");
                String store = "";
                JSONArray variants = it.optJSONArray("variants");
                if (variants != null && variants.length() > 0) {
                    store = variants.getJSONObject(0).optString("appStore", "");
                }
                if (uuid.isEmpty() || title.isEmpty()) continue;
                Game g = new Game(0, title, store);
                g.uuid = uuid;
                games.add(g);
            }

            JSONObject pageInfo = apps.getJSONObject("pageInfo");
            if (!pageInfo.optBoolean("hasNextPage", false)) break;
            cursor = pageInfo.optString("endCursor", "");
            if (cursor.isEmpty()) break;
        }
        return games;
    }
}
