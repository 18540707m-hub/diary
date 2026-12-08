#!/usr/bin/env python3
"""Loopback-only private viewer for a local Diary export or Takeout ZIP.

Notes are read into memory at startup and served only to a browser on this
same phone. The repository contains this program, never the selected notes.
Only category labels are written to the local labels file.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
import zipfile
from collections import Counter
from html.parser import HTMLParser
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse


ROOT = Path(__file__).resolve().parent
MAX_LABELS_BODY = 128 * 1024

# User-provided keyword groups. Russian roots include common grammatical
# endings. These are literal, explainable rules; no language model is used.
GROUP_RULES = {
    "Politics": {
        "democracy": r"\bdemocrac(?:y|ies)\b",
        "school/schools": r"\bschools?\b",
        "Putin": r"\bputin\b",
        "Z (standalone letter)": r"(?<!\w)z(?!\w)",
        "Tchaikovsky": r"\btchaikovsky\b",
        "activism": r"\bactivism\b",
        "activist/activists": r"\bactivists?\b",
        "propaganda": r"\bpropaganda\b",
        "dictatorship/dictatorships": r"\bdictatorships?\b",
        "dictator/dictators": r"\bdictators?\b",
        "opposition": r"\bopposition\b",
        "Navalny": r"\bnavalny\b",
        "демократия (all endings)": r"\bдемократ\w*\b",
        "школы (all endings)": r"\bшкол\w*\b",
        "активизм (all endings)": r"\bактивизм\w*\b",
        "активисты (all endings)": r"\bактивист\w*\b",
        "пропаганда (all endings)": r"\bпропаганд\w*\b",
        "диктатура (all endings)": r"\bдиктатур\w*\b",
        "диктатор (all endings)": r"\bдиктатор\w*\b",
        "оппозиция (all endings)": r"\bоппозиц\w*\b",
        "Навальный (all endings)": r"\bнавальн\w*\b",
    },
    "Dreams": {
        "dream/dreams": r"\bdreams?\b",
        "dreamt": r"\bdreamt\b",
        "сон (common endings)": r"\b(?:сон|сна|сны|снов|сном|сну|сне|снами|снах)\b",
        "снилось (common forms)": r"\b(?:снилось|снился|снилась|снились)\b",
    },
    "Math": {
        "topos/topoi": r"\b(?:topos(?:es)?|topoi)\b",
        "category/categories": r"\bcategor(?:y|ies)\b",
        "Grothendieck": r"\bgrothendieck\b",
        "Lurie": r"\blurie\b",
        "math": r"\bmath(?:s|ematics?|ematical(?:ly)?)?\b",
        "graph/graphs": r"\bgraphs?\b",
        "Wittgenstein": r"\bwittgenstein\b",
        "Einstein": r"\beinstein\b",
        "Витгенштейн (all endings)": r"\bвитгенштейн\w*\b",
        "Гротендик (all endings)": r"\bгротендик\w*\b",
        "топос (all endings)": r"\bтопос\w*\b",
    },
    "Meditation": {
        "meditation/meditations": r"\bmeditations?\b",
        "медитация (all endings)": r"\bмедитац\w*\b",
    },
    "Food": {
        "food/foods": r"\bfoods?\b",
        "eat/eats/eating/eaten": r"\beat(?:s|ing|en)?\b",
        "ate": r"\bate\b",
        "meal/meals": r"\bmeals?\b",
        "diet/diets": r"\bdiets?\b",
        "keto": r"\bketo\b",
        "еда (common endings)": r"\b(?:еда|еде|еду|едой|еды)\b",
        "ел (common forms)": r"\b(?:ел|ела|ело|ели|ем|ешь|едим|едите|едят)\b",
        "диета (all endings)": r"\bдиет\w*\b",
        "кето": r"\bкето\b",
    },
}
PATTERNS = {
    group: {label: re.compile(pattern, re.IGNORECASE) for label, pattern in rules.items()}
    for group, rules in GROUP_RULES.items()
}


class NoteHTML(HTMLParser):
    """Read visible HTML text while discarding scripts, styles and metadata."""

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.body: list[str] = []
        self.title: list[str] = []
        self.in_title = False
        self.hidden = 0

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        tag = tag.lower()
        if tag in {"script", "style", "noscript"}:
            self.hidden += 1
        elif tag == "title":
            self.in_title = True
        elif tag in {"p", "div", "br", "li", "tr", "h1", "h2", "h3"}:
            if not self.hidden and not self.in_title:
                self.body.append("\n")

    def handle_endtag(self, tag: str) -> None:
        tag = tag.lower()
        if tag in {"script", "style", "noscript"} and self.hidden:
            self.hidden -= 1
        elif tag == "title":
            self.in_title = False
        elif tag in {"p", "div", "li", "tr", "h1", "h2", "h3"}:
            if not self.hidden and not self.in_title:
                self.body.append("\n")

    def handle_data(self, data: str) -> None:
        if self.hidden:
            return
        if self.in_title:
            self.title.append(data)
        else:
            self.body.append(data)


def clean(value: str) -> str:
    lines = [re.sub(r"[\t\f\v ]+", " ", line).strip() for line in value.replace("\r", "").split("\n")]
    return "\n".join(line for line in lines if line).strip()


def record(title: str, text: str, number: int, source: str) -> dict:
    title = clean(title) or f"Untitled note {number}"
    text = clean(text)
    searchable = f"{title}\n{text}"
    matched_by_group = {
        group: [label for label, pattern in patterns.items() if pattern.search(searchable)]
        for group, patterns in PATTERNS.items()
    }
    matched_by_group = {group: hits for group, hits in matched_by_group.items() if hits}
    return {
        "id": f"note_{number:05d}",
        "title": title,
        "text": text,
        "source": source,
        "auto_groups": list(matched_by_group),
        "matched_by_group": matched_by_group,
        "matched_keywords": [f"{group}: {keyword}" for group, hits in matched_by_group.items() for keyword in hits],
    }


def html_record(raw: bytes, number: int, source: str) -> dict:
    parser = NoteHTML()
    parser.feed(raw.decode("utf-8", errors="replace"))
    title = clean(" ".join(parser.title))
    text = clean(" ".join(parser.body))
    if not title and text:
        title = text[:80]
    return record(title, text, number, source)


def json_note(obj: object, number: int, source: str) -> dict | None:
    if not isinstance(obj, dict):
        return None
    title = obj.get("title", obj.get("name", ""))
    text = obj.get("text", obj.get("body", obj.get("content", "")))
    if not isinstance(title, str):
        title = str(title or "")
    if not isinstance(text, str):
        text = str(text or "")
    checklist = obj.get("listContent")
    if isinstance(checklist, list):
        text += "\n" + "\n".join(
            str(item.get("text", "")) for item in checklist if isinstance(item, dict)
        )
    if not title and not text:
        return None
    return record(title, text, number, source)


def load_export(path: Path) -> list[dict]:
    if path.suffix.lower() == ".zip":
        with zipfile.ZipFile(path) as archive:
            html_infos = sorted(
                [i for i in archive.infolist() if not i.is_dir() and Path(i.filename).suffix.lower() in {".html", ".htm"}],
                key=lambda i: i.filename.casefold(),
            )
            if html_infos:
                return [html_record(archive.read(i), n, "Takeout ZIP")
                        for n, i in enumerate(html_infos, start=1)]

            json_infos = sorted(
                [i for i in archive.infolist() if not i.is_dir() and Path(i.filename).suffix.lower() == ".json"],
                key=lambda i: i.filename.casefold(),
            )
            notes = []
            for info in json_infos:
                try:
                    obj = json.loads(archive.read(info).decode("utf-8", errors="replace"))
                except (json.JSONDecodeError, UnicodeDecodeError):
                    continue
                candidates = obj if isinstance(obj, list) else [obj]
                for candidate in candidates:
                    item = json_note(candidate, len(notes) + 1, "ZIP JSON export")
                    if item:
                        notes.append(item)
            return notes

    if path.suffix.lower() in {".ndjson", ".jsonl"}:
        notes = []
        with path.open("r", encoding="utf-8-sig") as stream:
            for line in stream:
                if not line.strip():
                    continue
                obj = json.loads(line)
                item = json_note(obj, len(notes) + 1, "Diary text export")
                if item:
                    notes.append(item)
        return notes

    if path.suffix.lower() == ".json":
        obj = json.loads(path.read_text(encoding="utf-8-sig"))
        candidates = obj if isinstance(obj, list) else [obj]
        return [item for n, candidate in enumerate(candidates, start=1)
                if (item := json_note(candidate, n, "JSON export"))]

    raise ValueError("Choose a .zip, .ndjson, .jsonl, or .json export.")


class ViewerServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def make_handler(notes: list[dict], labels_path: Path, port: int):
    note_ids = {note["id"] for note in notes}

    def read_labels() -> dict[str, list[str]]:
        try:
            data = json.loads(labels_path.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                return {str(k): [str(x) for x in v if isinstance(x, str)]
                        for k, v in data.items() if isinstance(v, list) and k in note_ids}
        except (OSError, json.JSONDecodeError):
            pass
        return {}

    class Handler(SimpleHTTPRequestHandler):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, directory=str(ROOT), **kwargs)

        def log_message(self, fmt: str, *args) -> None:
            # Log routes/status only; never log request bodies or note contents.
            super().log_message(fmt, *args)

        def end_headers(self) -> None:
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Referrer-Policy", "no-referrer")
            self.send_header("X-Frame-Options", "DENY")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'")
            super().end_headers()

        def _json(self, status: int, payload: object) -> None:
            raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self) -> None:
            if self.client_address[0] not in {"127.0.0.1", "::1"}:
                self._json(403, {"error": "Loopback access only."})
                return
            route = urlparse(self.path).path
            if route == "/api/notes":
                labels = read_labels()
                response = []
                for note in notes:
                    item = dict(note)
                    item["groups"] = labels.get(note["id"], list(note["auto_groups"]))
                    response.append(item)
                self._json(200, {"notes": response, "count": len(response)})
            elif route == "/api/labels":
                self._json(200, {"labels": read_labels()})
            else:
                super().do_GET()

        def do_POST(self) -> None:
            origin = self.headers.get("Origin", "")
            allowed = {f"http://127.0.0.1:{port}", f"http://localhost:{port}"}
            if self.client_address[0] not in {"127.0.0.1", "::1"} or origin not in allowed:
                self._json(403, {"error": "Local browser request required."})
                return
            if urlparse(self.path).path != "/api/labels":
                self._json(404, {"error": "Not found."})
                return
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > MAX_LABELS_BODY:
                self._json(413, {"error": "Invalid label update size."})
                return
            try:
                payload = json.loads(self.rfile.read(length).decode("utf-8"))
                note_id = payload["note_id"]
                raw_labels = payload["labels"]
                if note_id not in note_ids or not isinstance(raw_labels, list):
                    raise ValueError
                cleaned = []
                for label in raw_labels[:30]:
                    if isinstance(label, str):
                        label = re.sub(r"[\x00-\x1f\x7f]", "", label).strip()[:60]
                        if label and label not in cleaned:
                            cleaned.append(label)
                labels = read_labels()
                labels[note_id] = cleaned
                labels_path.parent.mkdir(parents=True, exist_ok=True)
                temporary = labels_path.with_suffix(labels_path.suffix + ".tmp")
                temporary.write_text(json.dumps(labels, ensure_ascii=False, indent=2), encoding="utf-8")
                os.chmod(temporary, 0o600)
                temporary.replace(labels_path)
                self._json(200, {"ok": True, "labels": cleaned})
            except (KeyError, ValueError, json.JSONDecodeError, UnicodeDecodeError):
                self._json(400, {"error": "Invalid label update."})

    return Handler


def main() -> int:
    parser = argparse.ArgumentParser(description="View and tag notes locally on this phone.")
    parser.add_argument("export", help="Takeout ZIP or Diary .ndjson/.json export")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--labels", default=None,
                        help="Optional local labels file; by default a private file is made in Termux home")
    args = parser.parse_args()
    source = Path(args.export).expanduser().resolve()
    if not source.is_file():
        print("Export file not found; check the path.", file=sys.stderr)
        return 2
    try:
        notes = load_export(source)
    except (OSError, zipfile.BadZipFile, RuntimeError, ValueError, json.JSONDecodeError) as exc:
        print(f"Could not read export: {exc}", file=sys.stderr)
        return 3
    if not notes:
        print("No text notes were found in this export.", file=sys.stderr)
        return 4

    print(f"Loaded {len(notes)} text notes into memory.")
    for group in GROUP_RULES:
        count = sum(group in note["auto_groups"] for note in notes)
        print(f"  {group}: {count} notes")
    print("Notes stay on this phone. Only local group labels are saved; press Ctrl+C to stop.")
    print(f"Open http://127.0.0.1:{args.port}/ in the phone browser.")
    if args.labels:
        labels_path = Path(args.labels).expanduser()
    else:
        digest = hashlib.sha256()
        with source.open("rb") as stream:
            for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(chunk)
        labels_path = Path.home() / f".diary-viewer-labels-{digest.hexdigest()[:16]}.json"
    server = ViewerServer(("127.0.0.1", args.port), make_handler(notes, labels_path, args.port))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nLocal viewer stopped.")
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
