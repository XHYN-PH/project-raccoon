package ch.plum.re2recomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.InputStream;

/** Add, enable, disable and delete .pak mods. */
public class ModsActivity extends Activity {
    private static final int PICK_MOD = 1;
    private ModManager mods;
    private LinearLayout list;
    private TextView status;
    private Button add;
    private boolean busy;

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView label(int sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setPadding(0, 0, 0, dp(10));
        return t;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(28), dp(22), dp(28), dp(22));

        TextView title = label(24, Ui.ACCENT);
        title.setText(R.string.mods_title);
        col.addView(title);
        TextView hint = label(13, Ui.MUTED);
        hint.setText(R.string.mods_hint);
        col.addView(hint);

        add = new Button(this);
        add.setText(R.string.mods_add);
        add.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, PICK_MOD);
        });
        Ui.pill(add, Ui.ACCENT, Ui.BG);
        col.addView(add);

        status = label(14, Ui.TEXT);
        col.addView(status);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        col.addView(list);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(Ui.BG);
        sv.addView(col);
        sv.setFitsSystemWindows(true);
        setContentView(sv);

        try {
            mods = new ModManager(Launcher.gameDir(this));
        } catch (Exception e) {
            fail(e);
            add.setEnabled(false);
        }
        refresh();
    }

    private void fail(Exception e) {
        status.setText(getString(R.string.mods_failed, String.valueOf(e.getMessage())));
    }

    private void refresh() {
        list.removeAllViews();
        if (mods == null) return;
        if (mods.list().isEmpty()) {
            TextView empty = label(14, Ui.MUTED);
            empty.setText(R.string.mods_empty);
            list.addView(empty);
        }
        for (ModManager.Mod m : mods.list()) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Switch sw = new Switch(this);
            sw.setText(m.name);
            sw.setTextColor(Ui.TEXT);
            sw.setChecked(m.enabled);
            sw.setEnabled(!busy);
            sw.setOnCheckedChangeListener((v, on) -> {
                try { mods.setEnabled(m.id, on); } catch (Exception e) { fail(e); }
                list.post(this::refresh);
            });
            row.addView(sw, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setBackground(Ui.round(this, Ui.CARD, 20));
            row.setPadding(dp(16), dp(10), dp(10), dp(10));
            Button del = new Button(this);
            del.setText(R.string.mods_delete);
            Ui.pill(del, Ui.TILE, Ui.TEXT);
            del.setEnabled(!busy);
            del.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setMessage(getString(R.string.mods_delete_confirm, m.name))
                    .setNegativeButton(R.string.btn_cancel, null)
                    .setPositiveButton(R.string.mods_delete, (d, w) -> {
                        try { mods.remove(m.id); } catch (Exception e) { fail(e); }
                        refresh();
                    })
                    .show());
            row.addView(del);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = dp(8);
            list.addView(row, rp);
        }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        }
        return String.valueOf(uri.getLastPathSegment());
    }

    private void setBusy(boolean b) {
        busy = b;
        add.setEnabled(!b);
        refresh();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK_MOD || res != RESULT_OK || data == null || data.getData() == null || mods == null) return;
        Uri uri = data.getData();
        setBusy(true);
        status.setText(R.string.mods_adding);
        new Thread(() -> {
            String msg;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException("cannot open file");
                int n = mods.add(in, displayName(uri));
                msg = n > 0 ? getString(R.string.mods_added, n) : getString(R.string.mods_unsupported);
            } catch (Exception e) {
                msg = getString(R.string.mods_failed, String.valueOf(e.getMessage()));
            }
            final String shown = msg;
            runOnUiThread(() -> {
                setBusy(false);
                status.setText(shown);
            });
        }, "mod-add").start();
    }
}
