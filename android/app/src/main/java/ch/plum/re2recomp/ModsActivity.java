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
import java.util.List;
import java.util.ArrayList;
import java.io.IOException;
import android.provider.DocumentsContract;

import java.io.InputStream;

/** Add, enable, disable and delete .pak mods. */
public class ModsActivity extends Activity {
    private static final int PICK_MOD = 1, PICK_FLUFFY = 2;
    private ModManager mods;
    private LinearLayout list;
    private TextView status;
    private Button add, fluffy, restore;
    private boolean busy;
    private java.io.File gameDir;

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = dp(10);
        return p;
    }

    private TextView label(int sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setPadding(0, 0, 0, dp(10));
        return t;
    }

    @Override protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Ui.localize(base));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.loadAccent(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(28), dp(22), dp(28), dp(22));

        TextView title = new TextView(this);
        title.setText(R.string.mods_title);
        col.addView(Ui.backHeader(this, title, v -> finish()), spaced());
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
        col.addView(add, spaced());

        fluffy = new Button(this);
        fluffy.setText(R.string.fluffy_import);
        Ui.pill(fluffy, Ui.TILE, Ui.TEXT);
        fluffy.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FLUFFY));
        col.addView(fluffy, spaced());

        restore = new Button(this);
        restore.setText(R.string.fluffy_restore);
        Ui.pill(restore, Ui.CARD, Ui.TEXT);
        restore.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage(R.string.fluffy_restore_confirm)
                .setNegativeButton(R.string.btn_cancel, null)
                .setPositiveButton(R.string.fluffy_restore, (d, w) -> run(() -> {
                    FluffyImport f = new FluffyImport(gameDir);
                    mods.withModsParked(() -> { f.restore(); return 0; });
                    return getString(R.string.fluffy_restored);
                }))
                .show());
        col.addView(restore, spaced());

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
            gameDir = Launcher.gameDir(this);
            mods = new ModManager(gameDir);
        } catch (Exception e) {
            fail(e);
            add.setEnabled(false);
            fluffy.setEnabled(false);
        }
        refresh();
    }

    private void fail(Exception e) {
        status.setText(getString(R.string.mods_failed, String.valueOf(e.getMessage())));
    }

    private void refresh() {
        list.removeAllViews();
        if (mods == null) return;
        int changed = 0;
        try { changed = new FluffyImport(gameDir).installedCount(); } catch (Exception e) { fail(e); }
        restore.setVisibility(changed > 0 ? View.VISIBLE : View.GONE);
        restore.setEnabled(!busy);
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
            sw.setOnCheckedChangeListener((v, on) -> list.post(() -> run(() -> {
                mods.setEnabled(m.id, on);
                return "";
            })));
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
                    .setPositiveButton(R.string.mods_delete, (d, w) -> run(() -> {
                        mods.remove(m.id);
                        return "";
                    }))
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
        fluffy.setEnabled(!b);
        getWindow().getDecorView().setKeepScreenOn(b);
        refresh();
    }

    private interface Job { String run() throws Exception; }

    /** Runs a file operation off the UI thread and shows its result. */
    private void run(Job job) {
        setBusy(true);
        status.setText(R.string.mods_working);
        new Thread(() -> {
            String msg;
            try {
                msg = job.run();
            } catch (Exception e) {
                msg = getString(R.string.mods_failed, String.valueOf(e.getMessage()));
            }
            final String shown = msg;
            runOnUiThread(() -> {
                setBusy(false);
                status.setText(shown);
            });
        }, "mods").start();
    }

    /** Lists every file below the picked folder, with paths that include the folder's own name. */
    private void walk(Uri tree, String docId, String path, List<FluffyImport.Source> out) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        try (Cursor c = getContentResolver().query(children, new String[] {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE }, null, null, null)) {
            if (c == null) throw new IOException("cannot read folder");
            while (c.moveToNext()) {
                String id = c.getString(0), name = path + c.getString(1);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2))) {
                    walk(tree, id, name + "/", out);
                    continue;
                }
                long size = c.getLong(3);
                Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                out.add(new FluffyImport.Source() {
                    @Override public String path() { return name; }
                    @Override public long size() { return size; }
                    @Override public InputStream open() throws IOException {
                        InputStream in = getContentResolver().openInputStream(uri);
                        if (in == null) throw new IOException("cannot open: " + name);
                        return in;
                    }
                });
            }
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null || mods == null) return;
        Uri uri = data.getData();
        if (req == PICK_MOD) {
            run(() -> {
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("cannot open file");
                    int n = mods.add(in, displayName(uri));
                    return n > 0 ? getString(R.string.mods_added, n) : getString(R.string.mods_unsupported);
                }
            });
        } else if (req == PICK_FLUFFY) {
            run(() -> {
                String root = DocumentsContract.getTreeDocumentId(uri);
                String folder = root.substring(Math.max(root.lastIndexOf('/'), root.lastIndexOf(':')) + 1);
                List<FluffyImport.Source> files = new ArrayList<>();
                walk(uri, root, folder + "/", files);
                FluffyImport f = new FluffyImport(gameDir);
                int n = mods.withModsParked(() -> f.install(files));
                return n > 0 ? getString(R.string.fluffy_done, n) : getString(R.string.fluffy_none);
            });
        }
    }
}
