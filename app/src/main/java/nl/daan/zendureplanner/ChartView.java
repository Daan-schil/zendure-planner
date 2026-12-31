package nl.daan.zendureplanner;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Lichte, toegankelijke grafiek: gebroken-witte achtergrond, witte
 * kaarten, warme/rustige kleuren. Conventie (v4/v6): verwacht/gepland =
 * gestippeld (lijn) of licht (staven), werkelijk = doorgetrokken en
 * dikker (lijn) of vol (staven). SOC is sinds v6 staven vanaf de
 * nullijn, met 0% exact op 0 W (uitgelijnde assen).
 */
public class ChartView extends View {
    public static final int LINE = 0, STEP = 1, BAR = 2;

    public static class Series {
        public String name; public int color; public double[] values;
        public int type = LINE; public boolean fill = false; public boolean rightAxis = false;
        public boolean dashed = false; public boolean thick = false;
        /** Optionele kleur per punt (gecombineerde planlijn, v6). */
        public int[] pointColors = null;
        /** Staafbreedte als fractie van de kwartierafstand (BAR). */
        public float barWidthFrac = 0.85f;
        public boolean inLegend = true;
        public Series(String name, int color, double[] values) {
            this.name = name; this.color = color; this.values = values;
        }
        public Series type(int t) { type = t; return this; }
        public Series fill() { fill = true; return this; }
        public Series right() { rightAxis = true; return this; }
        public Series dashed() { dashed = true; return this; }
        public Series thick() { thick = true; return this; }
        public Series pointColors(int[] c) { pointColors = c; return this; }
        public Series barWidth(float f) { barWidthFrac = f; return this; }
        public Series noLegend() { inLegend = false; return this; }
    }

    // Licht thema
    public static final int BG = Color.rgb(247, 243, 236);      // gebroken wit, warm
    public static final int CARD = Color.rgb(255, 255, 255);
    public static final int GRID = Color.rgb(227, 220, 208);
    public static final int TEXT = Color.rgb(43, 38, 32);
    public static final int MUTED = Color.rgb(107, 98, 87);
    public static final int LOAD = Color.rgb(198, 93, 46);     // terracotta: verbruik/ontladen
    public static final int SOLAR = Color.rgb(217, 144, 10);   // amber (donker genoeg op wit)
    public static final int PRICE = Color.rgb(62, 124, 177);   // rustig blauw: prijs/netladen
    public static final int GREEN = Color.rgb(62, 140, 84);    // laden uit zon
    public static final int TEAL = Color.rgb(23, 128, 128);    // SOC
    public static final int CHARCOAL = Color.rgb(68, 64, 60);  // werkelijk accuvermogen
    // Oude namen als alias zodat bestaande verwijzingen blijven werken
    public static final int PURPLE = LOAD, ORANGE = SOLAR, BLUE = PRICE, CYAN = TEAL;

    private String title = "", subtitle = "", unitLeft = "", unitRight = "";
    private long startEpochMin = 0;
    private long nowEpochMin = -1;
    private final List<Series> series = new ArrayList<>();
    private String annotationLeft = "", annotationRight = "";
    private Double fixedMinL, fixedMaxL, fixedMinR, fixedMaxR;
    private boolean alignRightZero = false;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;

    public ChartView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        text.setColor(MUTED);
        text.setTextSize(11 * density);
    }

    public ChartView setup(String title, String subtitle, String unitLeft,
                           String unitRight, long startEpochMin) {
        this.title = title; this.subtitle = subtitle;
        this.unitLeft = unitLeft; this.unitRight = unitRight;
        this.startEpochMin = startEpochMin;
        return this;
    }
    public ChartView add(Series s) { series.add(s); return this; }
    public ChartView annotate(String left, String right) {
        annotationLeft = left; annotationRight = right; return this;
    }
    public ChartView fixedLeft(double min, double max) {
        fixedMinL = min; fixedMaxL = max; return this;
    }
    public ChartView fixedRight(double min, double max) {
        fixedMinR = min; fixedMaxR = max; return this;
    }
    /** 0 op de rechteras valt samen met 0 op de linkeras (SOC-staven). */
    public ChartView alignRightZero() { alignRightZero = true; return this; }
    public ChartView nowMarker(long epochMin) { nowEpochMin = epochMin; return this; }
    public void refresh() { invalidate(); }

    private int legendRows(float width) {
        float x0 = 6 * density + 46 * density;
        float x1 = width - 6 * density - (unitRight.isEmpty() ? 12 : 42) * density;
        text.setTextSize(11 * density);
        float lx = x0;
        int rows = 1;
        for (Series s : series) {
            if (!s.inLegend) continue;
            float need = 24 * density + text.measureText(s.name) + 14 * density;
            if (lx + need > x1 && lx > x0) { rows++; lx = x0; }
            lx += need;
        }
        return rows;
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int rows = w > 0 ? legendRows(w) : 1;
        setMeasuredDimension(w, (int) ((252 + (rows - 1) * 16) * density));
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight(), pad = 6 * density;
        // Kaart met subtiele schaduw + rand
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(28, 80, 64, 40));
        c.drawRoundRect(new RectF(1 * density, 2 * density, w - 1 * density, h - 1 * density),
                14 * density, 14 * density, paint);
        paint.setColor(CARD);
        c.drawRoundRect(new RectF(0, 0, w, h - 2 * density), 14 * density, 14 * density, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(GRID); paint.setStrokeWidth(1);
        c.drawRoundRect(new RectF(0.5f, 0.5f, w - 0.5f, h - 2 * density - 0.5f),
                14 * density, 14 * density, paint);
        paint.setStyle(Paint.Style.FILL);

        float x0 = pad + 46 * density;
        float x1 = w - pad - (unitRight.isEmpty() ? 12 * density : 42 * density);
        float titleY = 25 * density;
        text.setColor(TEXT); text.setTextSize(16 * density);
        text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        c.drawText(title, pad + 10 * density, titleY, text);
        text.setTypeface(android.graphics.Typeface.DEFAULT);
        text.setColor(MUTED); text.setTextSize(11 * density);
        c.drawText(subtitle, pad + 10 * density, titleY + 16 * density, text);

        float top = titleY + 34 * density;
        float bottom = h - 28 * density;
        int n = 0;
        for (Series s : series) n = Math.max(n, s.values.length);
        if (n < 2) {
            c.drawText("Nog geen gegevens", x0, top + 30 * density, text);
            return;
        }
        double[] rangeL = range(false), rangeR = range(true);
        if (fixedMinL != null) { rangeL[0] = fixedMinL; rangeL[1] = fixedMaxL; }
        if (fixedMinR != null) { rangeR[0] = fixedMinR; rangeR[1] = fixedMaxR; }
        if (alignRightZero)
            rangeR[0] = DayUtil.alignedRightMin(rangeL[0], rangeL[1], rangeR[1]);

        // Legenda met wrap
        float lx = x0, ly = top - 4 * density;
        text.setTextSize(11 * density);
        for (Series s : series) {
            if (!s.inLegend) continue;
            float need = 24 * density + text.measureText(s.name) + 14 * density;
            if (lx + need > x1 && lx > x0) { lx = x0; ly += 16 * density; top += 16 * density; }
            paint.setColor(s.color);
            if (s.type == BAR) {
                // Staaf-swatch: gevuld blokje in de staafkleur (incl. alpha)
                paint.setStyle(Paint.Style.FILL);
                c.drawRect(lx + 3 * density, ly - 11 * density,
                        lx + 15 * density, ly - 1 * density, paint);
                lx += 22 * density;
            } else {
                paint.setStrokeWidth((s.thick ? 3.4f : 2.2f) * density);
                paint.setStyle(Paint.Style.STROKE);
                paint.setPathEffect(s.dashed
                        ? new DashPathEffect(new float[]{6 * density, 4 * density}, 0) : null);
                c.drawLine(lx, ly - 4 * density, lx + 18 * density, ly - 4 * density, paint);
                paint.setPathEffect(null);
                paint.setStyle(Paint.Style.FILL);
                lx += 22 * density;
            }
            text.setColor(TEXT);
            c.drawText(s.name, lx, ly, text);
            lx += text.measureText(s.name) + 14 * density;
        }
        top += 10 * density;

        text.setTextSize(10 * density);
        for (int i = 0; i <= 4; i++) {
            double v = rangeL[0] + (rangeL[1] - rangeL[0]) * i / 4;
            float y = yFor(v, rangeL, top, bottom);
            paint.setColor(GRID); paint.setStrokeWidth(1);
            c.drawLine(x0, y, x1, y, paint);
            text.setColor(MUTED);
            String lbl = fmtAxis(v);
            c.drawText(lbl, x0 - text.measureText(lbl) - 5 * density, y + 3 * density, text);
            if (!unitRight.isEmpty() && !alignRightZero) {
                double vr = rangeR[0] + (rangeR[1] - rangeR[0]) * i / 4;
                text.setColor(TEAL);
                c.drawText(fmtAxis(vr), x1 + 5 * density, y + 3 * density, text);
            }
        }
        if (!unitRight.isEmpty() && alignRightZero) {
            // Alleen 0..max labelen, op de uitgelijnde schaal (0% op 0 W)
            text.setColor(TEAL);
            for (int i = 0; i <= 4; i++) {
                double vr = rangeR[1] * i / 4;
                float y = yFor(vr, rangeR, top, bottom);
                c.drawText(fmtAxis(vr), x1 + 5 * density, y + 3 * density, text);
            }
        }
        if (!unitLeft.isEmpty()) {
            text.setColor(MUTED);
            c.save();
            c.rotate(-90, 12 * density, (top + bottom) / 2);
            c.drawText(unitLeft, 12 * density - text.measureText(unitLeft) / 2,
                    (top + bottom) / 2, text);
            c.restore();
        }
        if (rangeL[0] < 0 && rangeL[1] > 0) {
            float y0 = yFor(0, rangeL, top, bottom);
            paint.setColor(MUTED); paint.setStrokeWidth(1.2f * density);
            c.drawLine(x0, y0, x1, y0, paint);
        }
        text.setColor(MUTED);
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Europe/Amsterdam"));
        for (int i = 0; i < n; i += 16) {
            float x = xFor(i, n, x0, x1);
            cal.setTimeInMillis((startEpochMin + i * 15L) * 60000L);
            String lbl = String.format(Locale.ROOT, "%02d:00", cal.get(Calendar.HOUR_OF_DAY));
            c.drawText(lbl, x - text.measureText(lbl) / 2, bottom + 16 * density, text);
        }
        // "Nu"-lijn
        if (nowEpochMin >= startEpochMin && nowEpochMin < startEpochMin + n * 15L) {
            float x = x0 + (x1 - x0) * (nowEpochMin - startEpochMin) / (float) ((n - 1) * 15L);
            paint.setColor(Color.argb(160, 107, 98, 87));
            paint.setStrokeWidth(1.4f * density);
            paint.setStyle(Paint.Style.STROKE);
            paint.setPathEffect(new DashPathEffect(new float[]{4 * density, 4 * density}, 0));
            c.drawLine(x, top, x, bottom, paint);
            paint.setPathEffect(null);
            paint.setStyle(Paint.Style.FILL);
            text.setColor(MUTED);
            c.drawText("nu", x + 3 * density, top + 10 * density, text);
        }
        // Staven eerst (achtergrond), daarna lijnen eroverheen
        for (Series s : series)
            if (s.type == BAR)
                drawBars(c, s, n, x0, x1, top, bottom, s.rightAxis ? rangeR : rangeL);
        for (Series s : series)
            if (s.type != BAR)
                drawLine(c, s, n, x0, x1, top, bottom, s.rightAxis ? rangeR : rangeL);

        text.setTextSize(11 * density);
        if (!annotationLeft.isEmpty()) {
            text.setColor(PRICE);
            c.drawText(annotationLeft, x0 + 8 * density, bottom - 10 * density, text);
        }
        if (!annotationRight.isEmpty()) {
            text.setColor(LOAD);
            c.drawText(annotationRight,
                    x1 - text.measureText(annotationRight) - 8 * density,
                    top + 14 * density, text);
        }
    }

    private double[] range(boolean right) {
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (Series s : series) {
            if (s.rightAxis != right) continue;
            for (double v : s.values) {
                if (Double.isNaN(v)) continue;
                min = Math.min(min, v); max = Math.max(max, v);
            }
        }
        if (max == -Double.MAX_VALUE) { min = 0; max = 1; }
        if (min > 0) min = 0;
        if (max - min < 1e-9) max = min + 1;
        double pad = (max - min) * 0.08;
        return new double[]{min - (min < 0 ? pad : 0), max + pad};
    }

    private float xFor(int i, int n, float x0, float x1) {
        return x0 + (x1 - x0) * i / Math.max(1, n - 1);
    }
    private float yFor(double v, double[] range, float top, float bottom) {
        return (float) (bottom - (v - range[0]) / (range[1] - range[0]) * (bottom - top));
    }

    private void drawLine(Canvas c, Series s, int n, float x0, float x1,
                          float top, float bottom, double[] range) {
        float yZero = yFor(Math.max(range[0], Math.min(range[1], 0)), range, top, bottom);
        if (s.fill) {
            Path path = new Path();
            boolean started = false; float lastX = 0;
            for (int i = 0; i < s.values.length; i++) {
                double v = s.values[i];
                if (Double.isNaN(v)) {
                    if (started) { path.lineTo(lastX, yZero); path.close(); started = false; }
                    continue;
                }
                float x = xFor(i, n, x0, x1);
                float y = yFor(v, range, top, bottom);
                if (!started) { path.moveTo(x, yZero); path.lineTo(x, y); started = true; }
                else if (s.type == STEP && i > 0 && !Double.isNaN(s.values[i - 1])) {
                    path.lineTo(x, yFor(s.values[i - 1], range, top, bottom));
                    path.lineTo(x, y);
                } else path.lineTo(x, y);
                lastX = x;
            }
            if (started) { path.lineTo(lastX, yZero); path.close(); }
            paint.setColor(Color.argb(46, Color.red(s.color),
                    Color.green(s.color), Color.blue(s.color)));
            paint.setStyle(Paint.Style.FILL);
            c.drawPath(path, paint);
        }
        paint.setColor(s.color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth((s.thick ? 3.2f : 2.0f) * density);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setPathEffect(s.dashed
                ? new DashPathEffect(new float[]{7 * density, 5 * density}, 0) : null);
        float px = 0, py = 0; boolean first = true;
        for (int i = 0; i < s.values.length; i++) {
            double v = s.values[i];
            if (Double.isNaN(v)) { first = true; continue; }
            float x = xFor(i, n, x0, x1);
            float y = yFor(v, range, top, bottom);
            if (s.pointColors != null && i < s.pointColors.length)
                paint.setColor(s.pointColors[i]);
            if (!first) {
                // Segmentkleur: die van het eindpunt met de grootste
                // absolute waarde (soort-kleur wint van neutraal-op-nul)
                if (s.pointColors != null && i < s.pointColors.length
                        && Math.abs(s.values[i - 1]) > Math.abs(v))
                    paint.setColor(s.pointColors[i - 1]);
                if (s.type == STEP) {
                    c.drawLine(px, py, x, py, paint);
                    c.drawLine(x, py, x, y, paint);
                } else c.drawLine(px, py, x, y, paint);
            } else {
                // Los punt (meetpunt of enkel gepland kwartier) ook zichtbaar maken
                paint.setStyle(Paint.Style.FILL);
                c.drawCircle(x, y, 2.6f * density, paint);
                paint.setStyle(Paint.Style.STROKE);
            }
            px = x; py = y; first = false;
        }
        paint.setPathEffect(null);
        paint.setStyle(Paint.Style.FILL);
    }


    /** Staven vanaf de nullijn omhoog (SOC: 0% = nullijn, v6). */
    private void drawBars(Canvas c, Series s, int n, float x0, float x1,
                          float top, float bottom, double[] range) {
        float yZero = yFor(0, range, top, bottom);
        float step = (x1 - x0) / Math.max(1, n - 1);
        float half = Math.max(1f, step * s.barWidthFrac / 2f);
        paint.setColor(s.color);
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < s.values.length; i++) {
            double v = s.values[i];
            if (Double.isNaN(v) || v <= 0) continue;
            float x = xFor(i, n, x0, x1);
            float y = yFor(v, range, top, bottom);
            c.drawRect(x - half, y, x + half, yZero, paint);
        }
    }

    private String fmtAxis(double v) {
        return String.valueOf((int) Math.round(v));
    }
}
