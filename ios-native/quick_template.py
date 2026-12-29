"""Build the ultra-simple 2-action 记元快记 Shortcuts template using LiveActivityIntent.

Zero credentials, zero pairing, zero OCR text extraction, zero regex, zero app switching.
1. Take Screenshot (in-memory only, never saved to Photos)
2. Run 记元「AI 识图记账」(QuickCaptureIntent) in the background, popping up the Dynamic Island result.
"""

from __future__ import annotations

import os
import plistlib
import re
import subprocess
import tempfile
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
NAME = "记元快记"
BUNDLE_ID = "xin.origo.money"
INTENT_NAME = "QuickCaptureIntent"


def resolve_team() -> str:
    env_team = os.environ.get("DEVELOPMENT_TEAM", "").strip()
    if env_team:
        return env_team
    for candidate in (
        ROOT / "ios-native/Money.xcodeproj/project.pbxproj",
        ROOT.parent / "origo-x/ios/Runner.xcodeproj/project.pbxproj",
    ):
        if candidate.is_file():
            m = re.search(r"DEVELOPMENT_TEAM\s*=\s*([A-Z0-9]+);", candidate.read_text(errors="ignore"))
            if m:
                return m.group(1)
    return ""


def arg(ref: dict) -> dict:
    return {"WFSerializationType": "WFTextTokenAttachment", "Value": ref}


def build_flow(bundle_id: str = BUNDLE_ID, team: str | None = None) -> dict:
    actions = []

    def action(identifier: str, output: str = "", **params) -> dict:
        uid = str(uuid.uuid4()).upper()
        actions.append(
            {
                "WFWorkflowActionIdentifier": identifier,
                "WFWorkflowActionParameters": dict(params, UUID=uid),
            }
        )
        return {"Type": "ActionOutput", "OutputUUID": uid, "OutputName": output}

    screen = action("is.workflow.actions.takescreenshot", "Screenshot")

    descriptor = {
        "BundleIdentifier": bundle_id,
        "Name": "记元",
        "AppIntentIdentifier": INTENT_NAME,
    }
    team_id = resolve_team() if team is None else team
    if team_id:
        descriptor["TeamIdentifier"] = team_id

    action(
        f"{bundle_id}.{INTENT_NAME}",
        "AI 识图记账",
        AppIntentDescriptor=descriptor,
        ShowWhenRun=False,
        image=arg(screen),
    )

    return {
        "WFWorkflowActions": actions,
        "WFWorkflowTypes": [],
        "WFQuickActionSurfaces": [],
        "WFWorkflowName": NAME,
        "WFWorkflowImportQuestions": [],
        "WFWorkflowHasShortcutInputVariables": False,
        "WFWorkflowInputContentItemClasses": [],
        "WFWorkflowOutputContentItemClasses": [],
        "WFWorkflowHasOutputFallback": False,
        "WFWorkflowMinimumClientVersion": 900,
        "WFWorkflowMinimumClientVersionString": "900",
        "WFWorkflowIcon": {
            "WFWorkflowIconStartColor": 4274264319,
            "WFWorkflowIconGlyphNumber": 59722,
        },
    }


flow = build_flow()
out = ROOT / "out"


def sign():
    team = resolve_team()
    if not team:
        raise ValueError("缺少 DEVELOPMENT_TEAM，无法生成有效的 AppIntent 快捷指令模板")
    out.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out) as staging:
        src = Path(staging) / "template.shortcut"
        dest = Path(staging) / "付款记账.shortcut"
        src.write_bytes(plistlib.dumps(build_flow(team=team), fmt=plistlib.FMT_BINARY))
        subprocess.run(
            ["shortcuts", "sign", "--mode", "anyone", "-i", str(src), "-o", str(dest)],
            check=True,
            timeout=45,
        )
        if dest.read_bytes()[:4] != b"AEA1":
            raise ValueError("快捷指令签名文件异常")
        (ROOT / "ios-native" / dest.name).write_bytes(dest.read_bytes())
        dest.replace(out / dest.name)


if __name__ == "__main__":
    sign()
