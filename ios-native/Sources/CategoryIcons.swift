import SwiftUI

// 由 design/categories.py 生成，不要手改。
enum CategoryTone {
    case clay, ochre, sage, teal, blue, plum, plain
    var colors: (ink: Color, soft: Color) {
        switch self {
        case .clay: (Color(0xA04526, 0xEB9D82), Color(0xF6E6DD, 0x4A332A))
        case .ochre: (Color(0x7A5A12, 0xE0BE78), Color(0xF5EBD0, 0x423820))
        case .sage: (Color(0x4F6B3C, 0xA9C08F), Color(0xE6EDDC, 0x333D2B))
        case .teal: (Color(0x2F6B66, 0x8CC0B9), Color(0xDCECE9, 0x283C3A))
        case .blue: (Color(0x3F6383, 0x93B5D0), Color(0xE0E9F1, 0x2C3843))
        case .plum: (Color(0x7C4A6B, 0xD0A0BE), Color(0xF2E4EC, 0x43303C))
        case .plain: (Color(0x69665D, 0xB3AFA3), Color(0xEFEDE4, 0x3F3E3A))
        }
    }
}

struct CategoryGroup: Identifiable {
    let key: String, words: [String], tone: CategoryTone, symbol: String
    static let all = [
        CategoryGroup(key: "gift", words: ["人情", "礼", "红包", "聚会", "朋友"], tone: .clay, symbol: "gift"),
        CategoryGroup(key: "refund", words: ["退款", "退货", "报销"], tone: .teal, symbol: "arrow.uturn.backward"),
        CategoryGroup(key: "transfer", words: ["转账", "往来", "还款", "借"], tone: .blue, symbol: "arrow.left.arrow.right"),
        CategoryGroup(key: "charge", words: ["充电", "加油", "停车"], tone: .sage, symbol: "bolt.car"),
        CategoryGroup(key: "travel", words: ["住宿", "酒店", "旅", "机票"], tone: .teal, symbol: "suitcase"),
        CategoryGroup(key: "transport", words: ["交通", "出行", "打车", "地铁", "公交", "车"], tone: .blue, symbol: "bus"),
        CategoryGroup(key: "snack", words: ["零食", "饮料", "奶茶", "咖啡", "甜"], tone: .clay, symbol: "cup.and.saucer"),
        CategoryGroup(key: "food", words: ["餐", "饮", "吃", "外卖", "食"], tone: .clay, symbol: "fork.knife"),
        CategoryGroup(key: "daily", words: ["日用", "百货", "超市"], tone: .ochre, symbol: "basket"),
        CategoryGroup(key: "shopping", words: ["购物", "服饰", "衣", "网购"], tone: .plum, symbol: "bag"),
        CategoryGroup(key: "home", words: ["居", "房", "物业", "水电", "家具", "家电", "家用"], tone: .sage, symbol: "house"),
        CategoryGroup(key: "health", words: ["医", "药", "健康"], tone: .teal, symbol: "cross.case"),
        CategoryGroup(key: "sport", words: ["运动", "健身"], tone: .sage, symbol: "dumbbell"),
        CategoryGroup(key: "fun", words: ["娱乐", "游戏", "电影"], tone: .plum, symbol: "gamecontroller"),
        CategoryGroup(key: "culture", words: ["文化", "书", "教育", "学习"], tone: .ochre, symbol: "book"),
        CategoryGroup(key: "server", words: ["服务器", "算力", "AI", "科技", "开发"], tone: .blue, symbol: "server.rack"),
        CategoryGroup(key: "digital", words: ["数字", "数码", "通讯", "话费", "会员", "订阅", "软件"], tone: .blue, symbol: "iphone"),
        CategoryGroup(key: "income", words: ["工资", "薪", "收入", "奖金", "理财"], tone: .ochre, symbol: "yensign.circle"),
        CategoryGroup(key: "business", words: ["管理", "财务", "费用", "办公"], tone: .plain, symbol: "briefcase"),
        CategoryGroup(key: "pet", words: ["宠物", "猫", "狗"], tone: .ochre, symbol: "pawprint"),
        CategoryGroup(key: "baby", words: ["母婴", "孩子", "宝宝", "育儿"], tone: .clay, symbol: "stroller"),
        CategoryGroup(key: "beauty", words: ["美容", "美发", "理发", "护肤", "化妆"], tone: .plum, symbol: "scissors"),
        CategoryGroup(key: "insurance", words: ["保险"], tone: .teal, symbol: "checkmark.shield"),
        CategoryGroup(key: "repair", words: ["维修", "修理"], tone: .blue, symbol: "wrench.adjustable"),
        CategoryGroup(key: "photo", words: ["摄影", "相机"], tone: .plain, symbol: "camera"),
        CategoryGroup(key: "heart", words: ["公益", "捐"], tone: .clay, symbol: "heart"),
        CategoryGroup(key: "star", words: ["收藏"], tone: .ochre, symbol: "star"),
        CategoryGroup(key: "other", words: ["其他", "其它"], tone: .plain, symbol: "square.grid.2x2"),
    ]
    var id: String { key }
    /// 自选的图标优先，没有或认不出时按分类名匹配。
    static func of(_ name: String, chosen: String? = nil) -> CategoryGroup? {
        all.first { $0.key == chosen } ?? all.first { $0.words.contains { name.contains($0) } }
    }
}

/// 选分类时的用途分组。
struct CategorySection {
    let title: String, groups: [String], words: [String]
    static let all = [
        CategorySection(title: "吃喝", groups: ["food", "snack"], words: []),
        CategorySection(title: "出行", groups: ["transport", "charge", "travel"], words: []),
        CategorySection(title: "生活", groups: ["home", "daily", "health", "beauty", "baby", "pet", "insurance", "repair"], words: ["通信", "缴费", "快递", "物流"]),
        CategorySection(title: "购物娱乐", groups: ["shopping", "fun", "sport", "digital", "photo", "star"], words: []),
        CategorySection(title: "人情其他", groups: ["gift", "refund", "transfer", "culture", "server", "income", "business", "heart", "other"], words: []),
    ]
    /// 先看分类名，换图标不会让分类换组。返回在 all 里的位置。
    static func index(of name: String, chosen: String? = nil) -> Int {
        if let group = CategoryGroup.of(name) ?? CategoryGroup.of("", chosen: chosen) { return all.firstIndex { $0.groups.contains(group.key) }! }
        return all.firstIndex { $0.words.contains { name.contains($0) } } ?? all.count - 1
    }
}
