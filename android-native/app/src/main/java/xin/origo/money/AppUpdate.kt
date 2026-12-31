package xin.origo.money

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import ui.feice.mochi.basic.MochiProgressRing

/** 官网发布的最新安装包。[cert] 是签名证书摘要，自行编译的版本据此不会收到官方更新。 */
internal data class AppRelease(
    val code: Long, val name: String, val minSdk: Int, val size: Long,
    val sha256: String, val cert: String, val urls: List<String>, val notes: List<String>
) {
    val label get() = "$name ($code)"
    val sizeLabel get() = String.format(Locale.ROOT, "%.1f MB", size / 1_000_000.0)

    companion object {
        const val MAX_SIZE = 60_000_000L
        private val digest = Regex("[0-9a-f]{64}")

        /** 字段缺失、摘要不成形或下载地址不在 [roots] 之内，都视为无效。 */
        fun parse(text: String, roots: List<String>): AppRelease? = try {
            val o = JSONObject(text)
            fun list(key: String) = o.getJSONArray(key).let { a -> List(a.length()) { a.getString(it).trim() } }
            AppRelease(
                o.getLong("version_code"), o.getString("version_name").trim(), o.optInt("min_sdk"), o.getLong("size"),
                o.getString("sha256").lowercase(Locale.ROOT), o.getString("cert").lowercase(Locale.ROOT),
                list("urls").filter { url -> ".." !in url && roots.any(url::startsWith) },
                list("notes").filter { it.isNotEmpty() }.take(12)
            ).takeIf {
                it.code > 0 && it.name.isNotEmpty() && it.size in 1..MAX_SIZE &&
                    digest.matches(it.sha256) && digest.matches(it.cert) && it.urls.isNotEmpty()
            }
        } catch (_: JSONException) { null }
    }
}

internal object UpdatePolicy {
    const val DAY_MS = 24 * 3600_000L

    /** 每天自动查一次。系统时间被往回调过时也重新查。 */
    fun due(now: Long, last: Long) = now < last || now - last >= DAY_MS

    /** 边下载边核对，字节数或摘要对不上就失败。 */
    fun copy(input: InputStream, output: OutputStream, release: AppRelease, progress: (Float) -> Unit) {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > release.size) throw IOException("安装包大小不符")
            hash.update(buffer, 0, n)
            output.write(buffer, 0, n)
            progress(total.toFloat() / release.size)
        }
        if (total != release.size || hash.digest().hex() != release.sha256) throw IOException("安装包不完整")
    }
}

private fun ByteArray.hex() = joinToString("") { "%02x".format(Locale.ROOT, it) }

internal sealed interface UpdateStage {
    data object Ask : UpdateStage
    data class Loading(val part: Float) : UpdateStage
    /** 系统还不允许记元安装应用。 */
    data class Permission(val apk: File) : UpdateStage
    data class Ready(val apk: File) : UpdateStage
    data class Failed(val message: String) : UpdateStage
}

/** 检查、下载并校验新版，安装交给系统。只读公开文件，不带账号和设备信息。 */
class AppUpdater(private val app: Application, private val scope: CoroutineScope, private val toast: (String) -> Unit) {
    private val prefs = app.getSharedPreferences("updates", 0)
    private val folder = File(app.cacheDir, "updates")
    private val roots = BuildConfig.UPDATE_ROOTS.split(',')
    private var job: Job? = null
    private var triedAt = 0L

    /** 比当前更新的版本，没有就是 null。 */
    internal var release by mutableStateOf<AppRelease?>(null); private set
    internal var stage by mutableStateOf<UpdateStage>(UpdateStage.Ask); private set
    internal var asking by mutableStateOf(false); private set
    var checking by mutableStateOf(false); private set

    init {
        scope.launch(Dispatchers.IO) {
            // 装完的和没下完的都清掉。
            folder.listFiles()?.forEach { if ((it.nameWithoutExtension.toLongOrNull() ?: 0) <= BuildConfig.VERSION_CODE) it.delete() }
        }
    }

    /** 打开应用时调用，查不到就安静地等下次。每个版本只主动提示一次。 */
    fun autoCheck() {
        if (checking || asking || !UpdatePolicy.due(System.currentTimeMillis(), prefs.getLong("checked", 0))) return
        if (triedAt != 0L && SystemClock.elapsedRealtime() - triedAt < RETRY_MS) return
        check { found, _ -> if (found != null && found.code != prefs.getLong("skipped", 0)) ask() }
    }

    fun manualCheck() {
        // 每次都重新取，发布过的安装包可能已被替换。取不到时沿用已知的新版。
        if (checking) return
        check { found, failed -> if (found != null) ask() else toast(if (failed) "暂时查不到新版，请稍后再试" else "已经是最新版") }
    }

    private fun check(done: (found: AppRelease?, failed: Boolean) -> Unit) {
        checking = true
        triedAt = SystemClock.elapsedRealtime()
        scope.launch {
            try {
                val latest = withContext(Dispatchers.IO) { roots.firstNotNullOfOrNull(::latest) }
                if (latest != null) prefs.edit().putLong("checked", System.currentTimeMillis()).apply()
                val usable = latest?.takeIf {
                    it.code > BuildConfig.VERSION_CODE && it.minSdk <= Build.VERSION.SDK_INT && it.cert in installed().certs()
                }
                if (latest != null) release = usable
                done(release, latest == null)
            } finally { checking = false }
        }
    }

    /** 清单和安装包放在同一目录。GitHub 的地址带版本号，用它固定指向最新一版的写法。 */
    private fun latest(root: String): AppRelease? = try {
        val address = if (root.startsWith(GITHUB)) "${GITHUB}latest/download/latest.json" else root + "latest.json"
        open(address) { c ->
            val bytes = c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (out.size() <= MAX_MANIFEST) { val n = input.read(buffer); if (n < 0) break; out.write(buffer, 0, n) }
                out.toByteArray()
            }
            if (bytes.size > MAX_MANIFEST) null else AppRelease.parse(bytes.toString(Charsets.UTF_8), roots)
        }
    } catch (_: IOException) { null }

    private fun <T> open(address: String, use: (HttpURLConnection) -> T): T {
        val c = URL(address).openConnection() as HttpURLConnection
        try {
            c.useCaches = false
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", "origo-money")
            c.setRequestProperty("Accept-Encoding", "identity")
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return use(c)
        } finally { c.disconnect() }
    }

    private fun ask() { if (stage !is UpdateStage.Loading) stage = UpdateStage.Ask; asking = true }

    fun later() {
        job?.cancel()
        release?.let { prefs.edit().putLong("skipped", it.code).apply() }
        asking = false
    }

    fun cancel() { job?.cancel(); stage = UpdateStage.Ask }

    fun download() {
        val target = release ?: return
        job?.cancel()
        stage = UpdateStage.Loading(0f)
        job = scope.launch {
            val apk = withContext(Dispatchers.IO) { saved(target) ?: target.urls.firstNotNullOfOrNull { url -> ensureActive(); fetch(target, url, this) } }
            ensureActive()
            if (apk == null) stage = UpdateStage.Failed("没有下载成功，请检查网络后重试。") else install(apk)
        }
    }

    private fun file(target: AppRelease) = File(folder, "${target.code}.apk")

    /** 之前下载好、还没装的那份。核对过才能直接用。 */
    private fun saved(target: AppRelease): File? = try {
        file(target).takeIf { apk ->
            apk.isFile && apk.inputStream().use { UpdatePolicy.copy(it, java.io.ByteArrayOutputStream(), target) {}; true } && genuine(apk, target)
        }
    } catch (_: IOException) { null }

    private fun fetch(target: AppRelease, url: String, running: CoroutineScope): File? {
        val apk = file(target)
        // 存储空间不足时连临时文件也建不了。
        val part = try { folder.mkdirs(); File.createTempFile("get", ".part", folder) } catch (_: IOException) { return null }
        try {
            open(url) { c ->
                var shown = -1
                c.inputStream.use { input -> part.outputStream().use { output ->
                    UpdatePolicy.copy(input, output, target) { value ->
                        running.ensureActive()
                        val percent = (value * 100).toInt()
                        // 回主线程再改，取消之后到的进度不会把弹窗改回下载中。
                        if (percent != shown) { shown = percent; running.launch(Dispatchers.Main) { stage = UpdateStage.Loading(value) } }
                    }
                } }
            }
            if (!genuine(part, target)) throw IOException("安装包与当前应用不匹配")
            running.ensureActive()
            if (!part.renameTo(apk)) throw IOException("无法保存安装包")
            return apk
        } catch (_: IOException) { return null } finally { part.delete() }
    }

    /** 包名、版本和签名都要和当前应用对得上。系统安装时还会再核对一次签名。 */
    private fun genuine(file: File, target: AppRelease): Boolean {
        val info = app.packageManager.getPackageArchiveInfo(file.path, ARCHIVE_SIGNERS) ?: return false
        val certs = info.certs()
        return info.packageName == app.packageName && info.code() == target.code && certs.isNotEmpty() && certs == installed().certs()
    }

    private fun installed() = app.packageManager.getPackageInfo(app.packageName, SIGNERS)

    fun install(apk: File) {
        if (!apk.isFile) { stage = UpdateStage.Ask; return }
        if (!app.packageManager.canRequestPackageInstalls()) {
            // 有的系统改完这项权限会重启应用，回来后要能马上再提示。
            prefs.edit().remove("checked").apply()
            stage = UpdateStage.Permission(apk)
            return
        }
        stage = UpdateStage.Ready(apk)
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.chat.camera", apk)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            // 安装器可能还停在上次的「已安装」页，不清掉就看不到这次的确认。
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (runCatching { app.startActivity(intent) }.isFailure) stage = UpdateStage.Failed("没能打开系统安装界面，请重试。")
    }

    fun openPermission() {
        val action = Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
        val opened = runCatching { app.startActivity(Intent(action, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess ||
            runCatching { app.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!opened) toast("请在系统设置里允许记元安装应用")
    }

    /** 从系统设置允许后回来，接着安装。 */
    fun resume() {
        val waiting = stage as? UpdateStage.Permission ?: return
        if (asking && app.packageManager.canRequestPackageInstalls()) install(waiting.apk)
    }

    private companion object {
        const val GITHUB = "https://github.com/miloquinn/origo-money/releases/"
        const val RETRY_MS = 3600_000L
        const val MAX_MANIFEST = 64 * 1024
        @Suppress("DEPRECATION")
        val SIGNERS = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

        /** 安卓 9、10、13 只有带上旧标志才会读取安装包文件的证书。 */
        @Suppress("DEPRECATION")
        val ARCHIVE_SIGNERS = SIGNERS or PackageManager.GET_SIGNATURES

        @Suppress("DEPRECATION")
        fun PackageInfo.code() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

        @Suppress("DEPRECATION")
        fun PackageInfo.certs(): Set<String> =
            ((if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else null) ?: signatures).orEmpty()
                .mapTo(mutableSetOf()) { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }
    }
}

@Composable
internal fun UpdateDialog(updater: AppUpdater) {
    val release = updater.release ?: return
    val stage = updater.stage
    val c = MaterialTheme.colorScheme
    val (yes, act) = when (stage) {
        UpdateStage.Ask -> "更新" to updater::download
        is UpdateStage.Loading -> null to {}
        is UpdateStage.Permission -> "去允许" to updater::openPermission
        is UpdateStage.Ready -> "安装" to { updater.install(stage.apk) }
        is UpdateStage.Failed -> "重试" to updater::download
    }
    AlertDialog(
        // 下载时点到外面不会中断。
        { if (stage !is UpdateStage.Loading) updater.later() },
        { if (yes != null) ActionText(act) { Text(yes, fontWeight = FontWeight.SemiBold) } },
        dismissButton = {
            if (stage is UpdateStage.Loading) ActionText(updater::cancel) { Text("取消") }
            else ActionText(updater::later) { Text("以后再说") }
        },
        shape = CardShape, containerColor = c.surfaceContainerLow,
        title = { Text("有新版本") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("${release.label} · ${release.sizeLabel}", fontSize = 14.sp)
                when (stage) {
                    is UpdateStage.Loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MochiProgressRing(null, Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("正在下载 ${(stage.part * 100).toInt()}%", color = c.onSurface)
                    }
                    is UpdateStage.Permission -> Text("已经下载好。安卓要求先允许记元安装应用，打开开关后返回即可继续。", color = c.onSurface)
                    is UpdateStage.Ready -> Text("已经下载好，请在系统界面确认安装。账本不会受影响。", color = c.onSurface)
                    is UpdateStage.Failed -> Text(stage.message, color = c.error)
                    UpdateStage.Ask -> release.notes.forEach { Text(it, color = c.onSurface, lineHeight = 22.sp) }
                }
            }
        }
    )
}
