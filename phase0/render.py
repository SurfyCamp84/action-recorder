#!/usr/bin/env python3
"""Phase 0: render notes JSON to Markdown and a Comfortaa-styled DOCX."""

from __future__ import annotations

import argparse
import re
from pathlib import Path

from docx import Document
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml.ns import qn
from docx.shared import Cm, Pt

from common import ROOT, die, fmt_ts, read_json

FONT = "Comfortaa"
BODY_PT = 13.5
TITLE_PT = 24.5
H1_PT = 19.5
H2_PT = 14.0


def _first_ts(source) -> str:
    if isinstance(source, list) and source:
        s = source[0]
        if isinstance(s, dict):
            return fmt_ts(float(s.get("start", 0.0)))
    return ""


def _clean_inline(text) -> str:
    """Avoid broken/nested **bold** markers in model output."""
    s = str(text or "").strip()
    if s.count("**") > 2 or s.count("**") % 2:
        s = s.replace("**", "")
    return s


def _wrap_bold(text) -> str:
    s = _clean_inline(text)
    return s if "**" in s else f"**{s}**"


def _split_flags(notes: dict) -> tuple[list[dict], list[dict]]:
    flags = [f for f in (notes.get("exam_flags") or []) if isinstance(f, dict)]
    possible = [f for f in flags if f.get("reason") != "exclusion"]
    excluded = [f for f in flags if f.get("reason") == "exclusion"]
    return possible, excluded


def build_markdown(notes: dict) -> str:
    lines: list[str] = [f"# {_clean_inline(notes.get('title', 'Poznámky'))}", ""]
    if notes.get("summary"):
        lines += ["## Shrnutí", ""]
        lines += [f"- {_clean_inline(x)}" for x in notes["summary"]]
        lines.append("")
    for sec in notes.get("sections") or []:
        lines += [f"## {_clean_inline(sec.get('heading', ''))}", ""]
        for b in sec.get("bullets") or []:
            lines.append(f"- {_clean_inline(b.get('text', ''))}")
            for sub in b.get("subbullets") or []:
                lines.append(f"  - {_clean_inline(sub)}")
        lines.append("")
    if notes.get("terms"):
        lines += ["## Pojmy", ""]
        for t in notes["terms"]:
            lines.append(f"- {_wrap_bold(t.get('term', ''))} – {_clean_inline(t.get('definition', ''))}")
        lines.append("")
    possible, excluded = _split_flags(notes)
    if possible:
        lines += ["## Možné u testu", ""]
        for f in possible:
            ts = _first_ts(f.get("source"))
            meta = f"{f.get('reason', '')}, {int(round(float(f.get('confidence', 0)) * 100))} %"
            suffix = f" ({ts}; {meta})" if ts else f" ({meta})"
            lines.append(f"- {_wrap_bold(f.get('topic', ''))} – „{f.get('quote', '')}“{suffix}")
        lines.append("")
    if excluded:
        lines += ["## Co u testu nebude", ""]
        for f in excluded:
            ts = _first_ts(f.get("source"))
            suffix = f" ({ts})" if ts else ""
            lines.append(f"- {_wrap_bold(f.get('topic', ''))} – „{f.get('quote', '')}“{suffix}")
        lines.append("")
    if notes.get("qa"):
        lines += ["## Otázky a vyjasnění", ""]
        for q in notes["qa"]:
            ts = _first_ts(q.get("source"))
            suffix = f" ({ts})" if ts else ""
            lines.append(
                f"- {_clean_inline(q.get('question', ''))} – {_clean_inline(q.get('answer_summary', ''))}{suffix}"
            )
        lines.append("")
    if notes.get("questions_for_teacher"):
        lines += ["## Na co se zeptat", ""]
        lines += [f"- {_clean_inline(q)}" for q in notes["questions_for_teacher"]]
        lines.append("")
    return "\n".join(lines).rstrip() + "\n"


def _set_run_font(run, *, size: float, bold: bool = False, underline: bool = False) -> None:
    run.font.name = FONT
    run.font.size = Pt(size)
    run.font.bold = bold
    run.font.underline = underline
    rpr = run._element.get_or_add_rPr()
    rfonts = rpr.find(qn("w:rFonts"))
    if rfonts is None:
        rfonts = rpr.makeelement(qn("w:rFonts"), {})
        rpr.append(rfonts)
    for attr in ("w:ascii", "w:hAnsi", "w:cs", "w:eastAsia"):
        rfonts.set(qn(attr), FONT)


def _add_rich(paragraph, text: str, *, size: float = BODY_PT, bold: bool = False) -> None:
    text = _clean_inline(text)
    parts = text.split("**")
    for i, part in enumerate(parts):
        if not part:
            continue
        run = paragraph.add_run(part)
        _set_run_font(run, size=size, bold=bold or (i % 2 == 1))


def _title(doc: Document, text: str) -> None:
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(20)
    r = p.add_run(text)
    _set_run_font(r, size=TITLE_PT, bold=False)


def _h1(doc: Document, text: str) -> None:
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(18)
    p.paragraph_format.space_after = Pt(8)
    p.paragraph_format.keep_with_next = True
    r = p.add_run(text)
    _set_run_font(r, size=H1_PT, bold=True, underline=True)


def _h2(doc: Document, text: str) -> None:
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(12)
    p.paragraph_format.space_after = Pt(4)
    p.paragraph_format.keep_with_next = True
    r = p.add_run(text)
    _set_run_font(r, size=H2_PT, bold=True)


def _bullet(doc: Document, text: str, *, level: int = 0) -> None:
    indent_cm = 0.63 + 0.63 * level
    p = doc.add_paragraph()
    pf = p.paragraph_format
    pf.left_indent = Cm(indent_cm)
    pf.first_line_indent = Cm(-0.63)
    pf.space_before = Pt(0)
    pf.space_after = Pt(4)
    pf.line_spacing = 1.15
    r = p.add_run("- ")
    _set_run_font(r, size=BODY_PT)
    _add_rich(p, text, size=BODY_PT)


def build_docx(notes: dict, out_path: Path) -> None:
    doc = Document()
    section = doc.sections[0]
    section.page_width = Cm(21.0)
    section.page_height = Cm(29.7)
    section.left_margin = Cm(3.1)
    section.right_margin = Cm(2.8)
    section.top_margin = Cm(2.8)
    section.bottom_margin = Cm(2.5)

    # Base Normal style: Comfortaa 13.3 pt.
    normal = doc.styles["Normal"]
    normal.font.name = FONT
    normal.font.size = Pt(BODY_PT)
    rpr = normal.element.get_or_add_rPr()
    rfonts = rpr.find(qn("w:rFonts"))
    if rfonts is None:
        rfonts = rpr.makeelement(qn("w:rFonts"), {})
        rpr.append(rfonts)
    for attr in ("w:ascii", "w:hAnsi", "w:cs", "w:eastAsia"):
        rfonts.set(qn(attr), FONT)
    normal.paragraph_format.space_after = Pt(0)
    normal.paragraph_format.line_spacing = 1.15

    doc.core_properties.title = notes.get("title", "Poznámky")
    doc.core_properties.subject = notes.get("subject", "")
    doc.core_properties.author = notes.get("teacher", "")

    _title(doc, notes.get("title", "Poznámky"))

    if notes.get("summary"):
        _h1(doc, "Shrnutí")
        for item in notes["summary"]:
            _bullet(doc, str(item))

    for sec in notes.get("sections") or []:
        _h1(doc, sec.get("heading", ""))
        for b in sec.get("bullets") or []:
            _bullet(doc, b.get("text", ""))
            for sub in b.get("subbullets") or []:
                _bullet(doc, sub, level=1)

    if notes.get("terms"):
        _h1(doc, "Pojmy")
        for t in notes["terms"]:
            _bullet(doc, f"{_wrap_bold(t.get('term', ''))} – {t.get('definition', '')}")

    if notes.get("exam_flags"):
        possible, excluded = _split_flags(notes)
        if possible:
            _h1(doc, "Možné u testu")
            for f in possible:
                ts = _first_ts(f.get("source"))
                meta = f"{f.get('reason', '')}, {int(round(float(f.get('confidence', 0)) * 100))} %"
                suffix = f" ({ts}; {meta})" if ts else f" ({meta})"
                _bullet(doc, f"{_wrap_bold(f.get('topic', ''))} – „{f.get('quote', '')}“{suffix}")
        if excluded:
            _h1(doc, "Co u testu nebude")
            for f in excluded:
                ts = _first_ts(f.get("source"))
                suffix = f" ({ts})" if ts else ""
                _bullet(doc, f"{_wrap_bold(f.get('topic', ''))} – „{f.get('quote', '')}“{suffix}")

    if notes.get("qa"):
        _h1(doc, "Otázky a vyjasnění")
        for q in notes["qa"]:
            ts = _first_ts(q.get("source"))
            suffix = f" ({ts})" if ts else ""
            _bullet(
                doc,
                f"{q.get('question', '')} – {_clean_inline(q.get('answer_summary', ''))}{suffix}",
            )

    if notes.get("questions_for_teacher"):
        _h1(doc, "Na co se zeptat")
        for q in notes["questions_for_teacher"]:
            _bullet(doc, q)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    doc.save(out_path)


def render_notes(notes_path: Path, out_dir: Path, *, md_name: str = "notes.md", docx_name: str = "notes.docx") -> tuple[Path, Path]:
    notes = read_json(notes_path)
    out_dir.mkdir(parents=True, exist_ok=True)
    md_path = out_dir / md_name
    docx_path = out_dir / docx_name
    md_path.write_text(build_markdown(notes), encoding="utf-8")
    build_docx(notes, docx_path)
    print(f"wrote {md_path} and {docx_path}")
    return md_path, docx_path


def main() -> None:
    ap = argparse.ArgumentParser(description="Phase 0: render notes")
    ap.add_argument("notes", type=Path)
    ap.add_argument("--out-dir", type=Path, default=ROOT / "samples" / "phase0-output")
    ap.add_argument("--md-name", default="notes.md")
    ap.add_argument("--docx-name", default="notes.docx")
    args = ap.parse_args()
    render_notes(args.notes, args.out_dir, md_name=args.md_name, docx_name=args.docx_name)


if __name__ == "__main__":
    main()
