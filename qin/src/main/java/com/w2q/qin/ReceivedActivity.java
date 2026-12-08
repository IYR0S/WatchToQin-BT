package com.w2q.qin;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.w2q.bt.BtConfig;
import com.w2q.bt.FileNames;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Lists files received from the watch and opens them with KitKat's Gallery / Music player. */
public class ReceivedActivity extends Activity {

    private List<File> files;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = UiText.column(this);
        root.addView(UiText.title(this, getString(R.string.received_title)));

        files = collectFiles();
        if (files.isEmpty()) {
            root.addView(UiText.text(this, getString(R.string.received_empty), 14, UiText.MUTED));
            setContentView(root);
            return;
        }

        ListView list = new ListView(this);
        list.setBackgroundColor(UiText.BG);
        list.setDivider(UiText.divider());
        list.setDividerHeight(1);
        list.setAdapter(new ArrayAdapter<File>(this, android.R.layout.simple_list_item_1, files) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                File f = getItem(position);
                String mime = FileNames.mimeFor(f.getName(), null);
                String warn = FileNames.unsupportedOnKitKat(f.getName(), mime) ? " ⚠" : "";
                tv.setText(f.getName() + " (" + FileNames.humanSize(f.length()) + ")" + warn);
                tv.setTextColor(UiText.FG);
                tv.setTextSize(15);
                int p = UiText.dp(ReceivedActivity.this, 10);
                tv.setPadding(p, p, p, p);
                return tv;
            }
        });
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                openFile(files.get(position));
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        list.requestFocus();
    }

    private List<File> collectFiles() {
        List<File> out = new ArrayList<File>();
        String[] dirs = {
                Environment.DIRECTORY_PICTURES,
                Environment.DIRECTORY_MUSIC,
                Environment.DIRECTORY_MOVIES,
                Environment.DIRECTORY_DOWNLOADS
        };
        for (String d : dirs) {
            File folder = new File(Environment.getExternalStoragePublicDirectory(d), BtConfig.FOLDER);
            addDir(folder, out);
        }
        addDir(new File(getFilesDir(), "received"), out);
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        return out;
    }

    private static void addDir(File dir, List<File> out) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.isFile()) out.add(f);
        }
    }

    private void openFile(File f) {
        String mime = FileNames.mimeFor(f.getName(), null);
        if (FileNames.unsupportedOnKitKat(f.getName(), mime)) {
            Toast.makeText(this, R.string.format_warning, Toast.LENGTH_LONG).show();
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.fromFile(f), mime);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, getString(R.string.no_viewer_for, mime), Toast.LENGTH_LONG).show();
        }
    }
}
