package com.gfnshortcuts;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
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
     * host, falls back to a public DNS resolver (DNS over HTTPS) and connects to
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
                https.setSSLSocketFactory(new SniSocketFactory(host));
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

    // ----- Public-DNS fallback (DNS over HTTPS, since some routers block port 53) -----

    private static InetAddress resolveViaPublicDns(String host) {
        InetAddress cached = dnsCache.get(host);
        if (cached != null) return cached;
        // {ip, SNI hostname, DoH url prefix}
        String[][] doh = {
                {"8.8.8.8", "dns.google", "https://dns.google/resolve?name="},
                {"1.1.1.1", "cloudflare-dns.com", "https://cloudflare-dns.com/dns-query?name="},
        };
        for (String[] e : doh) {
            try {
                String url = e[2] + URLEncoder.encode(host, "UTF-8") + "&type=A";
                URL target = new URL(url);
                URL byIp = new URL(target.getProtocol(), e[0], target.getPort(), target.getFile());
                HttpsURLConnection c = (HttpsURLConnection) byIp.openConnection();
                c.setSSLSocketFactory(new SniSocketFactory(e[1]));
                c.setHostnameVerifier((h, session) ->
                        HttpsURLConnection.getDefaultHostnameVerifier().verify(e[1], session));
                c.setRequestProperty("Accept", "application/dns-json");
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                if (c.getResponseCode() != 200) {
                    android.util.Log.e("GFNShortcuts", "DoH " + e[1] + " HTTP " + c.getResponseCode());
                    continue;
                }
                InputStream is = c.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[2048];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                is.close();
                JSONObject root = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                JSONArray answers = root.optJSONArray("Answer");
                if (answers == null) continue;
                for (int i = 0; i < answers.length(); i++) {
                    JSONObject a = answers.getJSONObject(i);
                    if (a.optInt("type") == 1) {
                        InetAddress ip = InetAddress.getByName(a.getString("data"));
                        dnsCache.put(host, ip);
                        android.util.Log.i("GFNShortcuts", "DoH resolved " + host + " -> " + ip);
                        return ip;
                    }
                }
            } catch (Exception ex) {
                android.util.Log.e("GFNShortcuts", "DoH attempt " + e[1] + " failed: " + ex, ex);
            }
        }
        return null;
    }

    /** SSLSocketFactory that lets the URL use an IP while TLS uses the real hostname (SNI). */
    private static final class SniSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory base = (SSLSocketFactory) SSLSocketFactory.getDefault();
        private final String host;

        SniSocketFactory(String host) {
            this.host = host;
        }

        @Override public Socket createSocket(Socket s, String h, int port, boolean autoClose) throws IOException {
            // The caller's plain socket is already connected to the IP; wrap it with
            // TLS using the real hostname for SNI.
            return base.createSocket(s, host, port, autoClose);
        }
        @Override public Socket createSocket(String h, int port) throws IOException {
            Socket plain = new Socket();
            plain.connect(new InetSocketAddress(h, port), 15000);
            return createSocket(plain, h, port, true);
        }
        @Override public Socket createSocket(String h, int port, InetAddress localHost, int localPort) throws IOException {
            return createSocket(h, port);
        }
        @Override public Socket createSocket(InetAddress h, int port) throws IOException {
            return createSocket(h.getHostAddress(), port);
        }
        @Override public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return createSocket(address.getHostAddress(), port);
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
        String resp = postForm(DEVICE_AUTHORIZE, h, form);
        JSONObject o;
        try {
            o = new JSONObject(resp);
        } catch (Exception e) {
            int len = resp == null ? 0 : resp.length();
            throw new Exception("unexpected response from login server (length " + len + ")");
        }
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
        if (resp == null || resp.trim().isEmpty()) {
            // Empty response (e.g. a router/proxy quirk): treat as still pending
            // and let the caller poll again.
            return null;
        }
        JSONObject o;
        try {
            o = new JSONObject(resp);
        } catch (Exception parseError) {
            // Malformed body: treat as transient too, so a blip doesn't kill sign-in.
            return null;
        }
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
                if (uuid.isEmpty() || title.isEmpty()) continue;
                JSONArray variants = it.optJSONArray("variants");
                if (variants != null && variants.length() > 0) {
                    // One entry per store variant, so e.g. the Steam version of a
                    // game appears separately from the Ubisoft Connect version.
                    for (int j = 0; j < variants.length(); j++) {
                        JSONObject v = variants.getJSONObject(j);
                        String storeCode = v.optString("appStore", "");
                        long cmsId = 0;
                        try {
                            cmsId = Long.parseLong(v.optString("id", "0"));
                        } catch (NumberFormatException ignored) {
                        }
                        Game g = new Game(cmsId, title, prettyStore(storeCode));
                        g.storeCode = storeCode;
                        g.uuid = uuid;
                        games.add(g);
                    }
                } else {
                    Game g = new Game(0, title, "");
                    g.uuid = uuid;
                    games.add(g);
                }
            }

            JSONObject pageInfo = apps.getJSONObject("pageInfo");
            if (!pageInfo.optBoolean("hasNextPage", false)) break;
            cursor = pageInfo.optString("endCursor", "");
            if (cursor.isEmpty()) break;
        }
        return games;
    }

    /** Human-readable store name from the catalog's app-store code. */
    private static String prettyStore(String code) {
        switch (code == null ? "" : code) {
            case "STEAM": return "Steam";
            case "EPIC": return "Epic";
            case "UPLAY": return "Ubisoft Connect";
            case "EA_APP": return "EA app";
            case "XBOX": return "Xbox";
            case "GOG": return "GOG";
            case "BATTLE_NET": return "Battle.net";
            default: return code == null ? "" : code;
        }
    }
}
