"""Disposable local UI preview. Never points at the owner's database."""

import sqlite3
import tempfile
from datetime import date
from pathlib import Path

import uvicorn

from server import Entry, add, create_app


def seed(folder):
    today = date.today()
    with sqlite3.connect(folder / "money.sqlite") as conn:
        conn.row_factory = sqlite3.Row
        for back in range(6):
            y, month = divmod(today.year * 12 + today.month - 1 - back, 12)
            prefix = f"{y:04}-{month + 1:02}-"
            for i, (name, category, cents, kind) in enumerate(
                [
                    ("房租", "居住", 245000, "expense"),
                    ("工资", "薪资", 1280000, "income"),
                    ("地铁", "交通", 600, "expense"),
                    ("生鲜超市", "购物", 8312, "expense"),
                    ("社区食堂", "餐饮", 2100, "expense"),
                    ("城市书店", "文化", 7900, "expense"),
                    ("骑行月卡", "交通", 1690, "expense"),
                    ("便利店", "购物", 1250, "expense"),
                    ("超市退货", "购物", 860, "refund"),
                    ("宽带", "居住", 9900, "expense"),
                    ("省博物馆", "文化", 3000, "expense"),
                    ("小馆午餐", "餐饮", 3280, "expense"),
                    ("影院", "娱乐", 5900, "expense"),
                    ("咖啡馆", "餐饮", 1850, "expense"),
                ]
            ):
                day = min(1 + 2 * i, today.day if back == 0 else 27)
                add(
                    conn,
                    Entry(
                        time=f"{prefix}{day:02}T{9 + i % 12:02}:30:00",
                        merchant=name,
                        category=category,
                        cents=cents
                        + (back * 53 + i * 127 * back if kind == "expense" else 0),
                        kind=kind,
                        note="演示数据",
                    ),
                    ["manual", "xiaobu", "shortcut"][i % 3],
                    uid=1,
                )


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as d:
        folder = Path(d)
        (folder / "owner.key").write_text("local-preview-only-0000000000000000")
        app = create_app(folder)
        seed(folder)
        uvicorn.run(app, host="127.0.0.1", port=4297, access_log=False)
