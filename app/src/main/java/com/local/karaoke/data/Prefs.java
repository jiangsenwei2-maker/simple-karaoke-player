package com.local.karaoke.data;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 仅保存用户自定义的扫描目录（单一项配置）。
 */
public final class Prefs {

    private static final String FILE = "karaoke_prefs";
    private static final String KEY_TREE_URI = "tree_uri";
    private static final String KEY_LEGACY_PATH = "legacy_path";

    private Prefs() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static String getTreeUri(Context context) {
        return sp(context).getString(KEY_TREE_URI, null);
    }

    public static void setTreeUri(Context context, String uri) {
        sp(context).edit().putString(KEY_TREE_URI, uri)
                .remove(KEY_LEGACY_PATH).apply();
    }

    /** 传统文件路径模式（安卓 7.1 及以下使用，避开会崩溃的系统选择器）。 */
    public static String getLegacyPath(Context context) {
        return sp(context).getString(KEY_LEGACY_PATH, null);
    }

    public static void setLegacyPath(Context context, String path) {
        sp(context).edit().putString(KEY_LEGACY_PATH, path)
                .remove(KEY_TREE_URI).apply();
    }

    public static void clearFolder(Context context) {
        sp(context).edit().remove(KEY_TREE_URI).remove(KEY_LEGACY_PATH).apply();
    }

    public static boolean hasFolder(Context context) {
        return getLegacyPath(context) != null || getTreeUri(context) != null;
    }
}
