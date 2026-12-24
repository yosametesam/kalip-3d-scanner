#!/usr/bin/env python3
"""Compile W3C DTCG JSON design tokens into CSS custom properties and Android Kotlin DesignTokens."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOKENS_DIR = ROOT / "tokens"
CSS_OUT = ROOT / "web-studio" / "styles" / "tokens.css"
KT_OUT = ROOT / "android-app" / "app" / "src" / "main" / "java" / "com" / "kalip3d" / "scanner" / "ui" / "DesignTokens.kt"


def flatten(obj, prefix=""):
    out = {}
    for k, v in obj.items():
        if k.startswith("$"):
            continue
        key = f"{prefix}-{k}" if prefix else k
        if isinstance(v, dict) and "$value" in v:
            out[key] = v["$value"]
        elif isinstance(v, dict):
            out.update(flatten(v, key))
    return out


def to_camel(name: str) -> str:
    parts = name.replace("_", "-").split("-")
    return parts[0] + "".join(p[:1].upper() + p[1:] for p in parts[1:])


def hex_to_argb_literal(hex_str: str) -> str:
    h = hex_str.lstrip("#").upper()
    if len(h) == 6:
        return f"0xFF{h}.toInt()"
    return f"0x{h}.toInt()"


def main():
    primitives = flatten(json.loads((TOKENS_DIR / "primitives.json").read_text()))
    light = flatten(json.loads((TOKENS_DIR / "semantic.json").read_text()))
    dark = flatten(json.loads((TOKENS_DIR / "semantic.dark.json").read_text()))

    css_lines = [
        "/* Kalip 3D — Generated from tokens/*.json (W3C DTCG 2025.10) */",
        "/* critique: optical metrology slate + copper accent; zero pure black/white, verified WCAG 2.2 AA */",
        "",
        ":root {",
        "  color-scheme: dark light;",
        "",
        "  /* Primitives: typography, spacing, radii, Emil Kowalski motion curves */",
    ]
    for k, v in primitives.items():
        if not k.startswith("color-"):
            css_lines.append(f"  --{k}: {v};")

    css_lines.append("")
    css_lines.append("  /* Dark Studio Mode (Default for optical depth scanning) */")
    for k, v in dark.items():
        css_lines.append(f"  --{k}: {v};")
    css_lines.append("}")
    css_lines.append("")
    css_lines.append('[data-mode="light"] {')
    css_lines.append("  color-scheme: light;")
    for k, v in light.items():
        css_lines.append(f"  --{k}: {v};")
    css_lines.append("}")
    css_lines.append("")
    css_lines.append("@media (prefers-color-scheme: light) {")
    css_lines.append('  :root:not([data-mode]) {')
    for k, v in light.items():
        css_lines.append(f"    --{k}: {v};")
    css_lines.append("  }")
    css_lines.append("}")
    css_lines.append("")

    CSS_OUT.parent.mkdir(parents=True, exist_ok=True)
    CSS_OUT.write_text("\n".join(css_lines), encoding="utf-8")

    kt_lines = [
        "package com.kalip3d.scanner.ui",
        "",
        "/**",
        " * Generated from W3C DTCG 2025.10 JSON design tokens.",
        " * Single source of truth shared across Honor Magic 8 Pro, Meta Quest 3, and Web Studio.",
        " */",
        "object DesignTokens {",
        "    object Dark {",
    ]
    for k, v in dark.items():
        kt_lines.append(f"        const val {to_camel(k)}: Int = {hex_to_argb_literal(v)}")
    kt_lines.append("    }")
    kt_lines.append("")
    kt_lines.append("    object Light {")
    for k, v in light.items():
        kt_lines.append(f"        const val {to_camel(k)}: Int = {hex_to_argb_literal(v)}")
    kt_lines.append("    }")
    kt_lines.append("")
    kt_lines.append("    object Motion {")
    kt_lines.append("        const val DURATION_FAST_MS: Long = 140L")
    kt_lines.append("        const val DURATION_MEDIUM_MS: Long = 220L")
    kt_lines.append("        const val DURATION_SHEET_MS: Long = 300L")
    kt_lines.append("    }")
    kt_lines.append("}")
    kt_lines.append("")

    KT_OUT.parent.mkdir(parents=True, exist_ok=True)
    KT_OUT.write_text("\n".join(kt_lines), encoding="utf-8")
    print(f"Compiled {len(dark)} dark tokens, {len(light)} light tokens ->")
    print(f"  CSS:    {CSS_OUT}")
    print(f"  Kotlin: {KT_OUT}")


if __name__ == "__main__":
    main()
