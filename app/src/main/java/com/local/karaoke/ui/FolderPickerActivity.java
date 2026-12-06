package com.local.karaoke.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import com.google.android.material.button.MaterialButton;
import com.local.karaoke.R;
import com.local.karaoke.data.LibraryRepository;
import com.local.karaoke.data.Prefs;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 内置文件夹浏览器：安卓 7.1 及以下不使用系统 DocumentsUI（部分点歌机会崩溃）。
 * 直接以传统文件路径访问外部存储，选择后使用绝对路径模式扫描曲库。
 */
public class FolderPickerActivity extends AppCompatActivity {

    private static final int REQ_STORAGE = 2101;

    private final List<File> items = new ArrayList<>();
    private FolderAdapter adapter;
    private TextView pathView;
    private TextView upRow;
    private MaterialButton selectButton;

    private final List<File> roots = new ArrayList<>();
    private File currentRoot;
    private File current;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_folder_picker);

        pathView = findViewById(R.id.picker_path);
        upRow = findViewById(R.id.picker_up);
        selectButton = findViewById(R.id.btn_pick_folder);
        ListView list = findViewById(R.id.picker_list);
        ImageButton back = findViewById(R.id.btn_back);

        adapter = new FolderAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            File f = items.get(position);
            enter(f);
        });

        back.setOnClickListener(v -> finish());
        upRow.setOnClickListener(v -> goUp());
        selectButton.setOnClickListener(v -> selectCurrent());

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        } else {
            loadRoots();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                loadRoots();
            } else {
                Toast.makeText(this, R.string.folder_permission_denied,
                        Toast.LENGTH_LONG).show();
                finish();
            }
        }
    }

    private void loadRoots() {
        roots.clear();
        File primary = Environment.getExternalStorageDirectory();
        if (primary != null && primary.canRead()) roots.add(primary);
        File storage = new File("/storage");
        File[] children = storage.listFiles();
        if (children != null) {
            for (File f : children) {
                if (f == null || !f.isDirectory()) continue;
                String name = f.getName();
                if ("emulated".equals(name) || "self".equals(name)) continue;
                if (primary != null && samePath(f, primary)) continue;
                if (f.canRead()) roots.add(f);
            }
        }
        if (roots.isEmpty() && primary != null) roots.add(primary);
        String[] extras = {"/mnt/sdcard", "/mnt/external_sd", "/mnt/extsd", "/mnt/usb_storage"};
        for (String path : extras) {
            File f = new File(path);
            if (!f.isDirectory() || !f.canRead()) continue;
            boolean dup = false;
            for (File r : roots) {
                if (samePath(r, f)) {
                    dup = true;
                    break;
                }
            }
            if (!dup) roots.add(f);
        }
        current = null;
        currentRoot = null;
        showRoots();
    }

    private static boolean samePath(File a, File b) {
        try {
            return a.getCanonicalPath().equals(b.getCanonicalPath());
        } catch (Throwable t) {
            return a.getAbsolutePath().equals(b.getAbsolutePath());
        }
    }

    private void showRoots() {
        current = null;
        currentRoot = null;
        pathView.setText(R.string.folder_pick_storage);
        upRow.setVisibility(View.GONE);
        selectButton.setEnabled(false);
        selectButton.setAlpha(0.5f);
        items.clear();
        items.addAll(roots);
        adapter.notifyDataSetChanged();
    }

    private void enter(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        if (currentRoot == null) {
            for (File r : roots) {
                if (samePath(r, dir)) {
                    currentRoot = r;
                    break;
                }
            }
        }
        current = dir;
        pathView.setText(dir.getAbsolutePath());
        upRow.setVisibility(View.VISIBLE);
        boolean writable = dir.canWrite();
        selectButton.setEnabled(writable);
        selectButton.setAlpha(writable ? 1f : 0.5f);

        items.clear();
        File[] children = dir.listFiles();
        if (children != null) {
            List<File> dirs = new ArrayList<>();
            for (File f : children) {
                if (f != null && f.isDirectory() && !f.getName().startsWith(".")) {
                    dirs.add(f);
                }
            }
            Collections.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            items.addAll(dirs);
        }
        adapter.notifyDataSetChanged();
    }

    private void goUp() {
        if (current == null) return;
        if (currentRoot != null && samePath(current, currentRoot)) {
            showRoots();
            return;
        }
        File parent = current.getParentFile();
        if (parent == null) {
            showRoots();
            return;
        }
        if (currentRoot != null && !isUnder(parent, currentRoot)) {
            showRoots();
            return;
        }
        enter(parent);
    }

    private static boolean isUnder(File child, File parent) {
        try {
            return child.getCanonicalPath().startsWith(parent.getCanonicalPath());
        } catch (Throwable t) {
            return child.getAbsolutePath().startsWith(parent.getAbsolutePath());
        }
    }

    private void selectCurrent() {
        if (current == null) return;
        if (!current.canWrite()) {
            Toast.makeText(this, R.string.folder_not_writable, Toast.LENGTH_LONG).show();
            return;
        }
        Prefs.setLegacyPath(this, current.getAbsolutePath());
        LibraryRepository.get(this).scan();
        Toast.makeText(this, R.string.folder_changed, Toast.LENGTH_SHORT).show();
        finish();
    }

    private class FolderAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View view = convertView;
            if (view == null) {
                view = getLayoutInflater().inflate(R.layout.item_folder, parent, false);
            }
            TextView name = view.findViewById(R.id.folder_name);
            TextView detail = view.findViewById(R.id.folder_detail);
            File f = items.get(position);
            if (current == null) {
                File primary = Environment.getExternalStorageDirectory();
                boolean isPrimary = primary != null && samePath(primary, f);
                name.setText(isPrimary ? getString(R.string.folder_internal) : f.getName());
                detail.setText(f.getAbsolutePath());
                detail.setVisibility(View.VISIBLE);
            } else {
                name.setText(f.getName());
                detail.setVisibility(View.GONE);
            }
            return view;
        }
    }
}
