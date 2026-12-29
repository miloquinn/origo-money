package xin.origo.money

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** token 是发出请求时用的凭证，用来分辨失效的是当前会话还是已经换掉的旧会话。 */
class ApiError(val status: Int?, override val message: String, val token: String? = null, val body: JSONObject? = null) : Exception(message)
/** 服务端认为可能重复的已有流水。confirmation 只对这次提交的内容有效。 */
class Duplicate(val existing: Entry, val confirmation: String)
/** 与已有手动或快捷指令流水金额相同、时间相近的一笔，默认不导入。 */
class Similar(val index: Int, val item: Fields, val previousTime: String, val previousMerchant: String, val previousSource: String, val previousDevice: String = "")
class ImportResult(val added: Int, val skipped: Int, val warnings: List<String>, val rows: List<Fields>,
    val similar: List<Similar>, val revision: Long?, val month: String?)

/** 每个后端各有一个随机安装编号，不来自硬件，互相之间无法关联。不参与备份。 */
class InstallIds(context: Context) {
    private val prefs = context.getSharedPreferences("install", Context.MODE_PRIVATE)
    @Synchronized fun of(root: String): String = prefs.getString(root, null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString(root, it).commit() }
}
const val INSTALL_HEADER = "X-Money-Install"

/** 会话凭证用系统密钥库加密后落盘，不参与备份。 */
class TokenStore(context: Context, name: String = "session") {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private var memory: String? = null

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    fun hasSavedValue() = prefs.contains("code")
    @Synchronized fun read(): String? {
        memory?.let { return it }
        val raw = prefs.getString("code", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(raw, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
            String(cipher.doFinal(bytes, 12, bytes.size - 12))
        }.getOrNull().also { memory = it }
    }
    /** 密钥库不可用时只保留在内存，绝不明文落盘。 */
    @Synchronized fun write(value: String?, requireStorage: Boolean = false) {
        memory = value
        val sealed = value?.let {
            runCatching {
                val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }
                Base64.encodeToString(cipher.iv + cipher.doFinal(it.toByteArray()), Base64.NO_WRAP)
            }.getOrNull()
        }
        if (requireStorage && value != null && sealed == null) {
            memory = null
            error("无法安全保存配置，请解锁后重试")
        }
        prefs.edit().apply { if (sealed == null) remove("code") else putString("code", sealed) }.apply()
    }
    private companion object { const val ALIAS = "money.session"; const val MODE = "AES/GCM/NoPadding" }
}

class Api(private val tokens: TokenStore,private val origin:String=BuildConfig.API,private val install:String?=null) {
    private suspend fun send(path: String, method: String = "GET", body: ByteArray? = null, type: String = "application/json", token: String? = tokens.read(), open: Boolean = false, book: Long? = null, wait: Int = 25_000): String {
        // 凭证在发起时就取定，切换账号后，排队中的旧请求不会带上新账号的凭证。
        if (!open && token == null) throw ApiError(401, "请先登录")
        return withContext(Dispatchers.IO) {
            val c = URL(origin + path).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.instanceFollowRedirects = false // 避免凭证被带到别处
                c.useCaches = false
                c.connectTimeout = 15_000; c.readTimeout = wait
                if (!open) c.setRequestProperty("Authorization", "Bearer $token")
                if (install != null) c.setRequestProperty(INSTALL_HEADER, install)
                if (book != null) c.setRequestProperty("X-Money-Book", book.toString())
                if (body != null) {
                    c.setRequestProperty("Content-Type", type)
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(body.size)
                    c.outputStream.use { it.write(body) }
                }
                val status = c.responseCode
                val text = (if (status in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    val o = runCatching { JSONObject(text) }.getOrNull()
                    val detail = listOf("detail", "message").firstNotNullOfOrNull { key -> (o?.opt(key) as? String)?.takeIf { it.isNotBlank() } }
                    throw ApiError(status, detail ?: "账本暂时没有响应，请稍后重试。", token, o)
                }
                text
            } catch (e: SocketTimeoutException) {
                throw ApiError(null, "请求超时，请稍后重试或切换更快模型。")
            } catch (e: UnknownHostException) {
                throw ApiError(null, "当前无网络连接，请检查网络后重试。")
            } catch (e: ConnectException) {
                throw ApiError(null, "无法连接账本，请检查网络后重试。")
            } catch (e: IOException) {
                throw ApiError(null, "网络连接已中断，请重试。")
            } finally { c.disconnect() }
        }
    }

    private inline fun <T> decode(block: () -> T): T =
        try { block() } catch (e: JSONException) { throw ApiError(null, "账本返回的内容无法识别，请稍后重试。") }
        catch (e: NoSuchElementException) { throw ApiError(null, "账本返回的内容无法识别，请稍后重试。") }

    private fun fields(o: JSONObject) = Fields(o.getString("time"), Kind.of(o.getString("kind")), o.getLong("cents"), o.getString("merchant"), o.getString("category"), o.optString("note"))
    /** 旧服务端没有设备名，留空表示未知。 */
    private fun device(o: JSONObject) = if (o.isNull("device")) "" else o.optString("device").trim()
    private fun entry(o: JSONObject) = Entry(o.getLong("id"), o.getLong("version"), o.getString("source"), fields(o), device(o))
    private fun json(f: Fields) = JSONObject().put("time", f.time).put("kind", f.kind.key).put("cents", f.cents)
        .put("merchant", f.merchant).put("category", f.category).put("note", f.note)

    /* 账号 */
    private suspend fun post(path: String, vararg body: Pair<String, String?>, open: Boolean = false): String {
        val o = JSONObject()
        for ((key, value) in body) if (value != null) o.put(key, value)
        return send(path, "POST", o.toString().toByteArray(), open = open)
    }
    private fun user(o: JSONObject) = User(o.getLong("id"), o.optString("username"), o.optString("display_name"), o.getString("role") == "owner", o.getBoolean("needs_setup"), o.optBoolean("origo"),
        o.optString("handle"), o.optString("avatar_path").takeIf { origin == BuildConfig.API && o.optBoolean("origo") }.orEmpty())
    private fun auth(text: String): Auth = decode { auth(JSONObject(text)) }
    private fun auth(o: JSONObject): Auth =
        Auth(o.getString("token"), user(o.getJSONObject("user")), if (o.isNull("recovery_code")) null else o.getString("recovery_code"))

    /* 元知账号 */
    /** 元知的凭据和会话只能发往官方服务器。 */
    private fun officialOnly() { if (origin != BuildConfig.API) throw ApiError(null, "请先切换到官方服务器。") }
    private suspend fun origo(path: String, vararg body: Pair<String, String?>): OrigoReply {
        officialOnly()
        val text = post(path, *body, DEVICE, open = true)
        return decode {
            val o = JSONObject(text)
            val step = if (o.optBoolean("mfa_required")) OrigoStep.Mfa else if (o.optBoolean("invite_required")) OrigoStep.Invite else null
            if (step == null) OrigoReply.Signed(auth(o))
            else OrigoReply.More(step, o.getString("challenge").ifEmpty { throw JSONException("challenge") })
        }
    }
    suspend fun origoLogin(email: String, password: String) = origo("/auth/email", "email" to email, "password" to password)
    suspend fun origoMfa(challenge: String, code: String) = origo("/auth/email/mfa", "challenge" to challenge, "code" to code)
    suspend fun origoInvite(challenge: String, invite: String) = origo("/auth/email/invite", "challenge" to challenge, "invite" to invite)
    /** 查询当前登录元知账号的元知 AI 剩余积分与可用模型列表。 */
    suspend fun origoAIStatus(): OrigoAIStatus {
        officialOnly()
        val text = send("/ai/origo/status", "GET", wait = 20_000)
        return decode {
            val o = JSONObject(text)
            val plansArr = o.optJSONArray("plans") ?: JSONArray()
            val plans = List(plansArr.length()) { i -> plansArr.optString(i) }.filter { it.isNotBlank() }
            val modelsArr = o.optJSONArray("models") ?: JSONArray()
            val models = (0 until modelsArr.length()).mapNotNull { i ->
                val item = modelsArr.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optNonNullString("id")
                if (id.isEmpty()) return@mapNotNull null
                OrigoAIModel(id = id, label = item.optNonNullString("label").ifBlank { id }, vision = item.optBoolean("vision", false))
            }
            OrigoAIStatus(
                availableUnits = o.optLong("available_units", 0L),
                unitsPerPoint = maxOf(1L, o.optLong("units_per_point", 1000L)),
                availablePoints = o.optDouble("available_points", 0.0),
                hasQuota = o.optBoolean("has_quota", false),
                plans = plans,
                models = models
            )
        }
    }

    /** 截屏纯视觉识图：直传压缩 JPEG 至官方元知 AI，绝不经过本地文字提取。 */
    suspend fun origoVision(jpegBase64: String, model: String = "auto", bookKind: String = "personal"): String {
        officialOnly()
        val body = JSONObject()
            .put("image", jpegBase64)
            .put("model", model.trim().ifEmpty { "auto" })
            .put("book_kind", bookKind)
        val text = send("/ai/origo/vision", "POST", body.toString().toByteArray(), wait = AI_WAIT)
        return decode { JSONObject(text).getString("content") }
    }

    /** 用已登录的记元会话调用元知 AI（支持纯文本与直传图片），不需要另外的凭证。 */
    suspend fun origoAssistant(body: JSONObject, book: Long): String {
        officialOnly()
        val text = send("/assistant/origo", "POST", body.toString().toByteArray(), book = book, wait = AI_WAIT)
        return decode { JSONObject(text).getString("content") }
    }

    suspend fun session(): User { val text = send("/session"); return decode { user(JSONObject(text).getJSONObject("user")) } }
    suspend fun assistant(body:JSONObject,book:Long) = send("/assistant","POST",body.toString().toByteArray(),book=book,wait=AI_WAIT)
    suspend fun login(username: String, password: String) = auth(post("/auth/login", "username" to username, "password" to password, DEVICE, open = true))
    suspend fun legacy(code: String) = auth(post("/auth/legacy", "code" to code, DEVICE, open = true))
    suspend fun register(username: String, password: String, invite: String, name: String?) =
        auth(post("/auth/register", "username" to username, "password" to password, "invite" to invite, "display_name" to name, DEVICE, open = true))
    suspend fun recover(username: String, code: String, password: String) =
        auth(post("/auth/recover", "username" to username, "recovery_code" to code, "password" to password, DEVICE, open = true))
    suspend fun setup(username: String, password: String, name: String?) =
        auth(post("/auth/setup", "username" to username, "password" to password, "display_name" to name, DEVICE))
    suspend fun changePassword(current: String, next: String) = auth(post("/auth/password", "password" to current, "new_password" to next, DEVICE))
    suspend fun logout(token: String) { send("/auth/logout", "POST", "{}".toByteArray(), token = token) }

    val mcpUrl get() = "$origin/agent/v1/mcp"

    suspend fun grants(bookId: Long): List<AgentGrant> {
        val text = send("/account/agents")
        return decode {
            val all = JSONArray(text)
            List(all.length()) { all.getJSONObject(it) }
                .filter { it.optBoolean("all_books", false) || it.getLong("book_id") == bookId }
                .map {
                    AgentGrant(
                        id = it.getLong("id"),
                        name = it.getString("name"),
                        month = it.getString("month"),
                        expires = it.getLong("expires_at"),
                        allBooks = it.optBoolean("all_books", false),
                        perms = GrantPermissions(
                            canCreate = it.optBoolean("can_create", false),
                            canCategorize = it.optBoolean("can_categorize", false),
                            canEdit = it.optBoolean("can_edit", false),
                            canDelete = it.optBoolean("can_delete", false),
                            canReadNotes = it.optBoolean("can_read_notes", false)
                        )
                    )
                }
        }
    }

    suspend fun issueGrant(bookId: Long, allBooks: Boolean, name: String, month: String, perms: GrantPermissions, hours: Int,
                           unified: Boolean, password: String, code: String): String {
        val session = tokens.read() ?: throw ApiError(401, "请先登录")
        val proof = if (unified) {
            officialOnly()
            val auth = JSONObject().put("password", password).put("code", code.trim())
            val reply = send("/account/reauth", "POST", auth.toString().toByteArray(), token = session)
            decode { JSONObject(reply).getString("proof") }
        } else password
        val targetBook = if (allBooks) 0L else bookId
        val effCategorize = perms.effectiveCategorize
        val body = JSONObject().put("password", proof).put("month", month).put("name", name.trim())
            .put("book_id", targetBook).put("all_books", allBooks).put("hours", hours)
            .put("can_create", perms.canCreate)
            .put("can_categorize", effCategorize)
            .put("can_edit", perms.canEdit)
            .put("can_delete", perms.canDelete)
            .put("can_read_notes", perms.canReadNotes)
        val reply = send("/account/agents", "POST", body.toString().toByteArray(), token = session)
        return decode {
            val issued = JSONObject(reply)
            if (issued.getLong("book_id") != targetBook ||
                issued.optBoolean("all_books", false) != allBooks ||
                issued.getString("month") != month ||
                issued.optBoolean("can_create", false) != perms.canCreate ||
                issued.optBoolean("can_edit", false) != perms.canEdit ||
                issued.optBoolean("can_categorize", false) != effCategorize ||
                issued.optBoolean("can_delete", false) != perms.canDelete ||
                issued.optBoolean("can_read_notes", false) != perms.canReadNotes ||
                issued.getString("token").isBlank()) {
                throw ApiError(null, "授权范围与请求不符，请关闭后核对并撤销异常授权。")
            }
            issued.getString("token")
        }
    }

    suspend fun revokeGrant(id: Long) { send("/account/agents/$id", "DELETE") }

    suspend fun account(): Account {
        val text = send("/account")
        return decode {
            val o = JSONObject(text); val s = o.getJSONArray("sessions"); val e = o.getJSONArray("events")
            Account(user(o.getJSONObject("user")),
                List(s.length()) { i -> s.getJSONObject(i).let { Device(it.getLong("id"), device(it), it.getLong("created_at"), it.getLong("expires_at"), it.getBoolean("current")) } },
                List(e.length()) { i -> e.getJSONObject(i).let { Activity(it.getString("action"), it.getLong("created_at"), it.optString("device")) } })
        }
    }
    suspend fun rename(name: String): User { val text = post("/account/profile", "display_name" to name); return decode { user(JSONObject(text).getJSONObject("user")) } }
    suspend fun renewRecovery(password: String): String { val text = post("/account/recovery", "password" to password); return decode { JSONObject(text).getString("recovery_code") } }
    suspend fun revoke(device: Device) { send("/account/sessions/${device.id}", "DELETE") }
    /** 返回服务端实际保存的名称。 */
    suspend fun renameDevice(target: Device, name: String): String {
        val text = post("/account/sessions/${target.id}/rename", "device" to name)
        return decode { JSONObject(text).getString("device") }
    }
    suspend fun revokeOthers() { post("/account/revoke-others") }

    /* 账本 */
    private fun book(o: JSONObject) = Book(o.getLong("id"), o.getString("name"), when (o.getString("kind")) {
        "personal" -> false
        "company" -> true
        else -> throw JSONException("kind")
    })
    suspend fun books(): List<Book> {
        val text = send("/books")
        return decode {
            val a = JSONArray(text)
            val list = List(a.length()) { i -> book(a.getJSONObject(i)) }
            if (list.none { it.id == Book.Personal.id }) throw JSONException("personal")
            list
        }
    }
    /** previous 是用户看到的原名，别处改过时服务端会以 409 拒绝。 */
    suspend fun renameBook(target: Book, name: String): Book {
        val text = post("/books/${target.id}/rename", "name" to name, "previous" to target.name)
        return decode { book(JSONObject(text)).also { if (it.id != target.id) throw JSONException("id") } }
    }
    suspend fun createBook(name: String): Book { val text = post("/books", "name" to name); return decode { book(JSONObject(text)) } }

    /** 自选的分类图标：分类名 → 图标键，按账本区分。 */
    private fun icons(text: String) = decode {
        val a = JSONArray(text)
        List(a.length()) { i -> a.getJSONObject(i).let { it.getString("name") to it.getString("icon") } }.toMap()
    }
    suspend fun categories(book: Long) = icons(send("/categories", book = book))
    /** icon 传空表示取消自选。 */
    suspend fun saveCategory(book: Long, name: String, icon: String) =
        icons(send("/categories", "PUT", JSONObject().put("name", name).put("icon", icon).toString().toByteArray(), book = book))

    /* 流水。账本必须由调用者明确给出，避免落到别的账本。 */

    suspend fun load(book: Long): List<Entry> {
        val text = send("/entries", book = book)
        return withContext(Dispatchers.Default) {
            decode {
                val a = JSONArray(text)
                List(a.length()) { i -> entry(a.getJSONObject(i)) }
            }
        }
    }
    /** 返回 null 表示已记入，否则是需要用户核对的已有流水。其他 409 照常抛出。 */
    suspend fun create(book: Long, f: Fields, requestId: String, confirmation: String? = null): Duplicate? {
        val body = json(f).put("request_id", requestId)
        if (confirmation != null) body.put("confirmed_duplicate", confirmation)
        try { send("/entries", "POST", body.toString().toByteArray(), book = book) }
        catch (e: ApiError) { return duplicate(e) ?: throw e }
        return null
    }
    private fun duplicate(e: ApiError): Duplicate? {
        val o = e.body?.takeIf { e.status == 409 } ?: return null
        val confirmation = (o.opt("confirmation") as? String)?.takeIf { it.isNotBlank() } ?: return null
        val existing = o.optJSONObject("duplicate") ?: return null
        return runCatching { Duplicate(entry(existing), confirmation) }.getOrNull()
    }
    suspend fun update(book: Long, e: Entry, f: Fields) { send("/entries/${e.id}", "PUT", json(f).put("version", e.version).toString().toByteArray(), book = book) }
    suspend fun delete(book: Long, e: Entry) { send("/entries/${e.id}?version=${e.version}", "DELETE", book = book) }

    suspend fun importFile(book: Long, name: String, data: ByteArray, commit: Boolean, revision: Long? = null, include: Set<Int> = emptySet()): ImportResult {
        val mark = "money-" + UUID.randomUUID()
        val safe = name.replace(Regex("[\"\\r\\n]"), "_")
        val extra = (listOfNotNull(revision?.let { "revision" to it.toString() }) + include.sorted().map { "include" to it.toString() })
            .joinToString("") { (key, value) -> "--$mark\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n" }
        val head = "$extra--$mark\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$safe\"\r\nContent-Type: application/octet-stream\r\n\r\n"
        val text = send("/import?commit=$commit", "POST", head.toByteArray() + data + "\r\n--$mark--\r\n".toByteArray(), "multipart/form-data; boundary=$mark", book = book)
        return decode {
            val o = JSONObject(text)
            val w = o.getJSONArray("warnings"); val r = o.getJSONArray("rows")
            val s = o.optJSONArray("similar") ?: JSONArray()
            ImportResult(o.getInt("added"), o.getInt("skipped"), List(w.length()) { w.getString(it) }, List(r.length()) { fields(r.getJSONObject(it)) },
                List(s.length()) { i ->
                    val x = s.getJSONObject(i); val p = x.getJSONObject("previous")
                    Similar(x.getInt("index"), fields(x.getJSONObject("item")), p.getString("time"), p.getString("merchant"), p.getString("source"), device(p))
                },
                if (o.isNull("revision")) null else o.getLong("revision"), if (o.isNull("month")) null else o.getString("month"))
        }
    }
    private companion object { val DEVICE = "device" to "安卓手机"; const val AI_WAIT = 125_000 }
}
