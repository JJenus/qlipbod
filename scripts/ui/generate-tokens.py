#!/usr/bin/env python3
"""Generate CSS and Kotlin design tokens from docs/new-ui/tokens.json."""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "docs/new-ui/tokens.json"
CSS_OUTPUT = ROOT / "linux-app/src/main/resources/web/tokens.css"
KOTLIN_OUTPUT = ROOT / "android-app/src/main/kotlin/dev/qlipbod/app/android/ui/theme/UiTokens.kt"


def kebab(value: str) -> str:
    return re.sub(r"([a-z0-9])([A-Z])", r"\1-\2", value).lower()


def color_long(value: str) -> str:
    raw = value.removeprefix("#")
    if not re.fullmatch(r"[0-9a-fA-F]{6}([0-9a-fA-F]{2})?", raw):
        raise ValueError(f"Invalid color token: {value}")
    if len(raw) == 8:
        raw = raw[6:8] + raw[:6]  # CSS #RRGGBBAA -> Android ARGB
    return "0x" + (raw if len(raw) == 8 else "FF" + raw).upper() + "L"


def render_css(data: dict) -> str:
    def palette(name: str) -> str:
        rows = []
        for key, value in data["color"][name].items():
            variable = f"--q-color-{kebab(key)}"
            if isinstance(value, list):
                for suffix, color in zip(("start", "middle", "end"), value):
                    rows.append(f"  {variable}-{suffix}: {color};")
                rows.append(f"  {variable}: linear-gradient(115deg, {', '.join(value)});")
            else:
                color_long(value)  # validates the color before it reaches CSS
                rows.append(f"  {variable}: {value};")
        rows.append(f"  --q-shadow: {'none' if name == 'dark' else '0 8px 36px #19251e05'};")
        return "\n".join(rows)

    return (
        "/* Generated from docs/new-ui/tokens.json. Do not edit by hand. */\n"
        ":root {\n  color-scheme: light;\n" + palette("light") + "\n}\n"
        ':root[data-theme="light"] {\n  color-scheme: light;\n' + palette("light") + "\n}\n"
        ':root[data-theme="dark"] {\n  color-scheme: dark;\n' + palette("dark") + "\n}\n"
        "@media (prefers-color-scheme: dark) {\n  :root:not([data-theme]) {\n"
        "    color-scheme: dark;\n  " + palette("dark").replace("\n", "\n  ") +
        "\n  }\n}\n"
    )


def render_kotlin(data: dict) -> str:
    lines = [
        "package dev.qlipbod.app.android.ui.theme", "",
        "/** Generated from docs/new-ui/tokens.json. Do not edit by hand. */",
        "object UiTokens {",
    ]
    for theme, object_name in (("light", "Light"), ("dark", "Dark")):
        lines.append(f"    object {object_name} {{")
        for key, value in data["color"][theme].items():
            if isinstance(value, list):
                for suffix, color in zip(("Start", "Middle", "End"), value):
                    lines.append(f"        const val heroGradient{suffix}: Long = {color_long(color)}")
            else:
                lines.append(f"        const val {key[0].lower() + key[1:]}: Long = {color_long(value)}")
        lines.append("    }")
    for group in ("radius", "space", "size"):
        lines.append(f"    object {group.title()} {{")
        for key, value in data[group].items():
            lines.append(f"        const val {key[0].lower() + key[1:]}Dp: Int = {value}")
        lines.append("    }")
    lines.append("    object Type {")
    for group, props in data["type"].items():
        if not isinstance(props, dict):
            continue
        for prop, value in props.items():
            if isinstance(value, bool) or not isinstance(value, (int, float)):
                continue
            suffix = "Sp" if prop in ("size", "sizeMobile") else ("Em" if prop == "letterSpacing" else "")
            rendered = f"{value}f" if isinstance(value, float) or prop == "letterSpacing" else str(value)
            lines.append(f"        const val {group[0].lower() + group[1:]}{prop[0].upper() + prop[1:]}{suffix} = {rendered}")
    lines.extend(("    }", "}", ""))
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="fail if generated files are stale")
    args = parser.parse_args()
    data = json.loads(SOURCE.read_text(encoding="utf-8"))
    outputs = ((CSS_OUTPUT, render_css(data)), (KOTLIN_OUTPUT, render_kotlin(data)))
    stale = []
    for path, content in outputs:
        if args.check:
            if not path.exists() or path.read_text(encoding="utf-8") != content:
                stale.append(str(path.relative_to(ROOT)))
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
            print(f"Generated {path.relative_to(ROOT)}")
    if stale:
        print("Generated UI tokens are stale: " + ", ".join(stale), file=sys.stderr)
        print("Run: python3 scripts/ui/generate-tokens.py", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
