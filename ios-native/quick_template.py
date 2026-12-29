"""Build the ultra-simple 3-action 记元快记 Shortcuts template (built-in iOS actions only).

Zero credentials, zero pairing, zero OCR text extraction, zero regex.
1. Take Screenshot
2. Convert Image to stripped JPEG (fast & compact for Vision AI)
3. Open directly in 记元 (xin.origo.money), which runs the user's ordered Vision AI fallback chain.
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


def resolve_team() -> str:
    env_team = os.environ.get("DEVELOPMENT_TEAM", "").strip()
    if env_team:
        return env_team
    pbx = ROOT.parent / "origo-x/ios/Runner.xcodeproj/project.pbxproj"
    if pbx.is_file():
        m = re.search(r"DEVELOPMENT_TEAM\s*=\s*([A-Z0-9]+);", pbx.read_text(errors="ignore"))
        if m:
            return m.group(1)
    return ""


def arg(ref: dict) -> dict:
    return {"WFSerializationType": "WFTextTokenAttachment", "Value": ref}


def build_flow(bundle_id: str = BUNDLE_ID, team: str | None = None) -> dict:
    actions = []

    def action(kind: str, output: str = "", **params) -> dict:
        uid = str(uuid.uuid4()).upper()
        actions.append(
            {
                "WFWorkflowActionIdentifier": "is.workflow.actions." + kind,
                "WFWorkflowActionParameters": dict(params, UUID=uid),
            }
        )
        return {"Type": "ActionOutput", "OutputUUID": uid, "OutputName": output}

    screen = action("takescreenshot", "Screenshot")
    jpeg = action(
        "image.convert",
        "Converted Image",
        WFInput=arg(screen),
        WFImageFormat="JPEG",
        WFImageCompressionQuality=0.72,
        WFImagePreserveMetadata=False,
    )
    app_descriptor = {
        "BundleIdentifier": bundle_id,
        "Name": "记元",
    }
    team_id = resolve_team() if team is None else team
    if team_id:
        app_descriptor["TeamIdentifier"] = team_id

    action(
        "openin",
        "Open In",
        WFInput=arg(jpeg),
        WFOpenInAskWhenRun=False,
        WFSelectedApp=app_descriptor,
    )
    action("nothing")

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
    out.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out) as staging:
        src = Path(staging) / "template.shortcut"
        dest = Path(staging) / "付款记账.shortcut"
        src.write_bytes(plistlib.dumps(build_flow(), fmt=plistlib.FMT_BINARY))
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
