"""Focused Chinese cash-flow rules. Produces proposals only, never writes or calls a model."""

import re

from ledger import money

DUE = "【待收款】"
PENDING = re.compile(
    r"还?没(?:有)?(?:收?到[账帐款货钱]?|收款|打款|付款)|未(?:收款|收钱|到[账帐货]|结算|付钱)|等(?:待)?(?:收货|到[账帐]|打款|结算)|待(?:收款|到[账帐]|结算)|在途|赊销|还欠|欠我|款还没|钱还没"
)
SETTLED = re.compile(
    r"已(?:经)?到[账帐]|确认收货.{0,4}(?:钱|到)|收到了钱|到[账帐]了|收到.{0,12}(?:元|块|款)"
)
SALE = re.compile(
    r"卖掉|卖出|卖了?|出售|出手|转卖|出掉|闲鱼|咸鱼|回款|应收|收款|转给我|欠我|收到|收入|工资|薪资"
)
BUY = re.compile(r"买|购入|支出|付款|花了?|付了?|消费|转出")
PHONE = re.compile(
    r"(?i)(?:iphone|苹果)\s*(\d{1,2})(?:\s*(pro\s*max|pro|plus|air|mini))?(?!\d)"
)
NUMBER = re.compile(
    r"(?<![\d.])(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d{1,2})?(?![\d.年月日号时分点版代])"
)


def display(cents):
    return f"{cents // 100}.{cents % 100:02d}"


def product(text):
    hit = PHONE.search(text)
    if hit:
        return (
            "iPhone "
            + hit[1]
            + " "
            + re.sub(r"(?i)promax", "Pro Max", hit[2] or "").title()
        ).strip()
    for name in [
        "旧机",
        "新机",
        "手机",
        "电脑",
        "耳机",
        "相机",
        "显卡",
        "键盘",
        "手表",
        "电动车",
        "平板",
        "房租",
        "货款",
        "设计费",
        "工资",
        "项目款",
    ]:
        if name in text:
            return name
    return ""


def figures(text):
    clean = PHONE.sub("手机", text)
    clean = re.sub(
        r"(?i)\d+\s*(?:GB|TB|G版|成新|英寸|寸|折)|\d{4}[-/.]\d{1,2}[-/.]\d{1,2}|\d{1,2}:\d\d",
        "",
        clean,
    )
    vals = []
    for m in NUMBER.finditer(clean):
        if len(m[0]) > 13:
            continue
        try:
            cents = money(m[0])
        except ValueError:
            continue
        if 0 < cents <= 999999999999:
            vals.append(cents)
    return vals


def proposal(kind, amount, merchant, category, when, note):
    return {
        "kind": kind,
        "amount": display(amount),
        "merchant": merchant,
        "category": category,
        "date": when.strftime("%Y-%m-%d %H:%M"),
        "note": note,
    }


def suggest(text, history, when):
    if not text or re.search(
        r"假如|假设|如果|打算|计划|预算|想买|取消交易|不要记|别记|付款失败|支付失败|未支付|待支付",
        text,
    ):
        return None
    text = text.replace("咸鱼", "闲鱼")
    past = "，".join(t.text for t in history[-4:] if t.role == "user")
    # Resolve a short correction only against the immediately preceding dialogue.
    if (
        "到账" in text
        and SETTLED.search(text)
        and not PENDING.search(text)
        and not figures(text)
        and past
    ):
        amounts = [
            figures(t.text)
            for t in history[-4:]
            if t.role == "user" and SALE.search(t.text) and PENDING.search(t.text)
        ]
        if amounts and amounts[-1]:
            text = (
                ("闲鱼" if "闲鱼" in past else "")
                + text
                + " "
                + display(amounts[-1][-1])
                + "元"
            )
    if not figures(text) and PENDING.search(text) and past:
        last_sale = next(
            (
                t.text
                for t in reversed(history)
                if t.role == "user" and SALE.search(t.text) and figures(t.text)
            ),
            None,
        )
        if last_sale:
            pieces = [
                s
                for s in re.split("[，。；]", last_sale)
                if SALE.search(s) and figures(s)
            ]
            if pieces:
                text = pieces[-1] + "，" + text
    if not figures(text) and (PENDING.search(text) or SETTLED.search(text)) and past:
        if not SETTLED.search(text) and not SALE.search(past):
            return None
        text = past + "，" + text
    if not (
        PENDING.search(text)
        or SETTLED.search(text)
        or SALE.search(text)
        or (BUY.search(text) and product(text))
    ):
        return None
    if any(
        w in text
        for w in (
            "美元",
            "美金",
            "日元",
            "欧元",
            "港币",
            "英镑",
            "$",
            "¥-",
            "万块",
            "万元",
        )
    ):
        return ("请补充实际人民币金额。", [])
    due = bool(PENDING.search(text))
    if (
        not SETTLED.search(text)
        and due
        and not SALE.search(text)
        and not "待收" in text
    ):
        return ("这笔还没有到账。是等别人付款给你，还是你买的东西没到货？", [])
    parts = [
        s
        for s in re.split(r"[，。；、！\n]|,(?!\d{3}(?:\D|$))|然后|同时", text)
        if s.strip()
    ]
    if len(parts) > 15:
        return ("请把交易拆成几条发，方便逐笔确认。", [])
    rows = []
    for idx, part in enumerate(parts):
        values = figures(part)
        if not values:
            continue
        if len(values) > 1:
            split = re.search(r"旧(?:机|手机)|转手|卖|闲鱼|出售", part)
            if split and split.start() > 0 and len(figures(part[: split.start()])) == 1:
                return suggest(
                    text.replace(
                        part, part[: split.start()] + "，" + part[split.start() :], 1
                    ),
                    history,
                    when,
                )
            return ("有多个金额，请把每笔金额和用途分开说。", [])
        amount = values[0]
        prior = parts[idx - 1] if idx and not figures(parts[idx - 1]) else ""
        after = (
            parts[idx + 1]
            if idx + 1 < len(parts) and not figures(parts[idx + 1])
            else ""
        )
        line = part
        if not (SALE.search(part) or BUY.search(part)):
            line = (prior if SALE.search(prior) or BUY.search(prior) else "") + part
            if not (SALE.search(line) or BUY.search(line)):
                line += after
        if re.search("不是|差价|净花|合计|相当于|一共", part):
            continue
        title = (
            product(part)
            or product(line)
            or (product(after) if BUY.search(after) else "")
        )
        if BUY.search(line) and not re.search("卖|出售|回款|收款|收入|收到", part):
            rows.append(
                proposal(
                    "expense",
                    amount,
                    title or "购物",
                    "数码产品" if title else "购物",
                    when,
                    "购买" + title,
                )
            )
        elif SALE.search(line) or SETTLED.search(line) or PENDING.search(line):
            channel = (
                "闲鱼" if "闲鱼" in text or ("闲鱼" in past and "到账" in text) else ""
            )
            sold = bool(channel or re.search("卖|出售|转手", line))
            cat = (
                "闲置出售"
                if sold
                else "工资"
                if re.search("工资|薪资", line)
                else "其他收入"
            )
            title = title or ("闲置物品" if sold else cat)
            name = (channel + " · " if channel else "") + title
            local_due = bool(PENDING.search(part + "，" + after))
            pending = local_due or (due and not SETTLED.search(part))
            rows.append(
                proposal(
                    "receivable" if pending else "income",
                    amount,
                    name,
                    cat,
                    when,
                    "等待买家收货后打款"
                    if pending and "到货" in text
                    else "待确认收款"
                    if pending
                    else "已收款",
                )
            )
        elif amount and len(figures(text)) > 1:
            return ("有一笔用途不明确，请分别说出买入和卖出的金额。", [])
    if not rows:
        if due or (product(text) and not figures(text)):
            return ("请补充实际成交金额和到账情况。", [])
        return None
    if len(rows) > 8:
        return ("请每次最多发八笔。", [])
    if due and len([r for r in rows if r["kind"] != "expense"]) > 1:
        return ("有多笔收款，请分开说明哪笔还没有到账。", [])
    if due and not any(r["kind"] == "receivable" for r in rows):
        return ("款项状态还不确定，请单独说明待收金额。", [])
    paid = sum(money(r["amount"]) for r in rows if r["kind"] == "expense")
    pending = sum(money(r["amount"]) for r in rows if r["kind"] == "receivable")
    if pending:
        note = "待收款不计收入，到账时确认。"
        if paid and paid >= pending:
            note += "全部到账后预计净花 " + display(paid - pending) + " 元。"
        return note, rows
    return "请核对收支方向，保存后才入账。", rows
