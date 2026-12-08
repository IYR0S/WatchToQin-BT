package com.w2q.qin;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.w2q.bt.BtConfig;
import com.w2q.bt.Diagnostics;
import com.w2q.bt.LinkManager;

import java.util.List;

/**
 * Main screen on the Xiaomi QIN S1 (Android 4.4.4, physical keypad / D-pad).
 * Keeps screen on while actively transferring so the user can watch progress and KitKat does
 * not aggressively suspend Bluetooth or the foreground UI.
 */
public class MainActivity extends Activity implements LinkManager.Observer {
    private static final int REQ_ENABLE_BT = 101;
    private static final int REQ_DISCOVERABLE = 102;

    private LinkManager link;
    private TextView statusView;
    private TextView detailView;
    private TextView hintView;
    private Button retryBtn;
    private Button sendPhotosBtn;
    private Button sendAudioBtn;
    private LinearLayout transferBox;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        link = LinkManager.get(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(UiText.BG);
        LinearLayout root = UiText.column(this);
        scroll.addView(root);

        root.addView(UiText.title(this, getString(R.string.app_name)));

        statusView = UiText.text(this, "", 16, UiText.ACCENT);
        root.addView(statusView);

        detailView = UiText.text(this, "", 13, UiText.MUTED);
        root.addView(detailView);

        hintView = UiText.text(this, "", 13, UiText.OK);
        hintView.setVisibility(View.GONE);
        root.addView(hintView);

        Button discoverBtn = UiText.button(this, getString(R.string.btn_discoverable), new View.OnClickListener() {
            @Override public void onClick(View v) { requestDiscoverable(); }
        });
        root.addView(discoverBtn);

        sendPhotosBtn = UiText.button(this, getString(R.string.btn_send_photos), new View.OnClickListener() {
            @Override public void onClick(View v) { openPicker(PickActivity.KIND_IMAGE); }
        });
        root.addView(sendPhotosBtn);

        sendAudioBtn = UiText.button(this, getString(R.string.btn_send_audio), new View.OnClickListener() {
            @Override public void onClick(View v) { openPicker(PickActivity.KIND_AUDIO); }
        });
        root.addView(sendAudioBtn);

        retryBtn = UiText.button(this, getString(R.string.btn_retry_failed), new View.OnClickListener() {
            @Override public void onClick(View v) {
                int n = link.retryFailed();
                Toast.makeText(MainActivity.this, getString(R.string.retrying_count, n), Toast.LENGTH_SHORT).show();
            }
        });
        retryBtn.setVisibility(View.GONE);
        root.addView(retryBtn);

        root.addView(UiText.button(this, getString(R.string.btn_received), new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, ReceivedActivity.class));
            }
        }));

        root.addView(UiText.button(this, getString(R.string.btn_diagnostics), new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, DiagnosticsActivity.class));
            }
        }));

        root.addView(UiText.button(this, getString(R.string.btn_stop), new View.OnClickListener() {
            @Override public void onClick(View v) {
                TransferService.stop(MainActivity.this);
                finish();
            }
        }));

        root.addView(UiText.text(this, getString(R.string.section_transfers), 15, UiText.FG));
        transferBox = UiText.column(this);
        transferBox.setPadding(0, 0, 0, 0);
        root.addView(transferBox);

        setContentView(scroll);
        discoverBtn.requestFocus();

        ensureBtAndStart();
    }

    private void ensureBtAndStart() {
        BluetoothAdapter a = link.adapter();
        if (a == null) return;
        if (!a.isEnabled()) {
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT);
        } else {
            TransferService.start(this);
        }
    }

    private void requestDiscoverable() {
        Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, BtConfig.DISCOVERABLE_SECONDS);
        startActivityForResult(i, REQ_DISCOVERABLE);
    }

    private void openPicker(String kind) {
        if (!link.isConnected()) {
            Toast.makeText(this, R.string.need_watch_connected, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(this, PickActivity.class);
        i.putExtra(PickActivity.EXTRA_KIND, kind);
        startActivity(i);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ENABLE_BT || requestCode == REQ_DISCOVERABLE) {
            BluetoothAdapter a = link.adapter();
            if (a != null && a.isEnabled()) {
                TransferService.start(this);
            }
            render();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        link.addObserver(this);
        render();
    }

    @Override
    protected void onPause() {
        link.removeObserver(this);
        super.onPause();
    }

    @Override
    public void onLinkChanged() {
        render();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // Numeric shortcuts on QIN keypad: 1=Discoverable, 2=Send Photos, 3=Send Audio, 4=Received, 5=Diag
        if (keyCode == KeyEvent.KEYCODE_1) { requestDiscoverable(); return true; }
        if (keyCode == KeyEvent.KEYCODE_2) { openPicker(PickActivity.KIND_IMAGE); return true; }
        if (keyCode == KeyEvent.KEYCODE_3) { openPicker(PickActivity.KIND_AUDIO); return true; }
        if (keyCode == KeyEvent.KEYCODE_4) { startActivity(new Intent(this, ReceivedActivity.class)); return true; }
        if (keyCode == KeyEvent.KEYCODE_5) { startActivity(new Intent(this, DiagnosticsActivity.class)); return true; }
        return super.onKeyDown(keyCode, event);
    }

    private void render() {
        LinkManager.Snapshot s = link.snapshot();
        statusView.setText(UiText.state(this, s));
        statusView.setTextColor(UiText.stateColor(s));
        detailView.setText(s.detail);
        detailView.setVisibility(s.detail.isEmpty() ? View.GONE : View.VISIBLE);

        String hint = Diagnostics.hintFor(this, s.detail);
        if (hint != null) {
            hintView.setText("💡 " + hint);
            hintView.setVisibility(View.VISIBLE);
        } else {
            hintView.setVisibility(View.GONE);
        }

        boolean connected = link.isConnected();
        sendPhotosBtn.setAlpha(connected ? 1f : 0.55f);
        sendAudioBtn.setAlpha(connected ? 1f : 0.55f);

        int failed = s.failedOutgoing();
        retryBtn.setVisibility(connected && failed > 0 ? View.VISIBLE : View.GONE);
        if (failed > 0) retryBtn.setText(getString(R.string.btn_retry_failed_n, failed));

        if (s.activeCount() > 0) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        transferBox.removeAllViews();
        List<LinkManager.Item> items = s.items;
        if (items.isEmpty()) {
            transferBox.addView(UiText.text(this, getString(R.string.no_transfers), 13, UiText.MUTED));
        } else {
            int max = Math.min(items.size(), 20);
            for (int i = 0; i < max; i++) {
                final LinkManager.Item it = items.get(i);
                int color = it.status == LinkManager.Status.FAILED ? UiText.BAD
                        : it.status == LinkManager.Status.DONE ? UiText.OK : UiText.FG;
                TextView row = UiText.text(this, UiText.item(this, it), 13, color);
                if (it.status == LinkManager.Status.RUNNING || it.status == LinkManager.Status.QUEUED) {
                    row.setFocusable(true);
                    row.setBackgroundDrawable(UiText.focusBackground(this));
                    row.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            link.cancel(it);
                        }
                    });
                }
                transferBox.addView(row);
            }
        }
    }
}
