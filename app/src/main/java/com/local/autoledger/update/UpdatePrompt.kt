package com.local.autoledger.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.local.autoledger.BuildConfig
import com.local.autoledger.ui.MainActivity
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class UpdatePrompt(
    private val activity: MainActivity,
    private val openPermission: (Intent) -> Unit
) {
    private val prefs = activity.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    private var busy = false

    fun check(manual: Boolean = false) {
        if (BuildConfig.DEBUG) {
            if (manual) toast("请在正式版检查更新")
            return
        }
        if (busy) {
            if (manual) toast("正在检查或下载更新")
            return
        }
        val now = System.currentTimeMillis()
        val last = prefs.getLong("last_check", 0L)
        val attempt = prefs.getLong("last_attempt", 0L)
        if (!manual && (now - last in 0 until Duration.ofDays(1).toMillis() ||
                now - attempt in 0 until Duration.ofMinutes(15).toMillis())) return
        prefs.edit().putLong("last_attempt", now).apply()
        run(manual, {
            ReleaseUpdates.check().also {
                prefs.edit().putLong("last_check", System.currentTimeMillis()).apply()
            }
        }) { release ->
            if (release == null) {
                if (manual) toast("没有可用的新版")
                return@run
            }
            MaterialAlertDialogBuilder(activity)
                .setTitle("发现新版 ${release.version}")
                .setMessage(release.notes.ifBlank { "下载完成后，Android 会提示确认安装。" })
                .setNegativeButton("稍后", null)
                .setPositiveButton("下载更新") { _, _ -> download(release) }
                .show()
        }
    }

    fun permissionReturned() {
        if (activity.packageManager.canRequestPackageInstalls()) install()
    }

    private fun download(release: ReleaseUpdates.Release) {
        if (busy) return
        toast("正在下载更新")
        run(true, { ReleaseUpdates.download(activity.applicationContext, release) }) {
            if (activity.packageManager.canRequestPackageInstalls()) {
                install()
            } else {
                MaterialAlertDialogBuilder(activity).setTitle("允许安装更新")
                    .setMessage("首次安装随手记更新，请在系统设置中允许随手记安装应用。返回后可继续确认安装。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("打开设置") { _, _ ->
                        try {
                            openPermission(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                        } catch (_: ActivityNotFoundException) {
                            toast("当前设备未提供此安装设置")
                        }
                    }.show()
            }
        }
    }

    private fun install() {
        val apk = ReleaseUpdates.staged(activity)
        activity.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { ReleaseUpdates.verify(activity.applicationContext, apk) }
                activity.lifecycle.withResumed {
                    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", apk)
                    activity.startActivity(Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast("无法打开安装包，请重新检查更新")
            }
        }
    }

    private fun <T> run(interactive: Boolean, task: () -> T, success: (T) -> Unit) {
        busy = true
        activity.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { task() }
                if (interactive) {
                    activity.lifecycle.withResumed { success(result) }
                } else if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    success(result)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (interactive) toast(if (e is ReleaseUpdates.VerificationFailure) {
                    "更新包校验失败，已停止安装"
                } else {
                    "暂时无法获取更新，请检查网络后重试"
                })
            } finally {
                busy = false
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
}
