package xin.origo.money

/* 由 design/categories.py 生成，不要手改。 */
enum class CategoryTone(val ink: Long, val soft: Long, val darkInk: Long, val darkSoft: Long) {
    Clay(0xFFA04526, 0xFFF6E6DD, 0xFFEB9D82, 0xFF4A332A),
    Ochre(0xFF7A5A12, 0xFFF5EBD0, 0xFFE0BE78, 0xFF423820),
    Sage(0xFF4F6B3C, 0xFFE6EDDC, 0xFFA9C08F, 0xFF333D2B),
    Teal(0xFF2F6B66, 0xFFDCECE9, 0xFF8CC0B9, 0xFF283C3A),
    Blue(0xFF3F6383, 0xFFE0E9F1, 0xFF93B5D0, 0xFF2C3843),
    Plum(0xFF7C4A6B, 0xFFF2E4EC, 0xFFD0A0BE, 0xFF43303C),
    Plain(0xFF69665D, 0xFFEFEDE4, 0xFFB3AFA3, 0xFF3F3E3A),
}

enum class CategoryGroup(val words: List<String>, val tone: CategoryTone, val path: String) {
    Gift(listOf("人情", "礼", "红包", "聚会", "朋友"), CategoryTone.Clay, "M4.5 11h15v9h-15ZM3.5 7.25h17V11h-17ZM12 7.25V20M12 7.25C9 7.25 7.25 6 7.25 4.9 7.25 3.2 11 3 12 7.25ZM12 7.25c3 0 4.75-1.25 4.75-2.35C16.75 3.2 13 3 12 7.25Z"),
    Refund(listOf("退款", "退货", "报销"), CategoryTone.Teal, "M8.5 5 4.5 9l4 4M4.5 9H14a5 5 0 0 1 0 10H8"),
    Transfer(listOf("转账", "往来", "还款", "借"), CategoryTone.Blue, "M4 8.5h15M15.5 5 19 8.5 15.5 12M20 15.5H5M8.5 12 5 15.5 8.5 19"),
    Charge(listOf("充电", "加油", "停车"), CategoryTone.Sage, "M13 3 5.5 13.5H11L10.5 21 18.5 10.5H13Z"),
    Travel(listOf("住宿", "酒店", "旅", "机票"), CategoryTone.Teal, "M5.5 8h13A1.5 1.5 0 0 1 20 9.5v8a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 17.5v-8A1.5 1.5 0 0 1 5.5 8ZM9 8V5.5A1.5 1.5 0 0 1 10.5 4h3A1.5 1.5 0 0 1 15 5.5V8M8.5 8v11M15.5 8v11"),
    Transport(listOf("交通", "出行", "打车", "地铁", "公交", "车"), CategoryTone.Blue, "M7 4h10a2 2 0 0 1 2 2v11H5V6a2 2 0 0 1 2-2ZM5 11.5h14M7.5 17v2.5M16.5 17v2.5M8.5 14.25h.01M15.5 14.25h.01"),
    Snack(listOf("零食", "饮料", "奶茶", "咖啡", "甜"), CategoryTone.Clay, "M5 9h11v6a4 4 0 0 1-4 4H9a4 4 0 0 1-4-4ZM16 10.5h1.25a2.5 2.5 0 0 1 0 5H16M8.5 4v2M12.5 4v2"),
    Food(listOf("餐", "饮", "吃", "外卖", "食"), CategoryTone.Clay, "M7.5 3.5v17M4.5 3.5V8a3 3 0 0 0 6 0V3.5M16.5 20.5v-17c-2.5 1-3.5 4-3.5 7.5v2.5h3.5"),
    Daily(listOf("日用", "百货", "超市"), CategoryTone.Ochre, "M4 10h16l-1.6 8.2a1.8 1.8 0 0 1-1.8 1.4H7.4a1.8 1.8 0 0 1-1.8-1.4ZM8 10l3-6M16 10l-3-6M9.5 13v3.5M14.5 13v3.5"),
    Shopping(listOf("购物", "服饰", "衣", "网购"), CategoryTone.Plum, "M5.5 8h13l1 10.6a1.7 1.7 0 0 1-1.7 1.9H6.2a1.7 1.7 0 0 1-1.7-1.9ZM8.5 10.75V7a3.5 3.5 0 0 1 7 0v3.75"),
    Home(listOf("居", "房", "物业", "水电", "家具", "家电", "家用"), CategoryTone.Sage, "M3.75 11.25 12 4l8.25 7.25M6 9.5V20h12V9.5M10 20v-5.5h4V20"),
    Health(listOf("医", "药", "健康"), CategoryTone.Teal, "M5 8h14a1 1 0 0 1 1 1v9.5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1ZM9 8V5h6v3M12 11v5.5M9.25 13.75h5.5"),
    Sport(listOf("运动", "健身"), CategoryTone.Sage, "M7 7v10M4 9.5v5M17 7v10M20 9.5v5M7 12h10"),
    Fun(listOf("娱乐", "游戏", "电影"), CategoryTone.Plum, "M8 7h8a5 5 0 0 1 5 5v2.5a2.7 2.7 0 0 1-4.9 1.5L15 14.5H9L7.9 16A2.7 2.7 0 0 1 3 14.5V12a5 5 0 0 1 5-5ZM8.25 9.25v3M6.75 10.75h3M15 10.75h.01M17.25 10.75h.01"),
    Culture(listOf("文化", "书", "教育", "学习"), CategoryTone.Ochre, "M12 6.5C10 5 7 4.5 4 4.75v13.5c3-.25 6 .25 8 1.75 2-1.5 5-2 8-1.75V4.75C17 4.5 14 5 12 6.5ZM12 6.5V20"),
    Server(listOf("服务器", "算力", "AI", "科技", "开发"), CategoryTone.Blue, "M4.5 5h15v6h-15ZM4.5 13h15v6h-15ZM8 8h.01M8 16h.01M12 8h4M12 16h4"),
    Digital(listOf("数字", "数码", "通讯", "话费", "会员", "订阅", "软件"), CategoryTone.Blue, "M8 3.5h8A1.5 1.5 0 0 1 17.5 5v14a1.5 1.5 0 0 1-1.5 1.5H8A1.5 1.5 0 0 1 6.5 19V5A1.5 1.5 0 0 1 8 3.5ZM10.5 17.5h3"),
    Income(listOf("工资", "薪", "收入", "奖金", "理财"), CategoryTone.Ochre, "M3.75 12a8.25 8.25 0 1 0 16.5 0a8.25 8.25 0 1 0-16.5 0M8.75 7.5 12 11.5l3.25-4M12 11.5v5M9.25 12h5.5M9.25 14.5h5.5"),
    Business(listOf("管理", "财务", "费用", "办公"), CategoryTone.Plain, "M5 8h14a1 1 0 0 1 1 1v9.5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1ZM9 8V5h6v3M4 13h16"),
    Pet(listOf("宠物", "猫", "狗"), CategoryTone.Ochre, "M12 12.5c-2.7 0-5 2.5-5 4.8 0 1.6 1.2 2.5 2.6 2.5 1 0 1.5-.5 2.4-.5s1.4.5 2.4.5c1.4 0 2.6-.9 2.6-2.5 0-2.3-2.3-4.8-5-4.8ZM3.75 11.25a1.5 1.9 0 1 0 3 0a1.5 1.9 0 1 0-3 0M7.75 6.75a1.5 2 0 1 0 3 0a1.5 2 0 1 0-3 0M13.25 6.75a1.5 2 0 1 0 3 0a1.5 2 0 1 0-3 0M17.25 11.25a1.5 1.9 0 1 0 3 0a1.5 1.9 0 1 0-3 0"),
    Baby(listOf("母婴", "孩子", "宝宝", "育儿"), CategoryTone.Clay, "M4 11.5h15.5a7.75 7.75 0 0 1-7.75 6A7.75 7.75 0 0 1 4 11.5ZM11.75 11.5V4a7.75 7.75 0 0 1 7.75 7.5M4 11.5 3 8H1.75M7 20.25h.01M16.5 20.25h.01"),
    Beauty(listOf("美容", "美发", "理发", "护肤", "化妆"), CategoryTone.Plum, "M4 6.75a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M4 17.25a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M8.6 8.2 20 17M8.6 15.8 20 7"),
    Insurance(listOf("保险"), CategoryTone.Teal, "M12 3.5 19 6v5.5c0 4.2-2.8 7.3-7 9-4.2-1.7-7-4.8-7-9V6ZM9 12l2.2 2.2 3.8-4.2"),
    Repair(listOf("维修", "修理"), CategoryTone.Blue, "M19.7 7.3 16.6 10.4 13.6 7.4 16.7 4.3A4.9 4.9 0 0 0 10.3 10.7L4.4 16.6a2.1 2.1 0 0 0 3 3l5.9-5.9A4.9 4.9 0 0 0 19.7 7.3Z"),
    Photo(listOf("摄影", "相机"), CategoryTone.Plain, "M4.5 7.5H8L9.5 5h5L16 7.5h3.5A1.5 1.5 0 0 1 21 9v9a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 18V9a1.5 1.5 0 0 1 1.5-1.5ZM8.5 13.25a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0"),
    Heart(listOf("公益", "捐"), CategoryTone.Clay, "M12 20C5.5 15.5 3.5 12 3.5 8.9A4.4 4.4 0 0 1 12 7.2a4.4 4.4 0 0 1 8.5 1.7C20.5 12 18.5 15.5 12 20Z"),
    Star(listOf("收藏"), CategoryTone.Ochre, "M12 3.75l2.55 5.2 5.7.8-4.15 4 1 5.7L12 16.75l-5.1 2.7 1-5.7-4.15-4 5.7-.8Z"),
    Other(listOf("其他", "其它"), CategoryTone.Plain, "M5 5h5v5H5ZM14 5h5v5h-5ZM5 14h5v5H5ZM14 14h5v5h-5Z"),
    ;
    val key = name.lowercase()
    companion object {
        /** 自选的图标优先，没有或认不出时按分类名匹配。 */
        fun of(name: String, chosen: String? = null) = entries.firstOrNull { it.key == chosen } ?: entries.firstOrNull { group -> group.words.any { it in name } }
    }
}

/** 选分类时的用途分组。 */
enum class CategorySection(val title: String, val groups: List<CategoryGroup>, val words: List<String>) {
    Eat("吃喝", listOf(CategoryGroup.Food, CategoryGroup.Snack), listOf()),
    Move("出行", listOf(CategoryGroup.Transport, CategoryGroup.Charge, CategoryGroup.Travel), listOf()),
    Life("生活", listOf(CategoryGroup.Home, CategoryGroup.Daily, CategoryGroup.Health, CategoryGroup.Beauty, CategoryGroup.Baby, CategoryGroup.Pet, CategoryGroup.Insurance, CategoryGroup.Repair), listOf("通信", "缴费", "快递", "物流")),
    Play("购物娱乐", listOf(CategoryGroup.Shopping, CategoryGroup.Fun, CategoryGroup.Sport, CategoryGroup.Digital, CategoryGroup.Photo, CategoryGroup.Star), listOf()),
    Rest("人情其他", listOf(CategoryGroup.Gift, CategoryGroup.Refund, CategoryGroup.Transfer, CategoryGroup.Culture, CategoryGroup.Server, CategoryGroup.Income, CategoryGroup.Business, CategoryGroup.Heart, CategoryGroup.Other), listOf()),
    ;
    companion object {
        /** 先看分类名，换图标不会让分类换组。 */
        fun of(name: String, chosen: String? = null): CategorySection {
            val group = CategoryGroup.of(name) ?: CategoryGroup.of("", chosen)
            return if (group != null) entries.first { group in it.groups } else entries.firstOrNull { section -> section.words.any { it in name } } ?: Rest
        }
    }
}
