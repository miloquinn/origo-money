"""An account's personal ledger is always 0, including for legacy clients."""

import re
from contextlib import contextmanager

from fastapi import HTTPException, Request
from pydantic import BaseModel, ConfigDict, Field


class NewBook(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    name: str = Field(min_length=1, max_length=32)


class RenameBook(NewBook):
    previous: str = Field(min_length=1, max_length=32)


class CategoryIcon(BaseModel):
    """icon 是三端共用的图标键，留空表示不再自选。"""

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    name: str = Field(min_length=1, max_length=32)
    icon: str = Field(pattern=r"^[a-z]{0,20}$")


def initialize(c):
    if c.execute("pragma user_version").fetchone()[0] == 2:
        c.execute("""CREATE TABLE books(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            name TEXT COLLATE NOCASE NOT NULL, UNIQUE(user_id,name))""")
        c.execute("ALTER TABLE entries ADD COLUMN book_id INTEGER NOT NULL DEFAULT 0")
        c.execute("CREATE INDEX by_book ON entries(user_id,book_id,time)")
        for action in ("INSERT", "UPDATE OF user_id,book_id"):
            c.execute(f"""CREATE TRIGGER scope_{action.split()[0]} BEFORE {action} ON entries
                WHEN NEW.book_id<>0 AND NOT EXISTS(
                    SELECT 1 FROM books WHERE id=NEW.book_id AND user_id=NEW.user_id)
                BEGIN SELECT RAISE(ABORT, 'invalid book'); END""")
        c.execute("pragma user_version=3")
    c.execute("""CREATE TABLE IF NOT EXISTS personal_names(
              user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
              name TEXT NOT NULL)""")
    c.execute("""CREATE TABLE IF NOT EXISTS category_icons(
              user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
              book_id INTEGER NOT NULL, name TEXT NOT NULL, icon TEXT NOT NULL,
              PRIMARY KEY(user_id,book_id,name))""")
    c.execute("SELECT id,user_id,name FROM books LIMIT 0")
    c.execute("SELECT book_id FROM entries LIMIT 0")


def selected(r):
    header = r.headers.getlist("x-money-book")
    if not header:
        return 0
    if len(header) != 1 or not re.fullmatch(r"0|[1-9][0-9]{0,17}", header[0]):
        raise HTTPException(400, "账本编号无效")
    return int(header[0])


@contextmanager
def scope(accounts, r, write=False):
    book = selected(r)
    with accounts.ledger(r, write) as (c, uid):
        if (
            book
            and not c.execute(
                "SELECT 1 FROM books WHERE user_id=? AND id=?", (uid, book)
            ).fetchone()
        ):
            raise HTTPException(404, "账本不存在")
        yield c, uid, book


def receipt(book, key):
    return f"book-{book}:{key}" if book and key else key


def check_kind(book, entry):
    if entry.kind == "sales_return" and not book:
        raise HTTPException(422, "销售退款仅适用于公司账本")


def personal_name(c, uid):
    row = c.execute(
        "SELECT name FROM personal_names WHERE user_id=?", (uid,)
    ).fetchone()
    return row[0] if row else "个人账本"


def printable(name, label):
    if re.search(r"[\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069]", name):
        raise HTTPException(422, f"{label}中不能包含控制字符")


def icons(c, uid, book):
    return [
        dict(r)
        for r in c.execute(
            "SELECT name,icon FROM category_icons WHERE user_id=? AND book_id=? ORDER BY rowid",
            (uid, book),
        )
    ]


def available(c, uid, name, book=None):
    printable(name, "账本名")
    key = name.casefold()
    if (book != 0 and key == personal_name(c, uid).casefold()) or any(
        key == other.casefold() and book != bid
        for bid, other in c.execute("SELECT id,name FROM books WHERE user_id=?", (uid,))
    ):
        raise HTTPException(409, "请换一个未使用的账本名")


def create(c, uid, name):
    name = NewBook(name=name).name
    available(c, uid, name)
    book = c.execute(
        "INSERT INTO books(user_id,name) VALUES(?,?)", (uid, name)
    ).lastrowid
    return {"id": book, "name": name, "kind": "company"}


def rename(c, uid, bid, body):
    if bid == 0:
        old = personal_name(c, uid)
    else:
        row = c.execute(
            "SELECT name FROM books WHERE user_id=? AND id=?", (uid, bid)
        ).fetchone()
        if not row:
            raise HTTPException(404, "账本不存在")
        old = row[0]
    if old != body.name:
        if old != body.previous:
            raise HTTPException(409, "账本名称已变更，请刷新后重试")
        available(c, uid, body.name, bid)
        if bid == 0:
            c.execute(
                """INSERT INTO personal_names(user_id,name) VALUES(?,?)
            ON CONFLICT(user_id) DO UPDATE SET name=excluded.name""",
                (uid, body.name),
            )
        else:
            c.execute(
                "UPDATE books SET name=? WHERE id=? AND user_id=?",
                (body.name, bid, uid),
            )
    return {"id": bid, "name": body.name, "kind": "personal" if bid == 0 else "company"}


def attach(app, accounts):
    @app.get("/api/books")
    def list_books(request: Request):
        with accounts.ledger(request) as (c, uid):
            return [{"id": 0, "name": personal_name(c, uid), "kind": "personal"}] + [
                dict(r, kind="company")
                for r in c.execute(
                    "SELECT id,name FROM books WHERE user_id=? ORDER BY id", (uid,)
                )
            ]

    @app.post("/api/books")
    def new_book(request: Request, body: NewBook):
        with accounts.ledger(request, True) as (c, uid):
            return create(c, uid, body.name)

    @app.post("/api/books/{bid}/rename")
    def rename_book(request: Request, bid: int, body: RenameBook):
        if bid < 0 or bid > 10**18 - 1:
            raise HTTPException(404, "账本不存在")
        with accounts.ledger(request, True) as (c, uid):
            return rename(c, uid, bid, body)

    @app.get("/api/categories")
    def categories(request: Request):
        with scope(accounts, request) as (c, uid, book):
            return icons(c, uid, book)

    @app.put("/api/categories")
    def choose_icon(request: Request, body: CategoryIcon):
        printable(body.name, "分类名")
        with scope(accounts, request, True) as (c, uid, book):
            if body.icon:
                known = {x["name"] for x in icons(c, uid, book)}
                if body.name not in known and len(known) >= 300:
                    raise HTTPException(409, "自选分类已达上限")
                c.execute(
                    """INSERT INTO category_icons(user_id,book_id,name,icon) VALUES(?,?,?,?)
                    ON CONFLICT(user_id,book_id,name) DO UPDATE SET icon=excluded.icon""",
                    (uid, book, body.name, body.icon),
                )
            else:
                c.execute(
                    "DELETE FROM category_icons WHERE user_id=? AND book_id=? AND name=?",
                    (uid, book, body.name),
                )
            return icons(c, uid, book)

    @app.get("/api/summary")
    def summary(request: Request, year: int):
        if not 1 <= year <= 9999:
            raise HTTPException(422, "年份无效")
        with scope(accounts, request) as (c, uid, book):
            by_month = {}
            total = empty()
            for r in c.execute(
                """SELECT substr(time,1,7) month, kind,cents,note FROM entries
                WHERE user_id=? AND book_id=? AND deleted=0 AND time>=? AND time<? ORDER BY time""",
                (uid, book, f"{year:04}-01", f"{year:04}-13"),
            ):
                for part in (total, by_month.setdefault(r["month"], empty())):
                    due = r["kind"] == "transfer" and r["note"].startswith("【待收款】")
                    part["receivable" if due else r["kind"]] += r["cents"]
                    part["count"] += 1
                    part["review"] += int(r["note"].startswith("【待核对】"))
            for part in [total, *by_month.values()]:
                part["income"] -= part["sales_return"]
                part["net"] = part["expense"] - part["refund"]
                part["balance"] = part["income"] - part["net"]
            return {"book_id": book, "year": year, "total": total, "months": by_month}


def empty():
    return dict.fromkeys(
        (
            "income",
            "expense",
            "refund",
            "sales_return",
            "transfer",
            "receivable",
            "count",
            "review",
        ),
        0,
    )
