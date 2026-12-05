package com.sonyericsson.sync;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quản trị viên Xác thực Google OAuth 2.0 & Token Single Sign-On (SSO) chuẩn Sony
 * Chuẩn package: com.sonyericsson.sync
 */
public class SonyAuthManager {

    private static final String TAG = "SonyAuthManager";
    public static final String KEY_USER_LOGGED_OUT = "user_logged_out";
    private static volatile SonyAuthManager sInstance;

    private final Context mAppContext;
    private final SharedPreferences mPrefs;
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    // Danh sách các package của Sony Xperia Suite để chia sẻ Token SSO
    private static final String[] SONY_PACKAGE_HOSTS = new String[]{
            "com.sonymobile.android.dialer",
            "com.sonyericsson.android.socialphonebook",
            "com.sonymobile.android.contacts",
            "com.sonyericsson.conversations",
            "com.sonymobile.calendar",
            "com.sonyericsson.organizer",
            "com.sonymobile.email",
            "com.android.deskclock",
            "com.sonymobile.lifelog",
            "com.sonymobile.sketch",
            "com.sonyericsson.notes",
            "com.sonyericsson.textinput.uxp",
            "com.sonyericsson.album",
            "com.sonyericsson.walkman",
            "com.sonyericsson.dialerUI"
    };

    public interface AuthCallback {
        void onSuccess(String email, String token);
        void onFailure(String error);
    }

    public interface TokenCallback {
        void onTokenReady(String accessToken);
        void onError(String error);
    }

    public static SonyAuthManager getInstance(Context context) {
        if (sInstance == null) {
            synchronized (SonyAuthManager.class) {
                if (sInstance == null) {
                    sInstance = new SonyAuthManager(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private SonyAuthManager(Context context) {
        this.mAppContext = context;
        this.mPrefs = context.getSharedPreferences(SonySyncConfig.PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean isSignedIn() {
        if (mPrefs.getBoolean(KEY_USER_LOGGED_OUT, false)) {
            return false;
        }
        if (mPrefs.getBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, false)) {
            String refresh = mPrefs.getString(SonySyncConfig.KEY_REFRESH_TOKEN, "");
            if (!TextUtils.isEmpty(refresh)) {
                return true;
            }
        }
        return trySyncSSOFromPeerApps();
    }

    public String getUserEmail() {
        return mPrefs.getString(SonySyncConfig.KEY_USER_EMAIL, "");
    }

    public String getUserName() {
        return mPrefs.getString(SonySyncConfig.KEY_USER_NAME, "Sony User");
    }

    public String getUserAvatarUrl() {
        return mPrefs.getString(SonySyncConfig.KEY_USER_AVATAR, "");
    }

    public long getLastSyncTime() {
        return mPrefs.getLong(SonySyncConfig.KEY_LAST_SYNC_TIME, 0);
    }

    public int getLastSyncedCount() {
        return mPrefs.getInt(SonySyncConfig.KEY_LAST_SYNCED_COUNT, 0);
    }

    public void updateLastSyncInfo(int count) {
        mPrefs.edit()
                .putLong(SonySyncConfig.KEY_LAST_SYNC_TIME, System.currentTimeMillis())
                .putInt(SonySyncConfig.KEY_LAST_SYNCED_COUNT, count)
                .apply();
    }

    public boolean isAutoUploadEnabled() {
        return mPrefs.getBoolean(SonySyncConfig.KEY_AUTO_UPLOAD_ON_CALL, true);
    }

    public void setAutoUploadEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(SonySyncConfig.KEY_AUTO_UPLOAD_ON_CALL, enabled).apply();
    }

    public boolean isWifiOnlyEnabled() {
        return mPrefs.getBoolean(SonySyncConfig.KEY_WIFI_ONLY, false);
    }

    public void setWifiOnlyEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(SonySyncConfig.KEY_WIFI_ONLY, enabled).apply();
    }

    public String buildAuthorizationUrl(String redirectUri) {
        try {
            StringBuilder sb = new StringBuilder("https://accounts.google.com/o/oauth2/v2/auth?");
            sb.append("client_id=").append(URLEncoder.encode(SonySyncConfig.CLIENT_ID, "UTF-8"));
            sb.append("&redirect_uri=").append(URLEncoder.encode(redirectUri, "UTF-8"));
            sb.append("&response_type=").append("code");
            sb.append("&scope=").append(URLEncoder.encode(SonySyncConfig.COMBINED_SCOPES, "UTF-8"));
            sb.append("&access_type=offline");
            sb.append("&prompt=consent");
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public void exchangeCodeForToken(final String authCode, final String redirectUri, final AuthCallback callback) {
        mExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    URL url = new URL("https://oauth2.googleapis.com/token");
                    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(15000);
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");

                    String postData = "code=" + URLEncoder.encode(authCode, "UTF-8")
                            + "&client_id=" + URLEncoder.encode(SonySyncConfig.CLIENT_ID, "UTF-8")
                            + "&client_secret=" + URLEncoder.encode(SonySyncConfig.CLIENT_SECRET, "UTF-8")
                            + "&redirect_uri=" + URLEncoder.encode(redirectUri, "UTF-8")
                            + "&grant_type=authorization_code";

                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(postData.getBytes(StandardCharsets.UTF_8));
                        os.flush();
                    }

                    int responseCode = conn.getResponseCode();
                    InputStream is = (responseCode >= 200 && responseCode < 300) ? conn.getInputStream() : conn.getErrorStream();
                    String response = readStream(is);

                    if (responseCode >= 200 && responseCode < 300) {
                        JSONObject json = new JSONObject(response);
                        final String accessToken = json.optString("access_token");
                        final String refreshToken = json.optString("refresh_token");
                        long expiresIn = json.optLong("expires_in", 3600);
                        final long expiresAt = System.currentTimeMillis() + (expiresIn * 1000);

                        UserInfo userInfo = fetchUserInfo(accessToken);

                        SharedPreferences.Editor editor = mPrefs.edit();
                        editor.remove(KEY_USER_LOGGED_OUT);
                        editor.putBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, true);
                        editor.putString(SonySyncConfig.KEY_ACCESS_TOKEN, accessToken);
                        if (!TextUtils.isEmpty(refreshToken)) {
                            editor.putString(SonySyncConfig.KEY_REFRESH_TOKEN, refreshToken);
                        }
                        editor.putLong(SonySyncConfig.KEY_EXPIRES_AT, expiresAt);
                        if (userInfo != null) {
                            editor.putString(SonySyncConfig.KEY_USER_EMAIL, userInfo.email);
                            editor.putString(SonySyncConfig.KEY_USER_NAME, userInfo.name);
                            editor.putString(SonySyncConfig.KEY_USER_AVATAR, userInfo.avatarUrl);
                        }
                        editor.apply();

                        // Phát tán SSO tới các app Sony anh em
                        propagateSSOToPeerApps(refreshToken, accessToken, expiresAt, userInfo);

                        final String finalEmail = (userInfo != null) ? userInfo.email : "";
                        mMainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (callback != null) callback.onSuccess(finalEmail, accessToken);
                            }
                        });
                    } else {
                        final String err = "Lỗi OAuth: " + response;
                        mMainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (callback != null) callback.onFailure(err);
                            }
                        });
                    }
                } catch (final Exception e) {
                    Log.e(TAG, "exchangeCodeForToken error", e);
                    mMainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (callback != null) callback.onFailure(e.getMessage());
                        }
                    });
                }
            }
        });
    }

    public void getValidAccessToken(final TokenCallback callback) {
        String accessToken = mPrefs.getString(SonySyncConfig.KEY_ACCESS_TOKEN, "");
        long expiresAt = mPrefs.getLong(SonySyncConfig.KEY_EXPIRES_AT, 0);

        if (!TextUtils.isEmpty(accessToken) && System.currentTimeMillis() < (expiresAt - 120000)) {
            if (callback != null) callback.onTokenReady(accessToken);
            return;
        }

        final String refreshToken = mPrefs.getString(SonySyncConfig.KEY_REFRESH_TOKEN, "");
        if (TextUtils.isEmpty(refreshToken)) {
            if (trySyncSSOFromPeerApps()) {
                getValidAccessToken(callback);
                return;
            }
            if (callback != null) callback.onError("Chưa đăng nhập Google");
            return;
        }

        mExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    URL url = new URL("https://oauth2.googleapis.com/token");
                    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(15000);
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");

                    String postData = "client_id=" + URLEncoder.encode(SonySyncConfig.CLIENT_ID, "UTF-8")
                            + "&client_secret=" + URLEncoder.encode(SonySyncConfig.CLIENT_SECRET, "UTF-8")
                            + "&refresh_token=" + URLEncoder.encode(refreshToken, "UTF-8")
                            + "&grant_type=refresh_token";

                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(postData.getBytes(StandardCharsets.UTF_8));
                        os.flush();
                    }

                    int responseCode = conn.getResponseCode();
                    InputStream is = (responseCode >= 200 && responseCode < 300) ? conn.getInputStream() : conn.getErrorStream();
                    String response = readStream(is);

                    if (responseCode >= 200 && responseCode < 300) {
                        JSONObject json = new JSONObject(response);
                        final String newAccessToken = json.optString("access_token");
                        long expiresIn = json.optLong("expires_in", 3600);
                        long newExpiresAt = System.currentTimeMillis() + (expiresIn * 1000);

                        mPrefs.edit()
                                .putString(SonySyncConfig.KEY_ACCESS_TOKEN, newAccessToken)
                                .putLong(SonySyncConfig.KEY_EXPIRES_AT, newExpiresAt)
                                .apply();

                        mMainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (callback != null) callback.onTokenReady(newAccessToken);
                            }
                        });
                    } else {
                        mMainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (callback != null) callback.onError("Refresh token thất bại");
                            }
                        });
                    }
                } catch (final Exception e) {
                    mMainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (callback != null) callback.onError(e.getMessage());
                        }
                    });
                }
            }
        });
    }

    public void signOut() {
        mPrefs.edit().clear().putBoolean(KEY_USER_LOGGED_OUT, true).apply();
        for (String pkg : SONY_PACKAGE_HOSTS) {
            if (pkg.equals(mAppContext.getPackageName())) continue;
            try {
                Uri uri = Uri.parse("content://" + pkg + ".xperia.sso");
                mAppContext.getContentResolver().call(uri, SonySSOProvider.METHOD_CLEAR_AUTH, null, null);
            } catch (Throwable ignored) {}
        }
        try {
            java.io.File ssoFile = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Android/media/com.xperia.mod/sso.json");
            if (ssoFile.exists()) ssoFile.delete();
        } catch (Throwable ignored) {}
    }

    private boolean trySyncSSOFromPeerApps() {
        if (mPrefs.getBoolean(KEY_USER_LOGGED_OUT, false)) {
            return false;
        }
        // 1. Thử ContentProvider IPC
        for (String pkg : SONY_PACKAGE_HOSTS) {
            if (pkg.equals(mAppContext.getPackageName())) continue;
            try {
                Uri uri = Uri.parse("content://" + pkg + ".xperia.sso");
                Bundle res = mAppContext.getContentResolver().call(uri, SonySSOProvider.METHOD_GET_AUTH, null, null);
                if (res != null && res.getBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, false)) {
                    String refresh = res.getString(SonySyncConfig.KEY_REFRESH_TOKEN, "");
                    if (!TextUtils.isEmpty(refresh)) {
                        mPrefs.edit()
                                .remove(KEY_USER_LOGGED_OUT)
                                .putBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, true)
                                .putString(SonySyncConfig.KEY_REFRESH_TOKEN, refresh)
                                .putString(SonySyncConfig.KEY_ACCESS_TOKEN, res.getString(SonySyncConfig.KEY_ACCESS_TOKEN, ""))
                                .putLong(SonySyncConfig.KEY_EXPIRES_AT, res.getLong(SonySyncConfig.KEY_EXPIRES_AT, 0))
                                .putString(SonySyncConfig.KEY_USER_EMAIL, res.getString(SonySyncConfig.KEY_USER_EMAIL, ""))
                                .putString(SonySyncConfig.KEY_USER_NAME, res.getString(SonySyncConfig.KEY_USER_NAME, ""))
                                .putString(SonySyncConfig.KEY_USER_AVATAR, res.getString(SonySyncConfig.KEY_USER_AVATAR, ""))
                                .apply();
                        Log.i(TAG, "Successfully synced SSO token via ContentProvider IPC from: " + pkg);
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 2. Thử qua createPackageContext (nếu cùng sharedUserId / signature)
        for (String pkg : SONY_PACKAGE_HOSTS) {
            if (pkg.equals(mAppContext.getPackageName())) continue;
            try {
                Context peerContext = mAppContext.createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY);
                SharedPreferences peerPrefs = peerContext.getSharedPreferences(SonySyncConfig.PREFS_NAME, Context.MODE_PRIVATE);
                if (peerPrefs.getBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, false)) {
                    String refresh = peerPrefs.getString(SonySyncConfig.KEY_REFRESH_TOKEN, "");
                    if (!TextUtils.isEmpty(refresh)) {
                        mPrefs.edit()
                                .remove(KEY_USER_LOGGED_OUT)
                                .putBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, true)
                                .putString(SonySyncConfig.KEY_REFRESH_TOKEN, refresh)
                                .putString(SonySyncConfig.KEY_ACCESS_TOKEN, peerPrefs.getString(SonySyncConfig.KEY_ACCESS_TOKEN, ""))
                                .putLong(SonySyncConfig.KEY_EXPIRES_AT, peerPrefs.getLong(SonySyncConfig.KEY_EXPIRES_AT, 0))
                                .putString(SonySyncConfig.KEY_USER_EMAIL, peerPrefs.getString(SonySyncConfig.KEY_USER_EMAIL, ""))
                                .putString(SonySyncConfig.KEY_USER_NAME, peerPrefs.getString(SonySyncConfig.KEY_USER_NAME, ""))
                                .putString(SonySyncConfig.KEY_USER_AVATAR, peerPrefs.getString(SonySyncConfig.KEY_USER_AVATAR, ""))
                                .apply();
                        Log.i(TAG, "Successfully synced SSO token from peer app context: " + pkg);
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 3. Fallback: file cache dùng chung giữa các app Sony
        try {
            java.io.File ssoFile = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Android/media/com.xperia.mod/sso.json");
            if (ssoFile.exists()) {
                String jsonStr = new String(java.nio.file.Files.readAllBytes(ssoFile.toPath()), StandardCharsets.UTF_8);
                JSONObject obj = new JSONObject(jsonStr);
                String refresh = obj.optString(SonySyncConfig.KEY_REFRESH_TOKEN, "");
                if (!TextUtils.isEmpty(refresh)) {
                    mPrefs.edit()
                            .putBoolean(SonySyncConfig.KEY_IS_LOGGED_IN, true)
                            .putString(SonySyncConfig.KEY_REFRESH_TOKEN, refresh)
                            .putString(SonySyncConfig.KEY_ACCESS_TOKEN, obj.optString(SonySyncConfig.KEY_ACCESS_TOKEN, ""))
                            .putLong(SonySyncConfig.KEY_EXPIRES_AT, obj.optLong(SonySyncConfig.KEY_EXPIRES_AT, 0))
                            .putString(SonySyncConfig.KEY_USER_EMAIL, obj.optString(SonySyncConfig.KEY_USER_EMAIL, ""))
                            .putString(SonySyncConfig.KEY_USER_NAME, obj.optString(SonySyncConfig.KEY_USER_NAME, ""))
                            .putString(SonySyncConfig.KEY_USER_AVATAR, obj.optString(SonySyncConfig.KEY_USER_AVATAR, ""))
                            .apply();
                    Log.i(TAG, "Successfully synced SSO token from shared file cache.");
                    return true;
                }
            }
        } catch (Throwable ignored) {}

        return false;
    }

    private void propagateSSOToPeerApps(String refresh, String access, long expiresAt, UserInfo userInfo) {
        Bundle bundle = new Bundle();
        bundle.putString(SonySyncConfig.KEY_REFRESH_TOKEN, refresh);
        bundle.putString(SonySyncConfig.KEY_ACCESS_TOKEN, access);
        bundle.putLong(SonySyncConfig.KEY_EXPIRES_AT, expiresAt);
        if (userInfo != null) {
            bundle.putString(SonySyncConfig.KEY_USER_EMAIL, userInfo.email);
            bundle.putString(SonySyncConfig.KEY_USER_NAME, userInfo.name);
            bundle.putString(SonySyncConfig.KEY_USER_AVATAR, userInfo.avatarUrl);
        }

        for (String pkg : SONY_PACKAGE_HOSTS) {
            if (pkg.equals(mAppContext.getPackageName())) continue;
            try {
                Uri uri = Uri.parse("content://" + pkg + ".xperia.sso");
                mAppContext.getContentResolver().call(uri, SonySSOProvider.METHOD_SAVE_AUTH, null, bundle);
            } catch (Throwable ignored) {}
        }

        try {
            java.io.File ssoDir = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Android/media/com.xperia.mod");
            if (!ssoDir.exists()) ssoDir.mkdirs();
            java.io.File ssoFile = new java.io.File(ssoDir, "sso.json");
            JSONObject obj = new JSONObject();
            obj.put(SonySyncConfig.KEY_REFRESH_TOKEN, refresh);
            obj.put(SonySyncConfig.KEY_ACCESS_TOKEN, access);
            obj.put(SonySyncConfig.KEY_EXPIRES_AT, expiresAt);
            if (userInfo != null) {
                obj.put(SonySyncConfig.KEY_USER_EMAIL, userInfo.email);
                obj.put(SonySyncConfig.KEY_USER_NAME, userInfo.name);
                obj.put(SonySyncConfig.KEY_USER_AVATAR, userInfo.avatarUrl);
            }
            java.nio.file.Files.write(ssoFile.toPath(), obj.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    public static class UserInfo {
        public String email;
        public String name;
        public String avatarUrl;
    }

    private UserInfo fetchUserInfo(String accessToken) {
        try {
            URL url = new URL("https://www.googleapis.com/oauth2/v2/userinfo");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestProperty("Authorization", "Bearer " + accessToken);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            if (conn.getResponseCode() == 200) {
                JSONObject json = new JSONObject(readStream(conn.getInputStream()));
                UserInfo info = new UserInfo();
                info.email = json.optString("email");
                info.name = json.optString("name", "Sony User");
                info.avatarUrl = json.optString("picture");
                return info;
            }
        } catch (Exception e) {
            Log.e(TAG, "fetchUserInfo error", e);
        }
        return null;
    }

    private static String readStream(InputStream is) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
