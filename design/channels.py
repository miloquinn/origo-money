"""支付渠道小标。运行 .venv/bin/python design/channels.py 后同时更新安卓、iOS 和网页，需要本机 Chrome。

抖音用音符标，京东用红底「京」字。微信和支付宝沿用现有图片。
"""

import json
from pathlib import Path

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[1]
NOTE = "M12.525.02c1.31-.02 2.61-.01 3.91-.02.08 1.53.63 3.09 1.75 4.17 1.12 1.11 2.7 1.62 4.24 1.79v4.03c-1.44-.05-2.89-.35-4.2-.97-.57-.26-1.1-.59-1.62-.93-.01 2.92.01 5.84-.02 8.75-.08 1.4-.54 2.79-1.35 3.94-1.31 1.92-3.58 3.17-5.91 3.21-1.43.08-2.86-.31-4.08-1.03-2.02-1.19-3.44-3.37-3.65-5.71-.02-.5-.03-1-.01-1.49.18-1.9 1.12-3.72 2.58-4.96 1.66-1.44 3.98-2.13 6.15-1.72.02 1.48-.04 2.96-.04 4.44-.99-.32-2.15-.23-3.02.37-.63.41-1.11 1.04-1.36 1.75-.21.51-.15 1.07-.14 1.61.24 1.64 1.82 3.02 3.5 2.87 1.12-.01 2.19-.66 2.77-1.61.19-.33.4-.67.41-1.06.1-1.79.06-3.57.07-5.36.01-4.03-.01-8.05.02-12.07z"


def layer(x, y, color):
    return f'<path transform="translate({26 + x} {24 + y}) scale(2.9)" fill="{color}" d="{NOTE}"/>'


MARKS = {
    "douyin_pay": '<rect width="120" height="120" rx="26" fill="#161823"/>'
    + layer(-3, -2, "#25f4ee")
    + layer(3, 2, "#fe2c55")
    + layer(0, 0, "#fff"),
    "jd_pay": '<rect width="120" height="120" rx="26" fill="#e1251b"/><text x="60" y="89" text-anchor="middle" font-family="PingFang SC" font-weight="600" font-size="82" fill="#fff">京</text>',
}

if __name__ == "__main__":
    with sync_playwright() as w:
        page = w.chromium.launch(channel="chrome").new_page(viewport={"width": 120, "height": 120})
        for name, body in MARKS.items():
            page.set_content(f'<style>body{{margin:0}}svg{{display:block}}</style><svg width="120" height="120" viewBox="0 0 120 120">{body}</svg>')
            image = page.screenshot(omit_background=True)
            asset = ROOT / f"ios-native/Assets.xcassets/{name}.imageset"
            asset.mkdir(exist_ok=True)
            (asset / "Contents.json").write_text(json.dumps({"images": [{"filename": f"{name}.png", "idiom": "universal"}], "info": {"author": "xcode", "version": 1}}, indent=2) + "\n")
            for path in (asset / f"{name}.png", ROOT / f"web/{name}.png", ROOT / f"android-native/app/src/main/res/drawable-nodpi/{name}.png"):
                path.write_bytes(image)
