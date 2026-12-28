"""Exercise two isolated sessions against a disposable server; requires local Chrome."""

import tempfile
import threading
import time
from datetime import date
from pathlib import Path

import uvicorn
from playwright.sync_api import expect, sync_playwright

from preview import seed
from server import create_app


def check(root):
    folder = Path(root)
    app = create_app(folder)
    token = (folder / "owner.key").read_text().strip()
    server = uvicorn.Server(
        uvicorn.Config(app, host="127.0.0.1", port=0, log_level="error")
    )
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    for _ in range(100):
        if server.started:
            break
        time.sleep(0.05)
    url = "http://127.0.0.1:" + str(server.servers[0].sockets[0].getsockname()[1])
    errors = []
    shots = Path("out/qa")
    shots.mkdir(parents=True, exist_ok=True)

    def shot(p, name):
        p.wait_for_timeout(400)
        assert p.evaluate("document.documentElement.scrollWidth<=innerWidth"), name
        p.screenshot(path=shots / (name + ".png"))

    with sync_playwright() as w:
        browser = w.chromium.launch(channel="chrome")

        def login(width, height, theme):
            p = browser.new_page(
                viewport={"width": width, "height": height}, color_scheme=theme
            )
            p.set_default_timeout(10000)
            p.on("pageerror", lambda error: errors.append(str(error)))
            p.goto(url)
            p.click("#to-legacy")
            p.fill("#token", token)
            p.click("#login-submit")
            p.wait_for_selector("#app")
            return p

        phone = login(390, 844, "light")
        shot(phone, "empty")
        seed(folder)
        desktop = login(1400, 930, "light")
        shot(desktop, "desktop")
        phone.reload()
        phone.wait_for_selector(".cover-total")
        shot(phone, "phone")
        phone.emulate_media(color_scheme="dark")
        shot(phone, "dark")

        def choose(p, name, picture=None):
            p.click("#f-category")
            if picture:
                shot(p, picture)
            p.fill("#categories-query", name)
            p.press("#categories-query", "Enter")
            if p.locator("#category-form").is_visible():
                p.click("#category-icons [data-key=star]")
                p.click("#category-save")
            expect(p.locator("#categories")).to_be_hidden()
            expect(p.locator("#category-name")).to_have_text(name)

        def net(p):
            return round(
                float(p.inner_text(".cover-total").replace("¥", "").replace(",", ""))
                * 100
            )

        base = net(desktop)
        assert net(phone) == base
        phone.click("#month-prev")
        assert net(phone) != base
        phone.click("#month-next")
        phone.click("[data-action=new]:visible")
        phone.fill("#f-amount", "17.25")
        phone.fill("#f-merchant", "双端验证")
        choose(phone, "测试", "categories")
        shot(phone, "editor")
        phone.click("#editor-save")
        phone.wait_for_selector("#editor", state="hidden")
        desktop.reload()
        assert net(desktop) == base + 1725
        desktop.click("[data-nav=ledger]")
        desktop.locator(".entry").filter(has_text="双端验证").first.click()
        desktop.fill("#f-amount", "28.10")
        desktop.fill("#f-merchant", "长商户名称与金额换行检查" * 9)
        shot(desktop, "editdesk")
        desktop.click("#editor-save")
        desktop.wait_for_selector("#editor", state="hidden")
        phone.reload()
        assert net(phone) == base + 2810
        phone.click("[data-nav=ledger]")
        phone.set_viewport_size({"width": 320, "height": 680})
        shot(phone, "narrow")
        phone.locator(".entry").filter(has_text="长商户").first.click()
        phone.fill("#f-amount", "39.95")
        phone.click("#editor-save")
        phone.wait_for_selector("#editor", state="hidden")
        desktop.goto(url + "/#overview")
        desktop.reload()
        assert net(desktop) == base + 3995
        desktop.click("[data-nav=import]")
        today = date.today().strftime("%Y-%m")
        candidate = {
            "name": "复核.csv",
            "mimeType": "text/csv",
            "buffer": f"时间,收支,金额,商户,分类\n{today}-01 09:30,支出,2450,公寓,居住".encode(),
        }
        for view in (desktop, phone):
            view.click("[data-nav=import]")
            view.set_input_files("#import-file", candidate)
            box = view.locator(".review-pairs input")
            expect(box).not_to_be_checked()
            expect(view.get_by_role("button", name="导入 0 笔")).to_be_disabled()
            view.wait_for_timeout(3500 if view == phone else 150)
            view.locator("#import-result").scroll_into_view_if_needed()
            assert not view.locator("#import-result").inner_text().endswith("\n0")
            shot(view, "import-" + str(view.viewport_size["width"]))
            box.check()
            expect(view.get_by_role("button", name="导入 1 笔")).to_be_enabled()
            view.get_by_role("button", name="取消", exact=True).click()
        phone.click("[data-nav=ledger]")
        desktop.set_input_files(
            "#import-file",
            {
                "name": "账单.csv",
                "mimeType": "text/csv",
                "buffer": "时间,金额,收支,商户,分类\n2026-05-04,7.77,支出,文具铺,文具".encode(),
            },
        )
        desktop.get_by_role("button", name="导入 1 笔").click()
        expect(desktop.locator("#import-result")).to_contain_text("已导入 1 笔")
        phone.locator(".entry").filter(has_text="长商户").first.click()
        phone.click("#delete-ask")
        phone.click("#delete-yes")
        phone.wait_for_selector("#editor", state="hidden")
        desktop.goto(url + "/#overview")
        desktop.reload()
        assert net(desktop) == base
        # Commit the first request but lose both the response and the reconciliation GET.
        desktop.click("[data-action=new]:visible")
        desktop.fill("#f-amount", "1.23")
        desktop.fill("#f-merchant", "重试演示")
        choose(desktop, "测试")
        sent = []

        def lost_response(route):
            if route.request.method == "POST":
                sent.append(route.request.post_data_json["request_id"])
                if len(sent) == 1:
                    assert route.fetch().ok
                    return route.abort()
            elif len(sent) == 1:
                return route.abort()
            route.continue_()

        desktop.route("**/api/entries", lost_response)
        desktop.click("#editor-save")
        expect(desktop.locator("#editor-error")).to_be_visible()
        desktop.fill("#f-amount", "2.34")
        desktop.click("#editor-save")
        expect(desktop.locator("#editor-error")).to_contain_text("已处理")
        assert len(sent) == 2 and sent[0] == sent[1]
        desktop.unroute("**/api/entries", lost_response)
        phone.goto(url + "/#overview")
        phone.reload()
        assert net(phone) == base + 123
        print("Lost response and edited retry: one entry")
        assert not errors, errors
        print(
            "UI PASS: net cents",
            base,
            "->",
            base + 1725,
            "->",
            base + 2810,
            "->",
            base + 3995,
            "->",
            base,
        )
        browser.close()
    server.should_exit = True
    thread.join(4)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as folder:
        check(folder)
