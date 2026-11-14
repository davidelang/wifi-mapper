"""Sentence catalog shared by the resource generator.

Definition sites are S("…") literals. The catalog is not edited here.
"""
import hashlib
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main"
CATALOG = APP / "i18n"
APP_NAME = "Wi-Fi Mapper"

FORMAT_RE = re.compile(r"%(?:\d+\$)?[-#+0]*\d*(?:\.\d+)?[bBhHsScCdoxXeEfgGaAn%]")


def format_tokens(text: str) -> list[str]:
    tokens = []
    i = 0
    while i < len(text):
        if text[i] != "%":
            i += 1
            continue
        match = FORMAT_RE.match(text, i)
        if not match:
            i += 1
            continue
        tokens.append(match.group(0))
        i = match.end()
    return tokens


def same_tokens(a: str, b: str) -> bool:
    return sorted(format_tokens(a)) == sorted(format_tokens(b))


def formats_cleanly(text: str) -> bool:
    i = 0
    while i < len(text):
        if text[i] != "%":
            i += 1
            continue
        match = FORMAT_RE.match(text, i)
        if not match:
            return False
        i = match.end()
    return True


def kotlin_quote(text: str) -> str:
    out = ['"']
    for ch in text:
        if ch == "\\":
            out.append("\\\\")
        elif ch == '"':
            out.append('\\"')
        elif ch == "$":
            out.append("\\$")
        elif ch == "\n":
            out.append("\\n")
        elif ch == "\r":
            out.append("\\r")
        elif ch == "\t":
            out.append("\\t")
        else:
            out.append(ch)
    out.append('"')
    return "".join(out)


def escape_android(text: str) -> str:
    out = []
    for ch in text:
        if ch == "\\":
            out.append("\\\\")
        elif ch == "\n":
            out.append("\\n")
        elif ch == "\r":
            out.append("\\r")
        elif ch == "\t":
            out.append("\\t")
        elif ch == "'":
            out.append("\\'")
        elif ch == '"':
            out.append('\\"')
        elif ch == "&":
            out.append("&amp;")
        elif ch == "<":
            out.append("&lt;")
        else:
            out.append(ch)
    escaped = "".join(out)
    if escaped.startswith("@") or escaped.startswith("?"):
        escaped = "\\" + escaped
    return escaped


def parse_kotlin_string(text: str, i: int) -> tuple[str, int]:
    if text.startswith('"""', i):
        j = text.find('"""', i + 3)
        if j < 0:
            raise ValueError("unterminated triple string")
        return text[i + 3 : j], j + 3
    if text[i] != '"':
        raise ValueError("expected string")
    i += 1
    chars: list[str] = []
    while i < len(text):
        ch = text[i]
        if ch == '"':
            return "".join(chars), i + 1
        if ch == "\\":
            i += 1
            if i >= len(text):
                raise ValueError("truncated escape")
            n = text[i]
            chars.append(
                {"n": "\n", "r": "\r", "t": "\t", "$": "$", '"': '"', "\\": "\\", "'": "'"}.get(n, n)
            )
            i += 1
            continue
        chars.append(ch)
        i += 1
    raise ValueError("unterminated string")


def _skip_char(text: str, i: int) -> int:
    i += 1
    if i < len(text) and text[i] == "\\":
        i += 2
    elif i < len(text):
        i += 1
    if i < len(text) and text[i] == "'":
        i += 1
    return i


def _call_name(text: str, i: int, name: str) -> bool:
    if i >= 4 and text[i - 4 : i] == "fun ":
        return False
    if i > 0 and (text[i - 1].isalnum() or text[i - 1] == "_"):
        return False
    return text.startswith(name + "(", i)


def iter_kotlin_files() -> list[Path]:
    files = []
    for path in sorted(APP.rglob("*.kt")):
        if "build" in path.parts:
            continue
        files.append(path)
    return files


def scan_file(text: str) -> list[str]:
    found: list[str] = []
    i = 0
    n = len(text)
    while i < n:
        if text.startswith("//", i):
            j = text.find("\n", i)
            i = n if j < 0 else j + 1
            continue
        if text.startswith("/*", i):
            j = text.find("*/", i + 2)
            i = n if j < 0 else j + 2
            continue
        if text.startswith('"""', i) or text[i] == '"':
            _, i = parse_kotlin_string(text, i)
            continue
        if text[i] == "'":
            i = _skip_char(text, i)
            continue
        if text.startswith("S(", i) and _call_name(text, i, "S"):
            j = i + 2
            while j < n and text[j].isspace():
                j += 1
            if j < n and (text[j] == '"' or text.startswith('"""', j)):
                sentence, _nxt = parse_kotlin_string(text, j)
                found.append(sentence)
            i += 2
            continue
        i += 1
    return found


def definition_sentences() -> list[str]:
    seen: set[str] = set()
    ordered: list[str] = []
    for path in iter_kotlin_files():
        for sentence in scan_file(path.read_text(encoding="utf-8")):
            if sentence not in seen:
                seen.add(sentence)
                ordered.append(sentence)
    return ordered


def catalog_files() -> list[Path]:
    if not CATALOG.is_dir():
        return []
    files = []
    for path in sorted(CATALOG.glob("*.json")):
        if path.name.endswith(".override.json"):
            continue
        files.append(path)
    return files


def load_entries(path: Path) -> list[dict]:
    data = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, list):
        raise SystemExit(f"{path} is not a list")
    entries = []
    for item in data:
        entries.append(
            {
                "key": item["key"],
                "source": item["source"],
                "text": item["text"],
                "pending": bool(item.get("pending", False)),
            }
        )
    return entries


def load_catalog() -> dict[str, list[dict]]:
    out: dict[str, list[dict]] = {}
    for path in catalog_files():
        out[path.stem] = load_entries(path)
    return out


def load_overrides(pref: str) -> list[tuple[str, str]]:
    path = CATALOG / f"{pref}.override.json"
    if not path.is_file():
        return []
    data = json.loads(path.read_text(encoding="utf-8"))
    items = data if isinstance(data, list) else data.get("entries", [])
    ordered: list[tuple[str, str]] = []
    for item in items:
        if "key" in item and "text" in item:
            ordered.append((item["key"], item["text"]))
    return ordered


def resource_name(sentence: str, used: set[str]) -> str:
    if sentence == APP_NAME:
        name = "app_name"
    else:
        name = "s_" + hashlib.sha256(sentence.encode("utf-8")).hexdigest()[:12]
    if name in used:
        raise SystemExit(f"resource name collision {name}")
    used.add(name)
    return name
