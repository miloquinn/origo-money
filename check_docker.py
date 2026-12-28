"""Exercise two disposable Compose projects without touching the default volume."""

import os
import secrets
import subprocess
from contextlib import ExitStack, contextmanager
from pathlib import Path

import httpx


@contextmanager
def instance():
    project = "money-check-" + secrets.token_hex(6)

    def compose(*args):
        return subprocess.check_output(
            ["docker", "compose", "-f", "compose.yaml", "-p", project, *args],
            cwd=Path(__file__).resolve().parent,
            env={**os.environ, "MONEY_PORT": "0"},
            text=True,
        ).strip()

    def start():
        compose("up", "--build", "--wait", "--wait-timeout", "90", "--force-recreate")
        port = compose("port", "money", "4296")
        assert port.startswith("127.0.0.1:")
        return "http://" + port

    try:
        with httpx.Client(base_url=start(), trust_env=False) as client:
            assert compose("exec", "-T", "money", "id", "-u") != "0"
            assert client.get("/").status_code == 200
            assert client.get("/api/auth/mode").json() == {
                "origo": False,
                "open_signup": False,
            }
            assert client.get("/api/entries").status_code == 401
            key = compose("exec", "-T", "money", "cat", "/data/owner.key")
            account = {"username": "example", "password": secrets.token_urlsafe(24)}
            client.headers["Authorization"] = "Bearer " + key
            result = client.post("/api/auth/setup", json=account).raise_for_status()
            assert client.get("/api/entries").status_code == 401
            client.headers["Authorization"] = "Bearer " + result.json()["token"]
            yield client, account, start
    finally:
        compose("down", "--volumes", "--rmi", "local")


def check():
    with ExitStack() as stack:
        a, account, restart = stack.enter_context(instance())
        b, _, _ = stack.enter_context(instance())
        item = {
            "time": "2026-01-02T03:04:05",
            "kind": "expense",
            "cents": 1250,
            "merchant": "测试",
            "category": "餐饮",
        }
        a.post("/api/entries", json=item).raise_for_status()
        assert b.get("/api/entries").json() == []
        assert (
            b.get(
                "/api/entries", headers={"Authorization": a.headers["Authorization"]}
            ).status_code
            == 401
        )
        assert b.post("/api/auth/login", json=account).status_code == 400
        for path in ("/api/origo/assistant", "/api/assistant/origo", "/api/auth/email"):
            assert a.post(path, json={"text": "测试"}).status_code in (404, 405)
        a.post("/api/auth/logout", json={}).raise_for_status()
        assert a.get("/api/entries").status_code == 401
        a.base_url = restart()
        token = (
            a.post("/api/auth/login", json=account).raise_for_status().json()["token"]
        )
        a.headers["Authorization"] = "Bearer " + token
        assert [row["cents"] for row in a.get("/api/entries").json()] == [1250]
        print("Local login, isolation, logout, AI boundary and persistence OK")


if __name__ == "__main__":
    check()
