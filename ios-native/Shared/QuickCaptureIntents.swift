import ActivityKit
import AppIntents
import Foundation

/// 灵动岛内一键撤回刚刚自动入账的流水（主 App 后台进程直接执行）。
struct UndoCaptureEntryIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "撤回刚记的流水"
    static var description = IntentDescription("删除刚刚通过视觉 AI 自动记入的这笔流水。")
    static var isDiscoverable: Bool = false
    static var supportedModes: IntentModes = .background
    static var authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    @Parameter(title: "流水编号")
    var entryID: Int

    @Parameter(title: "版本号")
    var entryVersion: Int

    init() {
        self.entryID = 0
        self.entryVersion = 0
    }

    init(entryID: Int, entryVersion: Int) {
        self.entryID = entryID
        self.entryVersion = entryVersion
    }

    func perform() async throws -> some IntentResult {
        #if !MONEY_EXTENSION
        await QuickCaptureRunner.shared.undoEntry(id: entryID, version: entryVersion)
        #endif
        return .result()
    }
}

/// 灵动岛内一键确认入账（适用于重复确认「仍记一笔」或待支付「确认已付」）。
struct ConfirmPendingCaptureIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "确认记入这笔流水"
    static var description = IntentDescription("在灵动岛直接确认并写入 AI 识别出的这笔交易。")
    static var isDiscoverable: Bool = false
    static var supportedModes: IntentModes = .background
    static var authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    @Parameter(title: "抓图编号")
    var captureID: String

    init() {
        self.captureID = ""
    }

    init(captureID: String) {
        self.captureID = captureID
    }

    func perform() async throws -> some IntentResult {
        #if !MONEY_EXTENSION
        await QuickCaptureRunner.shared.confirmPendingCapture(captureID: captureID)
        #endif
        return .result()
    }
}

/// 灵动岛内立即关闭当前实时活动。
struct DismissCaptureIslandIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "收起灵动岛提示"
    static var isDiscoverable: Bool = false
    static var supportedModes: IntentModes = .background

    init() {}

    func perform() async throws -> some IntentResult {
        #if !MONEY_EXTENSION
        await QuickCaptureRunner.shared.dismissAllLocalIslands()
        #endif
        return .result()
    }
}
