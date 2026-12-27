package com.nemesis.kilowatch;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * A card with what's new, shown once after an update (DashView, over the Charging page), and
 * again from Settings > About. ID changes whenever LINES do, so each set is shown once. Not
 * shown on a fresh install: nothing there is "new" to its owner.
 */
final class WhatsNew {
    private WhatsNew() { }

    static final String ID = "0.2.1-ko1";
    static final String[] LINES = {
        "주행 전비 계산에 배터리에서 사용된 전체 에너지를 반영합니다.",
        "전비 수치가 이전보다 약 10% 낮아지고, 주행 비용은 조금 높아질 수 있습니다.",
        "이전 주행 기록도 추정값으로 보정됩니다.",
        "공조 장치로 인한 주행 가능 거리 감소량이 비정상적으로 크게 표시되던 문제를 수정했습니다.",
        "Fixed: cars without an outside temperature showed -40\u00b0.",
    };

    /** true once after an update that brought new LINES */
    static boolean due(Context c) {
        SharedPreferences sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
        String seen = sp.getString("seenNews", null);
        if (ID.equals(seen)) return false;
        boolean used = seen != null || new java.io.File(c.getFilesDir(), "sessions.csv").exists();
        if (!used) seen(c);   // a fresh install: nothing to show, and not next time either
        return used;
    }

    static void seen(Context c) {
        c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("seenNews", ID).apply();
    }
}
