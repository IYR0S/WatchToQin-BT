package com.w2q.qin;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import com.w2q.bt.BtLog;
import com.w2q.bt.Diagnostics;

import java.util.Collections;
import java.util.List;

/** On-device health checks + recent Bluetooth event log. */
public class DiagnosticsActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(UiText.BG);
        LinearLayout root = UiText.column(this);
        scroll.addView(root);

        root.addView(UiText.title(this, getString(R.string.diag_title)));

        List<Diagnostics.Check> checks = Diagnostics.run(this, Collections.<String>emptyList(), true);
        for (Diagnostics.Check c : checks) {
            String icon = c.level == Diagnostics.Level.OK ? "✔ "
                    : c.level == Diagnostics.Level.WARN ? "⚠ " : "✖ ";
            int color = c.level == Diagnostics.Level.OK ? UiText.OK
                    : c.level == Diagnostics.Level.WARN ? UiText.ACCENT : UiText.BAD;
            root.addView(UiText.text(this, icon + c.text, 14, color));
        }

        root.addView(UiText.text(this, getString(R.string.diag_log_header), 15, UiText.FG));
        List<String> lines = BtLog.snapshot();
        if (lines.isEmpty()) {
            root.addView(UiText.text(this, "—", 12, UiText.MUTED));
        } else {
            int max = Math.min(lines.size(), 40);
            for (int i = 0; i < max; i++) {
                root.addView(UiText.text(this, lines.get(i), 11, UiText.MUTED));
            }
        }
        setContentView(scroll);
    }
}
