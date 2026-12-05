package com.sonyericsson.sync

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.databinding.ActivitySonySyncBinding
import com.sonyericsson.music.model.WalkmanSyncPayload
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SonySyncActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySonySyncBinding
    private lateinit var authManager: SonyAuthManager
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        binding = ActivitySonySyncBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.syncRoot) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(top = sysBars.top + v.paddingTop, bottom = sysBars.bottom)
            insets
        }

        authManager = SonyAuthManager.getInstance(this)
        binding.syncBackBtn.setOnClickListener { finish() }

        binding.syncAuthBtn.setOnClickListener {
            if (authManager.isSignedIn) {
                authManager.signOut()
                refreshAccountUi()
            } else {
                SonyAuthFlowHelper.startSignInFlow(this, object : SonyAuthManager.AuthCallback {
                    override fun onSuccess(email: String, token: String) {
                        runOnUiThread {
                            refreshAccountUi()
                            Toast.makeText(this@SonySyncActivity, "Đã kết nối: $email", Toast.LENGTH_SHORT).show()
                        }
                    }

                    override fun onFailure(error: String) {
                        runOnUiThread {
                            Toast.makeText(this@SonySyncActivity, "Lỗi đăng nhập: $error", Toast.LENGTH_LONG).show()
                        }
                    }
                })
            }
        }

        binding.syncNowBtn.setOnClickListener {
            performTwoWaySync()
        }

        refreshAccountUi()
    }

    private fun refreshAccountUi() {
        val loggedIn = authManager.isSignedIn
        binding.syncAccountStatus.text = if (loggedIn) {
            "Đã kết nối: ${authManager.userEmail}"
        } else {
            "Chưa đăng nhập Google"
        }
        binding.syncAuthBtn.text = if (loggedIn) "Đăng xuất" else "Đăng nhập Google"
        binding.syncNowBtn.isEnabled = loggedIn
    }

    private fun performTwoWaySync() {
        val prefs = (application as WalkmanApp).preferences
        val driveClient = SonyDriveApiClient.getInstance()
        binding.syncNowBtn.isEnabled = false
        binding.syncLastStatus.text = "Đang tải dữ liệu từ Google Drive…"

        driveClient.downloadJsonFile(
            this,
            SonySyncConfig.FILE_WALKMAN_SYNC,
            object : SonyDriveApiClient.DriveCallback<String> {
                override fun onSuccess(remoteJson: String?) {
                    if (!remoteJson.isNullOrBlank()) {
                        runCatching {
                            val remotePayload = json.decodeFromString<WalkmanSyncPayload>(remoteJson)
                            prefs.applySyncPayload(remotePayload)
                        }
                    }

                    val mergedJson = json.encodeToString(prefs.exportSyncPayload())
                    driveClient.uploadJsonFile(
                        this@SonySyncActivity,
                        SonySyncConfig.FILE_WALKMAN_SYNC,
                        mergedJson,
                        object : SonyDriveApiClient.DriveCallback<Boolean> {
                            override fun onSuccess(result: Boolean?) {
                                val count = prefs.playlists.size
                                authManager.updateLastSyncInfo(count)
                                binding.syncNowBtn.isEnabled = authManager.isSignedIn
                                binding.syncLastStatus.text =
                                    "Đồng bộ thành công ($count playlist, cài đặt EQ & yêu thích)."
                            }

                            override fun onError(error: String) {
                                binding.syncNowBtn.isEnabled = authManager.isSignedIn
                                binding.syncLastStatus.text = "Lỗi upload: $error"
                            }
                        }
                    )
                }

                override fun onError(error: String) {
                    binding.syncNowBtn.isEnabled = authManager.isSignedIn
                    binding.syncLastStatus.text = "Lỗi tải xuống: $error"
                }
            }
        )
    }
}
