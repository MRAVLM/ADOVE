#!/usr/bin/env python3
"""همگام‌سازی دارایی‌های اپ موبایل با نسخه دسکتاپ ADOVE.

- پرامپت حقوقی را از prompts/ به assets کپی می‌کند.
- دیکشنری اصلاح دستی (manual_fixes.py + config.yaml) را به ManualFixes.java تبدیل می‌کند.
"""
from __future__ import annotations

import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]          # ریشه مخزن ADOVE
MOBILE = ROOT / "mobile"
ASSETS = MOBILE / "assets"
JAVA_PKG = MOBILE / "src" / "ir" / "mravlm" / "adove"


def java_str(text: str) -> str:
    out = (text.replace("\\", "\\\\").replace('"', '\\"')
           .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t"))
    return '"' + out + '"'


def parse_config_fixes(path: Path) -> dict[str, str]:
    fixes: dict[str, str] = {}
    lines = path.read_text(encoding="utf-8").splitlines()
    in_block = False
    for line in lines:
        if re.match(r"^spellfix:\s*$", line):
            in_block = True
            continue
        if in_block and re.match(r"^[A-Za-z_]", line):
            break
        if not in_block:
            continue
        if re.match(r"^\s+manual_fixes:\s*$", line):
            continue
        m = re.match(r"^\s{4}([^#:][^:]*?):\s*(.+?)\s*$", line)
        if m:
            key, value = m.group(1).strip(), m.group(2).strip()
            if (value.startswith("'") and value.endswith("'")) or \
                    (value.startswith('"') and value.endswith('"')):
                value = value[1:-1]
            fixes[key] = value
    return fixes


def main() -> int:
    sys.path.insert(0, str(ROOT))
    from manual_fixes import MANUAL_FIXES  # noqa: E402

    fixes = dict(MANUAL_FIXES)
    fixes.update(parse_config_fixes(ROOT / "config.yaml"))

    ASSETS.mkdir(parents=True, exist_ok=True)
    JAVA_PKG.mkdir(parents=True, exist_ok=True)

    shutil.copy2(ROOT / "prompts" / "legal_notes_fa.txt", ASSETS / "prompt_legal_fa.txt")
    shutil.copy2(ROOT / "assets" / "logo.png", ASSETS / "logo.png")

    rows = []
    for wrong, right in fixes.items():
        if not wrong:
            continue
        rows.append(f"        {{{java_str(str(wrong))}, {java_str(str(right))}}},")
    body = "\n".join(rows)
    java = f"""package ir.mravlm.adove;

import java.util.LinkedHashMap;
import java.util.Map;

/** دیکشنری اصلاح دستی قطعی (تولیدشده از manual_fixes.py و config.yaml). */
final class ManualFixes {{
    static final String[][] PAIRS = {{
{body}
    }};

    private ManualFixes() {{}}

    static Map<String, String> asMap() {{
        Map<String, String> map = new LinkedHashMap<>();
        for (String[] pair : PAIRS) {{
            map.put(pair[0], pair[1]);
        }}
        return map;
    }}
}}
"""
    (JAVA_PKG / "ManualFixes.java").write_text(java, encoding="utf-8")
    print(f"prompt copied, {len(fixes)} manual fixes written")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
