package com.sonyericsson.sync;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import android.text.TextUtils;
import android.util.Log;

/**
 * ContentProvider IPC chia sẻ Token OAuth 2.0 (Single Sign-On - SSO)
 * giữa các ứng dụng Sony Xperia Universal Suite có cùng chữ ký Keystore (tools/sony_app.keystore).
 * Chuẩn package: com.sonyericsson.sync
 */
public class SonySSOProvider extends ContentProvider {

    private static final String TAG = "SonySSOProvider";

    public static final String METHOD_GET_AUTH = "getAuthData";
    public static final String METHOD_SAVE_AUTH = "saveAuthData";
    public static final String METHOD_CLEAR_AUTH = "clearAuthData";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        if (context == null) return null;

        // Bảo mật: Chỉ cho phép ứng dụng có CÙNG CHỮ KÝ KEYSTORE hoặc CÙNG UID truy cập
        int callingUid = Binder.getCallingUid();
        if (callingUid != Process.myUid()) {
            PackageManager pm = context.getPackageManager();
            if (pm.checkSignatures(callingUid, Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
                Log.w(TAG, "Blocked unauthorized SSO access from UID: " + callingUid);
                return null;
            }
        }

        SharedPreferences prefs = context.getSharedPreferences(SonySyncConfig.PREFS_NAME, Context.MODE_PRIVATE);

        if (METHOD_GET_AUTH.equals(method)) {
            if (prefs.getBoolean("user_logged_out", false)) {
                return null;
            }
            boolean isLoggedIn = prefs.getBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, false);
            String refresh = prefs.getString(SonySyncConfig.KEY_REFRESH_TOKEN, "");
            if (isLoggedIn && !TextUtils.isEmpty(refresh)) {
                Bundle bundle = new Bundle();
                bundle.putBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, true);
                bundle.putString(SonySyncConfig.KEY_REFRESH_TOKEN, refresh);
                bundle.putString(SonySyncConfig.KEY_ACCESS_TOKEN, prefs.getString(SonySyncConfig.KEY_ACCESS_TOKEN, ""));
                bundle.putLong(SonySyncConfig.KEY_EXPIRES_AT, prefs.getLong(SonySyncConfig.KEY_EXPIRES_AT, 0));
                bundle.putString(SonySyncConfig.KEY_USER_EMAIL, prefs.getString(SonySyncConfig.KEY_USER_EMAIL, ""));
                bundle.putString(SonySyncConfig.KEY_USER_NAME, prefs.getString(SonySyncConfig.KEY_USER_NAME, ""));
                bundle.putString(SonySyncConfig.KEY_USER_AVATAR, prefs.getString(SonySyncConfig.KEY_USER_AVATAR, ""));
                return bundle;
            }
        } else if (METHOD_SAVE_AUTH.equals(method) && extras != null) {
            String refresh = extras.getString(SonySyncConfig.KEY_REFRESH_TOKEN, "");
            if (!TextUtils.isEmpty(refresh)) {
                prefs.edit()
                        .remove("user_logged_out")
                        .putBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, true)
                        .putString(SonySyncConfig.KEY_REFRESH_TOKEN, refresh)
                        .putString(SonySyncConfig.KEY_ACCESS_TOKEN, extras.getString(SonySyncConfig.KEY_ACCESS_TOKEN, ""))
                        .putLong(SonySyncConfig.KEY_EXPIRES_AT, extras.getLong(SonySyncConfig.KEY_EXPIRES_AT, 0))
                        .putString(SonySyncConfig.KEY_USER_EMAIL, extras.getString(SonySyncConfig.KEY_USER_EMAIL, ""))
                        .putString(SonySyncConfig.KEY_USER_NAME, extras.getString(SonySyncConfig.KEY_USER_NAME, ""))
                        .putString(SonySyncConfig.KEY_USER_AVATAR, extras.getString(SonySyncConfig.KEY_USER_AVATAR, ""))
                        .apply();
                Log.i(TAG, "SSO token successfully saved via IPC from UID: " + callingUid);
                Bundle res = new Bundle();
                res.putBoolean("success", true);
                return res;
            }
        } else if (METHOD_CLEAR_AUTH.equals(method)) {
            prefs.edit().clear().putBoolean("user_logged_out", true).apply();
            Log.i(TAG, "SSO token cleared via IPC from UID: " + callingUid);
            Bundle res = new Bundle();
            res.putBoolean("success", true);
            return res;
        }

        return null;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.item/vnd.com.sonyericsson.sso";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
