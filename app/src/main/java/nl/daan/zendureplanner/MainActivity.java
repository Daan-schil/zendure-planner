package nl.daan.zendureplanner;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Zendure planner v9: tabbladen Vandaag | Morgen | Tests | Instellingen,
 * licht thema. Grafieken altijd volledige kalenderdag 00:00-24:00. Vandaag
 * toont naast verwacht/gepland (gestippeld) ook werkelijk (doorgetrokken).
 * De automatische aansturing draait in ControlService (foreground service,
 * ook met scherm uit); op Vandaag staan de drie modusknoppen (opladen tot
 * max SOC / ontladen tot min SOC / automatisch app-plan). Het Tests-tabblad
 * bevat alleen nog de verbindingstest, noodstop, logboek en uitvallog.
 */
public class MainActivity extends Activity {
    private static final TimeZone TZ = DayUtil.TZ;
    private static final int TAB_TODAY = 0, TAB_TOMORROW = 1, TAB_TESTS = 2, TAB_SETTINGS = 3;
    private SharedPreferences prefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private float density;
    private int tab = TAB_TODAY;

    private LinearLayout dayContent;
    private ScrollView dayScroll, settingsScroll, testsScroll;
    private TextView[] tabButtons = new TextView[4];
    private TextView testStatusView, testLogView;
    private Button emergencyStopButton;
    private TextView outageView;
    private TextView regellogView;
    private final StringBuilder testLog = new StringBuilder();
    private volatile boolean testRunning = false;
    private volatile boolean testStopRequested = false;
    private volatile String testStopReason = "";
    private TextView statusView, zendureTestView, solarMeterTestView;
    private EditText ipField, zendureIpField, zendureSnField, solarMeterIpField, latField, lonField, kwpField, decField, azField;
    private EditText startSocField, minSocField, maxSocField, manualPowerField;
    private EditText exportField, solarFactorField, minSpreadField;
    private EditText emailField, otpField;

    private Forecast forecast;
    private String forecastStatus = "zon: nog niet opgehaald";
    private Prices prices;
    private String priceStatus = "prijzen: nog niet opgehaald";
    private String p1Status = "P1: nog niet getest";
    private String solarMeterStatus = "Zonne-meter: nog niet getest";
    private String liveP1Text = "Live P1: —";
    private Zendure zendure;
    private String zendureStatus = "Zendure: nog niet getest";
    private Prices.LoginState loginState;
    private Actuals actuals = new Actuals();
    private long lastGridRecordMs = 0;
    private long lastSolarMeterRecordMs = 0;

    private final Runnable pollLoop = new Runnable() {
        public void run() { pollP1(); pollSolarMeter(); ui.postDelayed(this, 5000); }
    };
    private final Runnable zendurePollLoop = new Runnable() {
        public void run() { fetchZendure(false); ui.postDelayed(this, 45000); }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences("planner", MODE_PRIVATE);
        AppLog.installCrashHandler(this);
        actuals = Actuals.parse(prefs.getString("actuals_v1", ""));
        actuals.prune(System.currentTimeMillis());
        buildUi();
        loadCaches();
        refreshDay();
        refreshRemote(false);
        fetchZendure(false);
    }
    @Override protected void onResume() {
        super.onResume();
        ui.post(pollLoop);
        ui.postDelayed(zendurePollLoop, 45000);
    }
    @Override protected void onPause() {
        // Aansturing draait in de foreground service en gaat gewoon door
        // als de app naar de achtergrond gaat.
        super.onPause();
        ui.removeCallbacks(pollLoop);
        ui.removeCallbacks(zendurePollLoop);
    }

    private int dp(float v) { return (int) (v * density); }

    private GradientDrawable cardBg() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(ChartView.CARD);
        d.setCornerRadius(dp(14));
        d.setStroke(1, ChartView.GRID);
        return d;
    }

    private TextView label(String s, float size, boolean bold, int color) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(8), 0, dp(4));
        return t;
    }

    private EditText field(String hint, String value, boolean decimal) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setText(value);
        e.setTextColor(ChartView.TEXT);
        e.setHintTextColor(ChartView.MUTED);
        e.setBackground(cardBg());
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setInputType(decimal
                ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                        | InputType.TYPE_NUMBER_FLAG_SIGNED
                : InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        e.setLayoutParams(lp);
        return e;
    }

    private Button button(String s, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s); b.setOnClickListener(l);
        b.setAllCaps(false);
        b.setTextSize(15);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(12));
        if (primary) {
            d.setColor(ChartView.TEAL);
            b.setTextColor(Color.WHITE);
        } else {
            d.setColor(ChartView.CARD);
            d.setStroke(1, ChartView.GRID);
            b.setTextColor(ChartView.TEXT);
        }
        b.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    // ---------------- UI-opbouw ----------------

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ChartView.BG);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(16), dp(16), dp(16), dp(4));
        TextView title = label("Zendure planner", 26, true, ChartView.TEXT);
        title.setPadding(0, 0, 0, 0);
        header.addView(title);
        TextView sub = label("Plan voor vandaag en morgen · aansturing via app-plan",
                13, false, ChartView.MUTED);
        sub.setPadding(0, dp(2), 0, 0);
        header.addView(sub);
        root.addView(header);

        FrameLayout content = new FrameLayout(this);
        content.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        dayContent = new LinearLayout(this);
        dayContent.setOrientation(LinearLayout.VERTICAL);
        dayContent.setPadding(dp(14), dp(8), dp(14), dp(24));
        dayScroll = new ScrollView(this);
        dayScroll.setBackgroundColor(ChartView.BG);
        dayScroll.addView(dayContent);
        content.addView(dayScroll);

        settingsScroll = new ScrollView(this);
        settingsScroll.setBackgroundColor(ChartView.BG);
        settingsScroll.addView(buildSettings());
        settingsScroll.setVisibility(View.GONE);
        content.addView(settingsScroll);

        testsScroll = new ScrollView(this);
        testsScroll.setBackgroundColor(ChartView.BG);
        testsScroll.addView(buildTests());
        testsScroll.setVisibility(View.GONE);
        content.addView(testsScroll);
        root.addView(content);

        root.addView(buildTabBar());
        setContentView(root);
        updateTabBar();
    }

    private LinearLayout buildTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(ChartView.CARD);
        bar.setPadding(dp(8), dp(6), dp(8), dp(10));
        String[] names = {"Vandaag", "Morgen", "Tests", "Instellingen"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setGravity(Gravity.CENTER);
            t.setTextSize(15);
            t.setPadding(dp(6), dp(10), dp(6), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(4), 0, dp(4), 0);
            t.setLayoutParams(lp);
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { selectTab(idx); }
            });
            tabButtons[i] = t;
            bar.addView(t);
        }
        return bar;
    }

    private void selectTab(int idx) {
        tab = idx;
        updateTabBar();
        settingsScroll.setVisibility(idx == TAB_SETTINGS ? View.VISIBLE : View.GONE);
        testsScroll.setVisibility(idx == TAB_TESTS ? View.VISIBLE : View.GONE);
        dayScroll.setVisibility(idx == TAB_TODAY || idx == TAB_TOMORROW
                ? View.VISIBLE : View.GONE);
        if (idx == TAB_TODAY || idx == TAB_TOMORROW) refreshDay();
        if (idx == TAB_TESTS) updateTestsView();
    }

    private void updateTabBar() {
        for (int i = 0; i < 4; i++) {
            boolean sel = i == tab;
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dp(12));
            d.setColor(sel ? Color.rgb(231, 240, 236) : Color.TRANSPARENT);
            tabButtons[i].setBackground(d);
            tabButtons[i].setTextColor(sel ? ChartView.TEAL : ChartView.MUTED);
            tabButtons[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    private LinearLayout buildSettings() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8), dp(14), dp(24));

        root.addView(button("Vernieuw zon + prijzen + Zendure", false,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        refreshRemote(true); fetchZendure(true); pollP1(); pollSolarMeter();
                    }
                }));
        statusView = label("", 12, false, ChartView.MUTED);
        root.addView(statusView);

        root.addView(label("Zonneplan-login (kwartierprijzen)", 17, true, ChartView.TEXT));
        emailField = field("e-mailadres Zonneplan-account",
                prefs.getString("zp_email", ""), false);
        emailField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        root.addView(emailField);
        root.addView(button("Stuur inlogcode naar e-mail", false,
                new View.OnClickListener() {
                    public void onClick(View v) { requestOtp(); }
                }));
        otpField = field("code uit e-mail", "", false);
        otpField.setInputType(InputType.TYPE_CLASS_NUMBER);
        root.addView(otpField);
        root.addView(button("Bevestig code en haal prijzen op", false,
                new View.OnClickListener() {
                    public void onClick(View v) { submitOtp(); }
                }));

        root.addView(label("Apparaten", 17, true, ChartView.TEXT));
        root.addView(label("IP-adres P1-meter (numeriek, bijv. 192.168.1.50)",
                12, false, ChartView.MUTED));
        ipField = field("192.168.x.x", prefs.getString("p1_ip", ""), false);
        root.addView(ipField);
        root.addView(label("IP-adres Zendure (numeriek, bijv. 192.168.1.60). "
                + "Lokale API aanzetten: HEMS toevoegen in de Zendure-app, "
                + "daarna de app verlaten. Voor aansturing moet HEMS voor dit "
                + "apparaat uit staan, anders worden commando's genegeerd.",
                12, false, ChartView.MUTED));
        zendureIpField = field("192.168.x.x", prefs.getString("zendure_ip", ""), false);
        root.addView(zendureIpField);
        root.addView(label("Serienummer Zendure (nodig voor aansturing; "
                + "wordt automatisch ingevuld zodra de uitlezing een sn-veld "
                + "teruggeeft, anders handmatig invullen — staat op het apparaat "
                + "en in de Zendure-app)",
                12, false, ChartView.MUTED));
        zendureSnField = field("serienummer", prefs.getString("zendure_sn", ""), false);
        root.addView(zendureSnField);
        root.addView(button("Verbinding testen (Zendure)", false,
                new View.OnClickListener() {
                    public void onClick(View v) { testZendure(); }
                }));
        zendureTestView = label("", 13, false, ChartView.MUTED);
        root.addView(zendureTestView);
        root.addView(label("IP-adres zonne-meter (HomeWizard, numeriek). "
                + "De Wi-Fi kWh-meter op de zonnepanelengroep; zet eerst de "
                + "Lokale API aan in de HomeWizard-app (Instellingen > "
                + "Apparaten > meter > Lokale API) en reserveer het IP in "
                + "Google Wifi. Hiermee toont Vandaag de echte zonopbrengst.",
                12, false, ChartView.MUTED));
        solarMeterIpField = field("192.168.x.x",
                prefs.getString("solar_meter_ip", ""), false);
        root.addView(solarMeterIpField);
        root.addView(button("Verbinding testen (zonne-meter)", false,
                new View.OnClickListener() {
                    public void onClick(View v) { testSolarMeter(); }
                }));
        solarMeterTestView = label("", 13, false, ChartView.MUTED);
        root.addView(solarMeterTestView);

        root.addView(label("Zonnepanelen", 17, true, ChartView.TEXT));
        root.addView(label("Breedtegraad / lengtegraad", 12, false, ChartView.MUTED));
        latField = field("52.12", prefs.getString("lat", "52.12"), true);
        lonField = field("5.28", prefs.getString("lon", "5.28"), true);
        root.addView(latField); root.addView(lonField);
        root.addView(label("Paneelvermogen totaal (kWp), 9 × 400 Wp = 3,6",
                12, false, ChartView.MUTED));
        kwpField = field("3.6", prefs.getString("kwp", "3.6"), true);
        root.addView(kwpField);
        root.addView(label("Helling (graden, 0 = plat, 90 = verticaal)",
                12, false, ChartView.MUTED));
        decField = field("35", prefs.getString("dec", "35"), true);
        root.addView(decField);
        root.addView(label("Azimuth (-90 = oost, 0 = zuid, 90 = west)",
                12, false, ChartView.MUTED));
        azField = field("0", prefs.getString("az", "0"), true);
        root.addView(azField);
        root.addView(label("Correctiefactor zon (1,0 = geijkt op historische opbrengst "
                + "dec 2025–nov 2026; alleen aanpassen als de lijn structureel afwijkt)", 12, false, ChartView.MUTED));
        solarFactorField = field("1.0", prefs.getString("solar_correction", "1.0"), true);
        root.addView(solarFactorField);

        root.addView(label("Accu", 17, true, ChartView.TEXT));
        root.addView(label("Start-SOC accu (%) — alleen fallback als Zendure niet "
                + "verbonden is; anders telt de gemeten SOC — / minimum-SOC (%)",
                12, false, ChartView.MUTED));
        startSocField = field("50", prefs.getString("start_soc", "50"), true);
        minSocField = field("10", prefs.getString("min_soc", "10"), true);
        root.addView(startSocField); root.addView(minSocField);
        root.addView(label("Maximum-SOC (%) — harde bovengrens voor laden, "
                + "wordt ook als socSet op de accu zelf gezet",
                12, false, ChartView.MUTED));
        maxSocField = field("95", prefs.getString("max_soc", "95"), true);
        root.addView(maxSocField);
        root.addView(label("Vermogen handmatig laden/ontladen (W, max 800) — "
                + "voor de knoppen op Vandaag",
                12, false, ChartView.MUTED));
        manualPowerField = field("800", prefs.getString("manual_power_w", "800"), true);
        root.addView(manualPowerField);
        root.addView(label("Teruglevering: ct/kWh onder importprijs (0 = gelijk)",
                12, false, ChartView.MUTED));
        exportField = field("0", prefs.getString("export_discount", "0"), true);
        root.addView(exportField);
        root.addView(label("Minimale prijs-spreiding voor netladen (ct) — "
                + "netladen alleen als het beste latere ontlaadtarief meer "
                + "dan dit hoger is dan het laadtarief (0-100)",
                12, false, ChartView.MUTED));
        minSpreadField = field("20", prefs.getString("min_spread_ct", "20"), true);
        root.addView(minSpreadField);
        root.addView(label("Aansturing op de achtergrond", 17, true, ChartView.TEXT));
        root.addView(label("De aansturing draait als foreground service en "
                + "start automatisch na een reboot. Android kan hem alsnog "
                + "stoppen bij batterij-optimalisatie; zet die voor deze app "
                + "uit via onderstaande knop (één keer toestaan).",
                12, false, ChartView.MUTED));
        root.addView(button("Batterij-optimalisatie uitzetten voor deze app", false,
                new View.OnClickListener() {
                    public void onClick(View v) { requestBatteryExemption(); }
                }));
        root.addView(button("Instellingen opslaan", true,
                new View.OnClickListener() {
                    public void onClick(View v) { saveSettings(); }
                }));

        TextView foot = label("Aanname: verbruiksprofiel is de netto afname van ma 21 dec "
                + "(winterdag, nauwelijks zon) en wordt als bruto verbruik benaderd. "
                + "Accu 5,1 kWh, max 800 W, RTE 80% (laadefficiëntie 0,8). "
                + "Aansturing draait in de achtergrondservice; werkelijke "
                + "grafiekdata wordt alleen gelogd zolang de app open is.",
                11, false, ChartView.MUTED);
        root.addView(foot);
        return root;
    }

    private void saveSettings() {
        // Prijs-spreiding valideren: ongeldig -> vorige waarde houden,
        // anders klemmen op 0-100 ct; veld toont wat er echt opgeslagen is.
        double prevSpread = Planner.sanitizeMinSpreadCt(
                prefDouble("min_spread_ct", 20), 20);
        double newSpread;
        try {
            newSpread = Planner.sanitizeMinSpreadCt(
                    Double.parseDouble(clean(minSpreadField)), prevSpread);
        } catch (Exception e) {
            newSpread = prevSpread;
        }
        minSpreadField.setText(newSpread == Math.floor(newSpread)
                ? String.valueOf((long) newSpread) : String.valueOf(newSpread));
        prefs.edit()
                .putString("min_spread_ct", String.valueOf(newSpread))
                .putString("p1_ip", ipField.getText().toString().trim())
                .putString("zendure_ip", zendureIpField.getText().toString().trim())
                .putString("zendure_sn", zendureSnField.getText().toString().trim())
                .putString("solar_meter_ip", solarMeterIpField.getText().toString().trim())
                .putString("lat", clean(latField)).putString("lon", clean(lonField))
                .putString("kwp", clean(kwpField)).putString("dec", clean(decField))
                .putString("az", clean(azField))
                .putString("solar_correction", clean(solarFactorField))
                .putString("start_soc", clean(startSocField))
                .putString("min_soc", clean(minSocField))
                .putString("max_soc", clean(maxSocField))
                .putString("manual_power_w", clean(manualPowerField))
                .putString("export_discount", clean(exportField))
                .apply();
        setStatus("Instellingen opgeslagen.");
        pollP1();
        pollSolarMeter();
        fetchZendure(true);
        refreshRemote(true);
        refreshDay();
    }

    private String clean(EditText e) {
        return e.getText().toString().trim().replace(',', '.');
    }

    private String fmtSpread() {
        double v = Planner.sanitizeMinSpreadCt(prefDouble("min_spread_ct", 20), 20);
        return v == Math.floor(v) ? String.valueOf((long) v)
                : String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    private double prefDouble(String key, double def) {
        try { return Double.parseDouble(prefs.getString(key, String.valueOf(def))); }
        catch (Exception e) { return def; }
    }

    private String statusText(String extra) {
        StringBuilder sb = new StringBuilder();
        if (extra != null && !extra.isEmpty()) sb.append(extra).append('\n');
        sb.append(zendureStatus).append('\n');
        sb.append(p1Status).append('\n');
        sb.append(solarMeterStatus).append('\n');
        sb.append(forecastStatus).append('\n');
        sb.append(priceStatus).append('\n');
        sb.append("verbruik: vast profiel 'Normaal gebruik (21 dec)', 10,9 kWh/dag");
        return sb.toString();
    }

    private void setStatus(String extra) {
        if (statusView != null) statusView.setText(statusText(extra));
    }

    // ---------------- P1 live + actuals ----------------

    private void pollP1() {
        final String ip = prefs.getString("p1_ip", "");
        if (ip == null || ip.trim().isEmpty()) {
            p1Status = "P1: geen IP-adres ingesteld";
            liveP1Text = "Live P1: stel bij Instellingen het IP-adres in";
            setStatus(null);
            return;
        }
        io.execute(new Runnable() {
            public void run() {
                try {
                    Http.Resp r = Http.get(P1.url(ip), null);
                    if (r.code >= 400) throw new Exception("HTTP " + r.code);
                    final P1 p = P1.parse(r.body);
                    ui.post(new Runnable() {
                        public void run() {
                            p1Status = "P1: verbonden (" + ip.trim() + ")";
                            liveP1Text = "Live P1: "
                                    + String.format(Locale.ROOT, "%.0f W ",
                                            Math.abs(p.activePowerW))
                                    + (p.activePowerW >= 0 ? "afname" : "teruglevering");
                            long now = System.currentTimeMillis();
                            if (now - lastGridRecordMs >= 30000) {
                                lastGridRecordMs = now;
                                actuals.recordGrid(now, p.activePowerW);
                                persistActuals();
                            }
                            setStatus(null);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() {
                            p1Status = "P1: onbereikbaar (" + e.getMessage() + ")";
                            liveP1Text = "Live P1: onbereikbaar";
                            setStatus(null);
                        }
                    });
                }
            }
        });
    }

    private void persistActuals() {
        prefs.edit().putString("actuals_v1", actuals.serialize()).apply();
    }

    // ---------------- HomeWizard zonne-meter (alleen lezen) ----------------
    // Wi-Fi kWh-meter op de panelengroep, zelfde lokale API als de P1:
    // GET http://<ip>/api/v1/data, active_power_w positief = opbrengst
    // (HomeWizard API-docs, api-documentation.homewizard.com).

    private void testSolarMeter() {
        String ip = solarMeterIpField.getText().toString().trim();
        prefs.edit().putString("solar_meter_ip", ip).apply();
        if (ip.isEmpty()) {
            solarMeterTestView.setText("Vul eerst het IP-adres van de zonne-meter in.");
            return;
        }
        solarMeterTestView.setText("Verbinding testen met " + ip + " …");
        pollSolarMeter();
    }

    private void pollSolarMeter() {
        final String ip = prefs.getString("solar_meter_ip", "");
        if (ip == null || ip.trim().isEmpty()) {
            solarMeterStatus = "Zonne-meter: niet ingesteld";
            setStatus(null);
            return;
        }
        io.execute(new Runnable() {
            public void run() {
                try {
                    Http.Resp r = Http.get(P1.url(ip), null);
                    if (r.code >= 400) throw new Exception("HTTP " + r.code);
                    final P1 m = P1.parse(r.body);
                    if (Double.isNaN(m.activePowerW))
                        throw new Exception("geen active_power_w in antwoord");
                    ui.post(new Runnable() {
                        public void run() {
                            solarMeterStatus = "Zonne-meter: verbonden ("
                                    + ip.trim() + "), nu "
                                    + String.format(Locale.ROOT, "%.0f W",
                                            Math.max(0, m.activePowerW))
                                    + " opbrengst";
                            if (solarMeterTestView != null)
                                solarMeterTestView.setText("Verbonden: nu "
                                        + String.format(Locale.ROOT, "%.0f W",
                                                Math.max(0, m.activePowerW))
                                        + " zonopbrengst.");
                            long now = System.currentTimeMillis();
                            if (now - lastSolarMeterRecordMs >= 30000) {
                                lastSolarMeterRecordMs = now;
                                actuals.recordSolarMeter(now, m.activePowerW);
                                persistActuals();
                                if (tab == TAB_TODAY) refreshDay();
                            }
                            setStatus(null);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() {
                            solarMeterStatus = "Zonne-meter: onbereikbaar ("
                                    + e.getMessage() + ")";
                            if (solarMeterTestView != null)
                                solarMeterTestView.setText("Niet bereikbaar: "
                                        + e.getMessage() + ". Controleer: Lokale API "
                                        + "aan in de HomeWizard-app (Instellingen > "
                                        + "Apparaten > meter > Lokale API), IP-adres "
                                        + "gereserveerd in Google Wifi, telefoon op "
                                        + "hetzelfde netwerk.");
                            setStatus(null);
                        }
                    });
                }
            }
        });
    }

    // ---------------- Zendure uitlezen (alleen lezen) ----------------

    private void testZendure() {
        String ip = zendureIpField.getText().toString().trim();
        prefs.edit().putString("zendure_ip", ip).apply();
        if (ip.isEmpty()) {
            zendureTestView.setText("Vul eerst het IP-adres van de Zendure in.");
            return;
        }
        zendureTestView.setText("Verbinding testen met " + ip + " …");
        fetchZendure(true);
    }

    private void fetchZendure(final boolean userInitiated) {
        final String ip = prefs.getString("zendure_ip", "");
        if (ip == null || ip.trim().isEmpty()) {
            zendureStatus = "Zendure: geen IP-adres ingesteld";
            if (userInitiated && zendureTestView != null)
                zendureTestView.setText("Geen IP-adres ingesteld.");
            setStatus(null);
            return;
        }
        io.execute(new Runnable() {
            public void run() {
                try {
                    Http.Resp r = Http.get(Zendure.url(ip), null);
                    if (r.code >= 400) throw new Exception("HTTP " + r.code);
                    final Zendure z = Zendure.parse(r.body);
                    z.fetchedAtMs = System.currentTimeMillis();
                    ui.post(new Runnable() {
                        public void run() {
                            zendure = z;
                            if (z.sn != null && !z.sn.equals(
                                    prefs.getString("zendure_sn", ""))) {
                                prefs.edit().putString("zendure_sn", z.sn).apply();
                                if (zendureSnField != null)
                                    zendureSnField.setText(z.sn);
                            }
                            updateTestsView();
                            actuals.recordZendure(z.fetchedAtMs,
                                    z.hasSoc() ? z.socPercent : Double.NaN,
                                    z.netPowerW(), z.solarInputW);
                            persistActuals();
                            zendureStatus = "Zendure: verbonden, " + z.describe()
                                    + ", bijgewerkt " + fmtClockSec(z.fetchedAtMs);
                            if (zendureTestView != null)
                                zendureTestView.setText("Verbonden: " + z.describe()
                                        + (z.product != null ? " (" + z.product + ")" : ""));
                            refreshDay();
                            setStatus(null);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() {
                            zendureStatus = "Zendure: niet bereikbaar (" + e.getMessage()
                                    + "). Controleer IP-adres en zelfde netwerk; "
                                    + "staat HEMS aan in de Zendure-app (daarna app verlaten)?";
                            if (zendureTestView != null)
                                zendureTestView.setText("Niet bereikbaar: " + e.getMessage()
                                        + ". Controleer het IP-adres, dat de telefoon op "
                                        + "hetzelfde wifi-netwerk zit, en dat HEMS is "
                                        + "toegevoegd in de Zendure-app (daarna de app verlaten).");
                            setStatus(null);
                        }
                    });
                }
            }
        });
    }

    private double measuredSocPercent() {
        if (zendure != null && zendure.hasSoc()
                && System.currentTimeMillis() - zendure.fetchedAtMs < 5 * 60000L)
            return zendure.socPercent;
        return Double.NaN;
    }

    private String fmtClockSec(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
        f.setTimeZone(TZ);
        return f.format(new java.util.Date(ms));
    }

    // ---------------- Forecast + prijzen ----------------

    private void loadCaches() {
        String fc = prefs.getString("forecast_cache_v4", null);
        if (fc != null) {
            try {
                int nl = fc.indexOf('\n');
                String kind = fc.substring(0, nl), body = fc.substring(nl + 1);
                forecast = "openmeteo".equals(kind)
                        ? Forecast.parseOpenMeteo(body, prefDouble("solar_correction", 1.0))
                        : Forecast.parse(body);
                forecast.fetchedAtMs = prefs.getLong("forecast_fetched_at", 0);
                forecastStatus = "zon: " + forecast.source + ", cache van "
                        + fmtTime(forecast.fetchedAtMs);
            } catch (Exception ignored) { }
        }
        prices = Prices.fromCache(prefs.getString("prices_cache", null));
        if (prices != null)
            priceStatus = "prijzen: " + prices.source + ", cache van "
                    + fmtTime(prices.fetchedAtMs) + priceUntil();
    }

    private String priceUntil() {
        if (prices == null || prices.eurPerKwh.isEmpty()) return "";
        long last = prices.eurPerKwh.lastKey() + 15;
        return ", tot " + fmtClock(last);
    }

    private void refreshRemote(final boolean force) {
        io.execute(new Runnable() {
            public void run() {
                long fcAge = System.currentTimeMillis()
                        - (forecast == null ? 0 : forecast.fetchedAtMs);
                if (force || forecast == null || fcAge > 60 * 60000L) {
                    String omError = null;
                    try {
                        String url = Forecast.openMeteoUrl(prefDouble("lat", 52.12),
                                prefDouble("lon", 5.28), (int) prefDouble("dec", 35),
                                (int) prefDouble("az", 0));
                        Http.Resp r = Http.get(url, null);
                        if (r.code >= 400) throw new Exception("HTTP " + r.code);
                        Forecast f = Forecast.parseOpenMeteo(r.body, prefDouble("solar_correction", 1.0));
                        f.fetchedAtMs = System.currentTimeMillis();
                        forecast = f;
                        prefs.edit().putString("forecast_cache_v4", "openmeteo\n" + r.body)
                                .putLong("forecast_fetched_at", f.fetchedAtMs).apply();
                        forecastStatus = "zon: " + f.source + ", opgehaald "
                                + fmtTime(f.fetchedAtMs);
                    } catch (Exception e) {
                        omError = e.getMessage();
                    }
                    if (omError != null) {
                        try {
                            String url = Forecast.url(prefDouble("lat", 52.12),
                                    prefDouble("lon", 5.28), (int) prefDouble("dec", 35),
                                    (int) prefDouble("az", 0), prefDouble("kwp", 3.6));
                            Http.Resp r = Http.get(url, null);
                            Forecast f = Forecast.parse(r.body);
                            f.fetchedAtMs = System.currentTimeMillis();
                            forecast = f;
                            prefs.edit().putString("forecast_cache_v4",
                                            "forecastsolar\n" + r.body)
                                    .putLong("forecast_fetched_at", f.fetchedAtMs).apply();
                            forecastStatus = "zon: Forecast.Solar (fallback; Open-Meteo "
                                    + "mislukt: " + omError + "), opgehaald "
                                    + fmtTime(f.fetchedAtMs);
                        } catch (Exception e2) {
                            forecastStatus = "zon: ophalen mislukt (Open-Meteo: " + omError
                                    + "; Forecast.Solar: " + e2.getMessage() + ")"
                                    + (forecast != null ? ", cache gebruikt"
                                            : ", rekenen met 0 W zon");
                        }
                    }
                }
                try {
                    Prices p = null;
                    String zpError = null;
                    if (Prices.isLoggedIn(prefs)) {
                        try { p = Prices.fetchZonneplan(prefs); }
                        catch (Exception e) { zpError = e.getMessage(); }
                    }
                    if (p == null || p.eurPerKwh.isEmpty()) {
                        Prices ez = Prices.fetchEnergyZero();
                        if (p == null) p = ez;
                    }
                    prices = p;
                    prefs.edit().putString("prices_cache", p.toCache()).apply();
                    priceStatus = "prijzen: " + p.source + ", opgehaald "
                            + fmtTime(p.fetchedAtMs) + priceUntil()
                            + (zpError != null ? " (Zonneplan mislukt: " + zpError + ")" : "")
                            + (Prices.isLoggedIn(prefs) ? ""
                                    : " — log in voor echte Zonneplan-prijzen");
                } catch (Exception e) {
                    priceStatus = "prijzen: ophalen mislukt (" + e.getMessage() + ")"
                            + (prices != null ? ", cache gebruikt" : "");
                }
                ui.post(new Runnable() {
                    public void run() { refreshDay(); setStatus(null); }
                });
            }
        });
    }

    private void requestOtp() {
        final String email = emailField.getText().toString().trim();
        if (email.isEmpty()) { setStatus("Vul eerst je Zonneplan e-mailadres in."); return; }
        prefs.edit().putString("zp_email", email).apply();
        setStatus("Inlogcode aanvragen…");
        io.execute(new Runnable() {
            public void run() {
                try {
                    loginState = Prices.requestOtp(email);
                    ui.post(new Runnable() {
                        public void run() {
                            setStatus("Code verstuurd naar " + email + ". Vul hem hieronder in.");
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() {
                            setStatus("Code aanvragen mislukt: " + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    private void submitOtp() {
        if (loginState == null) { setStatus("Vraag eerst een inlogcode aan."); return; }
        final String otp = otpField.getText().toString().trim();
        setStatus("Code bevestigen…");
        io.execute(new Runnable() {
            public void run() {
                try {
                    Prices.submitOtp(loginState, otp, prefs);
                    loginState = null;
                    ui.post(new Runnable() {
                        public void run() {
                            setStatus("Ingelogd bij Zonneplan. Prijzen ophalen…");
                            refreshRemote(true);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() {
                            setStatus("Inloggen mislukt: " + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    // ---------------- Dagberekening ----------------

    private static class DayData {
        long start; int n;
        double[] load, solar, price;
        double[] chargeGrid, chargeSolar, dischargeNeg, socPlan;
        boolean hasPlan;
        double solarKwh;
    }

    private DayData[] computeDays(Planner.Result[] planOut, double[] startSocOut) {
        long nowMs = System.currentTimeMillis();
        long todayStart = DayUtil.dayStartEpochMin(nowMs, 0);
        long tomorrowStart = DayUtil.dayStartEpochMin(nowMs, 1);
        long afterTomorrow = DayUtil.dayStartEpochMin(nowMs, 2);
        DayData[] days = new DayData[2];
        long[] starts = {todayStart, tomorrowStart};
        for (int d = 0; d < 2; d++) {
            DayData dd = new DayData();
            dd.start = starts[d];
            dd.n = DayUtil.quartersInDay(dd.start);
            dd.load = new double[dd.n];
            dd.solar = new double[dd.n];
            dd.price = new double[dd.n];
            dd.chargeGrid = nanArray(dd.n);
            dd.chargeSolar = nanArray(dd.n);
            dd.dischargeNeg = nanArray(dd.n);
            dd.socPlan = nanArray(dd.n);
            for (int i = 0; i < dd.n; i++) {
                long t = dd.start + i * 15L;
                dd.load[i] = NormalProfile.expectedNetW(t);
                dd.solar[i] = forecast == null ? 0 : forecast.wattsAt(t + 7);
                dd.solarKwh += dd.solar[i] * 0.25 / 1000.0;
                Double pr = prices == null ? null : prices.at(t);
                dd.price[i] = pr == null ? Double.NaN : pr * 100.0;
            }
            days[d] = dd;
        }

        // Planhorizon: vanaf nu tot morgen 24:00, ingekort tot bekende prijzen
        long horizonStart = DayUtil.quarterStartEpochMin(nowMs);
        long horizonEnd = afterTomorrow;
        if (prices != null && !prices.eurPerKwh.isEmpty()) {
            long lastEnd = prices.eurPerKwh.lastKey() + 15;
            if (lastEnd < horizonEnd) horizonEnd = Math.max(tomorrowStart, lastEnd);
        } else {
            horizonEnd = tomorrowStart;
        }
        int hn = (int) Math.max(0, (horizonEnd - horizonStart) / 15L);
        double[] hLoad = new double[hn], hSolar = new double[hn], hPrice = new double[hn];
        for (int i = 0; i < hn; i++) {
            long t = horizonStart + i * 15L;
            int d = t < tomorrowStart ? 0 : 1;
            int idx = (int) ((t - days[d].start) / 15L);
            hLoad[i] = days[d].load[idx];
            hSolar[i] = days[d].solar[idx];
            hPrice[i] = days[d].price[idx];
        }
        Planner.Params params = new Planner.Params();
        double measuredSoc = measuredSocPercent();
        double startSocPct = Double.isNaN(measuredSoc)
                ? clamp(prefDouble("start_soc", 50), 0, 100)
                : clamp(measuredSoc, 0, 100);
        params.startSocKwh = params.capacityKwh * startSocPct / 100.0;
        params.minSocKwh = params.capacityKwh
                * clamp(prefDouble("min_soc", 10), 0, 100) / 100.0;
        params.exportDiscountCt = prefDouble("export_discount", 0);
        params.minSpreadCt = Planner.sanitizeMinSpreadCt(
                prefDouble("min_spread_ct", 20), 20);
        Planner.Result plan = Planner.plan(hLoad, hSolar, hPrice, params);
        planOut[0] = plan;
        startSocOut[0] = startSocPct;

        for (int i = 0; i < hn; i++) {
            long t = horizonStart + i * 15L;
            int d = t < tomorrowStart ? 0 : 1;
            int idx = (int) ((t - days[d].start) / 15L);
            if (idx < 0 || idx >= days[d].n) continue;
            days[d].chargeGrid[idx] = plan.chargeGridW[i];
            days[d].chargeSolar[idx] = plan.chargeSolarW[i];
            days[d].dischargeNeg[idx] = -plan.dischargeW[i];
            days[d].socPlan[idx] = plan.socEndKwh[i] / params.capacityKwh * 100.0;
            days[d].hasPlan = true;
        }
        return days;
    }

    /**
     * Gecombineerde planlijn (v6): één gestippelde lijn, laden positief,
     * ontladen negatief, en waar niets gepland is loopt hij gewoon op de
     * nullijn (0) in plaats van te verdwijnen. Alleen buiten de
     * planhorizon (NaN) en op Vandaag vóór "nu" is er een gat.
     * Kleur per kwartier: blauw = net, groen = zon, terracotta =
     * ontladen, neutraal grijs op de nullijn.
     */
    private ChartView.Series planSeries(DayData dd, boolean isToday, int nowIdx) {
        double[] combined = DayUtil.planCombined(
                dd.chargeGrid, dd.chargeSolar, dd.dischargeNeg);
        int[] kinds = DayUtil.planKinds(
                dd.chargeGrid, dd.chargeSolar, dd.dischargeNeg);
        int[] colors = new int[kinds.length];
        for (int i = 0; i < kinds.length; i++) {
            colors[i] = kinds[i] == 1 ? ChartView.PRICE
                    : kinds[i] == 2 ? ChartView.GREEN
                    : kinds[i] == 3 ? ChartView.LOAD
                    : ChartView.MUTED;
        }
        if (isToday) combined = DayUtil.expectedFromNow(combined, nowIdx);
        return new ChartView.Series("Plan laden/ontladen", ChartView.MUTED, combined)
                .dashed().pointColors(colors).noLegend();
    }

    private double[] nanArray(int n) {
        double[] a = new double[n];
        java.util.Arrays.fill(a, Double.NaN);
        return a;
    }

    // ---------------- Dag-tabblad tekenen ----------------

    private TextView chip(LinearLayout row, String title, String value) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(cardBg());
        box.setPadding(dp(10), dp(8), dp(10), dp(8));
        // Alle vier blokken exact even groot: gelijke breedte (weight) én hoogte
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(78), 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        box.setLayoutParams(lp);
        TextView t = label(title, 11, false, ChartView.MUTED);
        t.setPadding(0, 0, 0, dp(2));
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(t);
        TextView v = label(value, 15, true, ChartView.TEXT);
        v.setPadding(0, 0, 0, 0);
        v.setMaxLines(2);
        v.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(v);
        row.addView(box);
        return v;
    }

    private void refreshDay() {
        if (dayContent == null || tab == TAB_SETTINGS || tab == TAB_TESTS) return;
        boolean isToday = tab == TAB_TODAY;
        Planner.Result[] planOut = new Planner.Result[1];
        double[] startSocOut = new double[1];
        DayData[] days = computeDays(planOut, startSocOut);
        DayData dd = days[isToday ? 0 : 1];
        Planner.Result plan = planOut[0];
        double startSocPct = startSocOut[0];
        long nowMs = System.currentTimeMillis();
        long nowQ = DayUtil.quarterStartEpochMin(nowMs);

        dayContent.removeAllViews();

        SimpleDateFormat df = new SimpleDateFormat("EEEE d MMMM", new Locale("nl", "NL"));
        df.setTimeZone(TZ);
        TextView dateLbl = label((isToday ? "Vandaag · " : "Morgen · ")
                + df.format(new java.util.Date(dd.start * 60000L)),
                15, true, ChartView.TEXT);
        dateLbl.setPadding(dp(3), dp(4), 0, dp(8));
        dayContent.addView(dateLbl);

        // Chips (alle vier even groot)
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        String accuVal, planVal;
        if (isToday) {
            double measuredSoc = measuredSocPercent();
            if (!Double.isNaN(measuredSoc) && zendure != null
                    && !Double.isNaN(zendure.netPowerW())) {
                double net = zendure.netPowerW();
                String power = net > 5 ? String.format(Locale.ROOT, "%.0f W laden", net)
                        : net < -5 ? String.format(Locale.ROOT, "%.0f W ontladen", -net)
                        : "stilstand";
                accuVal = String.format(Locale.ROOT, "%.0f%%\n%s", startSocPct, power);
            } else {
                accuVal = String.format(Locale.ROOT, "%.0f%% · %.1f kWh",
                        startSocPct, 5.1 * startSocPct / 100).replace('.', ',');
            }
            planVal = planChipValue(dd, plan);
        } else {
            double socStart = lastFinite(days[0].socPlan);
            accuVal = Double.isNaN(socStart) ? "—"
                    : String.format(Locale.ROOT, "%.0f%%\nverwacht 00:00", socStart);
            planVal = dd.hasPlan ? planChipValue(dd, plan) : "Nog onbekend";
        }
        chip(chips, "Accu", accuVal);
        chip(chips, "Zon verwacht",
                String.format(Locale.ROOT, "%.1f kWh", dd.solarKwh).replace('.', ','));
        if (isToday) {
            Double cur = prices == null ? null : prices.at(nowQ);
            chip(chips, "Prijs nu", cur == null ? "—" : fmtCt(cur * 100));
        } else {
            double avg = avgFinite(dd.price);
            chip(chips, "Prijs gem.", Double.isNaN(avg) ? "—" : fmtCt(avg));
        }
        chip(chips, "Plan", planVal);
        dayContent.addView(chips);

        if (isToday) {
            TextView live = label(liveP1Text, 13, false, ChartView.MUTED);
            live.setPadding(dp(3), dp(8), 0, 0);
            dayContent.addView(live);
            dayContent.addView(modeCard());
        }

        boolean tomorrowPricesKnown = DayUtil.pricesComplete(prices, days[1].start);
        if (!isToday && !tomorrowPricesKnown) {
            dayContent.addView(noteCard("Prijzen voor morgen nog niet bekend "
                    + "(meestal rond 13:00). Verbruik en zon hieronder zijn alvast "
                    + "de verwachting; het laadplan voor morgen volgt zodra de "
                    + "prijzen er zijn."));
        }

        // Grafiek 1: verbruik & zon. Uniforme conventie (v4): verwacht =
        // gestippeld, werkelijk = dik doorgetrokken; op Vandaag breken de
        // lijnen bij "nu" (werkelijk t/m nu, verwacht vanaf nu).
        int nowIdx = isToday ? DayUtil.indexInDay(dd.start, nowQ) : -1;
        ChartView c1 = new ChartView(this)
                .setup("Verbruik & zon",
                        isToday ? "Werkelijk t/m nu · verwacht vanaf nu"
                                : "Verwacht verbruik en zonneopbrengst",
                        "W", "", dd.start)
                .add(new ChartView.Series("Verbruik verwacht", ChartView.LOAD,
                        isToday ? DayUtil.expectedFromNow(dd.load, nowIdx) : dd.load).dashed())
                .add(new ChartView.Series("Zon verwacht", ChartView.SOLAR,
                        isToday ? DayUtil.expectedFromNow(dd.solar, nowIdx) : dd.solar)
                        .dashed().fill());
        if (isToday) {
            // Werkelijke zon alleen uit meting (Zendure solarInputPower),
            // nooit uit een forecast. Meet die niets (AC-koppeling: veld
            // 0/afwezig), dan geen zon-lijn en eerlijk de afgeleide
            // netto-lijn uit P1 + accu: verbruik - zon = net - acculading.
            if (actuals.solarMeasuredOnDay(dd.start)) {
                double[] loadAct = DayUtil.actualUntilNow(
                        actuals.loadSeriesForDay(dd.start), nowIdx);
                double[] solarAct = DayUtil.actualUntilNow(
                        actuals.bestSolarSeriesForDay(dd.start), nowIdx);
                if (anyFinite(loadAct))
                    c1.add(new ChartView.Series("Verbruik werkelijk", ChartView.LOAD, loadAct).thick());
                if (anyFinite(solarAct))
                    c1.add(new ChartView.Series("Zon werkelijk", ChartView.SOLAR, solarAct).thick());
            } else {
                double[] netAct = DayUtil.actualUntilNow(
                        actuals.netLoadSeriesForDay(dd.start), nowIdx);
                if (anyFinite(netAct))
                    c1.add(new ChartView.Series("Verbruik min zon werkelijk",
                            ChartView.LOAD, netAct).thick());
            }
            c1.nowMarker(nowQ);
        }
        addChart(c1);

        // Grafiek 2: prijs
        int cheapest = argExtreme(dd.price, true), dearest = argExtreme(dd.price, false);
        String annL = cheapest >= 0 ? "goedkoopste " + fmtClock(dd.start + cheapest * 15L)
                + " · " + fmtCt(dd.price[cheapest]) : "";
        String annR = dearest >= 0 ? "duurste " + fmtClock(dd.start + dearest * 15L)
                + " · " + fmtCt(dd.price[dearest]) : "";
        ChartView c2 = new ChartView(this)
                .setup("Kwartierprijs",
                        (prices == null ? "nog geen prijzen" : prices.source) + " · ct/kWh",
                        "ct/kWh", "", dd.start)
                .add(new ChartView.Series("Prijs", ChartView.PRICE, dd.price)
                        .type(ChartView.STEP).fill())
                .annotate(annL, annR);
        if (isToday) c2.nowMarker(nowQ);
        addChart(c2);

        // Grafiek 3 (v6): één gecombineerde gestippelde planlijn die op
        // de nullijn loopt als er niets gepland is (kleur per soort),
        // werkelijk accuvermogen dik doorgetrokken, en SOC als staven
        // vanaf de nullijn: 0% SOC = 0 W, 100% bovenaan het positieve
        // deel (uitgelijnde assen). Geplande SOC = lichte staven,
        // werkelijke SOC = volle, smallere staven. Breuk bij "nu".
        ChartView c3 = new ChartView(this)
                .setup("Plan laden / ontladen",
                        isToday ? "Werkelijk t/m nu · gepland vanaf nu · SOC-staven vanaf nullijn"
                                : "Laden positief · ontladen negatief · SOC-staven vanaf nullijn",
                        "W", "%", dd.start)
                .add(new ChartView.Series("SOC gepland",
                        android.graphics.Color.argb(64, 23, 128, 128),
                        isToday ? DayUtil.expectedFromNow(dd.socPlan, nowIdx) : dd.socPlan)
                        .type(ChartView.BAR).right())
                .add(planSeries(dd, isToday, nowIdx))
                .add(new ChartView.Series("laden net", ChartView.PRICE,
                        new double[]{Double.NaN}).dashed())
                .add(new ChartView.Series("laden zon", ChartView.GREEN,
                        new double[]{Double.NaN}).dashed())
                .add(new ChartView.Series("ontladen", ChartView.LOAD,
                        new double[]{Double.NaN}).dashed());
        if (isToday) {
            double[] battAct = DayUtil.actualUntilNow(
                    actuals.seriesForDay(dd.start, Actuals.BATT), nowIdx);
            double[] socAct = DayUtil.actualUntilNow(
                    actuals.seriesForDay(dd.start, Actuals.SOC), nowIdx);
            if (anyFinite(socAct))
                c3.add(new ChartView.Series("SOC werkelijk",
                        android.graphics.Color.argb(178, 23, 128, 128), socAct)
                        .type(ChartView.BAR).right().barWidth(0.5f));
            if (anyFinite(battAct))
                c3.add(new ChartView.Series("Accu werkelijk", ChartView.CHARCOAL, battAct).thick());
            c3.nowMarker(nowQ);
        }
        c3.fixedLeft(-900, 900).fixedRight(0, 100).alignRightZero();
        addChart(c3);

        // Beslissing + samenvatting
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBg());
        card.setPadding(dp(16), dp(12), dp(16), dp(14));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(12), 0, 0);
        card.setLayoutParams(clp);
        card.addView(label("Beslissing", 17, true, ChartView.TEXT));
        String decision;
        if (isToday) {
            decision = plan.decision;
        } else if (!dd.hasPlan) {
            decision = "Nog geen plan voor morgen: de kwartierprijzen zijn nog "
                    + "niet bekend (meestal rond 13:00).";
        } else {
            decision = "Plan voor morgen op basis van de verwachte zon, het "
                    + "verbruiksprofiel en de kwartierprijzen"
                    + (prices != null && prices.source.contains("indicatief")
                            ? " (indicatieve prijzen, niet Zonneplan)" : "")
                    + ". Zonne-overschot gaat eerst de accu in; netladen alleen "
                    + "bij spreiding > " + fmtSpread() + " ct en onvoldoende zon.";
        }
        TextView dv = label(decision, 14, false, ChartView.TEXT);
        card.addView(dv);
        TextView sv = label(buildDaySummary(dd, isToday, startSocPct), 13, false,
                ChartView.MUTED);
        card.addView(sv);
        dayContent.addView(card);

        if (isToday) {
            long first = actuals.firstQuarterForDay(dd.start);
            String actText = first < 0
                    ? "Werkelijke data: nog geen metingen voor vandaag "
                            + "(loggen gebeurt zolang de app open is)."
                    : "Werkelijke data gelogd vanaf " + fmtClock(first)
                            + " (alleen zolang de app open is; gaten = app was dicht).";
            if (actuals.solarMeterMeasuredOnDay(dd.start))
                actText += " Werkelijke zon via de HomeWizard zonne-meter; "
                        + "verbruik = net + zon - netto acculading.";
            else if (!actuals.solarMeasuredOnDay(dd.start))
                actText += " Werkelijke zon wordt niet apart gemeten "
                        + "(stel bij Instellingen het IP van de HomeWizard "
                        + "zonne-meter in; Zendure solarInputPower is 0/afwezig "
                        + "bij AC-koppeling en P1 meet alleen netto). "
                        + "'Verbruik min zon' = netvermogen - netto acculading.";
            TextView av = label(actText, 12, false, ChartView.MUTED);
            av.setPadding(dp(3), dp(10), 0, 0);
            dayContent.addView(av);
        }

        TextView st = label(statusText(null), 12, false, ChartView.MUTED);
        st.setPadding(dp(3), dp(6), 0, 0);
        dayContent.addView(st);
        dayContent.addView(button("Vernieuw zon + prijzen + Zendure", false,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        refreshRemote(true); fetchZendure(true); pollP1(); pollSolarMeter();
                    }
                }));
    }

    private LinearLayout noteCard(String text) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.rgb(253, 246, 227));
        d.setCornerRadius(dp(14));
        d.setStroke(1, Color.rgb(232, 213, 160));
        card.setBackground(d);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(12), 0, 0);
        card.setLayoutParams(lp);
        card.addView(label(text, 14, false, ChartView.TEXT));
        return card;
    }

    private String planChipValue(DayData dd, Planner.Result plan) {
        int firstGrid = firstPositive(dd.chargeGrid);
        if (firstGrid >= 0) return "Netladen " + fmtClock(dd.start + firstGrid * 15L);
        if (sumKwh(dd.chargeSolar) > 0.001) return "Alleen zon";
        if (!dd.hasPlan) return "Nog onbekend";
        return "Niets doen";
    }

    private String buildDaySummary(DayData dd, boolean isToday, double startSocPct) {
        StringBuilder sb = new StringBuilder();
        if (isToday) {
            sb.append("Start-SOC plan: ")
                    .append(String.format(Locale.ROOT, "%.0f%%", startSocPct))
                    .append(Double.isNaN(measuredSocPercent())
                            ? " (instelling, Zendure niet verbonden)\n"
                            : " (gemeten via Zendure)\n");
        }
        sb.append("Zon verwacht: ").append(fmtKwh(dd.solarKwh)).append('\n');
        double solarCharge = sumKwh(dd.chargeSolar);
        double gridCharge = sumKwh(dd.chargeGrid);
        double discharge = -sumKwh(dd.dischargeNeg);
        sb.append("Laden uit zon: ").append(fmtKwh(solarCharge)).append('\n');
        if (gridCharge > 0.001) {
            int f = firstPositive(dd.chargeGrid), l = lastPositive(dd.chargeGrid);
            sb.append("Laden uit net: ").append(fmtKwh(gridCharge))
                    .append(" (").append(fmtClock(dd.start + f * 15L))
                    .append("–").append(fmtClock(dd.start + (l + 1) * 15L))
                    .append(")\n");
        } else {
            sb.append("Laden uit net: 0 kWh\n");
        }
        if (discharge > 0.001) {
            int f = firstNegative(dd.dischargeNeg), l = lastNegative(dd.dischargeNeg);
            sb.append("Ontladen: ").append(fmtKwh(discharge))
                    .append(" (").append(fmtClock(dd.start + f * 15L))
                    .append("–").append(fmtClock(dd.start + (l + 1) * 15L))
                    .append(")\n");
        } else {
            sb.append("Ontladen: 0 kWh\n");
        }
        double endSoc = lastFinite(dd.socPlan);
        if (!Double.isNaN(endSoc))
            sb.append("SOC einde dag (gepland): ")
                    .append(String.format(Locale.ROOT, "%.0f%%", endSoc));
        return sb.toString().trim();
    }

    private void addChart(ChartView c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(12), 0, 0);
        c.setLayoutParams(lp);
        dayContent.addView(c);
    }


    // ---------------- Tests-tabblad (v8, handmatige sturing) ----------------
    // Eerste echte sturing, uitsluitend handmatig: elke test start met een
    // bevestigingsdialoog, heeft vaste max duur/vermogen (cap 400 W in
    // Control), ververst het setpoint elke ~10 s (behalve vervaltest),
    // eindigt altijd met een 0 W-commando en logt alles met tijdstempels.
    // Noodstop is zichtbaar tijdens elke sturingstest. Verlaten van het
    // tabblad of app naar achtergrond stopt de test direct (0 W).
    // GEEN automatische planner-sturing, geen achtergrondservice.


    // ---------------- Aansturing: modusknoppen ----------------

    /**
     * Drie modusknoppen prominent bovenaan Vandaag (niet op Tests: dit is
     * dagelijks gebruik, geen test). Actieve modus is altijd zichtbaar.
     */
    private LinearLayout modeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBg());
        card.setPadding(dp(16), dp(12), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(12), 0, 0);
        card.setLayoutParams(lp);
        card.addView(label("Aansturing", 17, true, ChartView.TEXT));
        boolean enabled = prefs.getBoolean("control_enabled", false);
        Regulator.Mode mode = Regulator.modeFromString(
                prefs.getString("control_mode", "AUTO"));
        String status = enabled
                ? "Actief: " + Regulator.modeLabel(mode)
                        + (prefs.getString("control_status", "").isEmpty() ? ""
                                : "\n" + prefs.getString("control_status", ""))
                : "Aansturing staat uit. Kies een modus om te starten.";
        card.addView(label(status, 13, false, ChartView.MUTED));
        int manualW = (int) clamp(prefDouble("manual_power_w", 800), 0, 800);
        card.addView(button("Opladen tot max SOC (" + manualW + " W)",
                enabled && mode == Regulator.Mode.CHARGE_MAX,
                new View.OnClickListener() {
                    public void onClick(View v) { setMode(Regulator.Mode.CHARGE_MAX); }
                }));
        card.addView(button("Ontladen tot min SOC (" + manualW + " W)",
                enabled && mode == Regulator.Mode.DISCHARGE_MIN,
                new View.OnClickListener() {
                    public void onClick(View v) { setMode(Regulator.Mode.DISCHARGE_MIN); }
                }));
        card.addView(button("Automatische aansturing (app-plan)",
                enabled && mode == Regulator.Mode.AUTO,
                new View.OnClickListener() {
                    public void onClick(View v) { setMode(Regulator.Mode.AUTO); }
                }));
        if (enabled) {
            card.addView(button("Aansturing stoppen (0 W)", false,
                    new View.OnClickListener() {
                        public void onClick(View v) { stopControl(); }
                    }));
        }
        return card;
    }

    private void setMode(Regulator.Mode mode) {
        prefs.edit().putString("control_mode", mode.name())
                .putBoolean("control_enabled", true).apply();
        AppLog.appendEvent(this, "INFO",
                "modus gekozen: " + Regulator.modeLabel(mode));
        requestNotificationPermission();
        ControlService.start(this, "handmatig gestart");
        logTest("Modus: " + Regulator.modeLabel(mode) + " (service gestart).");
        refreshDay();
    }

    private void stopControl() {
        prefs.edit().putBoolean("control_enabled", false).apply();
        ControlService.stop(this);
        logTest("Aansturing gestopt door gebruiker (service stuurt 0 W).");
        refreshDay();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(
                        new String[]{"android.permission.POST_NOTIFICATIONS"}, 9);
            } catch (Exception ignored) { }
        }
    }

    private void requestBatteryExemption() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && Build.VERSION.SDK_INT >= 23
                    && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                new AlertDialog.Builder(this).setTitle("Al uitgeschakeld")
                        .setMessage("Batterij-optimalisatie staat al uit voor "
                                + "deze app; de aansturing kan ongehinderd "
                                + "doorlopen.")
                        .setPositiveButton("OK", null).show();
                return;
            }
            Intent i = new Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            new AlertDialog.Builder(this).setTitle("Handmatig instellen")
                    .setMessage("Open Android-instellingen > Apps > Zendure "
                            + "planner > Batterij en kies 'Onbeperkt' / "
                            + "'Niet optimaliseren'.")
                    .setPositiveButton("OK", null).show();
        }
    }

    private LinearLayout buildTests() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8), dp(14), dp(24));
        root.addView(label("Tests & logboeken", 17, true, ChartView.TEXT));
        root.addView(label("De eenmalige sturingstests uit v8 zijn verwijderd "
                + "(live bewezen op 31 dec 2026: sturen werkt, setpoint "
                + "vervalt niet binnen 10 min, BMS begrenst bij leeg). "
                + "Aansturing zelf zit op Vandaag. Voorwaarde blijft: HEMS "
                + "voor dit apparaat uit in de Zendure-app, geen "
                + "ZENKI-regels, Zendure-app gesloten — er mag maar één "
                + "controller sturen.",
                12, false, ChartView.MUTED));
        testStatusView = label("", 13, false, ChartView.MUTED);
        root.addView(testStatusView);

        emergencyStopButton = button("NOODSTOP — aansturing uit, direct 0 W", true,
                new View.OnClickListener() {
                    public void onClick(View v) { emergencyStop(); }
                });
        GradientDrawable red = new GradientDrawable();
        red.setCornerRadius(dp(12));
        red.setColor(Color.rgb(178, 44, 36));
        emergencyStopButton.setBackground(red);
        root.addView(emergencyStopButton);

        root.addView(button("Verbindingstest (alleen lezen)", false,
                new View.OnClickListener() {
                    public void onClick(View v) { runConnectionTest(); }
                }));

        root.addView(label("Uitvallog", 17, true, ChartView.TEXT));
        root.addView(label("De aansturingsservice schrijft elke minuut een "
                + "hartslag weg. Bij elke start wordt een gat van meer dan "
                + "2 minuten als uitval gelogd, met startreden "
                + "(handmatig/reboot/crash-herstart/watchdog) en crashes "
                + "met stacktrace.",
                12, false, ChartView.MUTED));
        outageView = label("", 13, false, ChartView.TEXT);
        root.addView(outageView);
        root.addView(button("Uitvallog delen", false,
                new View.OnClickListener() {
                    public void onClick(View v) { shareOutageLog(); }
                }));
        root.addView(button("Uitvallog wissen", false,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        AppLog.clearEvents(MainActivity.this);
                        updateTestsView();
                    }
                }));

        root.addView(label("Regellog (nulmeting)", 17, true, ChartView.TEXT));
        root.addView(label("Elke regellus (~10 s) wordt vastgelegd in een "
                + "CSV per dag: P1-netvermogen, zon, setpoint, gemeten "
                + "accuvermogen en SOC. Alleen meten, de regeling is "
                + "ongewijzigd. Bewaartermijn 7 dagen. Deel na een dag "
                + "de CSV van vandaag/gisteren voor analyse.",
                12, false, ChartView.MUTED));
        regellogView = label("", 13, false, ChartView.TEXT);
        root.addView(regellogView);
        root.addView(button("Regellog CSV delen (vandaag)", false,
                new View.OnClickListener() {
                    public void onClick(View v) { shareRegellog(0); }
                }));
        root.addView(button("Regellog CSV delen (gisteren)", false,
                new View.OnClickListener() {
                    public void onClick(View v) { shareRegellog(1); }
                }));

        root.addView(label("Logboek", 17, true, ChartView.TEXT));
        root.addView(button("Logboek delen", false,
                new View.OnClickListener() {
                    public void onClick(View v) { shareTestLog(); }
                }));
        root.addView(button("Logboek wissen", false,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        synchronized (testLog) { testLog.setLength(0); }
                        if (testLogView != null) testLogView.setText("");
                    }
                }));
        testLogView = label("", 12, false, ChartView.TEXT);
        testLogView.setTypeface(Typeface.MONOSPACE);
        root.addView(testLogView);
        return root;
    }

    private void updateTestsView() {
        if (testStatusView == null) return;
        double soc = measuredSocPercent();
        String sn = prefs.getString("zendure_sn", "");
        boolean enabled = prefs.getBoolean("control_enabled", false);
        Regulator.Mode mode = Regulator.modeFromString(
                prefs.getString("control_mode", "AUTO"));
        testStatusView.setText("SOC: " + (Double.isNaN(soc)
                        ? "onbekend (Zendure niet verbonden)"
                        : String.format(Locale.ROOT, "%.0f%%", soc))
                + " · Serienummer: " + (sn == null || sn.isEmpty()
                        ? "nog onbekend (wordt opgehaald bij uitlezen, of vul in bij Instellingen)"
                        : sn)
                + "\nAansturing: " + (enabled
                        ? "aan — " + Regulator.modeLabel(mode) : "uit")
                + (prefs.getString("control_status", "").isEmpty() ? ""
                        : "\n" + prefs.getString("control_status", "")));
        if (outageView != null) {
            java.util.List<OutageLog.Event> events = AppLog.readEvents(this);
            long now = System.currentTimeMillis();
            OutageLog.Counters c7 = OutageLog.counters(events, now, 7);
            OutageLog.Counters c30 = OutageLog.counters(events, now, 30);
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(Locale.ROOT,
                    "Laatste 7 dagen: %d starts, %d herstarts, %d crashes, "
                            + "uitvaltijd %s\n",
                    c7.starts, c7.restarts, c7.crashes,
                    OutageLog.fmtDuration(c7.outageMs)));
            sb.append(String.format(Locale.ROOT,
                    "Laatste 30 dagen: %d starts, %d herstarts, %d crashes, "
                            + "uitvaltijd %s",
                    c30.starts, c30.restarts, c30.crashes,
                    OutageLog.fmtDuration(c30.outageMs)));
            java.util.List<OutageLog.Event> last = OutageLog.last(events, 20);
            if (!last.isEmpty()) {
                sb.append("\n\nLaatste gebeurtenissen:");
                SimpleDateFormat f = new SimpleDateFormat("d MMM HH:mm", Locale.ROOT);
                f.setTimeZone(TZ);
                for (OutageLog.Event e : last) {
                    sb.append("\n").append(f.format(new java.util.Date(e.tsMs)))
                            .append("  ").append(e.type).append("  ");
                    if ("OUTAGE".equals(e.type)) {
                        try {
                            sb.append("uitval ").append(OutageLog.fmtDuration(
                                    Long.parseLong(e.detail.trim())));
                        } catch (Exception ex) { sb.append(e.detail); }
                    } else {
                        sb.append(e.detail);
                    }
                }
            }
            outageView.setText(sb.toString());
        }
        updateRegellogView();
    }

    private void updateRegellogView() {
        if (regellogView == null) return;
        final java.io.File dir = getFilesDir();
        io.execute(new Runnable() {
            public void run() {
                long now = System.currentTimeMillis();
                java.util.List<Regellog.Row> rows =
                        Regellog.readRows(dir, now - 24L * 3600000, now);
                Regellog.Summary s24 = Regellog.summarize(
                        rows, now - 24L * 3600000, now);
                java.util.Calendar cal = java.util.Calendar.getInstance(TZ);
                cal.setTimeInMillis(now);
                cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
                cal.set(java.util.Calendar.MINUTE, 0);
                cal.set(java.util.Calendar.SECOND, 0);
                cal.set(java.util.Calendar.MILLISECOND, 0);
                Regellog.Summary today = Regellog.summarize(
                        rows, cal.getTimeInMillis(), now);
                final String text = "Laatste 24 uur: " + fmtSummary(s24)
                        + "\nVandaag: " + fmtSummary(today);
                ui.post(new Runnable() {
                    public void run() {
                        if (regellogView != null) regellogView.setText(text);
                    }
                });
            }
        });
    }

    private String fmtSummary(Regellog.Summary s) {
        if (s.cycles == 0) return "nog geen actieve cycli gelogd";
        return String.format(Locale.ROOT,
                "%d cycli, gem. |net| %.0f W, import %.0f Wh, export %.0f Wh, "
                        + "%.0f%% binnen \u00b150 W, gem. SOC %.0f%%",
                s.cycles, s.avgAbsNetW, s.importWh, s.exportWh,
                s.pctWithin50, s.avgSocPct);
    }

    private void shareRegellog(int daysAgo) {
        long ts = System.currentTimeMillis() - daysAgo * 24L * 3600000;
        String name = Regellog.fileNameFor(ts);
        java.io.File f = new java.io.File(getFilesDir(), name);
        if (!f.exists() || f.length() == 0) {
            logTest("Regellog: " + name + " bestaat nog niet of is leeg.");
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/csv");
        i.putExtra(Intent.EXTRA_SUBJECT, "Zendure planner " + name);
        i.putExtra(Intent.EXTRA_STREAM, RegellogProvider.uriFor(name));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "Regellog delen"));
    }

    private void shareOutageLog() {
        String text = AppLog.readEventsText(this);
        String crash = AppLog.readCrashText(this);
        if (!crash.isEmpty()) text += "\n\nLaatste crash-stacktrace:\n" + crash;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, "Zendure planner uitvallog");
        i.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(i, "Uitvallog delen"));
    }

    private void logTest(final String line) {
        final String stamped = fmtClockSec(System.currentTimeMillis()) + "  " + line;
        synchronized (testLog) { testLog.append(stamped).append('\n'); }
        ui.post(new Runnable() {
            public void run() {
                if (testLogView != null) {
                    synchronized (testLog) { testLogView.setText(testLog.toString()); }
                }
                updateTestsView();
            }
        });
    }

    private void shareTestLog() {
        String text;
        synchronized (testLog) { text = testLog.toString(); }
        if (text.isEmpty()) text = "(logboek leeg)";
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, "Zendure planner testlogboek");
        i.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(i, "Logboek delen"));
    }

    private void setTestUiRunning(final boolean running, final boolean control) {
        ui.post(new Runnable() {
            public void run() { updateTestsView(); }
        });
    }

    /** Start een test op een eigen thread; eindigt altijd met 0 W (bij sturing). */
    private void startTestThread(final String name, final boolean control,
                                 final Runnable body) {
        if (testRunning) { logTest(name + ": niet gestart, er loopt al een test."); return; }
        testRunning = true;
        testStopRequested = false;
        testStopReason = "";
        setTestUiRunning(true, control);
        new Thread(new Runnable() {
            public void run() {
                logTest("=== " + name + " gestart ===");
                try {
                    body.run();
                } catch (Exception e) {
                    logTest(name + " afgebroken door fout: " + e.getMessage());
                } finally {
                    if (control) {
                        try { sendCommand(0, "einde test"); }
                        catch (Exception e) {
                            logTest("WAARSCHUWING: 0 W aan einde mislukt: " + e.getMessage());
                        }
                    }
                    logTest("=== " + name + " klaar ===");
                    testRunning = false;
                    setTestUiRunning(false, false);
                }
            }
        }, "zendure-test").start();
    }

    private void requestTestStop(String reason) {
        if (!testRunning) return;
        testStopRequested = true;
        testStopReason = reason;
        logTest("Stop aangevraagd: " + reason + " — 0 W wordt gestuurd.");
        new Thread(new Runnable() {
            public void run() {
                try { sendCommand(0, "stop"); }
                catch (Exception e) {
                    logTest("WAARSCHUWING: 0 W bij stop mislukt: " + e.getMessage());
                }
            }
        }, "zendure-stop").start();
    }

    private void emergencyStop() {
        final long t0 = System.currentTimeMillis();
        logTest("NOODSTOP ingedrukt.");
        prefs.edit().putBoolean("control_enabled", false).apply();
        ControlService.stop(this);
        AppLog.appendEvent(this, "INFO", "noodstop ingedrukt");
        requestTestStop("noodstop");
        new Thread(new Runnable() {
            public void run() {
                // Verifieer: vermogen moet binnen enkele seconden naar ~0 zakken.
                for (int i = 0; i < 5; i++) {
                    sleepInterruptible(1000);
                    try {
                        Zendure z = readZendureRaw();
                        double net = z.netPowerW();
                        logTest(String.format(Locale.ROOT,
                                "noodstop-controle +%d s: gemeten %.0f W (SOC %.0f%%)",
                                (System.currentTimeMillis() - t0) / 1000, net, z.socPercent));
                        if (!Double.isNaN(net) && Math.abs(net) < 20) {
                            logTest("Noodstop geslaagd: vermogen is naar ~0 W gezakt.");
                            return;
                        }
                    } catch (Exception e) {
                        logTest("noodstop-controle mislukt: " + e.getMessage());
                    }
                }
                logTest("WAARSCHUWING: vermogen na noodstop nog niet ~0 W. "
                        + "Controleer de Zendure-app / schakel HEMS uit.");
            }
        }, "zendure-noodstop-check").start();
    }

    private boolean sleepInterruptible(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (testStopRequested) return false;
            try { Thread.sleep(Math.min(200, end - System.currentTimeMillis())); }
            catch (InterruptedException e) { return false; }
        }
        return !testStopRequested;
    }

    private String zendureIp() { return prefs.getString("zendure_ip", "").trim(); }
    private String zendureSn() {
        String sn = prefs.getString("zendure_sn", "");
        return sn == null ? "" : sn.trim();
    }

    private Zendure readZendureRaw() throws Exception {
        Http.Resp r = Http.get(Zendure.url(zendureIp()), null);
        if (r.code >= 400) throw new Exception("HTTP " + r.code + " bij uitlezen");
        Zendure z = Zendure.parse(r.body);
        z.fetchedAtMs = System.currentTimeMillis();
        if (z.sn != null && !z.sn.equals(zendureSn()))
            prefs.edit().putString("zendure_sn", z.sn).apply();
        return z;
    }

    /** Stuurt een commando (cap 800 W) en logt HTTP-code + antwoord. */
    private void sendCommand(int watts, String why) throws Exception {
        String ip = zendureIp();
        if (ip.isEmpty()) throw new Exception("geen Zendure-IP ingesteld");
        String sn = zendureSn();
        int w = Control.capWatts(watts);
        String json = Control.commandJson(sn, w);
        Http.Resp r = Http.postJson(Control.writeUrl(ip), json, null);
        logTest(String.format(Locale.ROOT, "commando %+d W (%s) -> HTTP %d %s",
                w, why, r.code, snippet(r.body)));
        if (r.code >= 400) throw new Exception("HTTP " + r.code + " bij schrijven");
    }

    private String snippet(String body) {
        if (body == null) return "";
        String b = body.trim().replace('\n', ' ');
        return b.length() > 160 ? b.substring(0, 160) + "…" : b;
    }

    private void runConnectionTest() {
        startTestThread("Verbindingstest", false, new Runnable() {
            public void run() {
                String p1Ip = prefs.getString("p1_ip", "").trim();
                if (p1Ip.isEmpty()) logTest("P1: geen IP ingesteld.");
                else {
                    try {
                        Http.Resp r = Http.get(P1.url(p1Ip), null);
                        P1 p = P1.parse(r.body);
                        logTest(String.format(Locale.ROOT,
                                "P1 (%s): HTTP %d, active_power_w=%.0f W (%s), ruw: %s",
                                p1Ip, r.code, p.activePowerW,
                                p.activePowerW >= 0 ? "afname" : "teruglevering",
                                snippet(r.body)));
                    } catch (Exception e) { logTest("P1 onbereikbaar: " + e.getMessage()); }
                }
                String smIp = prefs.getString("solar_meter_ip", "").trim();
                if (smIp.isEmpty()) logTest("Zonne-meter: geen IP ingesteld.");
                else {
                    try {
                        Http.Resp r = Http.get(P1.url(smIp), null);
                        P1 m = P1.parse(r.body);
                        logTest(String.format(Locale.ROOT,
                                "Zonne-meter (%s): HTTP %d, active_power_w=%.0f W opbrengst, ruw: %s",
                                smIp, r.code, m.activePowerW, snippet(r.body)));
                    } catch (Exception e) {
                        logTest("Zonne-meter onbereikbaar: " + e.getMessage());
                    }
                }
                if (zendureIp().isEmpty()) logTest("Zendure: geen IP ingesteld.");
                else {
                    try {
                        Http.Resp r = Http.get(Zendure.url(zendureIp()), null);
                        Zendure z = Zendure.parse(r.body);
                        if (z.sn != null) prefs.edit().putString("zendure_sn", z.sn).apply();
                        logTest(String.format(Locale.ROOT,
                                "Zendure (%s): HTTP %d, %s, sn=%s, acMode=%d, "
                                + "inputLimit=%d, outputLimit=%d, smartMode=%d, ruw: %s",
                                zendureIp(), r.code, z.describe(),
                                z.sn == null ? "(geen sn-veld)" : z.sn,
                                z.acMode, z.inputLimitW, z.outputLimitW, z.smartMode,
                                snippet(r.body)));
                    } catch (Exception e) {
                        logTest("Zendure onbereikbaar: " + e.getMessage());
                    }
                }
            }
        });
    }

    private boolean anyFinite(double[] v) {
        for (double x : v) if (!Double.isNaN(x)) return true;
        return false;
    }
    private double lastFinite(double[] v) {
        for (int i = v.length - 1; i >= 0; i--) if (!Double.isNaN(v[i])) return v[i];
        return Double.NaN;
    }
    private double avgFinite(double[] v) {
        double s = 0; int c = 0;
        for (double x : v) if (!Double.isNaN(x)) { s += x; c++; }
        return c == 0 ? Double.NaN : s / c;
    }
    private double sumKwh(double[] watts) {
        double s = 0;
        for (double x : watts) if (!Double.isNaN(x)) s += x * 0.25 / 1000.0;
        return s;
    }
    private int firstPositive(double[] v) {
        for (int i = 0; i < v.length; i++) if (!Double.isNaN(v[i]) && v[i] > 1) return i;
        return -1;
    }
    private int lastPositive(double[] v) {
        for (int i = v.length - 1; i >= 0; i--) if (!Double.isNaN(v[i]) && v[i] > 1) return i;
        return -1;
    }
    private int firstNegative(double[] v) {
        for (int i = 0; i < v.length; i++) if (!Double.isNaN(v[i]) && v[i] < -1) return i;
        return -1;
    }
    private int lastNegative(double[] v) {
        for (int i = v.length - 1; i >= 0; i--) if (!Double.isNaN(v[i]) && v[i] < -1) return i;
        return -1;
    }
    private int argExtreme(double[] v, boolean min) {
        int best = -1;
        for (int i = 0; i < v.length; i++) {
            if (Double.isNaN(v[i])) continue;
            if (best < 0 || (min ? v[i] < v[best] : v[i] > v[best])) best = i;
        }
        return best;
    }
    private double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
    private String fmtKwh(double kwh) {
        return String.format(Locale.ROOT, "%.2f kWh", kwh).replace('.', ',');
    }
    private String fmtCt(double ct) {
        return String.format(Locale.ROOT, "%.0f ct", ct);
    }
    private String fmtClock(long epochMin) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.ROOT);
        f.setTimeZone(TZ);
        return f.format(new java.util.Date(epochMin * 60000L));
    }
    private String fmtTime(long ms) {
        if (ms <= 0) return "onbekend";
        SimpleDateFormat f = new SimpleDateFormat("d MMM HH:mm", new Locale("nl", "NL"));
        f.setTimeZone(TZ);
        return f.format(new java.util.Date(ms));
    }
}
