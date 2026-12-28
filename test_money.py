import io
from concurrent.futures import ThreadPoolExecutor

import pytest
from fastapi.testclient import TestClient
from openpyxl import Workbook

from ledger import paid_by, parse
from server import create_app


@pytest.fixture
def clients(tmp_path, monkeypatch):
    monkeypatch.delenv("MONEY_AI_KEY", raising=False)
    app = create_app(tmp_path)

    def client(key):
        return TestClient(
            app,
            headers={
                "Authorization": "Bearer "
                + (tmp_path / (key + ".key")).read_text().strip()
            },
        )

    return client("owner"), client("shortcut"), TestClient(app)


path = "/api/entries"
entry = {
    "time": "2026-12-01T12:00:00",
    "kind": "expense",
    "cents": 1250,
    "merchant": "面馆",
    "category": "餐饮",
}
header = "时间,收支,交易对方,金额(元),分类,交易单号\n"
row = "2026/12/01 12:00,支出,面馆,12.50,餐饮,\n"


def send(client, data, commit=True):
    return client.post(
        "/api/import",
        params={"commit": commit},
        files={"file": ("sample.csv", data.encode())},
    )


def test_access(clients):
    c, s, anon = clients
    for other in (s, anon):
        assert other.get(path).status_code == 401
        assert send(other, header + row).status_code == 401
    assert c.post("/api/shortcut", json={}).status_code == 401
    for origin in (
        "capacitor://localhost",
        "https://localhost",
        "https://other.invalid",
    ):
        r = anon.options(
            path,
            headers={
                "Origin": origin,
                "Access-Control-Request-Method": "POST",
                "Access-Control-Request-Headers": "authorization,content-type",
            },
        )
        assert (r.status_code == 200) == ("localhost" in origin)


def test_edit_conflict(clients):
    c, *_ = clients
    assert c.post(path, json=entry).json()["version"] == 1
    with ThreadPoolExecutor(2) as pool:
        rs = list(
            pool.map(
                lambda n: c.put(path + "/1", json=dict(entry, version=1, cents=n)),
                [100, 200],
            )
        )
    assert sorted(r.status_code for r in rs) == [200, 409]
    assert c.delete(path + "/1?version=1").status_code == 409
    assert c.get(path).json()[0]["version"] == 2
    assert c.delete(path + "/1?version=2").status_code == 200
    assert not c.get(path).json()


@pytest.mark.parametrize(
    "change",
    [
        {"cents": 0},
        {"cents": 1.1},
        {"cents": True},
        {"kind": "other"},
        {"time": "2026-02-30T09:00"},
        {"merchant": "  "},
        {"source": "shortcut"},
    ],
)
def test_bad_inputs(clients, change):
    assert clients[0].post(path, json={**entry, **change}).status_code == 422


def test_preview_reimport(clients):
    c, *_ = clients
    data = header + row * 2
    assert send(c, data, False).json()["added"] == 2
    assert not c.get(path).json()
    assert send(c, data).json()["added"] == 2
    assert c.put(path + "/1", json=dict(entry, version=1, cents=80)).status_code == 200
    assert c.delete(path + "/2?version=1").status_code == 200
    assert send(c, data).json()["skipped"] == 2
    assert [e["cents"] for e in c.get(path).json()] == [80]
    assert send(c, header + row * 3).json()["added"] == 1


def test_import_atomic(clients):
    c, *_ = clients
    for val in ("12.333", "1e9999999999", "NaN", "-", "0.0001"):
        assert send(c, header + row + row.replace("12.50", val)).status_code == 422
    assert not c.get(path).json()
    c.post(path, json=entry)
    assert len(send(c, header + row, False).json()["similar"]) == 1


def test_xlsx():
    b = io.BytesIO()
    wb = Workbook()
    wb.active.append(header.strip().split(","))
    wb.active.append(["2026-12-02", "收入", "公司", 123.45, "薪资", "1001"])
    wb.save(b)
    assert parse(b.getvalue())[0][0].cents == 12345


def test_shortcut(clients):
    c, s, _ = clients

    def capture(text, key="capture_1"):
        return s.post("/api/shortcut", json={"request_id": key, "text": text})

    for text in (
        "支付成功 ¥20 ¥30 商户：超市",
        "支付失败 ¥30 商户：超市",
        "退款成功 ¥30",
    ):
        assert capture(text).status_code == 422
    text = "支付成功\n¥18.50\n商户：美宜佳"
    assert capture(text).status_code == 200
    assert capture(text).status_code == 200
    assert capture(text, "capture_2").status_code == 409
    assert [e["cents"] for e in c.get(path).json()] == [1850]


def test_paid_by(clients):
    c, s, _ = clients
    assert paid_by("京东支付\n付款方式 工商银行储蓄卡(1234)") == "京东支付 · 工行"
    assert paid_by("抖音支付 零钱") == "抖音支付"
    assert paid_by("收款方 中国银行食堂") == ""
    assert paid_by("收款方：张三 工商银行(1234)\n付款方式 支付宝") == "支付宝"
    assert paid_by("云闪付 工商银行信用卡") == "云闪付 · 工行"
    text = "抖音支付\n支付成功\n¥9.90\n商户：书店\n付款方式：招商银行信用卡(1234)"
    r = s.post("/api/shortcut", json={"request_id": "douyin_1", "text": text})
    assert r.status_code == 200
    assert [e["note"] for e in c.get(path).json()] == ["抖音支付 · 招行"]


def test_status_dedupe(clients):
    c = clients[0]
    columns = "时间,收支,交易对方,金额(元),分类,交易单号,支付方式,交易状态\n"
    current = "2026/12/01 12:00,支出,面馆,12.50,餐饮,001,微信,交易成功\n"
    r = send(
        c,
        columns
        + current
        + current.replace("交易成功", "支付失败")
        + current.replace("交易成功", "交易关闭"),
    ).json()
    assert (r["added"], r["skipped"]) == (1, 2)
    assert send(c, columns + current.replace("微信", "现金")).json()["added"] == 0
    assert (
        "变动"
        in send(c, columns + current.replace("12.50", "120.50")).json()["warnings"][0]
    )
    assert send(c, columns + current.replace("交易成功", "部分退款")).status_code == 422
    assert send(c, columns + current.replace("12.50", '"12,34"')).status_code == 422


def test_manual_retry_and_cors(clients):
    c, _, anon = clients
    data = dict(entry, request_id="one_request")
    assert c.post(path, json=data).json() == c.post(path, json=data).json()
    assert c.post(path, json=dict(data, cents=9)).status_code == 409
    assert len(c.get(path).json()) == 1
    r = anon.get(path, headers={"Origin": "capacitor://localhost"})
    assert (
        r.status_code == 401
        and r.headers["access-control-allow-origin"] == "capacitor://localhost"
    )


def test_payable(clients):
    c, s, _ = clients

    def sendone(text, key):
        return s.post(
            "/api/shortcut",
            json={
                "request_id": key,
                "text": "支付成功\n商户：面馆\n付款时间 2026-11-03 11:15\n" + text,
            },
        )

    assert sendone("优惠 ¥5.00", "receipt1").status_code == 422
    assert sendone("付款金额 100.00元\n优惠 ¥5.00", "receipt2").status_code == 200
    assert sendone("实付：1，234.56元", "receipt3").status_code == 200
    assert sendone("实付：12,34元", "receipt4").status_code == 422
    rows = c.get(path).json()
    assert [r["cents"] for r in rows] == [123456, 10000]
    assert rows[0]["time"] == "2026-11-03T11:15:00"


def test_review_nearby(clients):
    c = clients[0]
    c.post(path, json=entry)
    preview = send(c, header + row, False).json()
    assert (
        preview["added"] == 0
        and preview["similar"][0]["previous"]["merchant"] == "面馆"
    )
    assert send(c, header + row).json()["skipped"] == 1

    def accept(revision):
        return c.post(
            "/api/import?commit=true",
            data={"include": "0", "revision": str(revision)},
            files={"file": ("sample.csv", (header + row).encode())},
        )

    c.post(path, json=dict(entry, cents=1))
    assert accept(preview["revision"]).status_code == 409
    updated = send(c, header + row, False).json()
    result = accept(updated["revision"]).json()
    assert result["added"] == 1 and result["month"] == "2026-12"
    assert send(c, header + row).json()["skipped"] == 1


def test_short_receipt(clients):
    c, s, _ = clients
    c.post(path, json=entry)
    r = s.post(
        "/api/shortcut",
        json={"text": "微信支付成功\n面馆\n￥15.00", "request_id": "ios-12345"},
    )
    assert r.status_code == 200 and "餐饮" in r.json()["message"]


def test_provider_exports_and_overlap(clients):
    c, s, _ = clients
    wb = Workbook()
    ws = wb.active
    ws.append(["微信支付账单明细"])
    ws.append(
        [
            "交易时间",
            "交易类型",
            "交易对方",
            "商品",
            "收/支",
            "金额(元)",
            "支付方式",
            "当前状态",
            "交易单号",
            "商户单号",
            "备注",
        ]
    )
    ws.append(
        [
            "2026-12-01 12:00:01",
            "商户消费",
            "面馆",
            "牛肉面",
            "支出",
            "¥12.50",
            "零钱",
            "支付成功",
            "0001234567890123456789",
            "00001",
            "/",
        ]
    )
    ws.append(
        [
            "2026-12-01 13:00:01",
            "退款",
            "商家",
            "午饭",
            "收入",
            "¥1.20",
            "零钱",
            "退款成功",
            "0009876",
            "/",
            "/",
        ]
    )
    stream = io.BytesIO()
    wb.save(stream)

    def wx(commit):
        return c.post(
            "/api/import",
            params={"commit": commit},
            files={"file": ("微信.xlsx", stream.getvalue())},
        )

    assert s.post(
        "/api/shortcut",
        json={
            "text": "支付成功\n商户：面馆\n付款时间 2026-12-01 12:00\n实付：12.50",
            "request_id": "iphone-test",
        },
    ).is_success
    preview = wx(False).json()
    assert preview["similar"][0]["previous"]["source"] == "shortcut"
    assert preview["rows"][0]["kind"] == "refund"
    assert wx(True).json()["added"] == 1
    assert wx(True).json()["added"] == 0
    assert len(c.get(path).json()) == 2


def test_alipay_csv_with_tabs_and_preamble(clients):
    c = clients[0]
    csv = (
        "支付宝交易明细\r\n交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注,\r\n"
        "2026-12-01 13:30:00,餐饮美食,面馆,*,面,支出,12.50,余额,交易成功,0001234567890123456789\t,00001\t,,\r\n"
        "2026-12-01 14:30:00,交通,地铁,*,地铁,支出,2.00,余额,交易关闭,0009999\t,00002\t,,\r\n"
    )

    def upload(commit):
        return c.post(
            "/api/import",
            params={"commit": commit},
            files={"file": ("支付宝.csv", csv.encode("gb18030"))},
        ).json()

    assert upload(False)["rows"][0]["category"] == "餐饮美食"
    assert not c.get(path).json()
    result = upload(True)
    assert result["added"] == result["skipped"] == 1
    assert upload(True)["added"] == 0
    assert (
        parse("时间\t收支\t商户\t金额\n2026-12-01\t支出\t面馆\t12.50".encode())[0][
            0
        ].cents
        == 1250
    )


def test_refund_and_private_notes():
    data = "交易时间,交易类型,交易对方,收/支,金额,当前状态,备注\n2026-12-01,退款,,收入,2.50,已完成,个人备注\n"
    item = parse(data.encode())[0][0]
    assert (
        item.kind == "refund" and item.merchant != item.note and item.note == "个人备注"
    )


def test_concurrent_duplicate_confirmation(clients):
    c, _, _ = clients
    drafts = [dict(entry, request_id=f"payment_{i}") for i in range(2)]
    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(lambda d: c.post(path, json=d), drafts))
    assert sorted(r.status_code for r in results) == [200, 409]
    i = next(i for i, r in enumerate(results) if r.status_code == 409)
    warning = results[i].json()
    assert warning["duplicate"] == results[1 - i].json()
    assert len(c.get(path).json()) == 1
    new = dict(drafts[i], confirmed_duplicate=warning["confirmation"])
    assert c.post(path, json=dict(new, merchant="换了商家")).status_code == 409
    assert c.post(path, json=dict(new, request_id="payment_new")).status_code == 409
    second = c.post(path, json=new)
    assert second.status_code == 200
    assert c.post(path, json=drafts[i]).json() == second.json()
    assert len(c.get(path).json()) == 2


def test_duplicate_window_and_different_kinds(clients):
    c, s, _ = clients
    original = c.post(path, json=entry).json()
    other = dict(entry, time="2026-12-01T12:01:00", merchant="商户二")
    r = c.post(path, json=other)
    assert r.status_code == 409
    assert c.post(path, json=dict(other, time="2026-12-01T11:59:00")).status_code == 409
    assert c.post(path, json=dict(other, kind="income")).status_code == 200
    assert c.post(path, json=dict(other, time="2026-12-01T12:01:01")).status_code == 200
    # A second matching record invalidates the original confirmation.
    assert (
        c.post(
            path, json=dict(other, confirmed_duplicate=r.json()["confirmation"])
        ).status_code
        == 409
    )
    assert c.delete(path + f"/{original['id']}?version=1").status_code == 200
    assert c.post(path, json=entry).status_code == 200
    r = s.post(
        "/api/shortcut",
        json={
            "text": "支付成功\n商户：小吃店\n￥12.50\n支付时间 2026-12-01 12:00:30",
            "request_id": "shortcut_one",
        },
    )
    assert (
        r.status_code == 409
        and "未记入" in r.json()["message"]
        and "duplicate" not in r.json()
    )


def test_shortcut_requires_explicit_https_model(clients, monkeypatch):
    from unittest.mock import Mock

    _, shortcut, _ = clients
    http = Mock()
    monkeypatch.setattr("server.httpx.Client", http)
    monkeypatch.setenv("MONEY_AI_KEY", "test-only")
    monkeypatch.setenv("MONEY_AI_MODEL", "example")
    for index, url in enumerate(("", "http://example.invalid/v1/chat/completions")):
        monkeypatch.setenv("MONEY_AI_URL", url)
        assert shortcut.post(
            "/api/shortcut",
            json={
                "request_id": f"shortcut_{index}",
                "text": f"支付成功\n¥{index + 1}.50\n商户：超市",
            },
        ).is_success
    http.assert_not_called()


def test_partial_refund_preview_only(clients):
    c, s, _ = clients
    text = "示例商店\n−12.00\n退款记录\n已退款￥1.57\n2026年3月8日 02:33:55\n当前状态 已退款(¥1.57)\n支付时间 2026年3月7日 19:36:20\n商户单号 1234567890123456"

    def check(raw):
        r = s.post("/api/shortcut", json={"text": raw, "request_id": "refund_1"})
        assert r.status_code == 422
        return r.json()["message"]

    assert "净支出 ¥10.43" in check(text)
    assert "净支出 ¥0.00" in check(text.replace("1.57", "12.00"))

    def drafts(raw):
        r = c.post("/api/assistant", json={"text": "", "ocr": raw})
        assert r.status_code == 200 and "1234567890123456" not in r.text
        return r.json()["drafts"]

    assert [(x["kind"], x["amount"], x["date"]) for x in drafts(text)] == [
        ("expense", "12.00", "2026-03-07 19:36"),
        ("refund", "1.57", "2026-03-08 02:33"),
    ]
    for raw in (
        text.replace("1.57", "15.00"),
        text.replace("¥1.57", "¥1.56"),
        text.replace("已退款", "退款中"),
        text + "\n−10.00",
        text.replace("2026年3月8日", "无日期"),
        text.replace("2026年3月8日", "订单完成时间 2026年3月8日"),
        text + "\n退款记录 已退款¥1.57",
    ):
        assert not drafts(raw)
        check(raw)
    assert not c.get(path).json()
