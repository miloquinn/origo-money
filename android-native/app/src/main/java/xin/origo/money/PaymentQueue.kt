package xin.origo.money

import android.content.Context
import android.os.SystemClock
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 通过门禁的付款通知。只在内存里排队，识别完就丢。 */
internal class PayNotice(val source: String, val app: PaymentApp?, val label: String, val title: String, val body: String) {
    /** 原文明确写了已付款，识别失败时值得提醒用户。 */
    val saysPaid = NotificationGate.saysPaid("$title\n$body")

    /** 模型说已付款也要原文对得上：一笔支出，金额就是原文里唯一的付款金额。 */
    fun confirms(result: VisionCaptureResult): Boolean {
        val d = result.drafts.singleOrNull() ?: return false
        return d.kind == Kind.Expense.key && Money.parse(d.amount)?.let { NotificationGate.confirmsPaid("$title\n$body", it) } == true
    }
}

/**
 * 等待识别和入账的一笔。截图或通知原文只在内存里，锁屏后也继续处理。
 * [repeatable] 表示确实又付了一次款，和上一笔一模一样也要当成新的一笔。
 */
internal class PayItem(
    val label: String,
    val epoch: Long,
    val manual: Boolean = false,
    val repeatable: Boolean = false,
    val flowClass: String = "",
    val app: PaymentApp? = null,
    val jpeg: Deferred<ByteArray?>? = null,
    val notice: PayNotice? = null,
    val paidAt: LocalDateTime = Day.now(),
    val seenAt: Long = SystemClock.elapsedRealtime()
) {
    val source get() = notice?.source ?: "screen:${app?.id.orEmpty()}"
    /** 钱从哪个钱包出。在淘宝等应用里付款时不知道，留空。 */
    val wallet get() = (notice?.app ?: app)?.takeIf { it == PaymentApp.Wechat || it == PaymentApp.Alipay }
    /** 没记上时要不要告诉用户。拿不准是不是付款的通知不打扰。 */
    val loud get() = notice?.saysPaid ?: true
}

/** 用来判断两个来源说的是不是同一笔。 */
internal data class PayKey(val source: String, val kind: Kind, val cents: Long, val at: Long, val wallet: PaymentApp? = null) {
    /** 同一笔钱，截图可能认成转账，银行通知却写支出。 */
    private fun sameKind(other: PayKey) = kind == other.kind || setOf(kind, other.kind) == setOf(Kind.Expense, Kind.Transfer)

    fun near(other: PayKey, windowMs: Long = WINDOW_MS) = sameKind(other) && cents == other.cents &&
        (wallet == null || other.wallet == null || wallet == other.wallet) && kotlin.math.abs(at - other.at) <= windowMs

    companion object {
        const val WINDOW_MS = 90_000L
        /** 没再见过付款窗口，却又截到同额结果页，多半是重看刚才那页。 */
        const val REVISIT_MS = 30 * 60_000L

        fun of(item: PayItem, result: VisionCaptureResult): PayKey? {
            val d = result.drafts.singleOrNull() ?: return null
            val kind = if (d.kind == "receivable") Kind.Transfer else Kind.of(d.kind)
            return PayKey(item.source, kind, Money.parse(d.amount) ?: return null, item.seenAt, item.wallet)
        }
    }
}

/**
 * 同一笔付款会被截图、支付通知、银行通知各看到一次。每个来源对一笔只认一次：
 * 别的来源再看到就并进去，同一来源又看到则是新的一笔，连续两笔同额付款因此不会漏。
 */
internal class PaySightings {
    private class Seen(var key: PayKey, val sources: MutableSet<String>)

    private val seen = ArrayDeque<Seen>()

    /** 已由别的来源处理过就并进去并返回 true。 */
    fun merge(key: PayKey): Boolean {
        val hit = seen.firstOrNull { it.key.near(key) && key.source !in it.sources } ?: return false
        hit.sources += key.source
        // 银行先看到时不知道是哪个钱包，后来知道了就补上，免得再并进另一个钱包的付款。
        if (hit.key.wallet == null && key.wallet != null) hit.key = hit.key.copy(wallet = key.wallet)
        return true
    }

    /** 同一来源不久前处理过同额的一笔。 */
    fun revisited(key: PayKey) = seen.any { key.source in it.sources && it.key.near(key, PayKey.REVISIT_MS) }

    fun add(key: PayKey) {
        while (seen.size >= 40) seen.removeFirst()
        seen.addLast(Seen(key, mutableSetOf(key.source)))
    }

    /** 没记成，让别的来源还有机会记。 */
    fun remove(key: PayKey) { seen.removeAll { it.key.near(key, 0) && key.source in it.sources } }

    fun clear() = seen.clear()
}

/** 草稿转成要入账的内容，金额无效时返回 null。 */
internal fun draftFields(draft: ChatDraft, category: String): Fields? {
    val cents = Money.parse(draft.amount) ?: return null
    val receivable = draft.kind == "receivable"
    return Fields(
        time = Day.text(runCatching { Day.parse(draft.date.replace(' ', 'T')) }.getOrElse { Day.now() }),
        kind = if (receivable) Kind.Transfer else Kind.of(draft.kind),
        cents = cents,
        merchant = draft.merchant.trim(),
        category = category.ifBlank { "其他" },
        note = ((if (receivable) DUE_MARK else "") + draft.note.trim()).take(500)
    )
}

internal sealed interface SaveOutcome {
    data class Saved(val entryId: Long?) : SaveOutcome
    data class Duplicate(val fields: Fields, val existing: Entry, val confirmation: String) : SaveOutcome
    data class Failed(val message: String, val expired: Boolean = false) : SaveOutcome
}

/** 记入个人账本，自动记和卡片确认共用。断网时用同一个请求号重试，服务端据此保证只记一次。 */
internal suspend fun saveDraft(
    context: Context,
    draft: ChatDraft,
    category: String,
    epoch: Long,
    confirmation: String? = null,
    retries: Int = 0,
    findEntry: Boolean = false
): SaveOutcome {
    val fields = draftFields(draft, category) ?: return SaveOutcome.Failed("金额格式无效，请手动记")
    val (_, api) = withContext(Dispatchers.IO) { AutoBookkeeping.sessionApi(context) }
        ?: return SaveOutcome.Failed("请先登录记元", expired = true)
    var attempt = 0
    while (true) {
        // 等待重试时可能已经退出或换了账号，不能再提交。
        if (epoch != AutoBookkeeping.sessionEpoch) throw CancellationException("账号已切换")
        try {
            api.create(Book.Personal.id, fields, draft.requestId, confirmation)?.let {
                return SaveOutcome.Duplicate(fields, it.existing, it.confirmation)
            }
            break
        } catch (e: ApiError) {
            if (e.status != null || attempt >= retries) {
                return if (e.status == 401) SaveOutcome.Failed("登录已失效，请打开记元重新登录", expired = true)
                else SaveOutcome.Failed(e.message)
            }
            attempt++
            delay(2_000L * attempt)
        }
    }
    if (!findEntry) return SaveOutcome.Saved(null)
    val id = try {
        api.load(Book.Personal.id).firstOrNull {
            it.fields.time == fields.time && it.fields.cents == fields.cents &&
                it.fields.merchant == fields.merchant && it.fields.kind == fields.kind
        }?.id
    } catch (_: ApiError) { null }
    return SaveOutcome.Saved(id)
}
