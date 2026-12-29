import ActivityKit
import Foundation

/// App 与灵动岛小组件共用。保留既有 APNs 键名，新增可选字段均向下兼容。
struct PaymentActivity: ActivityAttributes, Codable, Hashable {
    struct ContentState: Codable, Hashable {
        /// 金额，单位为分（正数；符号由 kind 决定）。
        let cents: Int
        let merchant: String
        let category: String
        /// analyzing | recorded | duplicate | pending | refund | review | failed | undone | connectionTest
        let phase: String
        /// expense | income | refund | transfer | receivable
        var kind: String?
        /// 实际命中的模型名（如 DeepSeek Flash）。
        var model: String?
        /// 状态摘要、重复提示或错误信息。
        var detail: String?
        /// HH:mm 时间显示。
        var clock: String?
        /// 指向受限本地缓存（最多 10 条）的抓图 ID，用于岛内确认或点开编辑。
        var captureID: String?
        /// 后台识图动态回填的流水 ID（ActivityAttributes 不可变，需放在 ContentState 里更新）。
        var entryID: Int?
        /// 用于灵动岛内一键撤回删除。
        var entryVersion: Int?
        /// 草稿是否支持岛内一键确认记账。
        var canConfirm: Bool?

        var isConnectionTest: Bool { phase == "connectionTest" }
        var isAnalyzing: Bool { phase == "analyzing" }
        var isRecorded: Bool { phase == "recorded" }
        var isDuplicate: Bool { phase == "duplicate" }
        var isUndone: Bool { phase == "undone" }
        var isFailed: Bool { phase == "failed" }

        init(
            cents: Int,
            merchant: String,
            category: String,
            phase: String,
            kind: String? = nil,
            model: String? = nil,
            detail: String? = nil,
            clock: String? = nil,
            captureID: String? = nil,
            entryID: Int? = nil,
            entryVersion: Int? = nil,
            canConfirm: Bool? = nil
        ) {
            self.cents = cents
            self.merchant = merchant
            self.category = category
            self.phase = phase
            self.kind = kind
            self.model = model
            self.detail = detail
            self.clock = clock
            self.captureID = captureID
            self.entryID = entryID
            self.entryVersion = entryVersion
            self.canConfirm = canConfirm
        }

        enum CodingKeys: String, CodingKey {
            case cents, merchant, category, phase, kind, model, detail, clock, captureID, entryID, entryVersion, canConfirm
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            cents = (try? c.decode(Int.self, forKey: .cents)) ?? 0
            merchant = (try? c.decode(String.self, forKey: .merchant)) ?? ""
            category = (try? c.decode(String.self, forKey: .category)) ?? ""
            phase = (try? c.decode(String.self, forKey: .phase)) ?? "recorded"
            kind = try? c.decodeIfPresent(String.self, forKey: .kind)
            model = try? c.decodeIfPresent(String.self, forKey: .model)
            detail = try? c.decodeIfPresent(String.self, forKey: .detail)
            clock = try? c.decodeIfPresent(String.self, forKey: .clock)
            captureID = try? c.decodeIfPresent(String.self, forKey: .captureID)
            entryID = try? c.decodeIfPresent(Int.self, forKey: .entryID)
            entryVersion = try? c.decodeIfPresent(Int.self, forKey: .entryVersion)
            canConfirm = try? c.decodeIfPresent(Bool.self, forKey: .canConfirm)
        }
    }

    /// 本地 LiveActivityIntent 固定为 "local"；旧 APNs 推送为 32 位小写 hex。
    let route: String
    /// 旧 APNs 推送初始自带 entryID；本地识图初始为 0，识别完写入 ContentState.entryID。
    let entryID: Int

    var isLocal: Bool { route == "local" }

    /// 供兼容旧调用与兜底使用。
    var entryURL: URL? {
        if isLocal {
            return entryID > 0 ? URL(string: "jiyuan-money://edit/\(entryID)") : URL(string: "jiyuan-money://open")
        }
        guard entryID > 0, route.utf8.count == 32,
              route.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else { return nil }
        return URL(string: "jiyuan-money://entry/\(route)/\(entryID)")
    }

    /// 根据动态 ContentState 解析点按灵动岛的目标链接。
    func destinationURL(for state: ContentState) -> URL? {
        if isLocal {
            if state.isFailed {
                if let id = state.entryID, id > 0 {
                    return URL(string: "jiyuan-money://edit/\(id)")
                }
                return URL(string: "jiyuan-money://ai-settings")
            }
            if state.isDuplicate, let cid = state.captureID, !cid.isEmpty {
                return URL(string: "jiyuan-money://capture-result/\(cid)")
            }
            if let id = state.entryID, id > 0 {
                return URL(string: "jiyuan-money://edit/\(id)")
            }
            if let cid = state.captureID, !cid.isEmpty {
                return URL(string: "jiyuan-money://capture-result/\(cid)")
            }
            return entryURL
        }
        return entryURL
    }

    func editEntryURL(for state: ContentState) -> URL? {
        if isLocal, let id = state.entryID, id > 0 {
            return URL(string: "jiyuan-money://edit/\(id)")
        }
        return entryURL
    }
}
