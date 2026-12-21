#!/usr/bin/env python3
"""Deterministic quality checks for generated notes.

This module does not rewrite notes. It produces a report (repetitions, duplicate
bullets, weak exam flags, glossary issues) that is fed to the editor model pass
and stored in the run metadata so quality is measurable.
"""

from __future__ import annotations

import argparse
import json
import re
import unicodedata
from collections import Counter, defaultdict
from pathlib import Path

STOPWORDS = {
    "a", "aby", "aj", "ale", "ani", "ano", "asi", "az", "bez", "by", "byl", "byla", "byli", "bylo",
    "byt", "ci", "co", "cz", "do", "ho", "i", "jak", "jako", "je", "jeho", "jeji", "jejich", "jen",
    "jeste", "ji", "jich", "jim", "jiz", "jsou", "jsi", "jsme", "jsem", "jste", "k", "kam", "kde",
    "kdo", "kdy", "kdyz", "ke", "kolem", "ktery", "ktera", "ktere", "kteri", "ma", "maji", "me",
    "mezi", "mi", "mit", "mne", "mno", "mu", "muze", "my", "na", "nad", "nam", "napi", "nas", "ne",
    "nebo", "nej", "neni", "nez", "ni", "nim", "nimi", "o", "od", "on", "ona", "oni", "ono", "po",
    "pod", "podle", "pokud", "pro", "proto", "protoze", "pred", "pres", "pri", "s", "se", "si",
    "sice", "svuj", "svych", "svym", "tak", "take", "tam", "te", "teho", "ten", "tento", "teto",
    "tim", "timto", "to", "tohle", "toho", "tohoto", "tom", "tomto", "tomu", "tu", "tuto", "ty",
    "tyto", "u", "uz", "v", "vam", "vas", "ve", "vice", "vse", "vsechno", "vy", "z", "za", "zase",
    "ze", "zda", "zde", "zkratka", "zpet", "jenom", "velmi", "proste", "vlastne", "napr", "atd",
    "apod", "tzv",
}

EXAM_CUE_WORDS = (
    "test", "testu", "testem", "zkous", "zkousce", "zkouska", "zapamat", "pamatovat", "poznamen",
    "dulezit", "bude", "nebude", "nemusite", "musite", "otazka", "ptat", "u zkousky",
)


def _strip_accents(s: str) -> str:
    return "".join(c for c in unicodedata.normalize("NFD", s) if unicodedata.category(c) != "Mn")


def _norm(s: str) -> str:
    s = _strip_accents((s or "").lower())
    s = re.sub(r"[^a-z0-9\s]", " ", s)
    return re.sub(r"\s+", " ", s).strip()


def _tokens(s: str) -> list[str]:
    return [t for t in _norm(s).split() if len(t) >= 3 and t not in STOPWORDS]


def _words(s: str) -> list[str]:
    return re.findall(r"[\wěščřžýáíéúůďťňó]+", (s or "").lower(), flags=re.UNICODE)


def _jaccard(a: set[str], b: set[str]) -> float:
    if not a or not b:
        return 0.0
    return len(a & b) / len(a | b)


def _containment(a: set[str], b: set[str]) -> float:
    if not a or not b:
        return 0.0
    return len(a & b) / min(len(a), len(b))


def _flatten(notes: dict) -> list[dict]:
    items: list[dict] = []

    for x in notes.get("summary") or []:
        if isinstance(x, str) and x.strip():
            items.append({"location": "summary", "kind": "summary", "text": x.strip()})

    for sec in notes.get("sections") or []:
        if not isinstance(sec, dict):
            continue
        heading = sec.get("heading") or "?"
        for b in sec.get("bullets") or []:
            if not isinstance(b, dict):
                continue
            text = (b.get("text") or "").strip()
            if text:
                items.append({"location": f"section:{heading}", "kind": "bullet", "text": text})
            for sub in b.get("subbullets") or []:
                sub = sub.strip() if isinstance(sub, str) else ""
                if sub:
                    items.append({"location": f"section:{heading}", "kind": "subbullet", "text": sub})

    for t in notes.get("terms") or []:
        if isinstance(t, dict):
            items.append(
                {
                    "location": "terms",
                    "kind": "term",
                    "text": f"{t.get('term', '')} – {t.get('definition', '')}".strip(),
                }
            )
    for f in notes.get("exam_flags") or []:
        if isinstance(f, dict):
            items.append(
                {
                    "location": "exam_flags",
                    "kind": "flag",
                    "text": f"{f.get('topic', '')} – {f.get('quote', '')}".strip(),
                }
            )
    for q in notes.get("qa") or []:
        if isinstance(q, dict):
            items.append(
                {
                    "location": "qa",
                    "kind": "qa",
                    "text": f"{q.get('question', '')} – {q.get('answer_summary', '')}".strip(),
                }
            )
    for q in notes.get("questions_for_teacher") or []:
        if isinstance(q, str) and q.strip():
            items.append({"location": "questions_for_teacher", "kind": "question", "text": q.strip()})
    return items


def _alias_regex(alias: str) -> re.Pattern | None:
    a = _norm(alias)
    if len(a) < 3:
        return None
    if " " in a:
        return re.compile(r"\b" + re.escape(a) + r"\b")
    # Allow common Czech inflection suffixes (Chopin -> Chopina, epos -> eposu).
    return re.compile(r"\b" + re.escape(a) + r"\w{0,4}\b")


def _entity_patterns(analysis: dict | None, notes: dict) -> dict[str, list[re.Pattern]]:
    out: dict[str, list[re.Pattern]] = {}
    if isinstance(analysis, dict):
        for ent in analysis.get("entities") or []:
            if not isinstance(ent, dict):
                continue
            name = (ent.get("name") or "").strip()
            if not name or re.search(r"\d", name):
                continue
            aliases = [name] + [a for a in (ent.get("spoken_as") or []) if isinstance(a, str)]
            pats = []
            for a in aliases:
                p = _alias_regex(a)
                if p and p.pattern not in {x.pattern for x in pats}:
                    pats.append(p)
            if pats:
                out[name] = pats
    # Also include bolded terms from the notes so repetition is caught even without analysis.
    for m in re.finditer(r"\*\*(.+?)\*\*", json.dumps(notes, ensure_ascii=False)):
        name = m.group(1).strip()
        if name and name not in out and not re.search(r"\d", name):
            p = _alias_regex(name)
            if p:
                out[name] = [p]
    return out


def _count_entities(items: list[dict], patterns: dict[str, list[re.Pattern]]) -> list[dict]:
    results = []
    for name, pats in patterns.items():
        locs: dict[str, int] = defaultdict(int)
        distinct_items = 0
        total = 0
        for item in items:
            norm = _norm(item["text"])
            n = sum(len(p.findall(norm)) for p in pats)
            if n:
                total += n
                distinct_items += 1
                locs[item["location"]] += n
        if total:
            results.append(
                {
                    "entity": name,
                    "occurrences": total,
                    "distinct_items": distinct_items,
                    "locations": dict(locs),
                }
            )
    results.sort(key=lambda r: (-r["distinct_items"], -r["occurrences"], r["entity"]))
    return results


def _repeated_ngrams(items: list[dict], n: int = 4, limit: int = 15) -> list[dict]:
    grams: dict[tuple[str, ...], set[int]] = defaultdict(set)
    for idx, item in enumerate(items):
        toks = [t for t in _norm(item["text"]).split() if t not in STOPWORDS and len(t) >= 3]
        for i in range(len(toks) - n + 1):
            gram = tuple(toks[i : i + n])
            if len(set(gram)) < n:
                continue
            grams[gram].add(idx)
    repeated = [
        {
            "phrase": " ".join(g),
            "count": len(idxs),
            "locations": sorted({items[i]["location"] for i in idxs}),
        }
        for g, idxs in grams.items()
        if len(idxs) >= 2
    ]
    repeated.sort(key=lambda r: (-r["count"], -len(r["phrase"]), r["phrase"]))
    return repeated[:limit]


def _duplicate_bullets(items: list[dict], limit: int = 12) -> list[dict]:
    candidates = [it for it in items if it["kind"] in {"bullet", "subbullet", "summary"}]
    toks = [set(_tokens(it["text"])) for it in candidates]
    out = []
    for i in range(len(candidates)):
        if len(toks[i]) < 3:
            continue
        for j in range(i + 1, len(candidates)):
            if len(toks[j]) < 3:
                continue
            jac = _jaccard(toks[i], toks[j])
            cont = _containment(toks[i], toks[j])
            if jac >= 0.5 or (cont >= 0.75 and min(len(toks[i]), len(toks[j])) >= 4):
                out.append(
                    {
                        "a": {"location": candidates[i]["location"], "text": candidates[i]["text"]},
                        "b": {"location": candidates[j]["location"], "text": candidates[j]["text"]},
                        "jaccard": round(jac, 2),
                        "containment": round(cont, 2),
                    }
                )
    out.sort(key=lambda r: (-max(r["jaccard"], r["containment"]), r["a"]["text"]))
    return out[:limit]


def _term_issues(notes: dict, analysis: dict | None, body_items: list[dict]) -> list[dict]:
    issues = []
    entity_types = {}
    if isinstance(analysis, dict):
        for ent in analysis.get("entities") or []:
            if isinstance(ent, dict) and ent.get("name"):
                entity_types[_norm(ent["name"])] = (ent.get("type") or "").lower()
    body_sets = [set(_tokens(it["text"])) for it in body_items]
    for t in notes.get("terms") or []:
        if not isinstance(t, dict):
            continue
        term = (t.get("term") or "").strip()
        definition = (t.get("definition") or "").strip()
        if not term or not definition:
            continue
        etype = entity_types.get(_norm(term), "")
        if etype in {"person", "work", "place", "event"}:
            issues.append(
                {
                    "severity": "warning",
                    "kind": "glossary_non_concept",
                    "detail": f"'{term}' is a {etype}, not a concept; keep it in the sections, not in terms.",
                }
            )
        if len(_words(definition)) > 28:
            issues.append(
                {
                    "severity": "warning",
                    "kind": "glossary_too_long",
                    "detail": f"Definition of '{term}' has {len(_words(definition))} words; keep it to one short sentence.",
                }
            )
        dtoks = set(_tokens(f"{term} {definition}"))
        for it, btoks in zip(body_items, body_sets):
            if _jaccard(dtoks, btoks) >= 0.5 or _containment(dtoks, btoks) >= 0.8:
                issues.append(
                    {
                        "severity": "warning",
                        "kind": "glossary_duplicates_body",
                        "detail": f"Glossary entry '{term}' duplicates bullet in {it['location']}: {it['text'][:120]}",
                    }
                )
                break
    return issues


def _flag_issues(notes: dict, transcript: dict) -> list[dict]:
    issues = []
    flags = [f for f in (notes.get("exam_flags") or []) if isinstance(f, dict)]
    transcript_norm = _norm(transcript.get("text", ""))
    if len(flags) > 4:
        issues.append(
            {
                "severity": "warning",
                "kind": "too_many_flags",
                "detail": f"{len(flags)} exam flags; keep at most 4 strongest.",
            }
        )
    for f in flags:
        quote = (f.get("quote") or "").strip()
        topic = (f.get("topic") or "").strip()
        reason = (f.get("reason") or "").strip().lower()
        nq = _norm(quote)
        wc = len(_words(quote))
        has_cue = any(c in nq for c in EXAM_CUE_WORDS)
        if not nq or nq not in transcript_norm:
            issues.append(
                {
                    "severity": "critical",
                    "kind": "quote_not_in_transcript",
                    "detail": f"Flag '{topic}': quote is not verbatim in transcript: {quote!r}",
                }
            )
        if wc < 4 and not has_cue:
            issues.append(
                {
                    "severity": "warning",
                    "kind": "weak_flag_quote",
                    "detail": f"Flag '{topic}': quote is too short/weak ({wc} words): {quote!r}",
                }
            )
        if reason not in {"cue", "repetition", "emphasis", "exclusion"}:
            issues.append(
                {
                    "severity": "warning",
                    "kind": "bad_flag_reason",
                    "detail": f"Flag '{topic}': invalid reason {reason!r}",
                }
            )
        try:
            conf = float(f.get("confidence", 0.5))
        except (TypeError, ValueError):
            conf = 0.5
        if conf < 0.6:
            issues.append(
                {
                    "severity": "warning",
                    "kind": "low_confidence_flag",
                    "detail": f"Flag '{topic}': confidence {conf}; drop unless clearly justified.",
                }
            )
    return issues


def build_quality_report(
    notes: dict,
    transcript: dict,
    analysis: dict | None = None,
    *,
    check_summary: bool = True,
) -> dict:
    items = _flatten(notes)
    body_items = [it for it in items if it["kind"] in {"bullet", "subbullet"}]
    summary_items = [it for it in items if it["kind"] == "summary"]

    patterns = _entity_patterns(analysis, notes)
    body_entities = _count_entities(body_items, patterns)
    all_entities = _count_entities(items, patterns)

    entity_types: dict[str, str] = {}
    if isinstance(analysis, dict):
        for ent in analysis.get("entities") or []:
            if isinstance(ent, dict) and ent.get("name"):
                entity_types[_norm(ent["name"])] = (ent.get("type") or "").lower()

    # A canonical-place violation means the same person/work/concept is explained in
    # more than one section. Countries/places naturally occur in context, so skip them;
    # repeated mentions inside a single section are fine.
    entity_repetitions = [
        e
        for e in body_entities
        if e["distinct_items"] >= 2
        and len(e["locations"]) >= 2
        and entity_types.get(_norm(e["entity"]), "other") != "place"
    ]
    entity_overview = all_entities[:20]

    bold_counts: dict[str, dict] = {}
    for it in body_items:
        for m in re.finditer(r"\*\*(.+?)\*\*", it["text"]):
            name = m.group(1).strip()
            key = _norm(name)
            if not key:
                continue
            rec = bold_counts.setdefault(key, {"term": name, "items": set(), "locations": set()})
            rec["items"].add(it["text"])
            rec["locations"].add(it["location"])
    bold_repetitions = [
        {
            "term": r["term"],
            "distinct_items": len(r["items"]),
            "locations": sorted(r["locations"]),
        }
        for r in bold_counts.values()
        if len(r["items"]) >= 2
    ]
    bold_repetitions.sort(key=lambda r: (-r["distinct_items"], r["term"]))

    repeated_phrases = _repeated_ngrams(body_items)
    duplicate_bullets = _duplicate_bullets(items)

    summary_issues = []
    if check_summary and "summary" in notes:
        if not (2 <= len(summary_items) <= 4):
            summary_issues.append(
                {
                    "severity": "warning",
                    "kind": "summary_count",
                    "detail": f"Summary has {len(summary_items)} bullets; expected 2-4.",
                }
            )
        body_sets = [set(_tokens(it["text"])) for it in body_items]
        for s in summary_items:
            stoks = set(_tokens(s["text"]))
            for it, btoks in zip(body_items, body_sets):
                if _jaccard(stoks, btoks) >= 0.45 or _containment(stoks, btoks) >= 0.7:
                    summary_issues.append(
                        {
                            "severity": "warning",
                            "kind": "summary_duplicates_body",
                            "detail": f"Summary bullet repeats body ({it['location']}): {s['text'][:120]}",
                        }
                    )
                    break
            if len(_words(s["text"])) > 32:
                summary_issues.append(
                    {
                        "severity": "warning",
                        "kind": "summary_too_long",
                        "detail": f"Summary bullet has {len(_words(s['text']))} words; keep it short.",
                    }
                )

    term_issues = _term_issues(notes, analysis, body_items) if notes.get("terms") else []
    flag_issues = _flag_issues(notes, transcript) if "exam_flags" in notes else []

    question_issues = []
    questions = [q for q in (notes.get("questions_for_teacher") or []) if isinstance(q, str) and q.strip()]
    if len(questions) > 4:
        question_issues.append(
            {
                "severity": "warning",
                "kind": "too_many_questions",
                "detail": f"{len(questions)} questions for teacher; keep at most 3-4.",
            }
        )

    issue_records = (
        [
            {
                "severity": "warning",
                "kind": "entity_repetition",
                "detail": f"'{e['entity']}' appears in {e['distinct_items']} body items: {list(e['locations'])}",
            }
            for e in entity_repetitions[:12]
        ]
        + [
            {
                "severity": "warning",
                "kind": "duplicate_bullets",
                "detail": (
                    f"Near-duplicate: {d['a']['text'][:90]!r} vs {d['b']['text'][:90]!r} "
                    f"({max(d['jaccard'], d['containment'])})"
                ),
            }
            for d in duplicate_bullets
        ]
        + summary_issues
        + term_issues
        + flag_issues
        + question_issues
    )

    severity = Counter(r["severity"] for r in issue_records)
    counts = {
        "summary": len(summary_items),
        "sections": len(notes.get("sections") or []),
        "body_bullets": len(body_items),
        "terms": len(notes.get("terms") or []),
        "exam_flags": len(notes.get("exam_flags") or []),
        "qa": len(notes.get("qa") or []),
        "questions_for_teacher": len(questions),
        "body_words": sum(len(_words(it["text"])) for it in body_items),
    }
    return {
        "counts": counts,
        "severity": {
            "critical": severity.get("critical", 0),
            "warning": severity.get("warning", 0),
            "info": severity.get("info", 0),
        },
        "entity_repetitions": entity_repetitions[:15],
        "entity_overview": entity_overview,
        "bold_repetitions": bold_repetitions[:15],
        "repeated_phrases": repeated_phrases,
        "duplicate_bullets": duplicate_bullets,
        "summary_issues": summary_issues,
        "term_issues": term_issues,
        "flag_issues": flag_issues,
        "question_issues": question_issues,
        "issues": issue_records,
    }


def report_score(report: dict) -> int:
    sev = report.get("severity") or {}
    return (
        int(sev.get("critical", 0)) * 100
        + int(sev.get("warning", 0)) * 10
        + len(report.get("duplicate_bullets") or []) * 5
        + len(report.get("entity_repetitions") or []) * 2
        + len(report.get("repeated_phrases") or [])
    )


def needs_edit_retry(report: dict) -> bool:
    sev = report.get("severity") or {}
    if sev.get("critical", 0) or sev.get("warning", 0):
        return True
    if report.get("duplicate_bullets") or report.get("summary_issues") or report.get("flag_issues"):
        return True
    if report.get("term_issues"):
        return True
    if len(report.get("entity_repetitions") or []) >= 3:
        return True
    if len(report.get("repeated_phrases") or []) >= 3:
        return True
    return False


def main() -> None:
    ap = argparse.ArgumentParser(description="Quality report for notes JSON")
    ap.add_argument("notes", type=Path)
    ap.add_argument("transcript", type=Path)
    ap.add_argument("--analysis", type=Path)
    args = ap.parse_args()
    notes = json.loads(args.notes.read_text(encoding="utf-8"))
    transcript = json.loads(args.transcript.read_text(encoding="utf-8"))
    analysis = json.loads(args.analysis.read_text(encoding="utf-8")) if args.analysis else None
    report = build_quality_report(notes, transcript, analysis)
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
