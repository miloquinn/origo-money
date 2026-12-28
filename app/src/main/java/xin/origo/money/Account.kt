package xin.origo.money

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** origo 为真时就是元知账号本人，username 是元知邮箱。 */
data class User(val id: Long, val username: String, val name: String, val owner: Boolean, val needsSetup: Boolean, val origo: Boolean = false,
    val handle: String = "", val avatarPath: String = "")
class Auth(val token: String, val user: User, val recoveryCode: String?)
/** 官方登录每一步的结果：完成，或还差二步验证、邀请码。 */
sealed interface OrigoReply {
    class Signed(val auth: Auth) : OrigoReply
    class More(val step: OrigoStep, val challenge: String) : OrigoReply
}
enum class OrigoStep(val title: String, val action: String, val codeLabel: String?) {
    Email("记元", "登录", null),
    Mfa("二步验证", "验证并登录", "验证码"),
    Invite("填写邀请码", "完成并登录", "邀请码")
}
class Device(val id: Long, val name: String, val createdAt: Long, val expiresAt: Long, val current: Boolean)
/** 正在重命名的登录设备。 */
class DeviceNaming(val target: Device) {
    var name by mutableStateOf(target.name)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var tried by mutableStateOf(false)
    val nameError get() = name.trim().let { if (it.isEmpty()) "请填写设备名称" else if (it.codePointCount(0, it.length) > 32) "最多 32 个字" else null }
}
class Activity(val action: String, val at: Long, val device: String)
class Account(val user: User, val devices: List<Device>, val activity: List<Activity>)

enum class AccountTask(val title: String, val action: String) {
    Login("记元", "登录"),
    Legacy("原访问码", "进入账本"),
    Register("注册账本", "注册"),
    Recover("重设密码", "重设并登录"),
    Setup("设置登录账号", "完成"),
    Profile("修改昵称", "保存"),
    Password("修改密码", "保存"),
    Recovery("更换恢复码", "生成");

    val asksUsername get() = this == Login || this == Register || this == Recover || this == Setup
    val asksName get() = this == Register || this == Setup || this == Profile
    /** 核对身份用的现有密码。 */
    val asksPassword get() = this == Login || this == Password || this == Recovery
    val asksNewPassword get() = this == Register || this == Recover || this == Setup || this == Password
    /** 登录页上的操作，其余都在进入账本之后。 */
    val signsIn get() = this <= Recover
}

/** 一次账号操作。内容只留在内存，不写入系统的界面存档。 */
class AccountForm(val task: AccountTask, name: String = "") {
    var username by mutableStateOf("")
    var name by mutableStateOf(name)
    var password by mutableStateOf("")
    var newPassword by mutableStateOf("")
    var code by mutableStateOf("")
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var tried by mutableStateOf(false)

    val codeLabel get() = when (task) { AccountTask.Legacy -> "原访问码"; AccountTask.Register -> "邀请码"; AccountTask.Recover -> "恢复码"; else -> null }

    val usernameError get() = when {
        !task.asksUsername || (task == AccountTask.Login && username.isNotBlank()) -> null
        username.isBlank() -> "请填写用户名"
        !USERNAME.matches(username.trim()) -> "3 到 32 位字母、数字、下划线、点或短横线，以字母或数字开头"
        else -> null
    }
    val nameError get() = when {
        !task.asksName -> null
        name.isBlank() -> if (task == AccountTask.Profile) "请填写昵称" else null
        name.trim().length() > 32 -> "最多 32 个字"
        else -> null
    }
    val passwordError get() = if (task.asksPassword && password.isEmpty()) "请填写密码" else null
    val newPasswordError get() = if (task.asksNewPassword && newPassword.length() !in 12..128) "密码需要 12 到 128 个字符" else null
    val codeError get() = codeLabel?.let { if (code.isBlank()) "请填写$it" else null }
    val valid get() = listOf(usernameError, nameError, passwordError, newPasswordError, codeError).all { it == null }

    private fun String.length() = codePointCount(0, length)
    private companion object { val USERNAME = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{2,31}") }
}

/** 官方服务器的元知登录。密码和 challenge 只留在内存，换步、取消或换服务器后立即丢弃。 */
class OrigoForm(email: String = "") {
    var step by mutableStateOf(OrigoStep.Email); private set
    var challenge = ""; private set
    var email by mutableStateOf(email)
    var password by mutableStateOf("")
    var code by mutableStateOf("")
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var tried by mutableStateOf(false)

    val emailError get() = if (step != OrigoStep.Email) null else if (email.isBlank()) "请填写元知邮箱" else if ('@' !in email) "邮箱格式不正确" else null
    val passwordError get() = if (step == OrigoStep.Email && password.isEmpty()) "请填写密码" else null
    val codeError get() = step.codeLabel?.let { if (code.isBlank()) "请填写$it" else null }
    val valid get() = emailError == null && passwordError == null && codeError == null

    fun advance(next: OrigoReply.More) {
        error = if (next.step == step) "${step.codeLabel}没有通过，请重新输入。" else null
        step = next.step; challenge = next.challenge
        password = ""; code = ""; tried = false
    }
}
