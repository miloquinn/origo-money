"""Playwright integration using two independent contexts and a temporary account DB."""

import tempfile
import threading
import time
from pathlib import Path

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
    a.click("[data-focus=grant]")
    form(a,"#sheet",name="示例只读助手",password=PW)
    assert code(a).startswith("money_agent_")
    expect(a.locator("#account")).to_contain_text("示例只读助手")
    a.locator("[data-focus^=agent]").first.click()
    expect(a.locator("[data-focus^=agent]")).to_have_count(0)
    print("MCP web grant & revoke OK",flush=True)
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
