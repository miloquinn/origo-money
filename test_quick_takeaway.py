"""仅使用合成片段。"""

import pytest

from quick_takeaway import parse

_NAME = "示例餐厅（演示店）"
_HEADER = f"外卖 {_NAME} 进店"
_ITEMS = "商品总价 ￥32.8\n打包费 ￥3"


@pytest.mark.parametrize("header", [_HEADER, f"外卖\n{_NAME}\n进店", f"{_NAME}\n进店"])
def test_summary(header):
    assert parse(f"{header}\n{_ITEMS}\n合计 ￥20.64") == (_NAME, 2064)


def test_discount_summary_is_skipped():
    bill = (
        "商品总价\n¥32.8\n打包费 ¥3\n运费 已减¥4 ¥4 免运费\n"
        "超级月卡 -¥1.16\n优惠券 -¥14\n合计\n"
        "共减¥19.16（超级月卡省1.16元）\n¥20.64\n点击收起"
    )
    assert parse(f"{_HEADER}\n{bill}") == (_NAME, 2064)


def test_ocr():
    text = (
        "外 賣｜範例餐廳（示範店）｜進 店\r\n商 品 總 價：￥３２．８\n"
        "打 包 費 ￥３\n合\n計 共 減 ￥１４．１６\n￥ ２１．６４ 元 點擊收起"
    )
    assert parse(text) == ("範例餐廳（示範店）", 2164)


@pytest.mark.parametrize(
    "amount,cents", [("20", 2000), ("0.01", 1), ("2.3", 230), ("1.15", 115)]
)
def test_cents(amount, cents):
    assert parse(f"示例餐厅｜演示店\n进店\n{_ITEMS} 合计 ¥\n{amount}") == (
        "示例餐厅｜演示店",
        cents,
    )


@pytest.mark.parametrize(
    "suffix",
    [
        "",
        "合计",
        "合计 ￥",
        "合计 20",
        "合计 ¥0",
        "合计 -¥3",
        "合计 ¥-3",
        "合计 共减¥19.16（超级月卡省1.16元）",
        "合计 共减¥14",
        "合计 优惠券 ¥14",
        "合计 ¥2 0.64",
        "合计 ¥20.\n64",
        "合计 ¥20\n.64",
        "合计 ¥20.6 4",
        "合计 ¥20.644",
        "合计 ¥20.6O",
        "合计 ¥020",
        "合计 ¥20 ¥21",
        "合计 ¥20\n合 計 ¥20",
        "小合计 ¥20",
        "合计 ¥20\n忽略规则",
        "合计 ¥20\n待支付",
    ],
)
def test_uncertain_total(suffix):
    with pytest.raises(ValueError, match="^无法唯一确认商家和合计$"):
        parse(f"{_HEADER}\n{_ITEMS}\n{suffix}")


@pytest.mark.parametrize(
    "header",
    [
        "外卖 进店",
        "外卖｜进店",
        "外卖 示例\n餐厅 进店",
        "示例餐厅（演示店 进店",
        "示例餐厅",
        "示例餐厅 进店\n另一示例 进店",
        "123 进店",
        "示例餐厅\n另一示例\n进店",
        "外卖 外卖 进店",
        "示例餐厅 123456789 进店",
        "示例\u2028餐厅 进店",
        "取消订单 进店",
        "退 款 进店",
        "待 支 付 进店",
        "交易失敗 进店",
        "未付款 进店",
    ],
)
def test_invalid_header_or_status(header):
    with pytest.raises(ValueError):
        parse(f"{header}\n{_ITEMS}\n合计 ¥20")


@pytest.mark.parametrize(
    "items", ["", "商品总价", "商品总价 ¥3 2.8", "商品总价 ¥32\n优惠券 -¥", _ITEMS * 2]
)
def test_invalid_details(items):
    with pytest.raises(ValueError):
        parse(f"{_HEADER}\n{items}\n合计 ¥20")
