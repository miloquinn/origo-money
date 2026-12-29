"""从本地外卖片段提取待确认信息。付款状态由调用方确认。"""

import re

_ERROR = "无法唯一确认商家和合计"
_LABELS = str.maketrans(
    "賣進總價計減點擊運費優級滿敗關閉單異貨還裝務紅",
    "卖进总价计减点击运费优级满败关闭单异货还装务红",
)
_WIDTH = str.maketrans("０１２３４５６７８９．￥：－−（）", "0123456789.¥:--()")
_UNSAFE = re.compile(
    r"取消|退款|退[单回货费还]|已退|售[后後]|失败|失效|未成功|不成功|"
    r"待付|待支|待[结結]算|未付|未支|(?:去|立即|等待|尚未)(?:支付|付款)|"
    r"支付中|付款中|未完成|未扣款|拒付|超[时時]|关闭|异常|已作[废廢]|撤[销銷]"
)
_NUMBER = r"(?:0|[1-9][0-9]{0,7})(?:\.[0-9]{1,2})?"
_PRICE = rf"¥{_NUMBER}元?"
# 仅跳过有明确标签的费用和优惠，不从明细推算实付。
_DETAIL = re.compile(
    rf"(?:打包费|包装费|运费|配送费|餐盒费|服务费):?(?:已减{_PRICE})?(?:{_PRICE}(?:免运费)?|免运费)"
    rf"|(?:超级月卡|月卡|优惠券|红包|满减|商家优惠|平台优惠|优惠):?-{_PRICE}"
)
_TOTAL = re.compile(
    rf":?(?:共减{_PRICE}(?:\(超级月卡省¥?{_NUMBER}元\))?)?"
    rf"¥(?P<amount>{_NUMBER})元?(?:点击收起|收起)?"
)


def _merchant(header: str) -> str:
    header = re.sub(r"^外\s*[卖賣]", "", header.strip()).strip().strip("|｜").strip()
    if len(header.splitlines()) != 1 or not 2 <= len(header) <= 100:
        raise ValueError(_ERROR)
    name = " ".join(header.split())
    if not re.fullmatch(r"[\u3400-\u9fffA-Za-z0-9０-９ &·.'’()（）\-｜|]+", name):
        raise ValueError(_ERROR)
    if not re.search(r"[\u3400-\u9fffA-Za-z]", re.split(r"[（(|｜]", name)[0]):
        raise ValueError(_ERROR)
    if re.search(r"\d\s+\d|\d{7,}|外\s*[卖賣]|订单号|訂單號|手机号|手機號", name):
        raise ValueError(_ERROR)
    if not re.fullmatch(
        r"[^()（）|｜]+(?:[|｜][^()（）|｜]+)?(?:（[^（）()]+）|\([^（）()]+\))?", name
    ):
        raise ValueError(_ERROR)
    return name


def parse(text: str) -> tuple[str, int]:
    """返回商家和合计分值。无法确认时只给固定错误，不回显输入。"""
    if not isinstance(text, str) or not 0 < len(text) <= 4000:
        raise ValueError(_ERROR)
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    compact = "".join(text.split()).translate(_LABELS)
    if _UNSAFE.search(compact) or any(
        compact.count(label) != 1 for label in ("进店", "商品总价", "合计")
    ):
        raise ValueError(_ERROR)
    parts = re.split(r"[进進]\s*店", text)
    if len(parts) != 2:
        raise ValueError(_ERROR)
    header, bill = parts
    name = _merchant(header)
    bill = bill.translate(_LABELS).translate(_WIDTH)
    # 去掉 OCR 标签空白之前，先拒绝跨空白拼接的数字或小数点。
    if re.search(r"[\d.]\s+[\d.]", bill):
        raise ValueError(_ERROR)
    details, _, total = "".join(bill.split()).partition("合计")
    start = re.match(rf"商品总价:?{_PRICE}", details)
    if not start:
        raise ValueError(_ERROR)
    pos = start.end()
    while pos < len(details):
        item = _DETAIL.match(details, pos)
        if not item:
            raise ValueError(_ERROR)
        pos = item.end()
    match = _TOTAL.fullmatch(total)
    if not match:
        raise ValueError(_ERROR)
    whole, _, fraction = match["amount"].partition(".")
    cents = int(whole) * 100 + int(fraction.ljust(2, "0"))
    if cents <= 0:
        raise ValueError(_ERROR)
    return name, cents
