package nl.daan.zendureplanner;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.TreeMap;

/**
 * Zonneopbrengst-verwachting.
 *
 * Primaire bron (sinds v3): Open-Meteo, gratis zonder sleutel.
 * GET https://api.open-meteo.com/v1/forecast?latitude=..&longitude=..
 *   &hourly=global_tilted_irradiance&tilt=..&azimuth=..&forecast_days=2
 *   &timezone=Europe%2FAmsterdam
 *   &models=knmi_seamless,icon_seamless,gfs_seamless   (sinds v4)
 * Eén model kan er flink naast zitten: op 27 dec 2026 voorspelde het
 * KNMI-model (default) 292-420 W/m2 rond het middaguur bij 0-2%
 * bewolking, terwijl het de hele dag bewolkt was; ICON was realistischer
 * (piek ~303), GFS zat er nog boven (piek 493). Daarom sinds v4 de
 * mediaan per uur over de beschikbare modellen.
 * global_tilted_irradiance = W/m2 op het paneelvlak, gemiddelde over het
 * VOORAFGAANDE uur (docs open-meteo.com). Azimuth-conventie: 0 = zuid,
 * -90 = oost, 90 = west — identiek aan onze instelling.
 * Sinds v7 geijkt op Daans werkelijke opbrengst (HomeWizard kWh-meter,
 * dec 2025 - nov 2026, 2511 kWh/jaar): Vermogen W = GTI x coeff[maand][uur]
 * x correctiefactor (instelling, default 1,0). De oude formule
 * GTI x 3,6 kWp x 0,85 overschatte de opbrengst met ~78%. Zie
 * zon-ijking-analyse.md in de goalmap.
 *
 * Fallback: Forecast.Solar publieke API (geen sleutel, uurwaarden).
 * Eind dec 2026 gaf die HTTP 422 "No PVGIS database available" (storing
 * aan hun kant, al sinds v1); daarom is Open-Meteo nu primair.
 */
public class Forecast {
    // epochMin -> gemiddeld vermogen W rond dat moment (uurwaarden, geinterpoleerd)
    public TreeMap<Long, Double> watts = new TreeMap<>();
    public TreeMap<String, Double> wattHoursDay = new TreeMap<>();
    public long fetchedAtMs = 0;
    public String source = "";

    // ---------- Open-Meteo (primair) ----------

    /** Modellen waarover de mediaan wordt genomen (v4). */
    public static final String[] OPEN_METEO_MODELS =
            {"knmi_seamless", "icon_seamless", "gfs_seamless"};

    public static String openMeteoUrl(double lat, double lon, int tilt, int azimuth) {
        StringBuilder models = new StringBuilder();
        for (String m : OPEN_METEO_MODELS) {
            if (models.length() > 0) models.append(',');
            models.append(m);
        }
        return String.format(Locale.ROOT,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&hourly=global_tilted_irradiance&tilt=%d&azimuth=%d"
                        + "&forecast_days=2&timezone=Europe%%2FAmsterdam"
                        + "&models=%s",
                lat, lon, tilt, azimuth, models.toString());
    }

    /** Mediaan: middelste waarde, bij even aantal gemiddelde van de twee middelste. */
    static double median(List<Double> values) {
        double[] a = new double[values.size()];
        for (int i = 0; i < a.length; i++) a[i] = values.get(i);
        Arrays.sort(a);
        int mid = a.length / 2;
        return a.length % 2 == 1 ? a[mid] : (a[mid - 1] + a[mid]) / 2.0;
    }

    /** Geijkte coefficienten W per (W/m2 GTI), [maand-1][uur], v7. */
    static final double[][] CALIBRATED = {
            {1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.740,2.226,1.189,0.908,1.098,1.232,1.094,0.756,0.240,0.093,1.738,1.740,1.740,1.740,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.740,2.122,1.741,1.063,1.059,1.456,1.604,1.529,1.308,0.725,0.232,0.254,1.740,1.740,1.740,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.740,1.740,2.225,1.938,1.054,1.125,1.885,2.059,1.827,1.651,1.462,1.167,0.794,0.359,0.871,1.740,1.740,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.740,1.679,1.507,1.806,1.703,1.578,1.941,2.031,2.006,1.889,1.995,1.918,1.865,1.837,2.959,2.346,1.740,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.725,1.861,2.570,2.445,2.183,2.189,2.107,2.009,1.799,1.817,1.737,1.648,1.640,1.673,2.280,2.828,1.745,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.640,1.829,2.399,2.235,2.132,1.937,1.950,1.854,1.744,1.828,1.831,1.624,1.470,1.726,2.119,2.683,1.648,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.735,1.678,2.482,2.348,2.013,2.029,1.971,1.910,1.884,1.876,1.842,1.759,1.681,1.734,2.218,3.316,1.859,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.740,1.667,1.520,1.940,2.021,1.758,1.880,1.816,1.794,1.701,1.729,1.712,1.682,1.626,2.282,2.594,1.740,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.485,1.223,1.055,0.973,1.234,1.672,1.690,1.895,1.918,1.692,1.513,1.574,1.997,1.736,1.740,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.740,0.886,0.728,0.768,0.935,1.587,1.876,1.849,1.826,1.603,1.345,1.667,1.742,1.740,1.740,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.805,1.501,1.047,1.173,1.367,1.431,1.323,0.751,0.208,0.152,1.740,1.740,1.740,1.740,1.740,1.740},
            {1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.740,1.966,1.341,1.211,1.318,1.250,1.221,0.584,0.098,1.546,1.740,1.740,1.740,1.740,1.740,1.740},
    };
    static final double CALIBRATED_GLOBAL = 1.740;

    public static double calibratedCoeff(int month, int hour) {
        if (month < 1 || month > 12 || hour < 0 || hour > 23) return CALIBRATED_GLOBAL;
        return CALIBRATED[month - 1][hour];
    }

    /** correctionFactor: handmatige correctie, default 1,0. */
    public static Forecast parseOpenMeteo(String json, double correctionFactor)
            throws Exception {
        JSONObject root = new JSONObject(json);
        if (root.optBoolean("error", false))
            throw new Exception("Open-Meteo: " + root.optString("reason", "fout"));
        JSONObject hourly = root.getJSONObject("hourly");
        JSONArray times = hourly.getJSONArray("time");
        // Per model een GTI-reeks: "global_tilted_irradiance_<model>".
        // Oude cache / enkel model: kale sleutel "global_tilted_irradiance".
        List<JSONArray> modelSeries = new ArrayList<>();
        for (String m : OPEN_METEO_MODELS) {
            JSONArray a = hourly.optJSONArray("global_tilted_irradiance_" + m);
            if (a != null) modelSeries.add(a);
        }
        if (modelSeries.isEmpty()) {
            JSONArray a = hourly.optJSONArray("global_tilted_irradiance");
            if (a != null) modelSeries.add(a);
        }
        if (modelSeries.isEmpty())
            throw new Exception("Open-Meteo gaf geen GTI-reeks terug");
        Forecast f = new Forecast();
        f.source = modelSeries.size() == 1 ? "Open-Meteo, geijkt op historische opbrengst"
                : "Open-Meteo (mediaan " + modelSeries.size() + " modellen), geijkt op historische opbrengst";
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.ROOT);
        sdf.setTimeZone(DayUtil.TZ);
        sdf.setLenient(false);
        for (int i = 0; i < times.length(); i++) {
            List<Double> perModel = new ArrayList<>();
            for (JSONArray a : modelSeries) {
                if (i < a.length() && !a.isNull(i))
                    perModel.add(Math.max(0, a.optDouble(i, 0)));
            }
            if (perModel.isEmpty()) continue;
            double gti = median(perModel);
            String t = times.getString(i);
            long epochMin = sdf.parse(t).getTime() / 60000L;
            int month = Integer.parseInt(t.substring(5, 7));
            int hour = Integer.parseInt(t.substring(11, 13));
            double w = gti * calibratedCoeff(month, hour) * correctionFactor;
            // GTI = gemiddelde over voorafgaand uur -> punt op het midden (-30 min)
            f.watts.put(epochMin - 30, w);
            String date = t.substring(0, 10);
            // Energie van dat uur valt grotendeels op deze lokale datum
            Double prev = f.wattHoursDay.get(date);
            f.wattHoursDay.put(date, (prev == null ? 0 : prev) + w); // W x 1 uur = Wh
        }
        if (f.watts.isEmpty()) throw new Exception("Open-Meteo gaf geen waarden terug");
        return f;
    }

    // ---------- Forecast.Solar (fallback) ----------

    public static String url(double lat, double lon, int dec, int az, double kwp) {
        return String.format(Locale.ROOT,
                "https://api.forecast.solar/estimate/%.4f/%.4f/%d/%d/%.3f?time=utc",
                lat, lon, dec, az, kwp);
    }

    public static Forecast parse(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONObject msg = root.optJSONObject("message");
        if (msg != null && msg.optInt("code", 0) != 0)
            throw new Exception("Forecast.Solar: " + msg.optString("text", "fout"));
        JSONObject result = root.getJSONObject("result");
        Forecast f = new Forecast();
        f.source = "Forecast.Solar";
        JSONObject w = result.optJSONObject("watts");
        if (w != null) {
            Iterator<String> it = w.keys();
            while (it.hasNext()) {
                String k = it.next();
                Long t = parseKey(k);
                if (t != null) f.watts.put(t, w.optDouble(k, 0));
            }
        }
        JSONObject d = result.optJSONObject("watt_hours_day");
        if (d != null) {
            Iterator<String> it = d.keys();
            while (it.hasNext()) {
                String k = it.next();
                f.wattHoursDay.put(k, d.optDouble(k, 0));
            }
        }
        return f;
    }

    static Long parseKey(String k) {
        String[] pats = {"yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss"};
        for (String p : pats) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(p, Locale.ROOT);
                sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
                sdf.setLenient(false);
                return sdf.parse(k).getTime() / 60000L;
            } catch (Exception ignored) { }
        }
        return null;
    }

    /** Geinterpoleerd verwacht zonne-vermogen (W) op een moment. */
    public double wattsAt(long epochMin) {
        if (watts.isEmpty()) return 0;
        Long lo = watts.floorKey(epochMin);
        Long hi = watts.ceilingKey(epochMin);
        if (lo == null) return 0;
        if (hi == null || hi.equals(lo)) {
            if (epochMin - lo > 60) return 0;
            return watts.get(lo);
        }
        double frac = (double) (epochMin - lo) / (hi - lo);
        return watts.get(lo) + frac * (watts.get(hi) - watts.get(lo));
    }

    /** Verwachte zonne-energie Wh voor lokale datum yyyy-MM-dd, of NaN. */
    public double dayWh(String date) {
        Double v = wattHoursDay.get(date);
        return v == null ? Double.NaN : v;
    }
}
