import csv
import io
import json
import re
import zipfile
from datetime import datetime
from decimal import Decimal, InvalidOperation
from typing import Literal

from openpyxl import load_workbook
from pydantic import BaseModel, ConfigDict, Field, field_validator


class Entry(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    time: str
    kind: Literal["income", "expense", "refund", "transfer", "sales_return"]
    cents: int = Field(strict=True, gt=0, le=999999999999)
    merchant: str = Field(min_length=1, max_length=120)
    category: str = Field(min_length=1, max_length=32)
    note: str = Field(default="", max_length=500)

    @field_validator("time")
    @classmethod
    def normalize(cls, v):
        if not re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d(:\d\d)?", v):
            raise ValueError("日期格式错误")
        return datetime.fromisoformat(v).isoformat()


def money(value):
    try:
        raw = str(value).strip().replace("，", ",").strip("元 ￥¥")
        if not re.fullmatch(
            r"[+-]?(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\.[0-9]{1,2})?", raw
        ):
            raise ValueError
        d = Decimal(raw.replace(",", ""))
        if (
            not d.is_finite()
            or not 0 < abs(d) <= Decimal("9999999999.99")
            or d.as_tuple().exponent < -2
        ):
            raise ValueError
        return int(d * 100)
    except (InvalidOperation, ValueError, ArithmeticError):
        raise ValueError("金额无效") from None


WALLETS = "微信支付|支付宝|京东支付|京东白条|抖音支付|抖音月付|云闪付"
BANKS = {
    "工商": "工行",
    "农业": "农行",
    "中国": "中行",
    "建设": "建行",
    "交通": "交行",
    "招商": "招行",
    "邮政储蓄": "邮储",
    "邮储": "邮储",
    "浦发": "浦发",
    "中信": "中信银行",
    "光大": "光大银行",
    "民生": "民生银行",
    "兴业": "兴业银行",
    "平安": "平安银行",
    "广发": "广发银行",
}


def paid_by(text):
    """付款入口和实际出钱的银行，如“京东支付 · 工行”。没写明卡种，或写的是对方的卡时不猜。"""
    own = "\n".join(
        line
        for line in text.splitlines()
        if not re.search("收款|到账|提现|对方|付款给|商户|商家", line)
    )
    wallet = re.search(WALLETS, text)
    bank = re.search(
        "(" + "|".join(BANKS) + r")银行\s*(?:储蓄卡|信用卡|借记卡|[(（]\d{4})", own
    )
    return " · ".join(
        x for x in (wallet and wallet[0], bank and BANKS[bank[1]]) if x
    )


def records(data):
    if data.startswith(b"PK"):
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            if (
                len(z.infolist()) > 500
                or sum(i.file_size for i in z.infolist()) > 24000000
            ):
                raise ValueError("表格过大")
        wb = load_workbook(
            io.BytesIO(data), read_only=True, data_only=True, keep_links=False
        )
        try:
            if len(wb.worksheets) != 1:
                raise ValueError("请将账单工作表单独另存再导入")
            ws = wb.worksheets[0]
            if (ws.max_column or 0) > 80 or (ws.max_row or 0) > 20000:
                raise ValueError("表格过大")
            yield from ws.iter_rows(values_only=True, max_col=80)
        finally:
            wb.close()
    else:
        try:
            raw = data.decode("utf-8-sig")
        except UnicodeDecodeError:
            raw = data.decode("gb18030")
        # 支付平台常在长单号后加制表符，不能据此把 CSV 当成 TSV。
        delimiter = ","
        for line in raw.splitlines()[:25]:
            if ("时间" in line or "日期" in line) and "金额" in line:
                if line.count("\t") > line.count(","):
                    delimiter = "\t"
                break
        yield from csv.reader(io.StringIO(raw), delimiter=delimiter)


ALIASES = {
    "time": "交易时间 记账时间 日期时间 时间 日期 交易日期 消费时间 账单时间",
    "amount": "金额 金额(元) 金额（元） 交易金额 交易金额(元) 收支金额 消费金额 实付金额",
    "kind": "收/支 收支 收支类型 收支方式 类型 账单类型 交易类型",
    "merchant": "商户 商家 商户名称 商家名称 交易对方 交易对象 对方 名称 标题 商品 商品说明 消费项目",
    "category": "分类 类别 账单分类 支出分类 消费分类 一级分类 交易分类 交易类型",
    "note": "备注 说明 交易备注",
    "ref": "交易单号 交易订单号 订单号 交易号 流水号 账单ID 支付宝交易号",
    "status": "交易状态 订单状态 当前状态 状态",
}
KINDS = {
    "支出": "expense",
    "消费": "expense",
    "付款": "expense",
    "收入": "income",
    "收款": "income",
    "转账": "transfer",
    "不计收支": "transfer",
    "退款": "refund",
    "退回": "refund",
    "销售退款": "sales_return",
    "sales_return": "sales_return",
}


def parse(data, exclusions=None):
    cols = None
    result = []
    counts = {}
    for n, row in enumerate(records(data), 1):
        if n > 20000:
            raise ValueError("每次限两万行")
        values = ["" if v is None else str(v).strip() for v in row]
        if not any(values):
            continue
        if cols is None:
            cols = {
                k: values.index(h)
                for k, aliases in ALIASES.items()
                for h in [next((a for a in aliases.split() if a in values), None)]
                if h
            }
            if not {"time", "amount"} <= cols.keys():
                cols = None
                if n > 25:
                    break
            continue

        def get(k, values=values, cols=cols):
            return values[cols[k]] if k in cols and cols[k] < len(values) else ""

        status = get("status")
        direction = get("kind")
        if get("category") == "销售退款" and direction in ("支出", "退款", "退回"):
            direction = "销售退款"
        refund = get("category") in {"退款", "商户退款", "消费退款", "退款退货"} or get(
            "category"
        ).endswith("-退款")
        if refund and direction in {"收入", "不计收支", "/"}:
            direction = "退款"
        if direction == "/" and get("category") in {
            "零钱提现",
            "零钱充值",
            "充值",
            "提现",
        }:
            direction = "不计收支"
        if status in {
            "已关闭",
            "交易关闭",
            "支付失败",
            "交易失败",
            "已撤销",
            "已取消",
            "待付款",
            "待支付",
            "付款失败",
        }:
            if exclusions is not None:
                exclusions.append(n)
            continue
        if status not in {
            "",
            "已完成",
            "已支付",
            "支付成功",
            "交易成功",
            "付款成功",
            "收款成功",
            "成功",
            "已到账",
            "已收款",
            "已付款",
            "已支出",
            "已入账",
            "已存入零钱",
            "已存入余额",
        } and not (
            status in {"退款成功", "已退款", "已全额退款"}
            and direction in {"退款", "退回", "销售退款", "sales_return"}
        ):
            raise ValueError(f"第 {n} 行交易状态需要核对，请确认退款或未完成订单")
        try:
            amount = money(get("amount"))
            when = (
                get("time")
                .replace("/", "-")
                .replace("年", "-")
                .replace("月", "-")
                .replace("日", "")
                .replace("T", " ")
            )
            fmt = ["%Y-%m-%d", "%Y-%m-%d %H:%M", "%Y-%m-%d %H:%M:%S"][when.count(":")]
            time = datetime.strptime(when.strip(), fmt).isoformat()
            if "kind" not in cols and not get("amount").startswith(("+", "-")):
                raise ValueError
            kind = (
                KINDS[direction]
                if "kind" in cols
                else ("expense" if amount < 0 else "income")
            )
            item = Entry(
                time=time,
                kind=kind,
                cents=abs(amount),
                merchant=get("merchant") or get("category") or "未标注商户",
                category=(
                    get("category") if cols.get("category") != cols.get("kind") else ""
                )
                or "其他",
                note="" if get("note") == "/" else get("note"),
            )
        except (KeyError, ValueError, IndexError):
            raise ValueError(
                f"第 {n} 行日期、金额、收支或商户有误，请修正后重试。未导入任何行"
            ) from None
        ref = get("ref")
        if ref in ("/", "-", "无"):
            ref = ""
        key = json.dumps(
            ["id", ref, kind]
            if ref
            else ["row", time, kind, item.cents, item.merchant],
            ensure_ascii=False,
        )
        counts[key] = counts.get(key, 0) + 1
        result.append((item, key if ref else key + ":" + str(counts[key]), bool(ref)))
    if not result and not exclusions:
        raise ValueError("未发现流水，请检查时间、金额、收支、商户列")
    return result
