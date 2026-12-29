"""Playwright integration using two independent contexts and a temporary account DB."""

import tempfile
import threading
import time
from pathlib import Path
from urllib.parse import urlencode

import uvicorn
from playwright.sync_api import expect, sync_playwright

from preview import seed
from server import create_app

PW = "only-for-ui-test-8593"


def form(p, root, **fields):
    for name, value in fields.items():
        p.fill(f'{root} input[name="{name}"]:visible', value)
    p.click(root + " [type=submit]")


def code(page):
    page.wait_for_selector("#secret[open] code")
    result = page.inner_text("#secret code")
    assert len(result) >= 20
    page.check("#secret input")
    page.click("#secret .primary")
    expect(page.locator("#secret")).to_be_empty()
    return result


def run(browser, base, token):
    errors = []

    def page(width, theme):
        p = browser.new_page(
            viewport={"width": width, "height": 860}, color_scheme=theme
        )
        p.set_default_timeout(8500)
        p.on("pageerror", lambda err: errors.append(str(err)))
        p.goto(base)
        p.wait_for_selector("#to-legacy")
        return p

    def snap(p, name):
        assert p.evaluate("document.documentElement.scrollWidth<=innerWidth")
        p.screenshot(path="out/qa/" + name + ".png")

    a = page(1300, "light")
    snap(a, "account-login")
    a.click("#to-legacy")
    form(a, "#legacy-form", token=token)
    a.click("[data-nav=settings]")
    a.focus("#skip")
    expect(a.locator("#skip")).to_be_in_viewport()
    snap(a,"account-keyboard")
    a.click("#setup-open")
    form(a, "#sheet", username="demo_owner", display_name="演示管理员", password=PW)
    code(a)
    a.wait_for_selector("[data-focus=admin]")
    a.wait_for_selector("[data-focus=shortcut-on]")
    snap(a, "account-setup")
    expect(a.locator("#view-settings .setting:not(:has(> .tile))")).to_have_count(0)
    a.click("[data-focus=grant]")
    a.click("#sheet .grant-mode:has([value=custom])")
    # 文本框样式不能把开关拉长，底部按钮始终可见。
    assert a.evaluate("[...document.querySelectorAll('#sheet .switch')].every(x=>x.offsetWidth===46&&x.offsetHeight===28)")
    expect(a.locator("#sheet [type=submit]")).to_be_in_viewport(ratio=1)
    snap(a, "grant-sheet")
    a.click("#sheet .grant-mode:has([value=readonly])")
    form(a,"#sheet",name="示例只读助手",password=PW)
    assert code(a).startswith("money_agent_")
    expect(a.locator("#account")).to_contain_text("示例只读助手")
    a.locator("[data-focus^=agent]").first.click()
    expect(a.locator("[data-focus^=agent]")).to_have_count(0)
    # 测试一键「日常记账」快捷授权（全账本 + 不限时间 + 记账/改账/备注）
    a.click("[data-focus=grant]")
    a.click("#sheet .grant-mode:has([value=daily])")
    form(a, "#sheet", name="全能记账助手", password=PW)
    assert code(a).startswith("money_agent_")
    expect(a.locator("#account")).to_contain_text("全能记账助手")
    expect(a.locator("#account")).to_contain_text("全部账本 · 全部时间 · 记账 / 改账 / 备注")
    a.locator("[data-focus^=agent]").first.click()
    expect(a.locator("[data-focus^=agent]")).to_have_count(0)
    print("MCP web grant & revoke OK",flush=True)
    client = a.request.post(base + "/oauth/register", data={"client_name": "示例智能体", "redirect_uris": ["http://127.0.0.1/callback"]}).json()
    consent = browser.new_page(storage_state=a.context.storage_state())
    consent.set_default_timeout(8500)
    consent.on("pageerror", lambda err: errors.append(str(err)))
    for width, theme in ((1100, "dark"), (390, "light"), (320, "light")):
        consent.set_viewport_size({"width": width, "height": 720})
        consent.emulate_media(color_scheme=theme)
        consent.goto(base + "/oauth/authorize?" + urlencode({"response_type": "code", "client_id": client["client_id"], "redirect_uri": "http://127.0.0.1:4399/callback", "code_challenge": "a" * 43, "code_challenge_method": "S256"}))
        consent.click(".grant-mode:has([value=custom])")
        expect(consent.locator("button[type=submit]")).to_be_in_viewport(ratio=1)
        assert consent.evaluate("[...document.querySelectorAll('.switch')].every(x=>x.offsetWidth===46&&x.offsetHeight===28)")
        assert consent.evaluate("[...document.querySelectorAll('.icon use')].every(x=>document.querySelector(x.getAttribute('href')))")
        snap(consent, f"oauth-{width}-{theme}")
    consent.uncheck("[name=can_categorize]")
    expect(consent.locator("[name=can_edit]")).not_to_be_checked()
    consent.close()
    print("OAuth consent page OK", flush=True)
    # 在设置页换账本，账号区要跟着换。
    a.click("#rail-book")
    a.click("[data-focus=create]")
    form(a, "#sheet", name="演示公司")
    expect(a.locator("#rail-book")).to_contain_text("演示公司")
    expect(a.locator("#account")).to_contain_text("演示公司")
    a.click("#rail-book")
    a.locator("#sheet .book-item").first.click()
    expect(a.locator("#account")).not_to_contain_text("演示公司")
    expect(a.locator("#account")).to_contain_text("个人账本")
    # 触屏点菜单外面只关闭菜单，不能点中下面的内容。
    touch = browser.new_context(
        viewport={"width": 390, "height": 844},
        has_touch=True,
        storage_state=a.context.storage_state(),
    )
    t = touch.new_page()
    t.goto(base)
    t.tap("#view-overview .book-switch")
    expect(t.locator("#sheet.menu")).to_be_visible()
    add = t.locator(".nav-add").bounding_box()
    t.touchscreen.tap(add["x"] + add["width"] / 2, add["y"] + add["height"] / 2)
    expect(t.locator("#sheet")).not_to_be_visible()
    t.wait_for_timeout(400)
    expect(t.locator("#editor")).not_to_be_visible()
    touch.close()
    a.click("[data-focus=admin]")
    a.click("[data-focus=invite]")
    form(a, "#sheet", password=PW)
    invite = code(a)
    print("Owner setup and invitation OK", flush=True)
    b = page(360, "dark")
    b.click("#to-register")
    snap(b, "account-register")
    form(b, "#register-form", username="demo_member", password=PW, invite=invite)
    recovery = code(b)
    expect(b.locator("#view-overview")).to_contain_text("还没有流水")
    assert "房租" not in b.inner_text("body")
    b.click("[data-nav=settings]")
    b.click("[data-focus=rename]")
    form(b, "#sheet", display_name="演示成员")
    expect(b.locator("#account")).to_contain_text("演示成员")
    b.click("[data-focus=shortcut-on]")
    form(b, "#sheet", password=PW)
    code(b)
    b.click("[data-focus=shortcut-off]")
    form(b, "#sheet", password=PW)
    b.wait_for_selector("[data-focus=shortcut-off]", state="detached")
    b.click("[data-focus=password]")
    form(b, "#sheet", password=PW, new_password=PW + "b")
    b.wait_for_selector("#sheet", state="hidden")
    snap(b, "member-settings")
    print("Member profile, scoped shortcut, password OK", flush=True)
    a.reload()
    a.click('[aria-label="停用 demo_member"]')
    form(a, "#sheet", password=PW)
    a.wait_for_selector('[aria-label="启用 demo_member"]')
    snap(a, "account-admin")
    b.reload()
    b.wait_for_selector("#to-recover")
    a.click('[aria-label="启用 demo_member"]')
    form(a, "#sheet", password=PW)
    a.wait_for_selector('[aria-label="停用 demo_member"]')
    b.click("#to-recover")
    form(
        b,
        "#recover-form",
        username="demo_member",
        password=PW + "c",
        recovery_code=recovery,
    )
    assert code(b) != recovery
    b.click("[data-nav=settings]")
    b.click("[data-focus=delete]")
    form(b, "#sheet", password=PW + "c", confirm="注销账号")
    b.wait_for_selector("#to-register")
    a.reload()
    a.click("[data-nav=overview]")
    expect(a.locator(".cover-total")).not_to_have_text("¥0.00")
    assert not errors, errors
    print("Disable, enable, recover, delete and owner isolation OK")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as d, sync_playwright() as w:
        folder = Path(d)
        server = uvicorn.Server(
            uvicorn.Config(
                create_app(folder), host="127.0.0.1", port=0, log_level="error"
            )
        )
        seed(folder)
        thread = threading.Thread(target=server.run, daemon=True)
        thread.start()
        for _ in range(150):
            if server.started:
                break
            time.sleep(0.05)
        url = "http://127.0.0.1:" + str(server.servers[0].sockets[0].getsockname()[1])
        browser = w.chromium.launch(channel="chrome")
        try:
            run(browser, url, (folder / "owner.key").read_text().strip())
        finally:
            browser.close()
            server.should_exit = True
            thread.join(4)
