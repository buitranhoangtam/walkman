package com.sonyericsson.sync;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Trình tương tác với Google Drive REST API v3 thuần túy.
 * Lưu trữ file JSON riêng biệt vào phân vùng ẩn appDataFolder an toàn tuyệt đối.
 * Chuẩn package: com.sonyericsson.sync
 */
public class SonyDriveApiClient {

    private static final String TAG = "SonyDriveApi";
    private static volatile SonyDriveApiClient sInstance;

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private static final ConcurrentHashMap<String, String> sFileIdCache = new ConcurrentHashMap<>();

    public interface DriveCallback<T> {
        void onSuccess(T result);
        void onError(String error);
    }

    public static SonyDriveApiClient getInstance() {
        if (sInstance == null) {
            synchronized (SonyDriveApiClient.class) {
                if (sInstance == null) {
                    sInstance = new SonyDriveApiClient();
                }
            }
        }
        return sInstance;
    }

    private SonyDriveApiClient() {}

    public void downloadJsonFile(final Context context, final String fileName, final DriveCallback<String> callback) {
        SonyAuthManager.getInstance(context).getValidAccessToken(new SonyAuthManager.TokenCallback() {
            @Override
            public void onTokenReady(final String accessToken) {
                mExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            String fileId = findFileIdInAppData(accessToken, fileName);
                            if (TextUtils.isEmpty(fileId)) {
                                mMainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (callback != null) callback.onSuccess(null);
                                    }
                                });
                                return;
                            }

                            URL url = new URL("https://www.googleapis.com/drive/v3/files/" + fileId + "?alt=media");
                            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                            conn.setRequestMethod("GET");
                            conn.setRequestProperty("Authorization", "Bearer " + accessToken);
                            conn.setConnectTimeout(30000);
                            conn.setReadTimeout(60000);

                            int code = conn.getResponseCode();
                            if (code == 200) {
                                final String jsonContent = readStream(conn.getInputStream());
                                mMainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (callback != null) callback.onSuccess(jsonContent);
                                    }
                                });
                            } else {
                                final String err = "Download failed: HTTP " + code;
                                mMainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (callback != null) callback.onError(err);
                                    }
                                });
                            }
                        } catch (final Throwable t) {
                            Log.e(TAG, "Error downloading " + fileName, t);
                            mMainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (callback != null) callback.onError(t.getMessage());
                                }
                            });
                        }
                    }
                });
            }

            @Override
            public void onError(final String error) {
                if (callback != null) callback.onError(error);
            }
        });
    }

    public void uploadJsonFile(final Context context, final String fileName, final String jsonContent, final DriveCallback<Boolean> callback) {
        SonyAuthManager.getInstance(context).getValidAccessToken(new SonyAuthManager.TokenCallback() {
            @Override
            public void onTokenReady(final String accessToken) {
                mExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            String fileId = findFileIdInAppData(accessToken, fileName);
                            boolean success;
                            if (TextUtils.isEmpty(fileId)) {
                                success = createMultipartFile(accessToken, fileName, jsonContent);
                            } else {
                                success = updateFileContent(accessToken, fileId, jsonContent);
                            }

                            final boolean finalSuccess = success;
                            mMainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (callback != null) {
                                        if (finalSuccess) callback.onSuccess(true);
                                        else callback.onError("Upload failed");
                                    }
                                }
                            });
                        } catch (final Throwable t) {
                            Log.e(TAG, "Error uploading " + fileName, t);
                            mMainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (callback != null) callback.onError(t.getMessage());
                                }
                            });
                        }
                    }
                });
            }

            @Override
            public void onError(final String error) {
                if (callback != null) callback.onError(error);
            }
        });
    }

    private String findFileIdInAppData(String accessToken, String fileName) {
        String cached = sFileIdCache.get(fileName);
        if (!TextUtils.isEmpty(cached)) return cached;

        try {
            String query = "name = '" + fileName + "' and 'appDataFolder' in parents and trashed = false";
            URL url = new URL("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&q=" + URLEncoder.encode(query, "UTF-8") + "&fields=files(id,name)");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Authorization", "Bearer " + accessToken);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);

            if (conn.getResponseCode() == 200) {
                String resp = readStream(conn.getInputStream());
                JSONObject json = new JSONObject(resp);
                JSONArray files = json.optJSONArray("files");
                if (files != null && files.length() > 0) {
                    String id = files.getJSONObject(0).optString("id");
                    if (!TextUtils.isEmpty(id)) {
                        sFileIdCache.put(fileName, id);
                        return id;
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "findFileId error", e);
        }
        return null;
    }

    private boolean createMultipartFile(String accessToken, String fileName, String jsonContent) {
        try {
            String boundary = "-------SonySyncBoundary" + System.currentTimeMillis();
            URL url = new URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "Bearer " + accessToken);
            conn.setRequestProperty("Content-Type", "multipart/related; boundary=" + boundary);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);

            JSONObject metadata = new JSONObject();
            metadata.put("name", fileName);
            JSONArray parents = new JSONArray();
            parents.put("appDataFolder");
            metadata.put("parents", parents);

            String bodyHeader = "--" + boundary + "\r\n"
                    + "Content-Type: application/json; charset=UTF-8\r\n\r\n"
                    + metadata.toString() + "\r\n\r\n"
                    + "--" + boundary + "\r\n"
                    + "Content-Type: application/json\r\n\r\n";
            String bodyFooter = "\r\n--" + boundary + "--\r\n";

            try (OutputStream os = conn.getOutputStream()) {
                os.write(bodyHeader.getBytes(StandardCharsets.UTF_8));
                os.write(jsonContent.getBytes(StandardCharsets.UTF_8));
                os.write(bodyFooter.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }

            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                String resp = readStream(conn.getInputStream());
                JSONObject resJson = new JSONObject(resp);
                String newId = resJson.optString("id");
                if (!TextUtils.isEmpty(newId)) {
                    sFileIdCache.put(fileName, newId);
                }
                return true;
            }
        } catch (Exception e) {
            Log.e(TAG, "createMultipartFile error", e);
        }
        return false;
    }

    private boolean updateFileContent(String accessToken, String fileId, String jsonContent) {
        try {
            URL url = new URL("https://www.googleapis.com/upload/drive/v3/files/" + fileId + "?uploadType=media");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("PATCH");
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "Bearer " + accessToken);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonContent.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }

            return conn.getResponseCode() >= 200 && conn.getResponseCode() < 300;
        } catch (Exception e) {
            Log.e(TAG, "updateFileContent error", e);
        }
        return false;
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

    public static class DriveAudioFile {
        public final String id;
        public final String name;
        public final String mimeType;
        public final long sizeBytes;

        public DriveAudioFile(String id, String name, String mimeType, long sizeBytes) {
            this.id = id;
            this.name = name;
            this.mimeType = mimeType;
            this.sizeBytes = sizeBytes;
        }
    }

    public void listAudioFiles(final Context context, final DriveCallback<java.util.List<DriveAudioFile>> callback) {
        final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        SonyAuthManager.getInstance(context).getValidAccessToken(new SonyAuthManager.TokenCallback() {
            @Override
            public void onTokenReady(final String accessToken) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            String query = java.net.URLEncoder.encode("mimeType contains 'audio/' and trashed = false", "UTF-8");
                            String urlStr = "https://www.googleapis.com/drive/v3/files?q=" + query
                                    + "&pageSize=200&fields=files(id,name,mimeType,size)";
                            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                            conn.setRequestMethod("GET");
                            conn.setRequestProperty("Authorization", "Bearer " + accessToken);
                            conn.setConnectTimeout(15000);
                            conn.setReadTimeout(20000);

                            int code = conn.getResponseCode();
                            if (code >= 200 && code < 300) {
                                String body = readStream(conn.getInputStream());
                                org.json.JSONObject root = new org.json.JSONObject(body);
                                org.json.JSONArray files = root.optJSONArray("files");
                                final java.util.List<DriveAudioFile> result = new java.util.ArrayList<>();
                                if (files != null) {
                                    for (int i = 0; i < files.length(); i++) {
                                        org.json.JSONObject obj = files.getJSONObject(i);
                                        result.add(new DriveAudioFile(
                                                obj.optString("id"),
                                                obj.optString("name"),
                                                obj.optString("mimeType"),
                                                obj.optLong("size", 0L)
                                        ));
                                    }
                                }
                                handler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        callback.onSuccess(result);
                                    }
                                });
                            } else {
                                final String err = "HTTP " + code;
                                handler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        callback.onError(err);
                                    }
                                });
                            }
                        } catch (final Exception e) {
                            handler.post(new Runnable() {
                                @Override
                                public void run() {
                                    callback.onError(e.getMessage() != null ? e.getMessage() : "Unknown Drive error");
                                }
                            });
                        }
                    }
                }).start();
            }

            @Override
            public void onError(final String error) {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onError(error);
                    }
                });
            }
        });
    }
}
