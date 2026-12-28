"""Read-only assistant. Local rules and on-device OCR text. Never persist chats here."""

import re
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from fastapi import Request
from pydantic import BaseModel, ConfigDict, Field

import books
import dialogue
from ledger import money, paid_by


class Turn(BaseModel):
    role: str = Field(pattern="^(user|assistant)$")
    text: str = Field(max_length=4000)


class Question(BaseModel):
    model_config = ConfigDict(extra="forbid")
    text: str = Field(max_length=4000)
    ocr: str = Field(default="", max_length=8000)
    history: list[Turn] = Field(default_factory=list, max_length=10)


def answer(text, drafts=None):
    return {"text": text, "drafts": drafts or []}


def decimal(n):
    return f"{'-' if n < 0 else ''}{abs(n) // 100}.{abs(n) % 100:02d}"


def moment(text, now):
    date = re.search(
        r"(20\d\d)[-/.年](\d{1,2})[-/.月](\d{1,2})日?(?:\s+(\d{1,2})[:：](\d\d))?", text
    )
    if date:
        y, m, d, h, i = date.groups()
        return datetime(int(y), int(m), int(d), int(h or 12), int(i or 0))
    return now - timedelta(days=2 if "前天" in text else 1 if "昨天" in text else 0)


# Only reconcile a single, completed refund. The status often repeats its value.
_DETAIL_DATE = (
    r"(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})日?\s*(\d{1,2}):(\d\d)(?::(\d\d))?(?!\d)"
)
_DETAIL_AMOUNT = r"(\d{1,9}(?:,\d{3})*(?:\.\d{1,2})?)(?![\d.,])"


def refund_detail(raw):
    text = raw.translate(str.maketrans("−－￥，：（）", "--¥,:()"))
    if not re.search("退款|退回", text):
        return None
    if not re.search("已退款|退款成功", text) or re.search(
        "退款中|退款失败|已撤销|待退款|退款申请中|支付失败|转账|退给客户", text
    ):
        return answer("退款状态待核对，未记账。请在记元中核对交易详情。")
    unclear = answer("检测到退款，未记账。请核对原付款和每笔退款。")
    prices = list(
        re.finditer(
            r"(?m)^[ \t]*-[ \t]*¥?[ \t]*" + _DETAIL_AMOUNT + r"[ \t]*元?[ \t]*$", text
        )
    )
    refunds = re.findall(r"(?:已退款|退款成功)\s*[:(]?\s*¥?\s*" + _DETAIL_AMOUNT, text)
    if (
        len(prices) != 1
        or not refunds
        or len(refunds) > 2
        or (
            len(refunds) == 2
            and not re.search(r"当前状态\s*:?\s*(?:已退款|退款成功)", text)
        )
        or text.count("退款记录") > 1
    ):
        return unclear

    def dates(label):
        return [
            datetime(*map(int, m.groups(default="0")))
            for m in re.finditer(label + r"\s*:?\s*" + _DETAIL_DATE, text)
        ]

    try:
        paid = money(prices[0][1])
        (returned,) = {money(v) for v in refunds}
        (original,) = dates(r"(?:支付时间|付款时间|交易时间)")
    except ValueError:
        return unclear
    if not 0 < returned <= paid:
        return unclear
    message = f"付款 ¥{decimal(paid)}，已退 ¥{decimal(returned)}，净支出 ¥{decimal(paid - returned)}。"
    # A completion or order timestamp elsewhere is not a refund timestamp.
    block = re.search(
        r"退款记录\s*[:>]?\s*(?:已退款|退款成功)\s*[:(]?\s*¥?\s*"
        + _DETAIL_AMOUNT
        + r"\s*元?\s*\)?\s*[>›〉]?\s*(?:退款时间\s*:?\s*)?"
        + _DETAIL_DATE,
        text,
    )
    if not block or len(re.findall(_DETAIL_DATE, text)) != 2:
        return answer(message + "请核对退款时间。")
    try:
        refunded = datetime(*map(int, block.groups(default="0")[1:]))
    except ValueError:
        return answer(message + "请核对退款时间。")
    if refunded < original:
        return answer(message + "请核对退款时间。")
    title = text[: prices[0].start()].strip().splitlines()
    name = title[-1].strip() if title else ""
    if (
        not name
        or len(name) > 60
        or re.search(r"支付时间|退款|交易单号|\d{6}|¥|:", name)
    ):
        return answer(message + "请核对商户。")

    def draft(kind, cents, stamp, category):
        return {
            "kind": kind,
            "amount": decimal(cents),
            "date": stamp.strftime("%Y-%m-%d %H:%M"),
            "merchant": name,
            "category": category,
            "note": "【待核对】退款详情",
        }

    return answer(
        message + "原付款已入账时，只保存退款。",
        [
            draft(
                "expense", paid, original, "充电出行" if "充电桩" in text else "其他"
            ),
            draft("refund", returned, refunded, "退款"),
        ],
    )


def parse(q, now, company):
    if q.ocr and (detail := refund_detail(q.ocr)):
        return detail
    text = (q.ocr or q.text).strip().replace("，", ",").replace("−", "-")
    if re.search(
        "待支付|支付失败|付款失败|交易失败|已撤销|交易关闭|未支付|待收款|退款中|未付款|已取消",
        text,
    ):
        return answer("这笔交易还没有确认完成，请核对付款状态。")
    amount = r"([0-9][0-9,]*(?:\.[0-9]{1,2})?)(?![\d.,])"
    explicit = re.findall(
        r"(?:实付(?:金额)?|付款金额|到账金额|支付金额|收款金额|退款金额)\s*[:：]?\s*[¥￥]?\s*"
        + amount,
        text,
    )
    values = explicit or [
        v
        for line in text.splitlines()
        if not re.search("优惠|折扣|余额|抵扣|立减|原价|红包|手续费", line)
        for v in re.findall(r"(?:[￥¥]|^[+-])\s*" + amount, line.strip())
    ]
    if not values:
        values = re.findall(amount + r"\s*(?:元|块)", text)
    if not values and not q.ocr:
        values = re.findall(r"(?:^|[^\d.])" + amount + r"\s*$", text)
    try:
        figures = {money(v) for v in values}
        if (
            len(figures) != 1
            or len(values) > 1
            or not 0 < next(iter(figures)) <= 999999999999
        ):
            raise ValueError
        cents = figures.pop()
        when = moment(text, now)
    except (ValueError, OverflowError):
        return answer(
            "没能确定单笔实付金额和日期。可以裁成一笔再发，或直接说「昨天午饭 28 元」。多笔截图可选自定义视觉模型。"
        )
    vendor = re.search(
        r"(?:商户(?:名称)?|商家(?:名称)?|付款给|交易对方|收款方|对方户名)\s*[:：]?\s*([^\n]+)",
        text,
    )
    merchant = vendor[1].strip() if vendor else ""
    if not merchant and q.ocr:
        hit = re.search(
            r"(?:支付成功|付款成功|交易成功)\s*\n([^\n]{2,60})\n\s*[￥¥]", text
        )
        merchant = hit[1].strip() if hit else ""
    if not q.ocr:
        merchant = re.sub(
            r"^(帮我)?(记一下|记一笔|记个账|记账|记录)?(今天|昨天|前天)?\s*", "", text
        )
        merchant = re.sub(
            r"[¥￥]?\s*" + re.escape(values[0]) + r"\s*[元块]?", "", merchant
        ).strip(" ，,。")
    kind, cat = "expense", "其他"
    for pattern, k, c in [
        (
            r"销售退款|退给客户",
            "sales_return" if company else "transfer",
            "销售退款" if company else "转账",
        ),
        (r"退款|退回", "refund", "退款"),
        (r"工资|薪资", "income", "工资"),
        (r"转账|还款|提现|充值", "transfer", "转账"),
        (r"收入|收款成功|到账|收到", "income", "其他收入"),
        (r"早餐|午饭|晚饭|咖啡|餐|面馆|奶茶|外卖|火锅|吃饭", "expense", "餐饮"),
        (r"地铁|公交|打车|滴滴|出行|高铁|停车", "expense", "交通"),
        (r"超市|购物|便利店|淘宝|京东", "expense", "购物"),
    ]:
        if re.search(pattern, text):
            kind, cat = k, c
            break
    channel = paid_by(text)
    note = (
        "【待核对】"
        + ("截图识别" if q.ocr else "对话记账")
        + (" · " + channel if channel else "")
    )
    return answer(
        "请核对金额、收支方向和时间。打开草稿后点保存才会入账。",
        [
            {
                "kind": kind,
                "amount": decimal(cents),
                "date": when.strftime("%Y-%m-%d %H:%M"),
                "merchant": merchant[:120] or "未标注商户",
                "category": cat,
                "note": note,
            }
        ],
    )


def attach(app, accounts):
    @app.post("/api/assistant")
    def local(request: Request, body: Question):
        now = datetime.now(ZoneInfo("Asia/Shanghai"))
        with books.scope(accounts, request) as (c, uid, book):
            accounts.limits.take(("assistant", uid), 40, 60)
            if not body.ocr and re.search(
                "多少|汇总|结余|账单|统计|开销|花了多少钱", body.text
            ):
                y = re.search(r"(20\d\d)年", body.text)
                m = re.search(r"(?<!\d)(1[012]|0?[1-9])月", body.text)
                year = int(y[1]) if y else now.year - int("去年" in body.text)
                period = str(year)
                if m:
                    period += f"-{int(m[1]):02d}"
                elif "上月" in body.text or "上个月" in body.text:
                    period = (now.replace(day=1) - timedelta(days=1)).strftime("%Y-%m")
                elif "年" not in body.text:
                    period = now.strftime("%Y-%m")
                sums = books.empty()
                for kind, total in c.execute(
                    "select kind,sum(cents) from entries where user_id=? and book_id=? and deleted=0 and time like ? group by kind",
                    (uid, book, period + "-%"),
                ):
                    sums[kind] = total
                income = sums["income"] - sums["sales_return"]
                net = sums["expense"] - sums["refund"]
                return answer(
                    f"{period} 的收入 {decimal(income)} 元，净支出 {decimal(net)} 元，结余 {decimal(income - net)} 元。已扣除退款，转账不计入收支。"
                )
        if not body.ocr:
            if re.search(
                "假如|假设|如果|打算|计划|预算|想买|取消交易|不要记|别记|付款失败|支付失败|未支付|待支付",
                body.text,
            ):
                return answer("这笔还没有确认发生，先不生成草稿。")
            try:
                result = dialogue.suggest(
                    body.text, body.history, moment(body.text, now)
                )
            except (ValueError, OverflowError):
                return answer("请再确认交易日期和金额。")
            if result:
                return answer(*result)
        return parse(body, now, book)
