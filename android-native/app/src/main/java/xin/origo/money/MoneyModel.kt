package xin.origo.money

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface Phase {
    data object Boot : Phase
    data class Failed(val message: String) : Phase
    data class Login(val hint: String?) : Phase
    data object Ready : Phase
}
enum class Page(val label: String) { Overview("总览"), Ledger("明细"), Chat("对话"), Import("导入"), Settings("设置") }
enum class LedgerScope(val label: String) { Month("当月"), Year("本年"), All("全部月份") }
data class Filter(val query: String = "", val scope: LedgerScope = LedgerScope.Month, val kind: Kind? = null, val category: String? = null, val day: String? = null, val pending: Boolean = false) {
    val active get() = query.isNotBlank() || scope != LedgerScope.Month || kind != null || category != null || day != null || pending

    /** 待核对以外的条件，待核对笔数按它统计。 */
    fun covers(entry: Entry, month: String): Boolean {
        val f = entry.fields
        val inScope = when (scope) { LedgerScope.Month -> f.month == month; LedgerScope.Year -> f.month.take(4) == month.take(4); LedgerScope.All -> true }
        return inScope && (day == null || f.day == day) && (kind == null || f.kind == kind) && (category == null || f.category == category) && entry.matches(query)
    }
    fun title(month: String) = when (scope) { LedgerScope.Month -> Day.monthName(month); LedgerScope.Year -> "${month.take(4)}年"; LedgerScope.All -> scope.label }
}
class Bill(val name: String, val data: ByteArray)
sealed interface ImportStage {
    data object Pick : ImportStage
    data object Reading : ImportStage
    data class Failed(val message: String) : ImportStage
    /** book 是核对时所在的账本，提交只发往这里。 */
    data class Preview(val result: ImportResult, val book: Long, val chosen: Set<Int> = emptySet(), val busy: Boolean = false, val error: String? = null) : ImportStage
    data class Done(val result: ImportResult, val month: String?) : ImportStage
}

/** 选择、新建或重命名账本的面板。放在 ViewModel 里，转屏不会丢掉进行中的操作。 */
class BookPicker {
    var loading by mutableStateOf(false)
    /** 正在新建、重命名或打开，期间不能关闭。 */
    var busy by mutableStateOf(false)
    var creating by mutableStateOf(false)
    /** 正在重命名的账本，带着当前列表里的原名。 */
    var renaming by mutableStateOf<Book?>(null)
    var name by mutableStateOf("")
    var tried by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    fun create() { creating = true; renaming = null; name = ""; tried = false; error = null }
    fun rename(target: Book) { creating = false; renaming = target; name = target.name; tried = false; error = null }
    fun back() { creating = false; renaming = null; name = ""; tried = false; error = null }
    val nameError get() = name.trim().let { if (it.isEmpty()) "请填写账本名称" else if (it.codePointCount(0, it.length) > 32) "最多 32 个字" else null }
}

class MoneyModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", 0)
    val standard=BuildConfig.API.removeSuffix("/api")
    var serverAddress by mutableStateOf(prefs.getString("server",null)?.let { runCatching { serverRoot(it) }.getOrNull() } ?: standard); private set
    private fun tokenStore(root:String)=TokenStore(app,if(root==standard)"session" else "session_"+android.util.Base64.encodeToString(root.toByteArray(),android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE))
    internal val installs = InstallIds(app)
    private var tokens = tokenStore(serverAddress)
    private val cache = LedgerCache(app)
    val updater = AppUpdater(app, viewModelScope) { toast = it }
    private var cacheJob: Job? = null
    var api=Api(tokens,serverAddress+"/api",installs.of(serverAddress)); private set
    val official get()=serverAddress==standard
    /** 仅调试版可由启动参数打开，仍只连本地模拟服务。 */
    var qaOrigo by mutableStateOf(false)
    /** 官方服务器直接用元知邮箱登录。调试版默认沿用本地账号。 */
    val origoLogin get()=official && (!BuildConfig.DEBUG || qaOrigo)
    /** 当前会话就是元知账号。自建服务器的同名字段不算。 */
    val origoUser get()=official && user?.origo==true
    fun selectServer(address:String) {
        check(phase is Phase.Login && tokens.read()==null){"请先退出账号"}
        val root=if(address.isEmpty())standard else serverRoot(address)
        if(root==serverAddress)return
        check(!entrance.busy && !origoEntrance.busy){"请等待登录结束"}
        entrance=AccountForm(AccountTask.Login);origoEntrance=OrigoForm()
        tokens.write(null)
        check(prefs.edit().putString("server",root).commit()){"无法保存地址"}
        session++; pendingBill=null; pendingScreenshot=null
        AISettingsStore.recordActiveAccount(app, null, null, false)
        AutoBookkeeping.onSessionChanged(app)
        serverAddress=root;tokens=tokenStore(root);tokens.write(null);api=Api(tokens,root+"/api",installs.of(root));phase=Phase.Login("")
    }

    var phase by mutableStateOf<Phase>(Phase.Boot); private set
    var entries by mutableStateOf<List<Entry>>(emptyList()); private set
    /** 当前账本，entries 始终只属于它。只在内存里，不保存。 */
    var book by mutableStateOf(Book.Personal); private set
    var books by mutableStateOf(listOf(Book.Personal)); private set
    /** 当前账本里自选的分类图标：分类名 → 图标键。 */
    var icons by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var picker by mutableStateOf<BookPicker?>(null); private set
    var syncedAt by mutableStateOf(""); private set
    private var syncedOn = ""
    var syncing by mutableStateOf(false); private set
    var stale by mutableStateOf<String?>(null); private set
    var month by mutableStateOf(Day.thisMonth)
    var page by mutableStateOf(Page.Overview)
    var filter by mutableStateOf(Filter())
    var chatSession by mutableStateOf(ChatSession()); private set
    private fun discardChat(){
        chatSession.clear();chatSession.dropPhoto();chatSession.settings=null
        chatSession=ChatSession()
    }
    var quickCapture by mutableStateOf<QuickCaptureSession?>(null)
    var aiSettingsVersion by mutableIntStateOf(0)
    private var loadingScreenshot = false
    var editor by mutableStateOf<Editor?>(null)
    var toast by mutableStateOf<String?>(null)
    var appearance by mutableIntStateOf(prefs.getInt("appearance", 0)); private set
    var importing by mutableStateOf<ImportStage>(ImportStage.Pick); private set
    var bill by mutableStateOf<Bill?>(null); private set

    var user by mutableStateOf<User?>(null); private set
    var account by mutableStateOf<Account?>(null); private set
    var accountError by mutableStateOf<String?>(null); private set
    var revoking by mutableStateOf(false); private set
    /** 正在重命名的登录设备。 */
    var naming by mutableStateOf<DeviceNaming?>(null)
    /** 登录页的表单。 */
    var entrance by mutableStateOf(AccountForm(AccountTask.Login)); private set
    /** 官方服务器登录页的表单。 */
    var origoEntrance by mutableStateOf(OrigoForm()); private set
    /** 进入账本后打开的账号表单。 */
    var form by mutableStateOf<AccountForm?>(null)
    /** 只展示一次的恢复码。 */
    var recoveryCode by mutableStateOf<String?>(null)

    private var accountJob = 0
    private var pendingBill: Uri? = null
    private var pendingScreenshot: Uri? = null
    private var pendingAutoDraftOpen = false
    private var newest: Deferred<Boolean>? = null
    private var generation = 0
    var session = 0; private set
    private var lastTry = 0L
    private var seenMonth = Day.thisMonth
    private var importJob = 0
    private var booksJob = 0
    private var namesJob = 0
    private var iconsJob = 0

    val lastMonth get() = maxOf(Day.thisMonth, entries.maxOfOrNull { it.fields.month } ?: "")

    init {
        registerAutoBookkeepingHooks()
        boot()
    }
    private fun registerAutoBookkeepingHooks() {
        AutoBookkeeping.onEntrySaved = {
            if (phase == Phase.Ready && book.id == Book.Personal.id) viewModelScope.launch { refresh() }
        }
        AutoBookkeeping.merchantCategoryLookup = { merchant, kind ->
            if (phase == Phase.Ready && book.id == Book.Personal.id) {
                entries.newestFirst().firstOrNull { it.fields.merchant == merchant && it.fields.kind == kind }?.fields?.category
            } else null
        }
        AutoBookkeeping.categoryIconsProvider = {
            if (phase == Phase.Ready && book.id == Book.Personal.id) icons else emptyMap()
        }
    }
    override fun onCleared() {
        AutoBookkeeping.onEntrySaved = null
        AutoBookkeeping.merchantCategoryLookup = null
        AutoBookkeeping.categoryIconsProvider = null
        super.onCleared()
    }
    fun boot() {
        phase = Phase.Boot
        val ticket = session
        viewModelScope.launch {
            val token = withContext(Dispatchers.IO) { tokens.read() ?: run { cache.clear(); null } }
            if (ticket != session) return@launch
            if (token == null) { AutoBookkeeping.markSessionPresent(false); phase = Phase.Login(if (pendingScreenshot != null) "请登录后重新分享截图" else null); pendingScreenshot = null; return@launch }
            AutoBookkeeping.markSessionPresent(true)
            val saved = withContext(Dispatchers.IO) { cache.read(serverAddress, token) }
            if (ticket != session) return@launch
            if (saved != null) {
                // 先显示上次的内容，联网核对放到后台。登录失效时照常清空并回到登录页。
                user = saved.user; icons = saved.icons; acceptBooks(saved.books)
                accept(saved.entries, saved.syncedAt)
                launch { refresh() }
            }
            val before = user
            try {
                val found = api.session()
                if (ticket != session) return@launch
                // 等待期间改过资料就以改后的为准。
                if (user == before) user = found
                AISettingsStore.recordActiveAccount(app, serverAddress, found.id, official && found.origo)
            } catch (e: ApiError) {
                // 已有内容时，连不上的提示由流水刷新给出，这里只处理登录失效。
                if (ticket == session) if (saved != null) expired(e) else fail(e)
                return@launch
            }
            if (saved == null) refresh() else keep()
        }
    }
    /** 把刚同步到的个人账本加密存到本机。连续几次更新合成一次写入。 */
    private fun keep() {
        cacheJob?.cancel()
        val ticket = session; val store = tokens; val server = serverAddress
        cacheJob = viewModelScope.launch {
            delay(600)
            val owner = user ?: return@launch
            if (ticket != session || phase != Phase.Ready || book.id != Book.Personal.id || stale != null || syncedAt.isEmpty()) return@launch
            val snapshot = LedgerSnapshot(owner, books, icons, entries, syncedOn)
            withContext(Dispatchers.IO) { store.read()?.let { cache.write(server, it, snapshot, store::read) } }
        }
    }
    fun chooseAppearance(value: Int) { appearance = value; prefs.edit().putInt("appearance", value).apply() }

    /** 只有最新一次请求的结果会生效，较早的调用者等它的结果。 */
    suspend fun refresh(): Boolean {
        val mine = ++generation; val target = book.id
        lastTry = SystemClock.elapsedRealtime()
        syncing = true
        val names = syncBooks(); syncIcons()
        val job = viewModelScope.async {
            try {
                val list = api.load(target)
                // 首次进入稍等真实账本名，避免先闪出默认名。读不到也不拦着看流水。
                if (phase != Phase.Ready) withTimeoutOrNull(3000) { names.join() }
                if (mine != generation) return@async newest?.await() ?: false
                syncing = false; accept(list); keep(); true
            } catch (e: ApiError) {
                if (mine != generation) return@async newest?.await() ?: false
                syncing = false; fail(e); false
            }
        }
        newest = job
        return job.await()
    }
    fun manualRefresh() {
        val ticket = session
        viewModelScope.launch {
            val before = user
            if (!refresh() || ticket != session) return@launch
            if (origoUser) {
                try {
                    val updated = api.session()
                    if (ticket == session && before == user && before?.id == updated.id) user = updated
                } catch (e: ApiError) {
                    if (ticket == session) fail(e)
                    return@launch
                }
            }
            if (ticket == session) toast = "已是最新"
        }
    }
    /** 回到前台时静默刷新。 */
    fun wake() {
        updater.resume()
        if (phase == Phase.Ready) updater.autoCheck()
        if (phase == Phase.Ready && SystemClock.elapsedRealtime() - lastTry > 3000) viewModelScope.launch { refresh() }
    }

    /** [at] 是内容的同步时间，本机存的那份沿用当时的。 */
    private fun accept(list: List<Entry>, at: String = Day.text(Day.now())) {
        val current = Day.thisMonth
        if (month == seenMonth) month = current
        seenMonth = current
        syncedOn = at
        syncedAt = syncedLabel(at)
        stale = null
        entries = list
        if (phase != Phase.Ready) {
            phase = Phase.Ready
            pendingBill?.let { pendingBill = null; openBill(it) }
            pendingScreenshot?.let { pendingScreenshot = null; openScreenshot(it) }
            if (pendingAutoDraftOpen) {
                pendingAutoDraftOpen = false
                consumeAutoDraft()
            }
        }
        editor?.sync()
    }
    private fun fail(e: ApiError) {
        if (expired(e)) return
        if (phase == Phase.Ready) stale = "没有刷新成功，正在显示 $syncedAt 的内容。" else { pendingScreenshot = null; phase = Phase.Failed(e.message) }
    }
    /** 当前会话失效就清空并回到登录页。改密前发出的旧请求也会得到 401，那不算。 */
    fun expired(e: ApiError): Boolean {
        if (e.status != 401 || phase is Phase.Login || e.token != tokens.read()) return false
        wipe()
        phase = Phase.Login("登录已失效，请重新登录。没保存的内容已清除。")
        return true
    }
    fun logout() {
        val old = tokens.read()
        val target = api
        wipe()
        phase = Phase.Login("已退出登录。")
        val ticket = session
        if (old != null) viewModelScope.launch {
            try { target.logout(old) } catch (e: ApiError) {
                if (e.status != 401 && ticket == session) phase = Phase.Login("本机已退出，但没有连上账本。可在其他设备上撤销这次登录。")
            }
        }
    }
    /** 账号之间不共用任何状态。递增的序号让仍在途中的旧响应全部作废。 */
    private fun wipe() {
        discardChat()
        quickCapture?.cancel()
        quickCapture = null
        loadingScreenshot = false
        AISettingsStore.recordActiveAccount(app, null, null, false)
        AutoBookkeeping.onSessionChanged(app)
        session++; generation++; accountJob++; booksJob++; iconsJob++; icons = emptyMap()
        newest = null; syncing = false
        book = Book.Personal; books = listOf(Book.Personal); picker = null
        // 顺序不能换：先清凭证，还在写的那份会因此作废，再删文件。
        tokens.write(null)
        cacheJob?.cancel(); cache.clear()
        user = null; account = null; accountError = null; revoking = false; naming = null; recoveryCode = null
        entrance = AccountForm(AccountTask.Login); origoEntrance = OrigoForm(); form = null
        editor = null; entries = emptyList(); stale = null; syncedAt = ""; syncedOn = ""; filter = Filter(); toast = null
        page = Page.Overview; month = Day.thisMonth; seenMonth = month
        pendingBill = null
        pendingScreenshot = null
        pendingAutoDraftOpen = false
        resetImport()
    }

    /* 账号 */
    fun enterBy(task: AccountTask) {
        if (entrance.busy) return
        // 用户名在登录、注册、找回之间沿用，密码不沿用。
        entrance = AccountForm(task).also { it.username = entrance.username }
    }
    /** 回到填写邮箱那一步，途中的请求随旧表单一起作废。 */
    fun restartOrigo() { origoEntrance = OrigoForm(origoEntrance.email) }
    fun submitOrigo(f: OrigoForm) {
        f.tried = true
        if (f !== origoEntrance || f.busy || !f.valid || !origoLogin || phase !is Phase.Login) return
        f.busy = true; f.error = null
        val ticket = session; val target = api
        val step = f.step; val challenge = f.challenge
        val email = f.email.trim(); val password = f.password; val code = f.code.trim()
        viewModelScope.launch {
            try {
                val reply = when (step) {
                    OrigoStep.Email -> target.origoLogin(email, password)
                    OrigoStep.Mfa -> target.origoMfa(challenge, code)
                    OrigoStep.Invite -> target.origoInvite(challenge, code)
                }
                if (ticket != session || f !== origoEntrance) {
                    // 已经取消，把服务端刚建立的登录也撤掉。
                    if (reply is OrigoReply.Signed) target.logout(reply.auth.token)
                    return@launch
                }
                f.busy = false
                when (reply) { is OrigoReply.Signed -> adopt(reply.auth); is OrigoReply.More -> f.advance(reply) }
            } catch (e: ApiError) {
                if (ticket == session && f === origoEntrance) {
                    f.busy = false
                    if (step == OrigoStep.Email) f.error = e.message else {
                        // 二步验证和邀请码的 challenge 只能提交一次。
                        restartOrigo()
                        origoEntrance.error = e.message + " 请重新登录。"
                    }
                }
            }
        }
    }
    fun open(task: AccountTask) { form = AccountForm(task, if (task == AccountTask.Profile) user?.name.orEmpty() else "") }

    /** 在 ViewModel 里执行，转屏不会丢掉只返回一次的恢复码。 */
    fun submit(f: AccountForm) {
        f.tried = true
        if (f.busy || !f.valid) return
        f.busy = true; f.error = null
        val ticket = session
        val username = f.username.trim(); val code = f.code.trim(); val name = f.name.trim().ifEmpty { null }
        viewModelScope.launch {
            try {
                when (f.task) {
                    AccountTask.Login -> api.login(username, f.password).let { if (ticket == session) adopt(it) }
                    AccountTask.Legacy -> api.legacy(code).let { if (ticket == session) adopt(it) }
                    AccountTask.Register -> api.register(username, f.newPassword, code, name).let { if (ticket == session) adopt(it) }
                    AccountTask.Recover -> api.recover(username, code, f.newPassword).let { if (ticket == session) adopt(it) }
                    AccountTask.Setup -> api.setup(username, f.newPassword, name).let { if (ticket == session) { adopt(it); toast = "登录账号已设置" } }
                    AccountTask.Password -> api.changePassword(f.password, f.newPassword).let { if (ticket == session) { adopt(it); toast = "密码已修改，其他设备已退出" } }
                    AccountTask.Profile -> api.rename(name!!).let { if (ticket == session) { user = it; toast = "已保存" } }
                    AccountTask.Recovery -> api.renewRecovery(f.password).let { if (ticket == session) recoveryCode = it }
                }
                if (form === f) form = null
                if (phase == Phase.Ready) loadAccount()
            } catch (e: ApiError) {
                f.busy = false
                if (ticket != session || expired(e)) return@launch
                // 响应丢失时操作可能已经生效，原来的码或密码也随之作废。
                f.error = if (e.status == null && f.task.asksNewPassword) "${e.message}刚才的操作可能已经生效，可先用新密码登录试试。" else e.message
            }
        }
    }
    /** 换上新会话。换了人就先清空，同一个人改密或开通则留在原处。 */
    internal fun adopt(auth: Auth) {
        if (user?.id != auth.user.id) {
            // 登录前分享进来的账单属于正在登录的人。
            val shared = pendingBill
            wipe(); pendingBill = shared
            phase = Phase.Boot
        }
        tokens.write(auth.token)
        AutoBookkeeping.markSessionPresent(true)
        user = auth.user; recoveryCode = auth.recoveryCode
        AISettingsStore.recordActiveAccount(app, serverAddress, auth.user.id, official && auth.user.origo)
        registerAutoBookkeepingHooks()
        viewModelScope.launch { refresh() }
    }
    fun loadAccount() {
        if (user?.needsSetup != false) return
        val mine = ++accountJob
        viewModelScope.launch {
            try {
                val found = api.account()
                if (mine == accountJob) { account = found; user = found.user; accountError = null }
            } catch (e: ApiError) { if (mine == accountJob && !expired(e)) accountError = e.message }
        }
    }
    /** 不指定设备就撤销其他全部。 */
    fun revoke(device: Device?) {
        if (revoking) return
        revoking = true
        val ticket = session
        viewModelScope.launch {
            val failure = try { if (device == null) api.revokeOthers() else api.revoke(device); null } catch (e: ApiError) { e }
            if (ticket != session || (failure != null && expired(failure))) return@launch
            revoking = false
            toast = failure?.message ?: "已撤销"
            loadAccount()
        }
    }
    fun renameDevice(n: DeviceNaming) {
        n.tried = true
        if (n.busy || n.nameError != null) return
        val name = n.name.trim()
        if (name == n.target.name) { naming = null; return }
        n.busy = true; n.error = null
        val ticket = session
        viewModelScope.launch {
            val saved = try { api.renameDevice(n.target, name) } catch (e: ApiError) {
                if (ticket != session || expired(e)) return@launch
                n.busy = false
                n.error = if (e.status == 405 || e.message == "Not Found") "当前服务器版本较旧，还不能重命名设备。" else e.message
                // 名称可能已经改好，或这台设备已经退出，读回最新列表。
                if (e.status == null || e.status == 404) loadAccount()
                return@launch
            }
            if (ticket != session) return@launch
            account = account?.let { a -> Account(a.user, a.devices.map { if (it.id == n.target.id) Device(it.id, saved, it.createdAt, it.expiresAt, it.current) else it }, a.activity) }
            if (naming === n) naming = null
            toast = "已保存"
            loadAccount()
            // 流水里的设备名也可能随之改变。
            refresh()
        }
    }

    /* 账本 */

    /** 编辑、核对账单和提交期间不换账本，返回原因。 */
    private val bookLock: String? get() = when {
        editor != null -> "请先保存或关闭正在填写的流水，再换账本。"
        importing is ImportStage.Reading || importing is ImportStage.Preview -> "导入还没有完成，请先完成或取消，再换账本。"
        page != Page.Overview -> "请回到总览再换账本。"
        else -> null
    }
    fun chooseBook() {
        if (phase != Phase.Ready || picker != null) return
        bookLock?.let { toast = it; return }
        BookPicker().let { picker = it; loadBooks(it) }
    }
    fun closePicker() { if (picker?.busy != true) picker = null }
    /** 只更新名称和列表，不换账本，月份、筛选和草稿都不动。 */
    private fun acceptBooks(list: List<Book>) {
        books = list
        list.firstOrNull { it.id == book.id }?.let { book = it }
        picker?.let { p -> p.renaming?.let { old -> p.renaming = list.firstOrNull { it.id == old.id } } }
    }
    /** 随流水静默刷新账本名。面板读取、新建或改名之后，较早的结果作废。失败时沿用已有名称。 */
    private fun syncBooks(): Job {
        val mine = ++namesJob; val since = booksJob; val ticket = session
        return viewModelScope.launch {
            val list = try { api.books() } catch (e: ApiError) { return@launch }
            if (ticket == session && mine == namesJob && since == booksJob) { acceptBooks(list); keep() }
        }
    }
    /** 随流水静默刷新图标，失败时沿用已有的。 */
    private fun syncIcons() {
        val mine = ++iconsJob; val target = book.id
        viewModelScope.launch {
            val fresh = try { api.categories(target) } catch (e: ApiError) { return@launch }
            if (mine == iconsJob && target == book.id) { icons = fresh; keep() }
        }
    }
    /** 新建分类或换图标，icon 为空表示取消自选。返回出错说明，成功为 null；会话已变时也返回 null。 */
    suspend fun saveCategory(target: Book, name: String, icon: String): ApiError? = viewModelScope.async {
        // 在这里跑完，转屏或收起面板都不丢结果。
        val ticket = session
        try {
            val fresh = api.saveCategory(target.id, name, icon)
            // 更早发出的读取结果作废。
            if (ticket == session && target.id == book.id) { iconsJob++; icons = fresh; keep() }
            null
        } catch (e: ApiError) { if (ticket != session || expired(e)) null else e }
    }.await()
    private fun loadBooks(p: BookPicker, notice: String? = null) {
        val mine = ++booksJob
        p.loading = true; p.error = notice
        viewModelScope.launch {
            try {
                val list = api.books()
                if (mine != booksJob) return@launch
                acceptBooks(list)
            } catch (e: ApiError) {
                if (mine != booksJob || expired(e)) return@launch
                p.error = "${notice.orEmpty()}账本列表没有读出来，请关闭后重试。${e.message}"
            }
            p.loading = false
        }
    }
    fun createBook(p: BookPicker) {
        p.tried = true
        if (p.busy || p.nameError != null) return
        p.busy = true; p.error = null
        val ticket = session
        viewModelScope.launch {
            val made = try { api.createBook(p.name.trim()) } catch (e: ApiError) {
                if (ticket != session || expired(e)) return@launch
                p.busy = false
                if ((e.status ?: 0) in 400..499) p.error = e.message
                else if (picker === p) {
                    // 没收到结果时服务端可能已经建好，先核对列表，避免重复新建。
                    p.creating = false
                    loadBooks(p, "没有收到新建结果，账本可能已经建好，请先核对列表。")
                }
                return@launch
            }
            if (ticket != session) return@launch
            // 比新建更早发出的列表里没有它，作废。
            booksJob++; p.loading = false
            books = books.filter { it.id != made.id } + made
            p.creating = false; p.name = ""; p.tried = false
            enter(p, made)
        }
    }
    fun renameBook(p: BookPicker) {
        val target = p.renaming ?: return
        p.tried = true
        if (p.busy || p.loading || p.nameError != null) return
        val name = p.name.trim()
        if (name == target.name) { p.back(); return }
        p.busy = true; p.error = null
        val ticket = session
        viewModelScope.launch {
            val made = try { api.renameBook(target, name) } catch (e: ApiError) {
                if (ticket != session || expired(e)) return@launch
                p.busy = false
                when (e.status) {
                    // 重名或别处已改过，读回最新名称再让用户决定。
                    409 -> loadBooks(p, e.message)
                    in 400..499 -> p.error = e.message
                    else -> loadBooks(p, "没有收到结果，名称可能已经改好，请先核对当前名称。")
                }
                return@launch
            }
            if (ticket != session) return@launch
            // 比改名更早发出的列表还是旧名，作废。
            booksJob++; p.loading = false
            acceptBooks(books.map { if (it.id == made.id) made else it })
            p.busy = false; p.back()
        }
    }
    fun openBook(p: BookPicker, target: Book) {
        if (p.busy) return
        if (target.id == book.id) { picker = null; return }
        p.busy = true; p.error = null
        viewModelScope.launch { enter(p, target) }
    }
    /** 先取到目标账本的流水，再一起换上账本和内容。失败时原账本原样保留。 */
    private suspend fun enter(p: BookPicker, target: Book) {
        val ticket = session
        val list = try { api.load(target.id) } catch (e: ApiError) {
            if (ticket != session || expired(e)) return
            p.busy = false
            p.error = "没有打开“${target.name}”，仍在“${book.name}”。${e.message}"
            return
        }
        // 面板已被别的操作关掉，例如从其他应用分享账单进来，就不再切换。
        if (ticket != session || picker !== p) return
        bookLock?.let { p.busy = false; p.error = it; return }
        // 旧账本还没回来的刷新全部作废，等它的调用者直接得到已完成。
        generation++; newest = CompletableDeferred(true); syncing = false
        lastTry = SystemClock.elapsedRealtime()
        discardChat()
        book = target; filter = Filter(); month = Day.thisMonth; seenMonth = month
        resetImport()
        picker = null
        icons = emptyMap(); syncIcons()
        accept(list)
        toast = "已切换到${target.name}"
    }

    fun compose() { editor = Editor(this, null) }
    fun edit(entry: Entry) { editor = Editor(this, entry) }
    fun show(value: String) { month = value; filter = filter.copy(day = null) }
    fun openLedger(next: Filter) { filter = next; page = Page.Ledger }

    fun consumeAutoDraft() {
        if (phase == Phase.Boot) {
            pendingAutoDraftOpen = true
            return
        }
        if (phase != Phase.Ready) return
        if (!AutoBookkeeping.hasFreshDraft()) return
        if (editor != null || picker != null || form != null || page == Page.Import) {
            toast = "请先处理当前内容，再编辑识别结果"
            return
        }
        val draft = AutoBookkeeping.consumeDraft() ?: return
        val existingId = draft.existingEntryId
        if (existingId != null) {
            if (book.id != Book.Personal.id) {
                toast = "这笔已自动记入个人账本，请切换到个人账本查看修改"
                return
            }
            val existing = entries.firstOrNull { it.id == existingId }
            if (existing != null) {
                editor = Editor(this, existing)
                return
            }
            val ticket = session
            viewModelScope.launch {
                refresh()
                if (ticket != session || book.id != Book.Personal.id || editor != null) return@launch
                val refreshed = entries.firstOrNull { it.id == existingId }
                if (refreshed != null) editor = Editor(this@MoneyModel, refreshed)
                else toast = "已自动记入个人账本，请在明细中查看修改"
            }
            return
        }
        editor = Editor(this, null).apply {
            kind = draft.kind
            amount = if (draft.cents > 0) Money.input(draft.cents) else ""
            merchant = draft.merchant
            category = draft.category
            note = draft.note
            requestId = draft.requestId
            time = runCatching { Day.parse(draft.time) }.getOrElse { Day.now() }
        }
        if (book.id != Book.Personal.id) toast = "当前为${book.name}，保存前请确认账本"
    }

    fun startQuickCapture(session: QuickCaptureSession) = session.ensureStarted(this, viewModelScope)
    fun retryQuickCapture(session: QuickCaptureSession) = session.retry(this, viewModelScope)
    fun saveQuickCaptureDraft(
        session: QuickCaptureSession,
        draft: ChatDraft,
        result: VisionCaptureResult,
        savedSoFar: Set<String>,
        confirmation: String? = null
    ) = session.saveOne(this, viewModelScope, draft, result, savedSoFar, confirmation)
    fun closeQuickCapture() {
        quickCapture?.cancel()
        quickCapture = null
    }

    fun openVisionInChat(jpeg: ByteArray, thumb: android.graphics.Bitmap) {
        page = Page.Chat
        chatSession.attachPrepared(jpeg, thumb)
    }

    fun openScreenshot(uri: Uri) {
        when (phase) {
            Phase.Boot -> if (pendingBill == null && pendingScreenshot == null) pendingScreenshot = uri
            is Phase.Login -> phase = Phase.Login("请登录后重新分享截图")
            is Phase.Failed -> pendingScreenshot = null
            Phase.Ready -> {
                if (loadingScreenshot || editor != null || picker != null || form != null || page == Page.Import || quickCapture != null) {
                    toast = "请先处理当前内容，再分享截图"
                    return
                }
                loadingScreenshot = true
                val ticket = session
                val resolver = getApplication<Application>().contentResolver
                viewModelScope.launch {
                    try {
                        val prepared = withContext(Dispatchers.IO) { VisionImageCoder.prepareJPEG(resolver, uri) }
                        if (ticket != session || phase != Phase.Ready || editor != null || picker != null || form != null || page == Page.Import || quickCapture != null) {
                            prepared?.second?.recycle()
                            return@launch
                        }
                        if (prepared != null) {
                            quickCapture = QuickCaptureSession(prepared.first, prepared.second)
                        } else {
                            toast = "没有读出这张截图，请重新分享"
                        }
                    } finally {
                        loadingScreenshot = false
                    }
                }
            }
        }
    }

    /* 导入 */
    fun resetImport() { importJob++; bill = null; importing = ImportStage.Pick }
    fun openBill(uri: Uri) {
        if (phase != Phase.Ready) { pendingBill = uri; return }
        if ((importing as? ImportStage.Preview)?.busy == true) return
        picker = null
        page = Page.Import; bill = null; importing = ImportStage.Reading
        val mine = ++importJob
        viewModelScope.launch {
            val picked = withContext(Dispatchers.IO) { runCatching { readBill(uri) } }
            if (mine != importJob) return@launch
            picked.onSuccess { bill = it; preview() }
                .onFailure { importing = ImportStage.Failed((it as? ApiError)?.message ?: "没有读出这个文件，请重新选择。") }
        }
    }
    private fun readBill(uri: Uri): Bill {
        val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "账单"
        val out = java.io.ByteArrayOutputStream()
        app.contentResolver.openInputStream(uri)!!.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer); if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > 5_242_880) throw ApiError(413, "文件不能超过 5 MB。")
            }
        }
        return Bill(name, out.toByteArray())
    }
    fun choose(index: Int, on: Boolean) {
        val stage = importing as? ImportStage.Preview ?: return
        if (!stage.busy) importing = stage.copy(chosen = if (on) stage.chosen + index else stage.chosen - index)
    }
    fun preview(notice: String? = null) {
        val file = bill ?: return
        val mine = ++importJob; val target = book.id
        importing = ImportStage.Reading
        viewModelScope.launch {
            try {
                val result = api.importFile(target, file.name, file.data, false)
                if (mine == importJob) importing = ImportStage.Preview(result, target, error = notice)
            } catch (e: ApiError) {
                if (mine != importJob) return@launch
                if (!expired(e)) importing = ImportStage.Failed(e.message)
            }
        }
    }
    fun commitImport() {
        val file = bill ?: return
        val stage = importing as? ImportStage.Preview ?: return
        if (stage.busy) return
        importing = stage.copy(busy = true, error = null)
        val mine = ++importJob
        viewModelScope.launch {
            try {
                val result = api.importFile(stage.book, file.name, file.data, true, stage.result.revision, stage.chosen)
                if (mine != importJob) return@launch
                refresh()
                if (mine == importJob) importing = ImportStage.Done(result, result.month)
            } catch (e: ApiError) {
                if (mine != importJob) return@launch
                if (expired(e)) return@launch
                // 核对期间账本变过，旧预览已作废，直接重新核对。
                if (e.status == 409) { refresh(); if (mine == importJob) preview("核对期间账本有更新，已重新核对，请再确认一次。"); return@launch }
                importing = stage.copy(busy = false, error = "${e.message} 可重试，已导入的不会重复。")
                refresh()
            }
        }
    }
}

/** 一次编辑。草稿放在这里而不是界面里，转屏后还能接着填。 */
class Editor(private val model: MoneyModel, entry: Entry?) {
    sealed interface Conflict { data class Changed(val now: Entry) : Conflict; data object Deleted : Conflict }

    var receivable by mutableStateOf(false)
    fun receiveNow(){
        if(!receivable)return
        receivable=false;kind=Kind.Income;time=Day.now()
        note=note.replace("等待买家收货后打款","已收款").replace("待确认收款","已收款")
    }
    var kind by mutableStateOf(Kind.Expense)
    var amount by mutableStateOf("")
    var merchant by mutableStateOf("")
    var category by mutableStateOf("")
    var note by mutableStateOf("")
    var time by mutableStateOf<LocalDateTime>(Day.now())
    var base by mutableStateOf<Entry?>(null); private set
    var conflict by mutableStateOf<Conflict?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var tried by mutableStateOf(false); private set
    private var original: List<Any> = emptyList()
    /** 等用户核对的疑似重复，连同当时提交的内容。 */
    class DuplicateAsk(val data: Fields, val found: Duplicate)
    var duplicate by mutableStateOf<DuplicateAsk?>(null); private set
    /** 换类型时被清掉的分类，换回来就还原。声明在 init 之前，fill 会用到。 */
    private val replaced = mutableMapOf<Kind, String>()
    /** 分类删除后，这笔和换类型时记下的都不再用它。 */
    fun forget(name: String) {
        if (category.trim() == name) category = ""
        replaced.values.removeAll { it.trim() == name }
    }
    /** 本机在登录设备里的名称，还没读到时为空。 */
    val deviceName get() = model.account?.devices?.firstOrNull { it.current }?.name.orEmpty()
    var requestId = UUID.randomUUID().toString()
    /** 打开时所在的账本，保存和删除只发往这里。 */
    val book: Book = model.book

    init { fill(entry) }
    private fun fill(entry: Entry?) {
        base = entry; conflict = null; error = null; tried = false; replaced.clear()
        val f = entry?.fields
        kind = f?.kind ?: Kind.Expense
        amount = f?.let { Money.input(it.cents) }.orEmpty()
        merchant = f?.merchant.orEmpty(); category = f?.category.orEmpty(); note = f?.note.orEmpty()
        receivable=f?.receivable==true
        if(receivable)note=note.removePrefix(DUE_MARK)
        time = f?.let { Day.parse(it.time) } ?: Day.now()
        original = raw
    }
    private val raw: List<Any> get() = listOf(receivable,kind, amount, merchant, category, note, Day.text(time).take(16))
    val dirty get() = raw != original

    val pending get() = base != null && note.startsWith(PENDING_MARK)
    val reviewed get() = base?.fields?.pending == true && !note.startsWith(PENDING_MARK)
    /** 只改草稿，保存才写入账本。 */
    fun markReviewed() { if (pending) note = note.removePrefix(PENDING_MARK) }

    private fun String.size() = trim().let { it.codePointCount(0, it.length) }
    val amountError get() = if (Money.parse(amount) != null) null else if (amount.isEmpty()) "请填写金额" else "金额需大于 0，最多两位小数"
    val merchantError get() = if (merchant.isBlank()) "请填写商家或对象" else if (merchant.size() > 120) "最多 120 个字" else null
    val categoryError get() = if (category.isBlank()) "请选择或填写分类" else if (category.size() > 32) "最多 32 个字" else null
    val noteError get() = if (note.size() > (if(receivable)495 else 500)) "最多 500 个字" else null

    val fields: Fields get() {
        // 控件只到分钟，时间没改就保留原来的秒。
        val minute = Day.text(time).take(16)
        val full = base?.fields?.time?.takeIf { it.startsWith(minute) } ?: "$minute:00"
        return Fields(full, if(receivable)Kind.Transfer else kind, Money.parse(amount) ?: 0, merchant.trim(), category.trim(), (if(receivable)DUE_MARK else "")+note.trim())
    }
    /** 流水、图标或账本变了才重算，界面刷新时直接取用。 */
    private val use by derivedStateOf { CategoryUse(model.entries) }
    private val known by derivedStateOf { Kind.entries.associateWith { kind -> (use.ranked[kind].orEmpty() + presets(kind)).distinct() } }
    /** 自己新建、还没记过账的分类，各类型里都能选到。 */
    val unused: List<String> by derivedStateOf { val presets = Kind.entries.flatMap(::presets); model.icons.keys.filter { it !in use.total && it !in presets } }
    suspend fun saveCategory(name: String, icon: String) = model.saveCategory(book, name, icon)
    fun notify(text: String) { model.toast = text }
    /** 可选分类：常用的在前，正在用的一定列出。 */
    val categories: List<String> by derivedStateOf { (known.getValue(kind) + unused + listOf(category.trim()).filter { it.isNotEmpty() }).distinct() }
    /** 编辑页上直接点选的常用分类。只看使用次数，选了别的也不换位置。 */
    val quickCategories: List<String> by derivedStateOf { (known.getValue(kind) + unused).distinct().take(4) }
    /** 这本账的全部分类和笔数，不分类型。能删除的排在最前。 */
    val allCategories: List<Pair<String, Int>> by derivedStateOf {
        (Kind.entries.flatMap { use.ranked[it].orEmpty() } + kinds.flatMap(::presets) + unused).distinct().filter { it.isNotBlank() }.map { it to (use.total[it] ?: 0) }.sortedByDescending { if (it.first in unused) Int.MAX_VALUE else it.second }
    }
    /** 这本账能选的类型。 */
    val kinds get() = Kind.entries.filter { book.id != 0L || it != Kind.SalesReturn }
    private fun presets(kind: Kind) = if (book.id == 0L) kind.presets else when (kind) { Kind.Income -> listOf("主营业务收入", "其他收入"); Kind.Expense -> listOf("服务器与算力", "管理费用", "财务费用"); else -> kind.presets }
    /** 换类型。原分类不属于新类型就清空，再按商家带出或由用户重选。 */
    fun change(next: Kind) {
        if (next == kind) return
        val current = category.trim()
        val shared = next in kind.sharing
        kind.sharing.forEach { replaced[it] = category }
        kind = next
        val kept = categoryAfterChange(current, replaced[next]) { shared || suits(it, next) }
        if (kept == current && kept.isNotEmpty()) return
        category = kept
        suggestCategory()
    }
    /** 新建后没用过的分类各类型都能用。 */
    private fun suits(name: String, kind: Kind) =
        kind.sharing.any { name in known.getValue(it) } || name in unused
    /** 同一商家沿用最近一次的分类，已经填过就不动。 */
    fun suggestCategory() {
        if (category.isNotEmpty() || merchant.isBlank()) return
        model.entries.newestFirst().firstOrNull { it.fields.merchant == merchant.trim() && it.fields.kind == kind }?.let { category = it.fields.category }
    }

    private val latest get() = base?.let { b -> model.entries.firstOrNull { it.id == b.id } }
    private val open get() = model.editor === this

    /** 后台刷新后核对：没动过就跟上最新，动过就提示冲突。 */
    fun sync() {
        val b = base ?: return
        if (busy) return
        val now = latest
        when {
            now == null -> conflict = Conflict.Deleted
            now.version == b.version -> conflict = null
            dirty -> conflict = Conflict.Changed(now)
            else -> fill(now)
        }
    }
    fun useLatest() { (conflict as? Conflict.Changed)?.let { fill(it.now) } }
    fun overwrite() { (conflict as? Conflict.Changed)?.let { base = it.now; conflict = null; save(force = true) } }
    fun saveAsNew() { base = null; conflict = null; save() }

    fun dismissDuplicate() { duplicate = null }
    /** 确认只用于当时提交的那份内容，内容变了就重新核对。 */
    fun keepBoth() {
        val ask = duplicate ?: return
        duplicate = null
        save(confirmation = ask.found.confirmation.takeIf { base == null && fields == ask.data })
    }

    fun save(force: Boolean = false, confirmation: String? = null) {
        tried = true
        if (busy || duplicate != null || conflict != null || listOf(amountError, merchantError, categoryError, noteError).any { it != null }) return
        if (base != null && !dirty && !force) { model.editor = null; return }
        val data = fields; val from = base
        busy = true; error = null
        val ticket = model.session
        model.viewModelScope.launch {
            try {
                if (from != null) model.api.update(book.id, from, data) else {
                    // 响应丢失后即使修改草稿仍用原号，避免重复入账。
                    val found = model.api.create(book.id, data, requestId, confirmation)
                    if (found != null) {
                        busy = false
                        if (ticket == model.session && open) duplicate = DuplicateAsk(data, found)
                        return@launch
                    }
                }
            } catch (e: ApiError) {
                if (ticket != model.session) { busy = false; return@launch }
                if (model.expired(e)) { busy = false; return@launch }
                // 失败后核对服务器现状：可能已写入但响应丢失，也可能被别处改过。
                val fresh = model.refresh()
                busy = false
                if (ticket != model.session || !open) return@launch
                val now = latest
                when {
                    from == null || !fresh || now?.version == from.version -> return@launch run { error = e.message }
                    now == null -> return@launch run { conflict = Conflict.Deleted }
                    now.fields != data -> return@launch run { conflict = Conflict.Changed(now) }
                }
            }
            busy = false
            if (ticket != model.session) return@launch
            if (from == null) model.month = data.month
            if (open) model.editor = null
            val ok = model.refresh()
            if (ticket == model.session) model.toast = if (!ok) "已保存，列表暂未刷新" else if (from == null) "已记入${Day.monthName(data.month)}" else "已保存"
        }
    }
    fun delete() {
        val from = base ?: return
        if (busy) return
        busy = true; error = null
        val ticket = model.session
        model.viewModelScope.launch {
            try { model.api.delete(book.id, from) } catch (e: ApiError) {
                if (ticket != model.session) { busy = false; return@launch }
                if (model.expired(e)) { busy = false; return@launch }
                val fresh = model.refresh()
                busy = false
                if (ticket != model.session || !open) return@launch
                val now = latest
                if (!fresh || now != null) {
                    if (fresh && now != null && now.version != from.version) conflict = Conflict.Changed(now) else error = e.message
                    return@launch
                }
            }
            busy = false
            if (ticket != model.session) return@launch
            if (open) model.editor = null
            val ok = model.refresh()
            if (ticket == model.session) model.toast = if (ok) "已删除" else "已删除，列表暂未刷新"
        }
    }
}
