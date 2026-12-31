package nl.daan.zendureplanner;

/**
 * Regellus-logica (v9), puur en unit-testbaar. Bepaalt elke ~10 s het
 * setpoint voor de accu op basis van modus, plannerplan en live metingen.
 *
 * Tekenconventie overal: positief = laden, negatief = ontladen, 0 = idle.
 * P1-netvermogen: positief = afname van het net, negatief = teruglevering.
 * Huisnet zonder accu = P1 - netto accuvermogen (laden telt als afname).
 *
 * Regels:
 * - Handmatig laden/ontladen: vast vermogen tot max/min SOC bereikt is;
 *   dan goalReached=true en de aanroeper schakelt terug naar automatisch.
 * - Automatisch: het plannerplan voor dit kwartier is leidend.
 *   * Plan = netladen: laden met planvermogen.
 *   * Plan = zonladen: laden met min(plan, werkelijk zonne-overschot).
 *   * Plan = ontladen: ontladen met min(plan, werkelijk verbruikstekort),
 *     zodat er niet onnodig wordt teruggeleverd (nul-op-de-meter).
 *   * Plan = niets: 0 W, behalve dat een werkelijk zonne-overschot
 *     altijd eerst de accu in gaat (Daans regel 1), ook als de
 *     zonverwachting ernaast zat.
 * - SOC-grenzen zijn hard: nooit laden op/boven max SOC, nooit ontladen
 *   op/onder min SOC.
 * - Dode band ±20 W, traag bijregelen (max stap per cyclus) en een
 *   minimumtijd tussen richtingwissels tegen pendelen.
 */
public class Regulator {
    public enum Mode { AUTO, CHARGE_MAX, DISCHARGE_MIN }

    public static final int DEADBAND_W = 20;
    public static final int MAX_STEP_W = 200;          // per cyclus van ~10 s
    public static final long DIRECTION_HOLD_MS = 60000;
    public static final int HARD_MAX_W = 800;

    public static class Input {
        public Mode mode = Mode.AUTO;
        public double socPercent = Double.NaN;
        public double minSocPercent = 10;
        public double maxSocPercent = 95;
        public int manualPowerW = 800;
        // Plan voor het huidige kwartier (W, >= 0):
        public double planChargeGridW = 0;
        public double planChargeSolarW = 0;
        public double planDischargeW = 0;
        // Live metingen:
        public double p1NetW = Double.NaN;       // + afname, - teruglevering
        public double batteryNetW = 0;           // + laden, - ontladen
        public int previousSetpointW = 0;
        public long lastDirectionChangeMs = 0;
        public long nowMs = 0;
    }

    public static class Result {
        public int setpointW;
        public boolean goalReached;   // handmatig doel bereikt -> naar AUTO
        public String reason = "";
    }

    public static Mode modeFromString(String s) {
        if ("CHARGE_MAX".equals(s)) return Mode.CHARGE_MAX;
        if ("DISCHARGE_MIN".equals(s)) return Mode.DISCHARGE_MIN;
        return Mode.AUTO;
    }

    public static String modeLabel(Mode m) {
        switch (m) {
            case CHARGE_MAX: return "Opladen tot max SOC";
            case DISCHARGE_MIN: return "Ontladen tot min SOC";
            default: return "Automatische aansturing (app-plan)";
        }
    }

    public static Result compute(Input in) {
        Result r = new Result();
        double soc = in.socPercent;
        boolean socKnown = !Double.isNaN(soc);
        int manual = clampInt(in.manualPowerW, 0, HARD_MAX_W);

        double target;
        if (in.mode == Mode.CHARGE_MAX) {
            if (socKnown && soc >= in.maxSocPercent) {
                r.goalReached = true;
                r.setpointW = 0;
                r.reason = "max SOC bereikt";
                return r;
            }
            target = manual;
            r.reason = "handmatig laden";
        } else if (in.mode == Mode.DISCHARGE_MIN) {
            if (socKnown && soc <= in.minSocPercent) {
                r.goalReached = true;
                r.setpointW = 0;
                r.reason = "min SOC bereikt";
                return r;
            }
            target = -manual;
            r.reason = "handmatig ontladen";
        } else {
            target = autoTarget(in, r);
        }

        // Harde SOC-grenzen, ook in automatische modus.
        if (socKnown && target > 0 && soc >= in.maxSocPercent) {
            target = 0;
            r.reason = "max SOC bereikt";
        }
        if (socKnown && target < 0 && soc <= in.minSocPercent) {
            target = 0;
            r.reason = "min SOC bereikt";
        }

        target = clamp(target, -HARD_MAX_W, HARD_MAX_W);

        // Dode band: kleine vermogens zijn het pendelen niet waard.
        if (Math.abs(target) < DEADBAND_W) target = 0;

        int prev = in.previousSetpointW;
        // Binnen de dode band van het vorige setpoint: niets veranderen.
        if (target != 0 && prev != 0
                && Math.signum(target) == Math.signum(prev)
                && Math.abs(target - prev) <= DEADBAND_W) {
            r.setpointW = prev;
            return r;
        }

        // Richtingwissel: eerst naar 0 en de minimumtijd afwachten.
        if (target != 0 && prev != 0
                && Math.signum(target) != Math.signum(prev)
                && in.nowMs - in.lastDirectionChangeMs < DIRECTION_HOLD_MS) {
            r.setpointW = 0;
            r.reason = "richtingwissel: even wachten";
            return r;
        }

        // Traag bijregelen: begrens de stap per cyclus zodra er al
        // gestuurd wordt (naar 0 mag altijd in één keer, dat is de
        // veilige richting; starten vanuit stilstand mag direct).
        double stepped = target;
        if (target != 0 && prev != 0 && Math.abs(target - prev) > MAX_STEP_W)
            stepped = prev + Math.signum(target - prev) * MAX_STEP_W;

        r.setpointW = (int) Math.round(stepped);
        if (Math.abs(r.setpointW) < DEADBAND_W && target != 0)
            r.setpointW = target > 0 ? DEADBAND_W : -DEADBAND_W;
        return r;
    }

    private static double autoTarget(Input in, Result r) {
        double houseNet = Double.isNaN(in.p1NetW)
                ? Double.NaN : in.p1NetW - in.batteryNetW;
        double surplus = Double.isNaN(houseNet) ? 0 : Math.max(0, -houseNet);
        double deficit = Double.isNaN(houseNet) ? 0 : Math.max(0, houseNet);

        if (in.planChargeGridW > 0) {
            r.reason = "plan: netladen";
            return in.planChargeGridW;
        }
        if (in.planChargeSolarW > 0) {
            r.reason = "plan: zon opslaan";
            // Zonder P1-meting het planvermogen aanhouden; met meting
            // alleen het werkelijke overschot de accu in.
            return Double.isNaN(houseNet)
                    ? in.planChargeSolarW
                    : Math.min(in.planChargeSolarW, surplus);
        }
        if (in.planDischargeW > 0) {
            r.reason = "plan: ontladen";
            return Double.isNaN(houseNet)
                    ? -in.planDischargeW
                    : -Math.min(in.planDischargeW, deficit);
        }
        if (surplus >= DEADBAND_W) {
            r.reason = "zonne-overschot opslaan";
            return surplus;
        }
        r.reason = "plan: niets doen";
        return 0;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
