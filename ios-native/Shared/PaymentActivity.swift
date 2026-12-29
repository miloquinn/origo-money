import ActivityKit
import Foundation

/// App 与小组件共用。字段名即 APNs 的 attributes 与 content-state 键名，改名要同步服务端。
struct PaymentActivity: ActivityAttributes, Codable, Hashable {
    struct ContentState: Codable, Hashable {
        /// 支出金额，单位为分。
        let cents: Int
        let merchant: String
        let category: String
        /// 连接检查没有金额、商家或可编辑的流水。
        let phase: String
        var isConnectionTest: Bool { phase == "connectionTest" }
    }

    /// 随机 32 位小写 hex，只用于匹配本机快捷配对，不是密钥。
    let route: String
    let entryID: Int

    /// 标识不合规时返回 nil，点按只打开 App。
    var entryURL: URL? {
        guard entryID > 0, route.utf8.count == 32,
              route.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else { return nil }
        return URL(string: "jiyuan-money://entry/\(route)/\(entryID)")
    }
}
