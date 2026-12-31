package xin.origo.money

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/** 上次同步到的个人账本，打开应用时先拿它显示。 */
internal data class LedgerSnapshot(
    val user: User, val books: List<Book>, val icons: Map<String, String>, val entries: List<Entry>, val syncedAt: String
)

/** 快照与文字互转，不碰系统接口，便于测试。owner 对不上或格式变了都当作没有。 */
internal object LedgerCodec {
    private const val VERSION = 1

    fun encode(owner: String, s: LedgerSnapshot): String = JSONObject()
        .put("v", VERSION).put("owner", owner).put("synced", s.syncedAt)
        .put("user", with(s.user) {
            JSONObject().put("id", id).put("username", username).put("name", name).put("owner", this.owner).put("setup", needsSetup)
                .put("origo", origo).put("handle", handle).put("avatar", avatarPath)
        })
        .put("books", JSONArray().also { a -> s.books.forEach { a.put(JSONArray().put(it.id).put(it.name).put(it.company)) } })
        .put("icons", JSONObject().also { o -> s.icons.forEach { (k, v) -> o.put(k, v) } })
        .put("entries", JSONArray().also { a ->
            s.entries.forEach { e ->
                with(e.fields) { a.put(JSONArray().put(e.id).put(e.version).put(e.source).put(time).put(kind.key).put(cents).put(merchant).put(category).put(note).put(e.device)) }
            }
        }).toString()

    fun decode(owner: String, text: String): LedgerSnapshot? = runCatching {
        val o = JSONObject(text)
        if (o.getInt("v") != VERSION || o.getString("owner") != owner) return null
        val u = o.getJSONObject("user"); val b = o.getJSONArray("books"); val i = o.getJSONObject("icons"); val e = o.getJSONArray("entries")
        LedgerSnapshot(
            User(u.getLong("id"), u.getString("username"), u.getString("name"), u.getBoolean("owner"), u.getBoolean("setup"), u.getBoolean("origo"), u.getString("handle"), u.getString("avatar")),
            List(b.length()) { n -> b.getJSONArray(n).let { Book(it.getLong(0), it.getString(1), it.getBoolean(2)) } },
            i.keys().asSequence().associateWith { i.getString(it) },
            List(e.length()) { n ->
                e.getJSONArray(n).let { Entry(it.getLong(0), it.getLong(1), it.getString(2), Fields(it.getString(3), Kind.of(it.getString(4)), it.getLong(5), it.getString(6), it.getString(7), it.getString(8)), it.getString(9)) }
            },
            o.getString("synced")
        ).takeIf { s -> s.books.any { it.id == Book.Personal.id } }
    }.getOrNull()
}

/**
 * 加密存一份个人账本。内容用随机密钥加密，密钥由系统密钥库保管。文件放在不参与备份和换机迁移的目录。
 * 每份都绑定服务器和登录凭证，换账号、换站、重新登录后旧的自动失效。
 */
internal class LedgerCache(context: Context) {
    private val app = context.applicationContext
    private val file by lazy { File(app.noBackupFilesDir, "ledger.bin") }
    private val keys = TokenStore(app, "ledger_key")

    private fun owner(server: String, token: String) =
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest("$server\n$token".toByteArray()), Base64.NO_WRAP)

    @Synchronized fun read(server: String, token: String): LedgerSnapshot? = runCatching {
        if (!file.exists()) return null
        val key = keys.read() ?: return null
        val bytes = file.readBytes()
        val cipher = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, spec(key), GCMParameterSpec(128, bytes, 0, IV)) }
        LedgerCodec.decode(owner(server, token), String(cipher.doFinal(bytes, IV, bytes.size - IV)))
    }.getOrNull()

    /** [current] 在锁内再查一次：退出登录会先清凭证再清文件，晚到的写入不能把账本写回来。加密放在锁外，不让退出登录等它。 */
    fun write(server: String, token: String, snapshot: LedgerSnapshot, current: () -> String?) {
        runCatching {
            val key = synchronized(this) {
                if (current() != token) return
                keys.read() ?: Base64.encodeToString(ByteArray(32).also(SecureRandom()::nextBytes), Base64.NO_WRAP).also { keys.write(it, requireStorage = true) }
            }
            val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, spec(key)) }
            val sealed = cipher.iv + cipher.doFinal(LedgerCodec.encode(owner(server, token), snapshot).toByteArray())
            synchronized(this) {
                if (current() != token) return
                // 先写临时文件再换名，中途被杀也不会留下半份。
                val next = File(file.path + ".tmp")
                next.writeBytes(sealed)
                if (!next.renameTo(file)) next.delete()
            }
        }
    }

    @Synchronized fun clear() {
        runCatching { file.delete(); File(file.path + ".tmp").delete() }
        runCatching { keys.write(null) }
    }

    private fun spec(key: String) = SecretKeySpec(Base64.decode(key, Base64.NO_WRAP), "AES")
    private companion object { const val MODE = "AES/GCM/NoPadding"; const val IV = 12 }
}
