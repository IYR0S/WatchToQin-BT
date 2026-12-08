package com.w2q.qin;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.w2q.bt.FileNames;
import com.w2q.bt.LinkManager;
import com.w2q.bt.MediaSource;

import java.util.List;

/** D-pad file picker for images or audio stored on the QIN (MediaStore). */
public class PickActivity extends Activity {
    static final String EXTRA_KIND = "kind";
    static final String KIND_IMAGE = "image";
    static final String KIND_AUDIO = "audio";

    private List<MediaSource.Entry> entries;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean audio = KIND_AUDIO.equals(getIntent().getStringExtra(EXTRA_KIND));
        FileNames.Kind kind = audio ? FileNames.Kind.AUDIO : FileNames.Kind.IMAGE;

        LinearLayout root = UiText.column(this);
        root.addView(UiText.title(this, getString(audio ? R.string.pick_audio_title : R.string.pick_photos_title)));

        entries = MediaSource.list(this, kind, 200);
        if (entries.isEmpty()) {
            root.addView(UiText.text(this, getString(R.string.pick_empty), 14, UiText.MUTED));
            setContentView(root);
            return;
        }

        ListView list = new ListView(this);
        list.setBackgroundColor(UiText.BG);
        list.setDivider(UiText.divider());
        list.setDividerHeight(1);
        list.setAdapter(new ArrayAdapter<MediaSource.Entry>(this, android.R.layout.simple_list_item_1, entries) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                MediaSource.Entry e = getItem(position);
                tv.setText(e.name() + "  (" + FileNames.humanSize(e.size()) + ")");
                tv.setTextColor(UiText.FG);
                tv.setTextSize(15);
                int p = UiText.dp(PickActivity.this, 10);
                tv.setPadding(p, p, p, p);
                return tv;
            }
        });
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                MediaSource.Entry e = entries.get(position);
                LinkManager.get(PickActivity.this).send(e);
                Toast.makeText(PickActivity.this,
                        getString(R.string.queued_to_send, e.name()), Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        list.requestFocus();
    }
}
