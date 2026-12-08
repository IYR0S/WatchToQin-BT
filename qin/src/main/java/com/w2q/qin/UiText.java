package com.w2q.qin;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.w2q.bt.Diagnostics;
import com.w2q.bt.FileNames;
import com.w2q.bt.LinkManager;

/** Tiny programmatic UI kit: large, high-contrast, clearly focused controls for D-pad use. */
final class UiText {
    private UiText() {}

    static final int BG = Color.parseColor("#101418");
    static final int FG = Color.parseColor("#F2F5F7");
    static final int MUTED = Color.parseColor("#9AA7B0");
    static final int ACCENT = Color.parseColor("#3DA9FC");
    static final int OK = Color.parseColor("#4CC38A");
    static final int BAD = Color.parseColor("#FF6B6B");

    static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 8);
        l.setPadding(p, p, p, p);
        l.setBackgroundColor(BG);
        return l;
    }

    static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setPadding(0, dp(c, 3), 0, dp(c, 3));
        return t;
    }

    static TextView title(Context c, String s) {
        TextView t = text(c, s, 20, FG);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static Button button(Context c, String label, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(FG);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setBackgroundDrawable(focusBackground(c));
        b.setFocusable(true);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 44));
        lp.topMargin = dp(c, 4);
        b.setLayoutParams(lp);
        b.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        return b;
    }

    /** Thick accent border when focused – the QIN has no touch feedback, focus must be obvious. */
    static StateListDrawable focusBackground(Context c) {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(Color.parseColor("#1E252B"));
        normal.setCornerRadius(dp(c, 8));
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(Color.parseColor("#163650"));
        focused.setStroke(dp(c, 3), ACCENT);
        focused.setCornerRadius(dp(c, 8));
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, focused);
        s.addState(new int[]{android.R.attr.state_focused}, focused);
        s.addState(new int[]{}, normal);
        return s;
    }

    static ColorDrawable divider() {
        return new ColorDrawable(Color.parseColor("#2A333A"));
    }

    static String state(Context c, LinkManager.Snapshot s) {
        switch (s.state) {
            case LISTENING: return c.getString(R.string.state_listening);
            case CONNECTING: return c.getString(R.string.state_connecting);
            case CONNECTED: return c.getString(R.string.state_connected, s.peer == null ? "?" : s.peer);
            case BT_OFF: return c.getString(R.string.state_bt_off);
            case ERROR: return c.getString(R.string.state_error);
            default: return c.getString(R.string.state_idle);
        }
    }

    static int stateColor(LinkManager.Snapshot s) {
        switch (s.state) {
            case CONNECTED: return OK;
            case LISTENING:
            case CONNECTING: return ACCENT;
            case IDLE: return MUTED;
            default: return BAD;
        }
    }

    static String item(Context c, LinkManager.Item i) {
        String arrow = i.dir == LinkManager.Dir.OUT ? "⬆ " : "⬇ ";
        String status;
        switch (i.status) {
            case QUEUED: status = c.getString(R.string.status_queued); break;
            case RUNNING: status = i.percent() + "%"; break;
            case DONE: status = "✔"; break;
            default: status = "✖"; break;
        }
        StringBuilder b = new StringBuilder();
        b.append(arrow).append(i.name).append("  ").append(FileNames.humanSize(i.size)).append("  ").append(status);
        if (i.status == LinkManager.Status.FAILED && i.message != null && !i.message.isEmpty()) {
            b.append("\n   ").append(i.message);
            String hint = Diagnostics.hintFor(c, i.message);
            if (hint != null) b.append("\n   💡 ").append(hint);
        } else if (i.status == LinkManager.Status.DONE && i.message != null && i.message.contains("⚠")) {
            b.append("\n   ").append(c.getString(R.string.format_warning));
        }
        return b.toString();
    }
}
