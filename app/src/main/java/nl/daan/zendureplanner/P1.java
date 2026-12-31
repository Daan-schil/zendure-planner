package nl.daan.zendureplanner;

import org.json.JSONObject;

/** HomeWizard P1 local API v1: GET http://<ip>/api/v1/data */
public class P1 {
    public double activePowerW = Double.NaN;
    public double importT1, importT2, exportT1, exportT2;
    public boolean hasTotals = false;

    public static P1 parse(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        P1 p = new P1();
        if (o.has("active_power_w")) p.activePowerW = o.optDouble("active_power_w", Double.NaN);
        if (o.has("total_power_import_t1_kwh") || o.has("total_power_export_t1_kwh")) {
            p.hasTotals = true;
            p.importT1 = o.optDouble("total_power_import_t1_kwh", 0);
            p.importT2 = o.optDouble("total_power_import_t2_kwh", 0);
            p.exportT1 = o.optDouble("total_power_export_t1_kwh", 0);
            p.exportT2 = o.optDouble("total_power_export_t2_kwh", 0);
        }
        return p;
    }

    public static String url(String ip) {
        String host = ip.trim();
        if (host.startsWith("http://")) host = host.substring(7);
        if (host.startsWith("https://")) host = host.substring(8);
        while (host.endsWith("/")) host = host.substring(0, host.length() - 1);
        return "http://" + host + "/api/v1/data";
    }
}
