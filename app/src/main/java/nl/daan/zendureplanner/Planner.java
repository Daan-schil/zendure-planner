package nl.daan.zendureplanner;

/**
 * Pure planner (geen Android-dependencies, unit-testbaar).
 *
 * Model per kwartier: verwacht verbruik W, verwachte zon W, prijs ct/kWh.
 * Accu: capaciteit kWh, max laad/ontlaadvermogen W, round-trip efficiency
 * gemodelleerd als laadefficientie = RTE (0,80) en ontlaadefficientie = 1,0.
 * Dus 1 kWh laden uit net/zon levert 0,8 kWh opgeslagen energie op, die
 * later 1-op-1 ontladen kan worden.
 *
 * Regels (Daans specificatie):
 * 1. Zonne-overschot gaat ALTIJD eerst de accu in (tot 800 W en tot vol),
 *    ook als terugleveren rekenkundig beter zou zijn. Rest = teruglevering.
 * 2. Netladen alleen in kwartieren waar de beste latere ontlaadprijs
 *    (later kwartier met verbruikstekort) meer dan de ingestelde drempel (minSpreadCt, default 20 ct) hoger is dan de
 *    laadprijs, en alleen als de verwachte zonne-overschotenergie over de
 *    horizon onvoldoende is om de accu te vullen. Anders: niets doen.
 * 3. Ontladen dekt verbruikstekort, bij voorkeur in de duurste kwartieren.
 *
 * Implementatie: dynamisch programmeren over SOC-stappen van 0,01 kWh,
 * kostenminimalisatie (importkosten - terugleveropbrengst - eindwaarde SOC).
 * Eindwaarde per kWh = gemiddelde prijs in de horizon, zodat de accu aan
 * het einde niet tegen een lage prijs leeggetrokken wordt.
 */
public class Planner {

    public static class Params {
        public double capacityKwh = 5.1;
        public double maxPowerW = 800;
        public double rte = 0.80;              // laadefficientie; ontladen 1,0
        public double startSocKwh = 2.55;      // 50%
        public double minSocKwh = 0.51;        // 10%
        public double exportDiscountCt = 0;    // terugleverwaarde = prijs - dit
        public double minSpreadCt = 20;        // instelbaar (v6), default 20 ct
    }

    /** Drempel valideren: ongeldig (NaN/oneindig) -> fallback, anders
     *  geklemd op 0..100 ct. */
    public static double sanitizeMinSpreadCt(double v, double fallback) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return fallback;
        return clamp(v, 0, 100);
    }

    public static class Result {
        public double[] chargeSolarW;   // laadvermogen uit zon (invoer, W)
        public double[] chargeGridW;    // laadvermogen uit net (invoer, W)
        public double[] dischargeW;     // ontlaadvermogen (uitvoer, W)
        public double[] socEndKwh;      // SOC aan einde van kwartier
        public double[] importKwh;
        public double[] exportKwh;
        public double solarChargeKwh;   // invoer uit zon
        public double gridChargeKwh;    // invoer uit net
        public double gridChargeAvgCt = Double.NaN;
        public int gridFirst = -1, gridLast = -1;
        public double dischargeKwh;
        public int dischargeFirst = -1, dischargeLast = -1;
        public double totalImportKwh, totalExportKwh;
        public double estCostCt;        // importkosten - terugleveropbrengst
        public double maxSpreadCt;      // beste (latere ontlaadprijs - laadprijs)
        public int spreadChargeIdx = -1, spreadDischargeIdx = -1;
        public double solarSurplusKwh;  // totaal verwacht zonne-overschot
        public boolean solarSufficient; // zon kan accu (in theorie) vullen
        public String decision = "";
    }

    private static final double STEP = 0.01; // kWh SOC-stap

    public static Result plan(double[] loadW, double[] solarW, double[] priceCt, Params p) {
        int n = loadW.length;
        Result r = new Result();
        r.chargeSolarW = new double[n];
        r.chargeGridW = new double[n];
        r.dischargeW = new double[n];
        r.socEndKwh = new double[n];
        r.importKwh = new double[n];
        r.exportKwh = new double[n];
        if (n == 0) { r.decision = "Geen horizon."; return r; }

        double minSoc = clamp(p.minSocKwh, 0, p.capacityKwh);
        double startSoc = clamp(p.startSocKwh, minSoc, p.capacityKwh);
        int states = (int) Math.floor((p.capacityKwh - minSoc) / STEP + 1e-9) + 1;
        int startIdx = (int) Math.round((startSoc - minSoc) / STEP);
        startIdx = Math.max(0, Math.min(states - 1, startIdx));

        // Zonne-overschot totaal + beste spreiding + netlaad-eligibility
        double surplusKwh = 0;
        for (int i = 0; i < n; i++)
            surplusKwh += Math.max(0, solarW[i] - loadW[i]) * 0.25 / 1000.0;
        r.solarSurplusKwh = surplusKwh;
        double usableStored = p.capacityKwh - minSoc;
        // Zon "voldoende" als het overschot (na RTE) de bruikbare capaciteit
        // kan vullen bovenop de start-SOC.
        r.solarSufficient = surplusKwh * p.rte >= (p.capacityKwh - startSoc) - 1e-9
                && surplusKwh * p.rte >= usableStored * 0.5;

        boolean[] gridAllowed = new boolean[n];
        double bestSpread = -1e9;
        for (int i = 0; i < n; i++) {
            double bestLater = Double.NaN;
            int bestLaterIdx = -1;
            for (int j = i + 1; j < n; j++) {
                if (loadW[j] - solarW[j] > 0 && !Double.isNaN(priceCt[j])) {
                    if (Double.isNaN(bestLater) || priceCt[j] > bestLater) {
                        bestLater = priceCt[j];
                        bestLaterIdx = j;
                    }
                }
            }
            if (!Double.isNaN(bestLater) && !Double.isNaN(priceCt[i])) {
                double spread = bestLater - priceCt[i];
                if (spread > bestSpread) {
                    bestSpread = spread;
                    r.spreadChargeIdx = i;
                    r.spreadDischargeIdx = bestLaterIdx;
                }
                gridAllowed[i] = spread > p.minSpreadCt && !r.solarSufficient;
            }
        }
        r.maxSpreadCt = bestSpread == -1e9 ? 0 : bestSpread;

        double avgPrice = 0; int priceCount = 0;
        for (double v : priceCt) if (!Double.isNaN(v)) { avgPrice += v; priceCount++; }
        avgPrice = priceCount > 0 ? avgPrice / priceCount : 30;
        double terminalValueCt = Math.max(0, avgPrice); // ct per opgeslagen kWh

        int maxDischargeSteps = (int) Math.floor(p.maxPowerW * 0.25 / 1000.0 / STEP + 1e-9);
        int maxChargeSteps = (int) Math.floor(p.maxPowerW * 0.25 / 1000.0 * p.rte / STEP + 1e-9);

        final double INF = 1e18;
        double[] dp = new double[states];
        java.util.Arrays.fill(dp, INF);
        dp[startIdx] = 0;
        int[][] parent = new int[n][states];   // vorige state
        int[][] delta = new int[n][states];    // SOC-stappen (+ laden, - ontladen)

        for (int t = 0; t < n; t++) {
            double[] ndp = new double[states];
            java.util.Arrays.fill(ndp, INF);
            double netW = loadW[t] - solarW[t]; // >0 tekort, <0 overschot
            double price = Double.isNaN(priceCt[t]) ? avgPrice : priceCt[t];
            double exportPrice = price - p.exportDiscountCt;
            for (int s = 0; s < states; s++) {
                if (dp[s] >= INF / 2) continue;
                double soc = minSoc + s * STEP;
                if (netW < 0) {
                    // Regel 1: zonne-overschot altijd eerst de accu in.
                    double surplusKwhQ = -netW * 0.25 / 1000.0;
                    double maxStored = Math.min(p.capacityKwh - soc,
                            Math.min(surplusKwhQ * p.rte,
                                    p.maxPowerW * 0.25 / 1000.0 * p.rte));
                    int d = (int) Math.floor(maxStored / STEP + 1e-9);
                    d = Math.max(0, Math.min(d, states - 1 - s));
                    double inputKwh = d * STEP / p.rte;
                    double exportKwh = Math.max(0, surplusKwhQ - inputKwh);
                    double cost = -exportKwh * exportPrice;
                    int ns = s + d;
                    if (dp[s] + cost < ndp[ns]) {
                        ndp[ns] = dp[s] + cost;
                        parent[t][ns] = s;
                        delta[t][ns] = d;
                    }
                } else {
                    double deficitKwh = netW * 0.25 / 1000.0;
                    int maxDis = (int) Math.min(Math.min(maxDischargeSteps, s),
                            Math.floor(deficitKwh / STEP + 1e-9));
                    int maxGrid = gridAllowed[t]
                            ? Math.min(maxChargeSteps, states - 1 - s) : 0;
                    for (int d = -maxDis; d <= maxGrid; d++) {
                        double importKwh;
                        if (d < 0) importKwh = deficitKwh + d * STEP; // d negatief
                        else importKwh = deficitKwh + d * STEP / p.rte;
                        double cost = importKwh * price;
                        int ns = s + d;
                        if (dp[s] + cost < ndp[ns]) {
                            ndp[ns] = dp[s] + cost;
                            parent[t][ns] = s;
                            delta[t][ns] = d;
                        }
                    }
                }
            }
            dp = ndp;
        }

        int bestEnd = 0;
        double bestVal = INF;
        for (int s = 0; s < states; s++) {
            double soc = minSoc + s * STEP;
            double v = dp[s] - soc * terminalValueCt;
            if (v < bestVal) { bestVal = v; bestEnd = s; }
        }

        int[] chosenDelta = new int[n];
        int cur = bestEnd;
        for (int t = n - 1; t >= 0; t--) {
            chosenDelta[t] = delta[t][cur];
            cur = parent[t][cur];
        }

        double gridCostCt = 0;
        for (int t = 0; t < n; t++) {
            int d = chosenDelta[t];
            double netW = loadW[t] - solarW[t];
            double price = Double.isNaN(priceCt[t]) ? avgPrice : priceCt[t];
            if (netW < 0) {
                double inputKwh = Math.max(0, d) * STEP / p.rte;
                r.chargeSolarW[t] = inputKwh * 1000.0 / 0.25;
                r.solarChargeKwh += inputKwh;
                r.exportKwh[t] = Math.max(0, -netW * 0.25 / 1000.0 - inputKwh);
                r.importKwh[t] = 0;
            } else if (d < 0) {
                double outKwh = -d * STEP;
                r.dischargeW[t] = outKwh * 1000.0 / 0.25;
                r.dischargeKwh += outKwh;
                if (r.dischargeFirst < 0) r.dischargeFirst = t;
                r.dischargeLast = t;
                r.importKwh[t] = Math.max(0, netW * 0.25 / 1000.0 - outKwh);
            } else if (d > 0) {
                double inputKwh = d * STEP / p.rte;
                r.chargeGridW[t] = inputKwh * 1000.0 / 0.25;
                r.gridChargeKwh += inputKwh;
                gridCostCt += inputKwh * price;
                if (r.gridFirst < 0) r.gridFirst = t;
                r.gridLast = t;
                r.importKwh[t] = netW * 0.25 / 1000.0 + inputKwh;
            } else {
                r.importKwh[t] = netW * 0.25 / 1000.0;
            }
            r.totalImportKwh += r.importKwh[t];
            r.totalExportKwh += r.exportKwh[t];
            r.estCostCt += r.importKwh[t] * price
                    - r.exportKwh[t] * (price - p.exportDiscountCt);
        }
        // SOC-reeks exact vanaf startIdx
        int idx = startIdx;
        for (int t = 0; t < n; t++) {
            idx += chosenDelta[t];
            r.socEndKwh[t] = minSoc + idx * STEP;
        }
        if (r.gridChargeKwh > 0) r.gridChargeAvgCt = gridCostCt / r.gridChargeKwh;

        r.decision = buildDecision(r, p, priceCt);
        return r;
    }

    private static String buildDecision(Result r, Params p, double[] priceCt) {
        StringBuilder sb = new StringBuilder();
        if (r.gridChargeKwh > 0.001) {
            sb.append(String.format(java.util.Locale.ROOT,
                    "Zon onvoldoende om accu te vullen (overschot ca. %.1f kWh) -> "
                            + "netladen %.2f kWh tegen gem. %.1f ct. ",
                    r.solarSurplusKwh, r.gridChargeKwh, r.gridChargeAvgCt));
            if (r.spreadChargeIdx >= 0 && r.spreadDischargeIdx >= 0) {
                sb.append(String.format(java.util.Locale.ROOT,
                        "Spreiding %.0f ct (%.0f -> %.0f ct) > %.0f ct, dus laden loont "
                                + "ook na %.0f%% RTE. ",
                        r.maxSpreadCt, priceCt[r.spreadChargeIdx],
                        priceCt[r.spreadDischargeIdx], p.minSpreadCt, p.rte * 100));
            }
        } else if (r.solarSufficient && r.solarChargeKwh > 0.001) {
            sb.append(String.format(java.util.Locale.ROOT,
                    "Geen netladen: verwachte zon (overschot ca. %.1f kWh) vult de accu. ",
                    r.solarSurplusKwh));
        } else if (r.maxSpreadCt <= p.minSpreadCt) {
            sb.append(String.format(java.util.Locale.ROOT,
                    "Geen netladen: grootste spreiding %.0f ct <= %.0f ct, dus niets doen. ",
                    r.maxSpreadCt, p.minSpreadCt));
        } else if (r.solarSufficient) {
            sb.append(String.format(java.util.Locale.ROOT,
                    "Geen netladen: verwachte zon (overschot ca. %.1f kWh) vult de accu. ",
                    r.solarSurplusKwh));
        } else {
            sb.append(String.format(java.util.Locale.ROOT,
                    "Geen netladen: spreiding %.0f ct, maar na %.0f%% RTE en verwachte "
                            + "zonlading niet nodig/voordelig. ",
                    r.maxSpreadCt, p.rte * 100));
        }
        sb.append(String.format(java.util.Locale.ROOT,
                "Zonne-overschot gaat altijd eerst de accu in (%.2f kWh gepland). "
                        + "Ontladen %.2f kWh, accu eindigt op %.0f%% SOC.",
                r.solarChargeKwh, r.dischargeKwh,
                r.socEndKwh.length > 0
                        ? r.socEndKwh[r.socEndKwh.length - 1] / p.capacityKwh * 100 : 0));
        return sb.toString();
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
