"""分类图标和配色的唯一来源。运行 python3 design/categories.py 后同时更新安卓、iOS 和网页。

按顺序匹配分类名里的关键词，先中先用。都没中时显示分类名的第一个字。
键会存进用户自选的图标，发布后不要改名或删除。
每组：键，关键词，色调，SF Symbol，24 格线条路径。
"""

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
# 色调：浅色下的线条、底色，深色下的线条、底色。
TONES = {
    "clay": ("A04526", "F6E6DD", "EB9D82", "4A332A"),
    "ochre": ("7A5A12", "F5EBD0", "E0BE78", "423820"),
    "sage": ("4F6B3C", "E6EDDC", "A9C08F", "333D2B"),
    "teal": ("2F6B66", "DCECE9", "8CC0B9", "283C3A"),
    "blue": ("3F6383", "E0E9F1", "93B5D0", "2C3843"),
    "plum": ("7C4A6B", "F2E4EC", "D0A0BE", "43303C"),
    "plain": ("69665D", "EFEDE4", "B3AFA3", "3F3E3A"),
}
GROUPS = [
    ("gift", "人情 礼 红包 聚会 朋友", "clay", "gift", "M4.5 11h15v9h-15ZM3.5 7.25h17V11h-17ZM12 7.25V20M12 7.25C9 7.25 7.25 6 7.25 4.9 7.25 3.2 11 3 12 7.25ZM12 7.25c3 0 4.75-1.25 4.75-2.35C16.75 3.2 13 3 12 7.25Z"),
    ("refund", "退款 退货 报销", "teal", "arrow.uturn.backward", "M8.5 5 4.5 9l4 4M4.5 9H14a5 5 0 0 1 0 10H8"),
    ("transfer", "转账 往来 还款 借", "blue", "arrow.left.arrow.right", "M4 8.5h15M15.5 5 19 8.5 15.5 12M20 15.5H5M8.5 12 5 15.5 8.5 19"),
    ("charge", "充电 加油 停车", "sage", "bolt.car", "M13 3 5.5 13.5H11L10.5 21 18.5 10.5H13Z"),
    ("travel", "住宿 酒店 旅 机票", "teal", "suitcase", "M5.5 8h13A1.5 1.5 0 0 1 20 9.5v8a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 17.5v-8A1.5 1.5 0 0 1 5.5 8ZM9 8V5.5A1.5 1.5 0 0 1 10.5 4h3A1.5 1.5 0 0 1 15 5.5V8M8.5 8v11M15.5 8v11"),
    ("transport", "交通 出行 打车 地铁 公交 车", "blue", "bus", "M7 4h10a2 2 0 0 1 2 2v11H5V6a2 2 0 0 1 2-2ZM5 11.5h14M7.5 17v2.5M16.5 17v2.5M8.5 14.25h.01M15.5 14.25h.01"),
    ("snack", "零食 饮料 奶茶 咖啡 甜", "clay", "cup.and.saucer", "M5 9h11v6a4 4 0 0 1-4 4H9a4 4 0 0 1-4-4ZM16 10.5h1.25a2.5 2.5 0 0 1 0 5H16M8.5 4v2M12.5 4v2"),
    ("food", "餐 饮 吃 外卖 食", "clay", "fork.knife", "M7.5 3.5v17M4.5 3.5V8a3 3 0 0 0 6 0V3.5M16.5 20.5v-17c-2.5 1-3.5 4-3.5 7.5v2.5h3.5"),
    ("daily", "日用 百货 超市", "ochre", "basket", "M4 10h16l-1.6 8.2a1.8 1.8 0 0 1-1.8 1.4H7.4a1.8 1.8 0 0 1-1.8-1.4ZM8 10l3-6M16 10l-3-6M9.5 13v3.5M14.5 13v3.5"),
    ("shopping", "购物 服饰 衣 网购", "plum", "bag", "M5.5 8h13l1 10.6a1.7 1.7 0 0 1-1.7 1.9H6.2a1.7 1.7 0 0 1-1.7-1.9ZM8.5 10.75V7a3.5 3.5 0 0 1 7 0v3.75"),
    ("home", "居 房 物业 水电 家具 家电 家用", "sage", "house", "M3.75 11.25 12 4l8.25 7.25M6 9.5V20h12V9.5M10 20v-5.5h4V20"),
    ("health", "医 药 健康", "teal", "cross.case", "M5 8h14a1 1 0 0 1 1 1v9.5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1ZM9 8V5h6v3M12 11v5.5M9.25 13.75h5.5"),
    ("sport", "运动 健身", "sage", "dumbbell", "M7 7v10M4 9.5v5M17 7v10M20 9.5v5M7 12h10"),
    ("fun", "娱乐 游戏 电影", "plum", "gamecontroller", "M8 7h8a5 5 0 0 1 5 5v2.5a2.7 2.7 0 0 1-4.9 1.5L15 14.5H9L7.9 16A2.7 2.7 0 0 1 3 14.5V12a5 5 0 0 1 5-5ZM8.25 9.25v3M6.75 10.75h3M15 10.75h.01M17.25 10.75h.01"),
    ("culture", "文化 书 教育 学习", "ochre", "book", "M12 6.5C10 5 7 4.5 4 4.75v13.5c3-.25 6 .25 8 1.75 2-1.5 5-2 8-1.75V4.75C17 4.5 14 5 12 6.5ZM12 6.5V20"),
    ("server", "服务器 算力 AI 科技 开发", "blue", "server.rack", "M4.5 5h15v6h-15ZM4.5 13h15v6h-15ZM8 8h.01M8 16h.01M12 8h4M12 16h4"),
    ("digital", "数字 数码 通讯 话费 会员 订阅 软件", "blue", "iphone", "M8 3.5h8A1.5 1.5 0 0 1 17.5 5v14a1.5 1.5 0 0 1-1.5 1.5H8A1.5 1.5 0 0 1 6.5 19V5A1.5 1.5 0 0 1 8 3.5ZM10.5 17.5h3"),
    ("income", "工资 薪 收入 奖金 理财", "ochre", "yensign.circle", "M3.75 12a8.25 8.25 0 1 0 16.5 0a8.25 8.25 0 1 0-16.5 0M8.75 7.5 12 11.5l3.25-4M12 11.5v5M9.25 12h5.5M9.25 14.5h5.5"),
    ("business", "管理 财务 费用 办公", "plain", "briefcase", "M5 8h14a1 1 0 0 1 1 1v9.5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1ZM9 8V5h6v3M4 13h16"),
    ("pet", "宠物 猫 狗", "ochre", "pawprint", "M12 12.5c-2.7 0-5 2.5-5 4.8 0 1.6 1.2 2.5 2.6 2.5 1 0 1.5-.5 2.4-.5s1.4.5 2.4.5c1.4 0 2.6-.9 2.6-2.5 0-2.3-2.3-4.8-5-4.8ZM3.75 11.25a1.5 1.9 0 1 0 3 0a1.5 1.9 0 1 0-3 0M7.75 6.75a1.5 2 0 1 0 3 0a1.5 2 0 1 0-3 0M13.25 6.75a1.5 2 0 1 0 3 0a1.5 2 0 1 0-3 0M17.25 11.25a1.5 1.9 0 1 0 3 0a1.5 1.9 0 1 0-3 0"),
    ("baby", "母婴 孩子 宝宝 育儿", "clay", "stroller", "M4 11.5h15.5a7.75 7.75 0 0 1-7.75 6A7.75 7.75 0 0 1 4 11.5ZM11.75 11.5V4a7.75 7.75 0 0 1 7.75 7.5M4 11.5 3 8H1.75M7 20.25h.01M16.5 20.25h.01"),
    ("beauty", "美容 美发 理发 护肤 化妆", "plum", "scissors", "M4 6.75a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M4 17.25a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M8.6 8.2 20 17M8.6 15.8 20 7"),
    ("insurance", "保险", "teal", "checkmark.shield", "M12 3.5 19 6v5.5c0 4.2-2.8 7.3-7 9-4.2-1.7-7-4.8-7-9V6ZM9 12l2.2 2.2 3.8-4.2"),
    ("repair", "维修 修理", "blue", "wrench.adjustable", "M19.7 7.3 16.6 10.4 13.6 7.4 16.7 4.3A4.9 4.9 0 0 0 10.3 10.7L4.4 16.6a2.1 2.1 0 0 0 3 3l5.9-5.9A4.9 4.9 0 0 0 19.7 7.3Z"),
    ("photo", "摄影 相机", "plain", "camera", "M4.5 7.5H8L9.5 5h5L16 7.5h3.5A1.5 1.5 0 0 1 21 9v9a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 18V9a1.5 1.5 0 0 1 1.5-1.5ZM8.5 13.25a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0"),
    ("heart", "公益 捐", "clay", "heart", "M12 20C5.5 15.5 3.5 12 3.5 8.9A4.4 4.4 0 0 1 12 7.2a4.4 4.4 0 0 1 8.5 1.7C20.5 12 18.5 15.5 12 20Z"),
    ("star", "收藏", "ochre", "star", "M12 3.75l2.55 5.2 5.7.8-4.15 4 1 5.7L12 16.75l-5.1 2.7 1-5.7-4.15-4 5.7-.8Z"),
    ("other", "其他 其它", "plain", "square.grid.2x2", "M5 5h5v5H5ZM14 5h5v5h-5ZM5 14h5v5H5ZM14 14h5v5h-5Z"),
]
# 选分类时的用途分组：标题，图标组，补充关键词。先看分类名，再看自选图标，再看补充词，都没中归最后一组。
SECTIONS = [
    ("eat", "吃喝", "food snack", ""),
    ("move", "出行", "transport charge travel", ""),
    ("life", "生活", "home daily health beauty baby pet insurance repair", "通信 缴费 快递 物流"),
    ("play", "购物娱乐", "shopping fun sport digital photo star", ""),
    ("rest", "人情其他", "gift refund transfer culture server income business heart other", ""),
]
assert sorted(k for s in SECTIONS for k in s[2].split()) == sorted(g[0] for g in GROUPS), "每个图标组要归入且只归入一个用途"
NOTE = "由 design/categories.py 生成，不要手改。"


def kotlin():
    tones = "\n".join(
        f"    {k.capitalize()}(" + ", ".join(f"0xFF{v}" for v in c) + ")," for k, c in TONES.items()
    )
    groups = "\n".join(
        f'    {k.capitalize()}(listOf({", ".join(json.dumps(w, ensure_ascii=False) for w in words.split())}), CategoryTone.{t.capitalize()}, "{path}"),'
        for k, words, t, _, path in GROUPS
    )
    sections = "\n".join(
        f'    {k.capitalize()}("{title}", listOf({", ".join("CategoryGroup." + g.capitalize() for g in keys.split())}), listOf({", ".join(json.dumps(w, ensure_ascii=False) for w in words.split())})),'
        for k, title, keys, words in SECTIONS
    )
    return f"""package xin.origo.money

/* {NOTE} */
enum class CategoryTone(val ink: Long, val soft: Long, val darkInk: Long, val darkSoft: Long) {{
{tones}
}}

enum class CategoryGroup(val words: List<String>, val tone: CategoryTone, val path: String) {{
{groups}
    ;
    val key = name.lowercase()
    companion object {{
        /** 自选的图标优先，没有或认不出时按分类名匹配。 */
        fun of(name: String, chosen: String? = null) = entries.firstOrNull {{ it.key == chosen }} ?: entries.firstOrNull {{ group -> group.words.any {{ it in name }} }}
    }}
}}

/** 选分类时的用途分组。 */
enum class CategorySection(val title: String, val groups: List<CategoryGroup>, val words: List<String>) {{
{sections}
    ;
    companion object {{
        /** 先看分类名，换图标不会让分类换组。 */
        fun of(name: String, chosen: String? = null): CategorySection {{
            val group = CategoryGroup.of(name) ?: CategoryGroup.of("", chosen)
            return if (group != null) entries.first {{ group in it.groups }} else entries.firstOrNull {{ section -> section.words.any {{ it in name }} }} ?: Rest
        }}
    }}
}}
"""


def swift():
    tones = "\n".join(
        f"        case .{k}: (Color(0x{a}, 0x{c}), Color(0x{b}, 0x{d}))" for k, (a, b, c, d) in TONES.items()
    )
    groups = "\n".join(
        f'        CategoryGroup(key: "{k}", words: [{", ".join(json.dumps(w, ensure_ascii=False) for w in words.split())}], tone: .{t}, symbol: "{s}"),'
        for k, words, t, s, _ in GROUPS
    )
    sections = "\n".join(
        f'        CategorySection(title: "{title}", groups: {json.dumps(keys.split())}, words: {json.dumps(words.split(), ensure_ascii=False)}),'
        for _, title, keys, words in SECTIONS
    )
    return f"""import SwiftUI

// {NOTE}
enum CategoryTone {{
    case {", ".join(TONES)}
    var colors: (ink: Color, soft: Color) {{
        switch self {{
{tones}
        }}
    }}
}}

struct CategoryGroup: Identifiable {{
    let key: String, words: [String], tone: CategoryTone, symbol: String
    static let all = [
{groups}
    ]
    var id: String {{ key }}
    /// 自选的图标优先，没有或认不出时按分类名匹配。
    static func of(_ name: String, chosen: String? = nil) -> CategoryGroup? {{
        all.first {{ $0.key == chosen }} ?? all.first {{ $0.words.contains {{ name.contains($0) }} }}
    }}
}}

/// 选分类时的用途分组。
struct CategorySection {{
    let title: String, groups: [String], words: [String]
    static let all = [
{sections}
    ]
    /// 先看分类名，换图标不会让分类换组。返回在 all 里的位置。
    static func index(of name: String, chosen: String? = nil) -> Int {{
        if let group = CategoryGroup.of(name) ?? CategoryGroup.of("", chosen: chosen) {{ return all.firstIndex {{ $0.groups.contains(group.key) }}! }}
        return all.firstIndex {{ $0.words.contains {{ name.contains($0) }} }} ?? all.count - 1
    }}
}}
"""


def script():
    groups = "\n".join(
        "  " + json.dumps([k, words.split(), t, path], ensure_ascii=False) + ","
        for k, words, t, _, path in GROUPS
    )
    return f"""// {NOTE}
const GROUPS = [
{groups}
];
export const categoryIcons = GROUPS.map(([key, words]) => ({{ key, label: words[0] }}));
// 自选的图标优先，没有或认不出时按分类名匹配。
export const categoryGroup = (name, chosen) => {{
  const hit = GROUPS.find(([key]) => key === chosen) || GROUPS.find(([, words]) => words.some(word => name.includes(word)));
  return hit ? {{ key: hit[0], tone: hit[2], path: hit[3] }} : {{ key: '', tone: 'plain', path: '' }};
}};
"""


def style():
    def block(selector, i):
        return "\n".join(
            f'{selector}[data-tone="{k}"] {{ --cat-ink: #{c[i].lower()}; --cat-soft: #{c[i + 1].lower()}; }}' for k, c in TONES.items()
        )

    return f"/* {NOTE} */\n" + block(".cat-icon", 0) + "\n" + block('[data-theme="dark"] .cat-icon', 2) + "\n"


if __name__ == "__main__":
    for path, text in {
        "android-native/app/src/main/java/xin/origo/money/CategoryIcons.kt": kotlin(),
        "ios-native/Sources/CategoryIcons.swift": swift(),
        "web/categories.js": script(),
        "web/categories.css": style(),
    }.items():
        (ROOT / path).write_text(text)
