package com.sonyericsson.sync;

/**
 * Cấu hình toàn cục cho hệ thống đồng bộ đám mây Xperia Sync (Google Drive & OAuth 2.0)
 * Chuẩn định danh: com.sonyericsson.sync
 */
public class SonySyncConfig {

    public static final String APP_NAME = "Xperia Sync";

    // Google OAuth 2.0 Credentials
    public static final String CLIENT_ID = "536762123404-kqqutpaosofpspr6o906qq23t57kg6rj.apps.googleusercontent.com";
    public static final String CLIENT_SECRET = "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";

    // Scopes: appDataFolder, drive.readonly (đọc nhạc từ Drive) và thông tin cơ bản
    public static final String SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata";
    public static final String SCOPE_DRIVE_READONLY = "https://www.googleapis.com/auth/drive.readonly";
    public static final String SCOPE_USERINFO_EMAIL = "https://www.googleapis.com/auth/userinfo.email";
    public static final String SCOPE_USERINFO_PROFILE = "https://www.googleapis.com/auth/userinfo.profile";
    public static final String COMBINED_SCOPES = SCOPE_DRIVE_APPDATA + " " + SCOPE_DRIVE_READONLY + " " + SCOPE_USERINFO_EMAIL + " " + SCOPE_USERINFO_PROFILE;

    // Redirect URIs
    public static final String REDIRECT_URI = "https://oauth2.googleapis.com/token";
    public static final String REDIRECT_URI_LOOPBACK = "http://localhost/oauth2callback";

    // Tệp đồng bộ dialer chuẩn Zero Data Loss Guard
    public static final String FILE_DIALER_SYNC = "xperia_dialer_sync.json";
    public static final String FILE_WALKMAN_SYNC = "xperia_walkman_sync.json";

    // SharedPreferences keys
    public static final String PREFS_NAME = "xperia_sync_preferences";
    public static final String KEY_IS_LOGGED_IN = "is_logged_in";
    public static final String KEY_ACCESS_TOKEN = "access_token";
    public static final String KEY_REFRESH_TOKEN = "refresh_token";
    public static final String KEY_EXPIRES_AT = "expires_at";
    public static final String KEY_USER_EMAIL = "user_email";
    public static final String KEY_USER_NAME = "user_name";
    public static final String KEY_USER_AVATAR = "user_avatar";
    public static final String KEY_LAST_SYNC_TIME = "last_sync_time";
    public static final String KEY_LAST_SYNCED_COUNT = "last_synced_count";

    // Cài đặt đồng bộ
    public static final String KEY_AUTO_UPLOAD_ON_CALL = "auto_upload_on_call";
    public static final String KEY_WIFI_ONLY = "sync_wifi_only";
    public static final String KEY_DEVICE_ID = "sync_device_id";
}
