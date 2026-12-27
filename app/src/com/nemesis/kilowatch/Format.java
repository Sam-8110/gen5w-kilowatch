package com.nemesis.kilowatch;

import com.nemesis.kilowatch.core.Snapshot;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Korean display formats and units used in South Korea. */
final class Format {
    private Format() {}

    static final String DASH = "—";

    static String num(float v, int decimals) {
        if (Float.isNaN(v)) return DASH;
        return String.format(Locale.KOREA, "%." + decimals + "f", v);
    }

    /** battery level, in percent */
    static String pct(float v) {
        return Float.isNaN(v) || v < 0 ? DASH : String.valueOf(com.nemesis.kilowatch.core.Level.whole(v));
    }

    static String duration(int minutes) {
        if (minutes < 0) return DASH;
        if (minutes < 60) return minutes + "분";
        return String.format(Locale.KOREA, "%d시간 %02d분", minutes / 60, minutes % 60);
    }

    /** Korean 24-hour clock */
    static String clock(long t) {
        return new SimpleDateFormat("HH:mm", Locale.KOREA).format(new Date(t));
    }

    /** Korean date */
    static String day(long t) {
        return new SimpleDateFormat("M월 d일", Locale.KOREA).format(new Date(t));
    }

    static String doneAt(Snapshot s) {
        return s.minutesLeft < 0 ? DASH : clock(s.time + s.minutesLeft * 60000L);
    }

    /** distance is always shown in kilometres in South Korea */
    static String dist(Snapshot s, float km) {
        if (Float.isNaN(km)) return DASH;
        return String.format(Locale.KOREA, "%.0f", km);
    }

    /** driving efficiency is always kilometres per kilowatt-hour */
    static String efficiency(Snapshot s, float km, float kwh) {
        if (!(km > 0) || !(kwh > 0)) return DASH;
        return String.format(Locale.KOREA, "%.1f km/kWh", km / kwh);
    }

    static String unit(Snapshot s) {
        return "km";
    }

    /** temperature is always shown in Celsius in South Korea */
    static String temp(Snapshot s, int c) { return c == Integer.MIN_VALUE ? DASH : temp(s, (float) c); }

    static String temp(Snapshot s, float c) {
        if (Float.isNaN(c)) return DASH;
        return Math.round(c) + "°C";
    }

    /** Korean won, rounded to the nearest won */
    static String money(float v) {
        return Float.isNaN(v) ? DASH : String.format(Locale.KOREA, "₩%,.0f", v);
    }
}
