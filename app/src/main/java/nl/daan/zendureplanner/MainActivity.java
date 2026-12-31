package nl.daan.zendureplanner;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
 * Zendure planner v3: tabbladen Vandaag | Morgen | Instellingen, licht thema.
 * Grafieken altijd volledige kalenderdag 00:00-24:00. Vandaag toont naast
 * verwacht/gepland (gestippeld) ook werkelijk (doorgetrokken, gelogd zolang
 * de app open is). Stuurt niets aan.
 */
public class MainActivity extends Activity {
    private static final TimeZone TZ = DayUtil.TZ;
    private static final int TAB_TODAY = 0, TAB_TOMORROW = 1, TAB_SETTINGS = 2;
    private SharedPreferences prefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private float density;
    private int tab = TAB_TODAY;

    private LinearLayout dayContent;
    private ScrollView dayScroll, settingsScroll;
    private TextView[] tabButtons = new TextView[3];
    private TextView statusView, zendureTestView, solarMeterTestView;
    private EditText ipField, zendureIpField, solarMeterIpField, latField, lonField, kwpField, decField, azField;
    private EditText startSocField, minSocField, exportField, solarFactorField, minSpreadField;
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
        TextView sub = label("Plan voor vandaag en morgen · stuurt niets aan",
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
        String[] names = {"Vandaag", "Morgen", "Instellingen"};
        for (int i = 0; i < 3; i++) {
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
        boolean settings = idx == TAB_SETTINGS;
        settingsScroll.setVisibility(settings ? View.VISIBLE : View.GONE);
        dayScroll.setVisibility(settings ? View.GONE : View.VISIBLE);
        if (!settings) refreshDay();
    }

    private void updateTabBar() {
        for (int i = 0; i < 3; i++) {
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
                + "daarna de app verlaten. Alleen uitlezen, geen aansturing.",
                12, false, ChartView.MUTED));
        zendureIpField = field("192.168.x.x", prefs.getString("zendure_ip", ""), false);
        root.addView(zendureIpField);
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
        root.addView(button("Instellingen opslaan", true,
                new View.OnClickListener() {
                    public void onClick(View v) { saveSettings(); }
                }));

        TextView foot = label("Aanname: verbruiksprofiel is de netto afname van ma 21 dec "
                + "(winterdag, nauwelijks zon) en wordt als bruto verbruik benaderd. "
                + "Accu 5,1 kWh, max 800 W, RTE 80% (laadefficiëntie 0,8). "
                + "Werkelijke data wordt alleen gelogd zolang de app open is.",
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
                .putString("solar_meter_ip", solarMeterIpField.getText().toString().trim())
                .putString("lat", clean(latField)).putString("lon", clean(lonField))
                .putString("kwp", clean(kwpField)).putString("dec", clean(decField))
                .putString("az", clean(azField))
                .putString("solar_correction", clean(solarFactorField))
                .putString("start_soc", clean(startSocField))
                .putString("min_soc", clean(minSocField))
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
        if (dayContent == null || tab == TAB_SETTINGS) return;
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

    // ---------------- helpers ----------------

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
