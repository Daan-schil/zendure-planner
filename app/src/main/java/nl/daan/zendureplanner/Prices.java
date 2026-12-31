package nl.daan.zendureplanner;

import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/**
 * Quarter-hour electricity prices.
 * Primary: Zonneplan app API (unofficial, as used by pyzonneplan):
 *   OAuth2 authorization-code + PKCE with e-mail OTP, then
 *   GET /api/connections/{uuid}/consumer-prices/charts/electricity-quarter-hourly
 *   (geverifieerd in pyzonneplan 0.3.2 broncode, dec 2026)
 *   price_tax_included.amount is in 1e-7 EUR/kWh (all-in).
 * Fallback: EnergyZero public API (indicative, NOT Zonneplan contract price),
 *   all_in_with_vat stream, EUR/kWh decimal strings, UTC timestamps.
 */
public class Prices {
    public TreeMap<Long, Double> eurPerKwh = new TreeMap<>(); // epochMin -> EUR/kWh
    public String source = "";
    public long fetchedAtMs = 0;

    public Double at(long epochMin) {
        Map.Entry<Long, Double> e = eurPerKwh.floorEntry(epochMin);
        if (e == null || epochMin - e.getKey() >= 15) return null;
        return e.getValue();
    }

    // ---------- parsing (unit-testable) ----------

    public static Prices parseZonneplan(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        // pyzonneplan 0.3.2: response is {"chart": {...}} (geen "data"-wrapper);
        // accepteer beide vormen.
        JSONObject chart = root.has("chart") ? root.getJSONObject("chart")
                : root.getJSONObject("data").getJSONObject("chart");
        JSONArray arr = chart.getJSONObject("series").getJSONArray("prices");
        Prices p = new Prices();
        p.source = "Zonneplan (all-in)";
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            long t = parseIso(o.getString("start_date"));
            JSONObject incl = o.optJSONObject("price_tax_included");
            if (incl == null) continue;
            double eur = incl.optLong("amount", 0) / 10000000.0;
            p.eurPerKwh.put(t, eur);
        }
        return p;
    }

    public static Prices parseEnergyZero(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONArray arr = root.optJSONArray("all_in_with_vat");
        if (arr == null) arr = root.optJSONArray("base_with_vat");
        if (arr == null) arr = root.optJSONArray("base");
        Prices p = new Prices();
        p.source = "EnergyZero indicatief (niet Zonneplan)";
        if (arr == null) return p;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            long t = parseIso(o.getString("start"));
            Object v = o.getJSONObject("price").opt("value");
            double eur = v instanceof Number ? ((Number) v).doubleValue()
                    : Double.parseDouble(String.valueOf(v));
            p.eurPerKwh.put(t, eur);
        }
        return p;
    }

    /** Parse ISO-8601 with offset or Z to epoch minutes, without java.time (minSdk 23). */
    public static long parseIso(String s) throws Exception {
        // 2026-12-27T08:00:00+01:00 | 2026-12-27T07:00:00Z
        String t = s.trim();
        int offsetMin = 0;
        if (t.endsWith("Z")) {
            t = t.substring(0, t.length() - 1);
        } else {
            int idx = Math.max(t.lastIndexOf('+'), t.lastIndexOf('-'));
            if (idx > 10) {
                String off = t.substring(idx);
                t = t.substring(0, idx);
                int sign = off.charAt(0) == '-' ? -1 : 1;
                String[] parts = off.substring(1).split(":");
                offsetMin = sign * (Integer.parseInt(parts[0]) * 60
                        + (parts.length > 1 ? Integer.parseInt(parts[1]) : 0));
            }
        }
        String pat = t.length() > 16 ? "yyyy-MM-dd'T'HH:mm:ss" : "yyyy-MM-dd'T'HH:mm";
        SimpleDateFormat sdf = new SimpleDateFormat(pat, Locale.ROOT);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        sdf.setLenient(false);
        long ms = sdf.parse(t).getTime();
        return ms / 60000L - offsetMin;
    }

    public static String energyZeroUrl(Calendar dayLocal) {
        SimpleDateFormat df = new SimpleDateFormat("dd-MM-yyyy", Locale.ROOT);
        df.setTimeZone(TimeZone.getTimeZone("Europe/Amsterdam"));
        return "https://public.api.energyzero.nl/public/v1/prices"
                + "?energyType=ENERGY_TYPE_ELECTRICITY&date=" + df.format(dayLocal.getTime())
                + "&interval=INTERVAL_QUARTER";
    }

    // ---------- Zonneplan auth + fetch ----------

    private static final String BASE = "https://app-api.zonneplan.nl";

    private static Map<String, String> zpHeaders(String token) {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", "zendure-planner-prototype/0.1");
        h.put("x-app-version", "6.23.0");
        h.put("x-app-environment", "production");
        if (token != null) h.put("Authorization", "Bearer " + token);
        return h;
    }

    public static class LoginState {
        public String verifier;
        public String authSession;
    }

    /** Step 1: request OTP e-mail. Success is HTTP 403 with otp_required. */
    public static LoginState requestOtp(String email) throws Exception {
        byte[] rnd = new byte[72];
        new SecureRandom().nextBytes(rnd);
        String verifier = Base64.encodeToString(rnd,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        if (verifier.length() > 128) verifier = verifier.substring(0, 128);
        byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII));
        String challenge = Base64.encodeToString(hash,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        JSONObject body = new JSONObject();
        body.put("response_type", "code");
        body.put("email", email);
        body.put("code_challenge", challenge);
        body.put("code_challenge_method", "S256");
        body.put("source_name", "zendure-planner-prototype");
        Http.Resp r = Http.postJson(BASE + "/oauth/authorize-challenge", body.toString(), zpHeaders(null));
        JSONObject o = new JSONObject(r.body);
        if (!o.optBoolean("otp_required", false) || o.optString("auth_session").isEmpty())
            throw new Exception("Zonneplan login stap 1 mislukt (HTTP " + r.code + "): " + r.body);
        LoginState s = new LoginState();
        s.verifier = verifier;
        s.authSession = o.getString("auth_session");
        return s;
    }

    /** Steps 2+3: submit OTP, exchange code for tokens, store in prefs. */
    public static void submitOtp(LoginState s, String otp, SharedPreferences prefs) throws Exception {
        JSONObject body = new JSONObject();
        body.put("auth_session", s.authSession);
        body.put("otp", otp.trim());
        Http.Resp r = Http.postJson(BASE + "/oauth/authorize-challenge", body.toString(), zpHeaders(null));
        JSONObject o = new JSONObject(r.body);
        String code = o.optString("authorization_code");
        if (code.isEmpty())
            throw new Exception("Code onjuist of verlopen (HTTP " + r.code + ")");
        JSONObject tok = new JSONObject();
        tok.put("grant_type", "authorization_code");
        tok.put("code", code);
        tok.put("code_verifier", s.verifier);
        Http.Resp r2 = Http.postJson(BASE + "/oauth/token", tok.toString(), zpHeaders(null));
        storeTokens(new JSONObject(r2.body), prefs, r2.code);
    }

    private static void storeTokens(JSONObject o, SharedPreferences prefs, int httpCode) throws Exception {
        String access = o.optString("access_token");
        String refresh = o.optString("refresh_token");
        if (access.isEmpty()) throw new Exception("Geen token ontvangen (HTTP " + httpCode + ")");
        long expiresIn = 3600;
        try { expiresIn = Long.parseLong(o.optString("expires_in", "3600")); } catch (Exception ignored) { }
        // NOTE: plain SharedPreferences (prototype). See README warning.
        prefs.edit()
                .putString("zp_access", access)
                .putString("zp_refresh", refresh)
                .putLong("zp_expires_at", System.currentTimeMillis() + expiresIn * 1000L)
                .apply();
    }

    private static synchronized String validToken(SharedPreferences prefs) throws Exception {
        String access = prefs.getString("zp_access", null);
        String refresh = prefs.getString("zp_refresh", null);
        if (access == null || refresh == null) return null;
        long exp = prefs.getLong("zp_expires_at", 0);
        if (System.currentTimeMillis() < exp - 60000) return access;
        JSONObject tok = new JSONObject();
        tok.put("grant_type", "refresh_token");
        tok.put("refresh_token", refresh);
        Http.Resp r = Http.postJson(BASE + "/oauth/token", tok.toString(), zpHeaders(access));
        if (r.code >= 400) {
            prefs.edit().remove("zp_access").remove("zp_refresh").apply();
            throw new Exception("Zonneplan-sessie verlopen, log opnieuw in met e-mailcode");
        }
        storeTokens(new JSONObject(r.body), prefs, r.code);
        return prefs.getString("zp_access", null);
    }

    public static boolean isLoggedIn(SharedPreferences prefs) {
        return prefs.getString("zp_refresh", null) != null;
    }

    /** Fetch Zonneplan quarter prices; null if not logged in. */
    public static Prices fetchZonneplan(SharedPreferences prefs) throws Exception {
        String token = validToken(prefs);
        if (token == null) return null;
        String uuid = prefs.getString("zp_connection_uuid", null);
        if (uuid == null) {
            Http.Resp me = Http.get(BASE + "/user-accounts/me", zpHeaders(token));
            if (me.code < 400) {
                uuid = findElectricityConnection(new JSONObject(me.body));
                if (uuid != null) prefs.edit().putString("zp_connection_uuid", uuid).apply();
            }
        }
        String url = uuid != null
                ? BASE + "/api/connections/" + uuid + "/consumer-prices/charts/electricity-quarter-hourly"
                : BASE + "/api/consumer-prices/charts/electricity-quarter-hourly";
        Http.Resp r = Http.get(url, zpHeaders(token));
        if (r.code >= 400) throw new Exception("Zonneplan prijzen HTTP " + r.code);
        Prices p = parseZonneplan(r.body);
        p.fetchedAtMs = System.currentTimeMillis();
        return p;
    }

    static String findElectricityConnection(JSONObject me) {
        try {
            // pyzonneplan: /user-accounts/me geeft address_groups op topniveau
            JSONArray groups = me.optJSONArray("address_groups");
            if (groups == null && me.has("data"))
                groups = me.getJSONObject("data").optJSONArray("address_groups");
            if (groups == null) return null;
            for (int i = 0; i < groups.length(); i++) {
                JSONArray conns = groups.getJSONObject(i).optJSONArray("connections");
                if (conns == null) continue;
                for (int j = 0; j < conns.length(); j++) {
                    JSONObject c = conns.getJSONObject(j);
                    if ("electricity".equals(c.optString("market_segment")))
                        return c.optString("uuid", null);
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** EnergyZero fallback for today + tomorrow (local days). */
    public static Prices fetchEnergyZero() throws Exception {
        Prices merged = new Prices();
        merged.source = "EnergyZero indicatief (niet Zonneplan)";
        Calendar day = Calendar.getInstance(TimeZone.getTimeZone("Europe/Amsterdam"));
        for (int i = 0; i < 2; i++) {
            try {
                Http.Resp r = Http.get(energyZeroUrl(day), null);
                if (r.code < 400) {
                    Prices p = parseEnergyZero(r.body);
                    merged.eurPerKwh.putAll(p.eurPerKwh);
                }
            } catch (Exception ignored) { /* tomorrow may not be published yet */ }
            day.add(Calendar.DAY_OF_YEAR, 1);
        }
        if (merged.eurPerKwh.isEmpty()) throw new Exception("EnergyZero gaf geen prijzen terug");
        merged.fetchedAtMs = System.currentTimeMillis();
        return merged;
    }

    // Cache (de)serialisation as simple lines epochMin,eur
    public String toCache() {
        StringBuilder sb = new StringBuilder();
        sb.append(source).append('\n').append(fetchedAtMs).append('\n');
        for (Map.Entry<Long, Double> e : eurPerKwh.entrySet())
            sb.append(e.getKey()).append(',').append(e.getValue()).append('\n');
        return sb.toString();
    }

    public static Prices fromCache(String s) {
        if (s == null || s.isEmpty()) return null;
        String[] lines = s.split("\n");
        if (lines.length < 2) return null;
        Prices p = new Prices();
        p.source = lines[0];
        try { p.fetchedAtMs = Long.parseLong(lines[1].trim()); } catch (Exception ignored) { }
        for (int i = 2; i < lines.length; i++) {
            String[] f = lines[i].split(",");
            if (f.length == 2) {
                try { p.eurPerKwh.put(Long.parseLong(f[0]), Double.parseDouble(f[1])); }
                catch (Exception ignored) { }
            }
        }
        return p.eurPerKwh.isEmpty() ? null : p;
    }
}
