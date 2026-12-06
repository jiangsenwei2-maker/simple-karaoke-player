package com.local.karaoke.ui;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.local.karaoke.R;
import com.local.karaoke.data.LibraryRepository;
import com.local.karaoke.data.Prefs;
import com.local.karaoke.http.HttpService;

public class SettingsActivity extends AppCompatActivity {

    private TextView dirPath;
    private TextView httpStatus;
    private TextView httpAddress;
    private ImageView httpQr;
    private MaterialButton btnHttpToggle;
    private String lastQrAddress;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable httpPoller = new Runnable() {
        @Override
        public void run() {
            refreshHttp();
            ui.postDelayed(this, 1000L);
        }
    };

    private final ActivityResultLauncher<Uri> folderLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
                if (uri != null) applyFolder(uri);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        dirPath = findViewById(R.id.dir_path);
        httpStatus = findViewById(R.id.http_status);
        httpAddress = findViewById(R.id.http_address);
        httpQr = findViewById(R.id.http_qr);
        btnHttpToggle = findViewById(R.id.btn_http_toggle);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_change_dir).setOnClickListener(v -> openFolderPicker());
        btnHttpToggle.setOnClickListener(v -> toggleHttp());
        httpAddress.setOnClickListener(v -> copyAddress());

        updatePath();
        refreshHttp();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatePath();
        refreshHttp();
        ui.removeCallbacks(httpPoller);
        ui.postDelayed(httpPoller, 1000L);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(httpPoller);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(httpPoller);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 网页传歌

    private void toggleHttp() {
        if (HttpService.isRunning()) {
            stopService(new Intent(this, HttpService.class));
            Toast.makeText(this, R.string.http_stopped, Toast.LENGTH_SHORT).show();
            refreshHttp();
            return;
        }
        if (!Prefs.hasFolder(this)) {
            Toast.makeText(this, R.string.http_need_folder, Toast.LENGTH_LONG).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2001);
        }
        try {
            ContextCompat.startForegroundService(this,
                    new Intent(this, HttpService.class).setAction(HttpService.ACTION_START));
            httpStatus.setText(R.string.http_starting);
            ui.postDelayed(this::refreshHttp, 800L);
        } catch (Throwable t) {
            Toast.makeText(this, R.string.http_start_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void refreshHttp() {
        boolean running = HttpService.isRunning();
        String address = HttpService.getAddress();
        btnHttpToggle.setText(running ? R.string.http_stop : R.string.http_start);
        if (!running) {
            httpStatus.setText(Prefs.hasFolder(this)
                    ? R.string.http_off : R.string.http_need_folder);
            httpAddress.setVisibility(View.GONE);
            httpQr.setVisibility(View.GONE);
            lastQrAddress = null;
            return;
        }
        if (address == null) {
            httpStatus.setText(R.string.http_no_wifi);
            httpAddress.setVisibility(View.GONE);
            httpQr.setVisibility(View.GONE);
            lastQrAddress = null;
        } else {
            httpStatus.setText(R.string.http_on);
            httpAddress.setText(address);
            httpAddress.setVisibility(View.VISIBLE);
            updateQr(address);
        }
    }

    private void updateQr(final String address) {
        if (address.equals(lastQrAddress) && httpQr.getVisibility() == View.VISIBLE) return;
        lastQrAddress = address;
        android.graphics.Bitmap bitmap = QrUtils.encode(address, 480);
        if (bitmap == null) {
            httpQr.setVisibility(View.GONE);
            return;
        }
        httpQr.setImageBitmap(bitmap);
        httpQr.setVisibility(View.VISIBLE);
        httpQr.setOnClickListener(v -> showQrDialog(address));
    }

    private void showQrDialog(String address) {
        android.graphics.Bitmap bitmap = QrUtils.encode(address, 900);
        if (bitmap == null) return;
        ImageView image = new ImageView(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        image.setPadding(pad, pad, pad, pad);
        image.setBackgroundColor(0xFFFFFFFF);
        image.setImageBitmap(bitmap);
        image.setAdjustViewBounds(true);
        new AlertDialog.Builder(this)
                .setTitle(address)
                .setView(image)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void copyAddress() {
        String address = HttpService.getAddress();
        if (address == null) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("http", address));
            Toast.makeText(this, R.string.http_address_copied, Toast.LENGTH_SHORT).show();
        }
    }

    /** 安卓 7.1 及以下用自带文件夹浏览器，避免系统选择器崩溃。 */
    private void openFolderPicker() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.N_MR1) {
            startActivity(new Intent(this, FolderPickerActivity.class));
            return;
        }
        try {
            folderLauncher.launch(null);
        } catch (Throwable t) {
            startActivity(new Intent(this, FolderPickerActivity.class));
        }
    }

    private void updatePath() {
        String legacy = Prefs.getLegacyPath(this);
        if (legacy != null) {
            dirPath.setText("本机存储 / " + legacy);
            return;
        }
        String value = Prefs.getTreeUri(this);
        if (value == null) {
            dirPath.setText(R.string.not_set);
            return;
        }
        dirPath.setText(displayPath(value));
    }

    private String displayPath(String value) {
        try {
            Uri uri = Uri.parse(value);
            String docId = DocumentsContract.getTreeDocumentId(uri);
            if (docId != null) {
                int colon = docId.indexOf(':');
                String volume = colon > 0 ? docId.substring(0, colon) : docId;
                String path = colon >= 0 ? docId.substring(colon + 1) : "";
                String volumeName;
                if ("primary".equalsIgnoreCase(volume)) {
                    volumeName = "内部存储";
                } else if (volume != null && volume.toLowerCase().startsWith("home")) {
                    volumeName = "文档";
                } else {
                    volumeName = "存储卡 / U盘";
                }
                if (path.isEmpty()) return volumeName;
                return volumeName + " / " + path;
            }
        } catch (Throwable ignored) {
        }
        return value;
    }

    private void applyFolder(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException e) {
            try {
                getContentResolver().takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) {
            }
        }
        Prefs.setTreeUri(this, uri.toString());
        LibraryRepository.get(this).scan();
        updatePath();
        Toast.makeText(this, R.string.folder_changed, Toast.LENGTH_SHORT).show();
    }
}
