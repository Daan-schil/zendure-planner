package nl.daan.zendureplanner;

import android.content.SharedPreferences;

/**
 * Rekent het plannerplan voor het huidige kwartier uit op basis van de
 * caches in SharedPreferences (zonverwachting + prijzen), dezelfde
 * horizon en parameters als het Vandaag-tabblad in MainActivity:
 * vanaf nu tot morgen 24:00, ingekort tot bekende prijzen.
 * Gebruikt door ControlService; de service ververst de caches zelf
 * periodiek zodat het plan ook zonder geopende app actueel blijft.
 */
public class PlanProvider {

    public static class CurrentPlan {
        public double chargeGridW;
        public double chargeSolarW;
        public double dischargeW;
        public String decision = "";
        public boolean hasPrices;
        public boolean hasForecast;
    }

    public static double prefDouble(SharedPreferences prefs, String key,
                                    double def) {
        try {
            return Double.parseDouble(prefs.getString(key, String.valueOf(def)));
        } catch (Exception e) {
            return def;
        }
    }

    public static Forecast loadForecast(SharedPreferences prefs) {
        String fc = prefs.getString("forecast_cache_v4", null);
        if (fc == null) return null;
        try {
            int nl = fc.indexOf('\n');
            String kind = fc.substring(0, nl), body = fc.substring(nl + 1);
            Forecast f = "openmeteo".equals(kind)
                    ? Forecast.parseOpenMeteo(body, prefDouble(prefs, "solar_correction", 1.0))
                    : Forecast.parse(body);
            f.fetchedAtMs = prefs.getLong("forecast_fetched_at", 0);
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    public static CurrentPlan currentPlan(SharedPreferences prefs,
                                          double measuredSocPercent) {
        CurrentPlan out = new CurrentPlan();
        Forecast forecast = loadForecast(prefs);
        Prices prices = Prices.fromCache(prefs.getString("prices_cache", null));
        out.hasForecast = forecast != null;
        out.hasPrices = prices != null && !prices.eurPerKwh.isEmpty();

        long nowMs = System.currentTimeMillis();
        long tomorrowStart = DayUtil.dayStartEpochMin(nowMs, 1);
        long afterTomorrow = DayUtil.dayStartEpochMin(nowMs, 2);
        long horizonStart = DayUtil.quarterStartEpochMin(nowMs);
        long horizonEnd = afterTomorrow;
        if (out.hasPrices) {
            long lastEnd = prices.eurPerKwh.lastKey() + 15;
            if (lastEnd < horizonEnd) horizonEnd = Math.max(tomorrowStart, lastEnd);
        } else {
            horizonEnd = tomorrowStart;
        }
        int hn = (int) Math.max(1, (horizonEnd - horizonStart) / 15L);
        double[] load = new double[hn], solar = new double[hn],
                price = new double[hn];
        for (int i = 0; i < hn; i++) {
            long t = horizonStart + i * 15L;
            load[i] = NormalProfile.expectedNetW(t);
            solar[i] = forecast == null ? 0 : forecast.wattsAt(t + 7);
            Double pr = prices == null ? null : prices.at(t);
            price[i] = pr == null ? Double.NaN : pr * 100.0;
        }

        Planner.Params params = new Planner.Params();
        double startSocPct = Double.isNaN(measuredSocPercent)
                ? clamp(prefDouble(prefs, "start_soc", 50), 0, 100)
                : clamp(measuredSocPercent, 0, 100);
        params.startSocKwh = params.capacityKwh * startSocPct / 100.0;
        params.minSocKwh = params.capacityKwh
                * clamp(prefDouble(prefs, "min_soc", 10), 0, 100) / 100.0;
        params.exportDiscountCt = prefDouble(prefs, "export_discount", 0);
        params.minSpreadCt = Planner.sanitizeMinSpreadCt(
                prefDouble(prefs, "min_spread_ct", 20), 20);

        Planner.Result plan = Planner.plan(load, solar, price, params);
        out.chargeGridW = plan.chargeGridW[0];
        out.chargeSolarW = plan.chargeSolarW[0];
        out.dischargeW = plan.dischargeW[0];
        out.decision = plan.decision;
        return out;
    }

    /**
     * Ververst zon- en prijzencaches (zelfde bronnen als MainActivity).
     * Faalt stil: oude cache blijft staan. Geeft korte status terug.
     */
    public static String refreshCaches(SharedPreferences prefs) {
        StringBuilder sb = new StringBuilder();
        try {
            String url = Forecast.openMeteoUrl(prefDouble(prefs, "lat", 52.12),
                    prefDouble(prefs, "lon", 5.28),
                    (int) prefDouble(prefs, "dec", 35),
                    (int) prefDouble(prefs, "az", 0));
            Http.Resp r = Http.get(url, null);
            if (r.code >= 400) throw new Exception("HTTP " + r.code);
            Forecast f = Forecast.parseOpenMeteo(r.body,
                    prefDouble(prefs, "solar_correction", 1.0));
            f.fetchedAtMs = System.currentTimeMillis();
            prefs.edit().putString("forecast_cache_v4", "openmeteo\n" + r.body)
                    .putLong("forecast_fetched_at", f.fetchedAtMs).apply();
            sb.append("zon ververst");
        } catch (Exception e) {
            sb.append("zon verversen mislukt: ").append(e.getMessage());
        }
        try {
            Prices p = null;
            if (Prices.isLoggedIn(prefs)) {
                try { p = Prices.fetchZonneplan(prefs); }
                catch (Exception ignored) { }
            }
            if (p == null || p.eurPerKwh.isEmpty()) {
                Prices ez = Prices.fetchEnergyZero();
                if (p == null) p = ez;
            }
            prefs.edit().putString("prices_cache", p.toCache()).apply();
            sb.append(", prijzen ververst (").append(p.source).append(")");
        } catch (Exception e) {
            sb.append(", prijzen verversen mislukt: ").append(e.getMessage());
        }
        return sb.toString();
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
