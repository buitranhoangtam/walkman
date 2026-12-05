package com.sonyericsson.sync;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Trình hỗ trợ luồng đăng nhập Google OAuth 2.0 chuẩn qua trình duyệt
 * Tự động bắt mã xác thực từ Clipboard (loopback localhost/oauth2callback?code=...)
 * Chuẩn package: com.sonyericsson.sync
 */
public class SonyAuthFlowHelper {

    private static final String TAG = "SonyAuthFlow";

    public static void startSignInFlow(final Activity activity, final SonyAuthManager.AuthCallback callback) {
        if (activity == null || activity.isFinishing()) return;

        final String redirectUri = SonySyncConfig.REDIRECT_URI_LOOPBACK;
        final String authUrl = SonyAuthManager.getInstance(activity).buildAuthorizationUrl(redirectUri);

        try {
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(authUrl));
            browserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(browserIntent);
        } catch (Throwable t) {
            Log.e(TAG, "Cannot open external browser", t);
        }

        showCodeCaptureDialog(activity, authUrl, redirectUri, callback);
    }

    private static void showCodeCaptureDialog(final Activity activity, final String authUrl, final String redirectUri, final SonyAuthManager.AuthCallback callback) {
        final Context context = activity;
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        try {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        } catch (Throwable ignored) {}

        FrameLayout rootLayout = new FrameLayout(context);
        rootLayout.setBackgroundColor(Color.parseColor("#B3000000"));

        ScrollView scrollView = new ScrollView(context);
        scrollView.setFillViewport(true);

        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(context, 24), dp(context, 24), dp(context, 24), dp(context, 24));

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#1C1C1E"));
        cardBg.setCornerRadius(dp(context, 20));
        cardBg.setStroke(dp(context, 1), Color.parseColor("#33FFFFFF"));
        container.setBackground(cardBg);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(dp(context, 340), ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.CENTER;
        scrollView.addView(container, cardLp);
        rootLayout.addView(scrollView);

        dialog.setContentView(rootLayout);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        TextView titleTv = new TextView(context);
        titleTv.setText("🔐 Đăng nhập Google (Sony SSO)");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setPadding(0, 0, 0, dp(context, 12));
        container.addView(titleTv);

        TextView guideTv = new TextView(context);
        guideTv.setText("1. Đăng nhập tài khoản trên Chrome.\n2. Khi xuất hiện trang báo lỗi hoặc đường dẫn localhost, sao chép toàn bộ đường link trên thanh địa chỉ.\n3. Nhấn nút Dán Mã bên dưới để hoàn tất.");
        guideTv.setTextColor(Color.parseColor("#B0BEC5"));
        guideTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        guideTv.setLineSpacing(dp(context, 4), 1f);
        guideTv.setPadding(0, 0, 0, dp(context, 16));
        container.addView(guideTv);

        final EditText codeInput = new EditText(context);
        codeInput.setHint("Dán link hoặc mã code vào đây...");
        codeInput.setHintTextColor(Color.parseColor("#607D8B"));
        codeInput.setTextColor(Color.WHITE);
        codeInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        codeInput.setSingleLine(true);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(Color.parseColor("#2C2C2E"));
        inputBg.setCornerRadius(dp(context, 10));
        inputBg.setStroke(dp(context, 1), Color.parseColor("#44FFFFFF"));
        codeInput.setBackground(inputBg);
        codeInput.setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12));
        container.addView(codeInput);

        LinearLayout btnRow = new LinearLayout(context);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        btnRow.setPadding(0, dp(context, 20), 0, 0);

        TextView pasteBtn = createButton(context, "Dán từ Clipboard", Color.parseColor("#37474F"), Color.WHITE);
        pasteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence text = cm.getPrimaryClip().getItemAt(0).getText();
                    if (!TextUtils.isEmpty(text)) {
                        String raw = text.toString().trim();
                        String extracted = extractCodeFromUrl(raw);
                        codeInput.setText(extracted);
                        Toast.makeText(context, "Đã nhận diện mã xác thực!", Toast.LENGTH_SHORT).show();
                    }
                }
            }
        });
        btnRow.addView(pasteBtn);

        TextView confirmBtn = createButton(context, "Xác nhận", Color.parseColor("#00838F"), Color.WHITE);
        LinearLayout.LayoutParams cfLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cfLp.setMarginStart(dp(context, 8));
        confirmBtn.setLayoutParams(cfLp);

        confirmBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String input = codeInput.getText().toString().trim();
                final String code = extractCodeFromUrl(input);
                if (TextUtils.isEmpty(code)) {
                    Toast.makeText(context, "Vui lòng nhập hoặc dán mã hợp lệ", Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(context, "Đang xác thực Google OAuth...", Toast.LENGTH_SHORT).show();
                dialog.dismiss();

                SonyAuthManager.getInstance(context).exchangeCodeForToken(code, redirectUri, callback);
            }
        });
        btnRow.addView(confirmBtn);

        container.addView(btnRow);

        dialog.show();

        // Tự động kiểm tra clipboard sau 2 giây nếu có link localhost
        container.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                        CharSequence text = cm.getPrimaryClip().getItemAt(0).getText();
                        if (text != null && text.toString().contains("code=")) {
                            String code = extractCodeFromUrl(text.toString());
                            codeInput.setText(code);
                            Toast.makeText(context, "Đã tự động bắt mã xác thực!", Toast.LENGTH_SHORT).show();
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }, 2000);
    }

    private static String extractCodeFromUrl(String url) {
        if (TextUtils.isEmpty(url)) return "";
        if (url.contains("code=")) {
            try {
                Uri uri = Uri.parse(url);
                String code = uri.getQueryParameter("code");
                if (!TextUtils.isEmpty(code)) return code;
            } catch (Throwable ignored) {}
            int idx = url.indexOf("code=");
            String sub = url.substring(idx + 5);
            int amp = sub.indexOf("&");
            if (amp != -1) sub = sub.substring(0, amp);
            return sub.trim();
        }
        return url.trim();
    }

    private static TextView createButton(Context context, String text, int bgColor, int textColor) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(context, 8));
        tv.setBackground(bg);
        return tv;
    }

    private static int dp(Context context, float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics());
    }
}
