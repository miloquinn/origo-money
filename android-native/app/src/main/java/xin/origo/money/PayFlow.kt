package xin.origo.money

/** 付款流程关心的窗口种类，由类名判断，不含任何页面文字。 */
enum class PayWindow { Prepare, Kinda, Cashier, Chat, Other }

enum class PayStep {
    None,
    /** 打开填写页或单独的支付容器。 */
    Started,
    /** 填写页再次上报，流程和已存画面都保留。 */
    Resumed,
    /** 提交后的过渡窗口，此时金额完整可见，应截取画面。 */
    Capture,
    CashierOpened,
    /** 收银台关闭后闪回填写页。付款成功会马上回到聊天，停住不动才是取消。 */
    MaybeCancelled,
    Paid,
    /** 没进收银台就回到聊天。 */
    Abandoned
}

/**
 * 发红包、转账的窗口顺序判断。不碰系统接口，便于用真实窗口顺序做回归测试。
 *
 * 微信实际顺序：填写页 → 过渡窗口 → 填写页再次上报 → 收银台 → 填写页闪回 → 聊天页。
 */
class PayFlow {
    companion object {
        /** 要容得下慢慢输金额、写祝福语和输密码。画面是否过旧另有限制。 */
        const val TTL_MS = 180_000L
        /** 过渡窗口到收银台实测约 2 秒。隔得太久说明中途可能改过金额，旧画面不能用。 */
        const val SNAPSHOT_MAX_AGE_MS = 10_000L
        /** 同一次提交可能连续上报多个过渡窗口，这段时间内前一张画面仍有效。 */
        const val SAME_SUBMIT_MS = 1_500L
        /** 填写页再次上报后收银台实测 0.1 秒内打开。停留更久说明用户回到了填写页，可能改过金额。 */
        const val RESUMED_MAX_MS = 1_500L
    }

    var pkg = ""
        private set
    var cls = ""
        private set
    var cashier = false
        private set
    private var seenAt: Long? = null
    private var snapshotAt: Long? = null
    private var resumedAt: Long? = null

    val active get() = seenAt != null

    fun expired(now: Long) = seenAt?.let { now - it > TTL_MS } ?: false

    fun reset() {
        pkg = ""
        cls = ""
        cashier = false
        seenAt = null
        snapshotAt = null
        resumedAt = null
    }

    /** 确认取消后回到「刚打开填写页」的状态，可以改金额重新提交。 */
    fun restart(pkg: String, cls: String, now: Long) {
        reset()
        this.pkg = pkg
        this.cls = cls
        seenAt = now
    }

    /**
     * [dropSnapshot] 在旧画面不再可信时调用。[passwordShown] 只在需要时查询，因为要遍历窗口节点。
     */
    fun on(
        window: PayWindow,
        pkg: String,
        cls: String,
        now: Long,
        dropSnapshot: () -> Unit,
        passwordShown: () -> Boolean
    ): PayStep {
        val same = active && this.pkg == pkg
        return when (window) {
            PayWindow.Prepare -> when {
                same && cashier -> { seenAt = now; PayStep.MaybeCancelled }
                same && this.cls == cls -> { seenAt = now; resumedAt = now; PayStep.Resumed }
                else -> { dropSnapshot(); restart(pkg, cls, now); PayStep.Started }
            }
            PayWindow.Kinda -> when {
                !same -> { dropSnapshot(); restart(pkg, cls, now); PayStep.Started }
                // 钱包等页面也用这个容器，且会重复上报。单独打开时不算收银台，否则返回时会误截聊天。
                !cashier && this.cls == cls -> { seenAt = now; PayStep.Started }
                else -> openCashier(now, dropSnapshot)
            }
            PayWindow.Cashier -> {
                if (!same) { dropSnapshot(); restart(pkg, cls, now) }
                openCashier(now, dropSnapshot)
            }
            PayWindow.Chat -> when {
                !same -> PayStep.None
                cashier -> PayStep.Paid
                else -> { dropSnapshot(); reset(); PayStep.Abandoned }
            }
            PayWindow.Other -> when {
                !same || cashier -> PayStep.None
                passwordShown() -> openCashier(now, dropSnapshot)
                else -> {
                    if (snapshotAt?.let { now - it > SAME_SUBMIT_MS } == true) dropSnapshot()
                    seenAt = now
                    snapshotAt = now
                    resumedAt = null
                    PayStep.Capture
                }
            }
        }
    }

    private fun openCashier(now: Long, dropSnapshot: () -> Unit): PayStep {
        // 收银台会连续上报多次，只在第一次打开时检查画面是否过旧。
        val stale = snapshotAt?.let { now - it > SNAPSHOT_MAX_AGE_MS } == true ||
            resumedAt?.let { now - it > RESUMED_MAX_MS } == true
        if (!cashier && stale) {
            dropSnapshot()
            snapshotAt = null
        }
        cashier = true
        seenAt = now
        return PayStep.CashierOpened
    }
}
