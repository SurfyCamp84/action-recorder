#!/usr/bin/env python3
"""Fast web fact-checking helper for lecture notes.

Uses Wikipedia (cs/en) and DuckDuckGo as fallback, caches results, and builds a
compact verified-facts context for the notes model. It never rewrites notes and
never invents facts; the model is instructed to use it only to correct obvious
ASR/name/date errors, not to add lecture content.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import re
import time
import unicodedata
import urllib.parse
from pathlib import Path

import requests

from common import read_json, write_json

USER_AGENT = "action-recorder/0.3 (personal lecture notes; https://github.com/SurfyCamp84/action-recorder)"
WIKI_LANGS = ("cs", "en")
CACHE_NAME = "factcheck.cache.json"


def _norm(s: str) -> str:
    s = "".join(c for c in unicodedata.normalize("NFD", (s or "").lower()) if unicodedata.category(c) != "Mn")
    s = re.sub(r"[^a-z0-9\s]", " ", s)
    return re.sub(r"\s+", " ", s).strip()


def _wiki_search(query: str, lang: str, *, limit: int = 2, timeout: int = 8) -> list[dict]:
    params = {
        "action": "query",
        "generator": "search",
        "gsrsearch": query,
        "gsrlimit": limit,
        "prop": "extracts",
        "exintro": 1,
        "explaintext": 1,
        "format": "json",
        "utf8": 1,
    }
    try:
        r = requests.get(
            f"https://{lang}.wikipedia.org/w/api.php",
            params=params,
            headers={"User-Agent": USER_AGENT},
            timeout=timeout,
        )
    except requests.RequestException:
        return []
    if r.status_code != 200:
        return []
    try:
        data = r.json()
    except ValueError:
        return []
    pages = ((data.get("query") or {}).get("pages") or {})
    out = []
    for page in pages.values():
        extract = re.sub(r"\s+", " ", (page.get("extract") or "")).strip()
        title = (page.get("title") or "").strip()
        if not extract or not title:
            continue
        out.append(
            {
                "title": title,
                "extract": extract[:700],
                "url": f"https://{lang}.wikipedia.org/wiki/{urllib.parse.quote(title.replace(' ', '_'))}",
                "source": f"wikipedia:{lang}",
                "rank": int(page.get("index") or 0),
            }
        )
    out.sort(key=lambda x: x["rank"])
    return out[:limit]


def _ddg_search(query: str, *, timeout: int = 8) -> list[dict]:
    try:
        r = requests.get(
            "https://api.duckduckgo.com/",
            params={"q": query, "format": "json", "no_html": 1, "skip_disambig": 1},
            headers={"User-Agent": USER_AGENT},
            timeout=timeout,
        )
    except requests.RequestException:
        return []
    if r.status_code != 200:
        return []
    try:
        d = r.json()
    except ValueError:
        return []
    out = []
    if d.get("AbstractText"):
        out.append(
            {
                "title": d.get("Heading") or query,
                "extract": re.sub(r"\s+", " ", d["AbstractText"]).strip()[:700],
                "url": d.get("AbstractURL") or "",
                "source": "duckduckgo",
            }
        )
    for topic in (d.get("RelatedTopics") or [])[:2]:
        if isinstance(topic, dict) and topic.get("Text"):
            out.append(
                {
                    "title": str(topic.get("Text", ""))[:80],
                    "extract": re.sub(r"\s+", " ", str(topic["Text"])).strip()[:700],
                    "url": topic.get("FirstURL") or "",
                    "source": "duckduckgo",
                }
            )
    return out


def _search_one(query: str, *, timeout: int = 8) -> list[dict]:
    for lang in WIKI_LANGS:
        results = _wiki_search(query, lang, timeout=timeout)
        if results:
            return results
    return _ddg_search(query, timeout=timeout)


def collect_queries(analysis: dict, *, max_queries: int = 16) -> list[str]:
    """Pick checkable names/terms, prioritizing ASR-mismatched people/works/concepts."""
    priority: list[tuple[int, str]] = []
    seen: set[str] = set()

    def add(name: str, score: int) -> None:
        name = (name or "").strip()
        key = _norm(name)
        if len(key) < 3 or key in seen:
            return
        seen.add(key)
        priority.append((score, name))

    if isinstance(analysis, dict):
        for ent in analysis.get("entities") or []:
            if not isinstance(ent, dict):
                continue
            name = (ent.get("name") or "").strip()
            if not name:
                continue
            etype = (ent.get("type") or "other").lower()
            if etype == "place":
                continue
            spoken = [s for s in (ent.get("spoken_as") or []) if isinstance(s, str) and s.strip()]
            mismatch = any(_norm(s) != _norm(name) and _norm(name) not in _norm(s) for s in spoken)
            if mismatch and etype in {"person", "work", "concept"}:
                add(name, 0)
            elif mismatch:
                add(name, 1)
            elif etype in {"person", "work"}:
                add(name, 2)
            elif etype in {"concept", "event"}:
                add(name, 3)
            else:
                add(name, 5)
        for d in analysis.get("definitions") or []:
            if isinstance(d, dict) and d.get("term"):
                add(str(d["term"]), 4)
        for u in analysis.get("uncertain") or []:
            if isinstance(u, dict) and u.get("note"):
                # Add short quoted names/terms from uncertainty notes, if any.
                for q in re.findall(r"[„“\"']([^„“\"']{3,40})[“”\"']", str(u["note"])):
                    if len(q.split()) <= 5:
                        add(q, 4)

    priority.sort(key=lambda x: x[0])
    out: list[str] = []
    for _, name in priority:
        if len(out) >= max_queries:
            break
        out.append(name)
    return out


def run_factcheck(
    analysis: dict,
    out_dir: Path,
    *,
    enabled: bool = True,
    max_queries: int = 16,
    timeout: int = 8,
) -> dict:
    out_dir.mkdir(parents=True, exist_ok=True)
    cache_path = out_dir / CACHE_NAME
    cache = read_json(cache_path) if cache_path.exists() else {}
    if not isinstance(cache, dict):
        cache = {}

    if not enabled:
        result = {"enabled": False, "queries": [], "verified_context": "", "elapsed": 0.0}
        write_json(out_dir / "factcheck.json", result)
        return result

    t0 = time.perf_counter()
    queries = collect_queries(analysis, max_queries=max_queries)
    missing = [q for q in queries if _norm(q) not in cache]
    if missing:
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
            futures = {pool.submit(_search_one, q, timeout=timeout): q for q in missing}
            for fut in concurrent.futures.as_completed(futures):
                q = futures[fut]
                try:
                    cache[_norm(q)] = fut.result()
                except Exception:
                    cache[_norm(q)] = []
        write_json(cache_path, cache)

    records = []
    lines = [
        "OVĚŘENO Z WEBU (použij jen na opravu zjevných chyb přepisu jmen, názvů, děl a dat; "
        "nepřidávej nová tvrzení nad rámec přednášky a neopravuj obsah, který je v přepisu jasný):"
    ]
    for q in queries:
        results = cache.get(_norm(q)) or []
        top = results[:2]
        records.append({"query": q, "results": top})
        if top:
            lines.append(f"- {q}:")
            for r in top:
                lines.append(f"  - {r.get('title', '')} — {str(r.get('extract', ''))[:320]} ({r.get('url', '')})")
        else:
            lines.append(f"- {q}: (bez výsledku)")
    context = "\n".join(lines)
    result = {
        "enabled": True,
        "queries": records,
        "verified_context": context,
        "elapsed": round(time.perf_counter() - t0, 2),
    }
    write_json(out_dir / "factcheck.json", result)
    return result


def main() -> None:
    ap = argparse.ArgumentParser(description="Web fact-check analysis JSON")
    ap.add_argument("analysis", type=Path)
    ap.add_argument("--out-dir", type=Path, required=True)
    ap.add_argument("--max-queries", type=int, default=16)
    args = ap.parse_args()
    analysis = read_json(args.analysis)
    result = run_factcheck(analysis, args.out_dir, max_queries=args.max_queries)
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
