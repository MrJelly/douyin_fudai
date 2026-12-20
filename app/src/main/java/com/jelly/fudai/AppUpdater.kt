package com.jelly.fudai

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Button
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

internal class AppUpdater(private val activity: Activity, private val button: Button) {
    private val prefs = activity.getSharedPreferences("updates", 0)
    private val worker = Executors.newSingleThreadExecutor()
    private val pm = activity.packageManager
    private val pkg = activity.packageName
    private val installed = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
    private val current = installed.versionName.orEmpty()
    private var resumed = false
    private var pending: (() -> Unit)? = null
    private var checked = false
    private var dialog: AlertDialog? = null

    init { button.setOnClickListener { checkUpdate(true) } }

    fun onResume(manual: Boolean) {
        resumed = true
        val next = pending
        pending = null
        if (next != null) next()
        else if (manual && button.isEnabled) checkUpdate(true)
        else if (!checked && System.currentTimeMillis() - prefs.getLong("lastCheck", 0) !in 0L until 86_400_000L) {
            checkUpdate(false)
        }
    }

    fun onPause() { resumed = false }

    fun close() {
        dialog?.dismiss()
        worker.shutdownNow()
        pending = null
    }

    private fun finish(action: () -> Unit) = activity.runOnUiThread {
        if (activity.isFinishing || activity.isDestroyed || worker.isShutdown) return@runOnUiThread
        button.isEnabled = true
        button.text = "检查更新"
        if (resumed) action() else pending = action
    }

    private fun show(title: String, text: String, label: String, action: () -> Unit) {
        dialog = AlertDialog.Builder(activity).setTitle(title).setMessage(text)
            .setNegativeButton("稍后", null)
            .setPositiveButton(label) { _, _ -> action() }.show()
    }

    private fun message(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private fun failed(reason: String) {
        show("更新未完成", reason, "查看发布页") {
            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$releases/latest"))) }
                .onFailure { message("无法打开浏览器") }
        }
    }

    private fun checkUpdate(manual: Boolean) {
        checked = true
        button.isEnabled = false
        button.text = "正在检查更新…"
        worker.execute {
            try {
                val (version, url, size, digest) = latestRelease()
                val newer = isNewer(version, current)
                val mb = size / 1048576
                finish {
                    prefs.edit().putLong("lastCheck", System.currentTimeMillis()).apply()
                    if (newer) {
                        show("发现新版本 v$version", "当前版本 v$current\n下载大小约 $mb MB\n安装时会中断正在运行的任务。", "下载更新") {
                            download(version, url, size, digest)
                        }
                    } else if (manual) message("已是最新版本")
                }
            } catch (_: Exception) {
                finish { if (manual) failed("无法获取最新版本，请检查网络或稍后重试。") }
            }
        }
    }

    private fun download(version: String, url: String, size: Long, digest: String) {
        button.isEnabled = false
        button.text = "正在下载 0%"
        worker.execute {
            val dir = File(activity.cacheDir, "updates")
            var temp: File? = null
            try {
                dir.mkdirs()
                dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86400000L }
                    ?.forEach { it.delete() }
                val file = File.createTempFile("update", ".apk", dir)
                temp = file
                val sha = MessageDigest.getInstance("SHA-256")
                read(url) { input ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(65536)
                        var total = 0L
                        var last = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= size && !worker.isShutdown)
                            sha.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                            val percent = total * 100 / size
                            if (percent != last) {
                                last = percent
                                activity.runOnUiThread { button.text = "正在下载 $percent%" }
                            }
                        }
                        require(total == size)
                    }
                }
                require(sha.digest().joinToString("", "sha256:") { "%02x".format(it) } == digest)
                val info = requireNotNull(pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES))
                require(info.packageName == pkg && info.versionName == version &&
                    info.longVersionCode > installed.longVersionCode)
                val signers = requireNotNull(installed.signingInfo).apkContentsSigners.toSet()
                if (signers.isEmpty() || signers != info.signingInfo?.apkContentsSigners?.toSet()) {
                    file.delete()
                    finish { message("签名不同，无法覆盖安装。请使用同一签名的安装包。") }
                    return@execute
                }
                finish { install(file) }
            } catch (_: Exception) {
                temp?.delete()
                finish { failed("下载失败或安装包校验未通过，已取消安装。") }
            }
        }
    }

    private fun install(file: File) {
        if (!pm.canRequestPackageInstalls()) {
            show("允许安装更新", "请允许此应用安装未知来源的应用，返回后继续安装。", "去设置") {
                pending = {
                    if (pm.canRequestPackageInstalls()) install(file)
                    else message("未授权，已取消安装")
                }
                runCatching {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$pkg")))
                }.onFailure { pending = null; message("请在系统设置中允许安装应用") }
            }
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(activity, "$pkg.updates", file)
            activity.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { message("无法打开系统安装程序") }
    }

    companion object {
        const val ACTION_CHECK_UPDATE = "com.jelly.fudai.CHECK_UPDATE"
        private const val repo = "MrJelly/douyin_fudai"
        private const val releases = "https://github.com/$repo/releases"

        data class Release(val version: String, val url: String, val size: Long, val digest: String)

        fun latestRelease(): Release {
            val data = read("https://api.github.com/repos/$repo/releases/latest") {
                JSONObject(it.bufferedReader().readText())
            }
            val tag = data.getString("tag_name")
            require(tag.matches(Regex("""v\d+\.\d+\.\d+""")))
            val version = tag.drop(1)
            val assets = data.getJSONArray("assets")
            val name = "douyin_fudai-$tag.apk"
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .single { it.getString("name") == name }
            val size = apk.getLong("size")
            val digest = apk.optString("digest")
            require(size in 1L..250_000_000L && digest.matches(Regex("sha256:[0-9a-f]{64}")))
            return Release(version, "$releases/download/$tag/$name", size, digest)
        }

        private fun <T> read(url: String, block: (InputStream) -> T): T {
            val conn = URL(url).openConnection() as HttpsURLConnection
            try {
                conn.connectTimeout = 10000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", "Fudai-Android")
                conn.useCaches = false
                require(conn.responseCode == 200)
                return conn.inputStream.use(block)
            } finally {
                conn.disconnect()
            }
        }

        fun isNewer(remote: String, local: String): Boolean {
            val a = remote.split('.').map(String::toInt)
            val b = local.substringBefore('-').split('.').map(String::toInt)
            require(a.size == 3 && b.size == 3)
            val index = a.indices.firstOrNull { a[it] != b[it] } ?: return false
            return a[index] > b[index]
        }
    }
}
