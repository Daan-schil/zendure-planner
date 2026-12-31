package nl.daan.zendureplanner;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Lokale zenSDK-API van de Zendure SolarFlow: GET http://<ip>/properties/report
 * Deze klasse leest alleen uit; schrijven (alleen handmatige tests, v8)
 * zit in Control.java.
 *
 * Veldnamen/semantiek geverifieerd tegen open-source bronnen (zie README):
 * - Zendure/zenSDK (officieel): GET /properties/report, POST /properties/write
 *   met {"sn": ..., "properties": {...}}; lokale API aanzetten door HEMS toe
 *   te voegen in de Zendure-app en de app daarna te verlaten.
 * - ioBroker.zendure-solarflow / openHAB-community / evcc: properties.electricLevel
 *   = SOC %, outputPackPower = laadvermogen de accu in (W), packInputPower =
 *   ontlaadvermogen uit de accu (W), outputHomePower = vermogen naar huis (W),
 *   gridInputPower = netinname (W), solarInputPower = PV-in (W),
 *   minSoc/socSet in tienden van een procent (100 = 10%, 1000 = 100%),
 *   packData[].socLevel = SOC % per accupack.
 * Nog niet live geverifieerd op Daans SolarFlow 2400 AC+; parser is daarom
 * defensief: ontbrekende velden geven NaN/-1 en nooit een crash.
 */
public class Zendure {
    public double socPercent = Double.NaN;      // properties.electricLevel
    public double chargeW = Double.NaN;         // properties.outputPackPower
    public double dischargeW = Double.NaN;      // properties.packInputPower
    public double outputHomeW = Double.NaN;     // properties.outputHomePower
    public double gridInputW = Double.NaN;      // properties.gridInputPower
    public double solarInputW = Double.NaN;     // properties.solarInputPower
    public double minSocPercent = Double.NaN;   // properties.minSoc / 10
    public double maxSocPercent = Double.NaN;   // properties.socSet / 10
    public int acMode = -1;                     // 1 = laden (AC in), 2 = ontladen (AC uit)
    public int packState = -1;                  // 0 standby, 1 laden, 2 ontladen (indicatief)
    public int smartMode = -1;
    public int inputLimitW = -1;
    public int outputLimitW = -1;
    public int packCount = -1;
    public String product = null;
    public String sn = null;                    // root.sn (serienummer, voor /properties/write)
    public long fetchedAtMs = 0;

    /** Netto accuvermogen: positief = laden, negatief = ontladen. */
    public double netPowerW() {
        double c = Double.isNaN(chargeW) ? 0 : chargeW;
        double d = Double.isNaN(dischargeW) ? 0 : dischargeW;
        if (Double.isNaN(chargeW) && Double.isNaN(dischargeW)) return Double.NaN;
        return c - d;
    }

    public boolean hasSoc() {
        return !Double.isNaN(socPercent) && socPercent >= 0 && socPercent <= 100;
    }

    public static Zendure parse(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONObject p = root.optJSONObject("properties");
        if (p == null) p = root; // defensief: platte variant
        Zendure z = new Zendure();
        z.product = root.optString("product", null);
        if (z.product != null && z.product.isEmpty()) z.product = null;
        z.sn = root.optString("sn", null);
        if (z.sn != null && z.sn.trim().isEmpty()) z.sn = null;
        if (z.sn == null) { // defensief: sn kan ook in properties zitten
            z.sn = p.optString("sn", null);
            if (z.sn != null && z.sn.trim().isEmpty()) z.sn = null;
        }
        z.socPercent = num(p, "electricLevel");
        z.chargeW = num(p, "outputPackPower");
        z.dischargeW = num(p, "packInputPower");
        z.outputHomeW = num(p, "outputHomePower");
        z.gridInputW = num(p, "gridInputPower");
        z.solarInputW = num(p, "solarInputPower");
        double minSoc = num(p, "minSoc");
        if (!Double.isNaN(minSoc)) z.minSocPercent = minSoc / 10.0;
        double socSet = num(p, "socSet");
        if (!Double.isNaN(socSet)) z.maxSocPercent = socSet / 10.0;
        z.acMode = p.optInt("acMode", -1);
        z.packState = p.optInt("packState", -1);
        z.smartMode = p.optInt("smartMode", -1);
        z.inputLimitW = p.optInt("inputLimit", -1);
        z.outputLimitW = p.optInt("outputLimit", -1);
        z.packCount = p.optInt("packNum", -1);

        // Fallback: SOC uit packData als electricLevel ontbreekt.
        JSONArray packs = root.optJSONArray("packData");
        if (packs != null) {
            if (z.packCount < 0) z.packCount = packs.length();
            if (Double.isNaN(z.socPercent) && packs.length() > 0) {
                double sum = 0; int cnt = 0;
                for (int i = 0; i < packs.length(); i++) {
                    JSONObject pack = packs.optJSONObject(i);
                    if (pack != null && pack.has("socLevel")) {
                        sum += pack.optDouble("socLevel", Double.NaN);
                        cnt++;
                    }
                }
                if (cnt > 0 && !Double.isNaN(sum)) z.socPercent = sum / cnt;
            }
        }
        return z;
    }

    private static double num(JSONObject o, String key) {
        if (!o.has(key) || o.isNull(key)) return Double.NaN;
        return o.optDouble(key, Double.NaN);
    }

    public static String url(String ip) {
        String host = ip.trim();
        if (host.startsWith("http://")) host = host.substring(7);
        if (host.startsWith("https://")) host = host.substring(8);
        while (host.endsWith("/")) host = host.substring(0, host.length() - 1);
        return "http://" + host + "/properties/report";
    }

    /** Korte menselijke samenvatting, ook als ruwe fallback in de UI. */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        if (hasSoc())
            sb.append(String.format(Locale.ROOT, "SOC %.0f%%", socPercent));
        double net = netPowerW();
        if (!Double.isNaN(net)) {
            if (sb.length() > 0) sb.append(", ");
            if (net > 5) sb.append(String.format(Locale.ROOT, "%.0f W laden", net));
            else if (net < -5) sb.append(String.format(Locale.ROOT, "%.0f W ontladen", -net));
            else sb.append("stilstand (0 W)");
        }
        if (!Double.isNaN(outputHomeW))
            sb.append(String.format(Locale.ROOT, ", naar huis %.0f W", outputHomeW));
        if (!Double.isNaN(gridInputW) && gridInputW > 5)
            sb.append(String.format(Locale.ROOT, ", netinname %.0f W", gridInputW));
        if (!Double.isNaN(solarInputW) && solarInputW > 5)
            sb.append(String.format(Locale.ROOT, ", zon %.0f W", solarInputW));
        if (sb.length() == 0) sb.append("verbonden, maar geen herkenbare velden in antwoord");
        return sb.toString();
    }
}
