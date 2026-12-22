#!/usr/bin/env python3
"""Render pure lecture notes (theme or year document) to Markdown, HTML, DOCX and PDF.

Document shape (year doc):
{
  "year": 2026, "subject": "Čeština",
  "themes": [
    {"theme": "Romantismus", "lectures": [...], "sections": [...],
     "summary": ["..."], "exam": {"will": [...], "wont": [...]}}
  ]
}
A single theme doc ({"theme": "...", "sections": [...], ...}) is also accepted.
"""

from __future__ import annotations

import argparse
import html
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

from docx import Document
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml.ns import qn
from docx.shared import Cm, Pt

from common import ROOT, fmt_ts, read_json

FONT = "Comfortaa"
BODY_PT = 13.5
TITLE_PT = 24.5
H1_PT = 19.5
H2_PT = 14.0


def _clean_inline(text) -> str:
    s = str(text or "").strip()
    # Keep balanced bold markers (including multiple pairs per bullet); strip only unbalanced ones.
    if s.count("**") % 2:
        s = s.replace("**", "")
    return s


def _wrap_bold(text) -> str:
    s = _clean_inline(text)
    return s if "**" in s else f"**{s}**"


def _html_inline(text) -> str:
    s = html.escape(_clean_inline(text), quote=False)
    parts = s.split("**")
    return "".join(f"<strong>{p}</strong>" if i % 2 == 1 and p else p for i, p in enumerate(parts))


def _exam_line(item: dict) -> str:
    topic = _wrap_bold(item.get("topic", ""))
    detail = _clean_inline(item.get("detail", ""))
    return f"{topic} – {detail}" if detail else topic


def _doc_structure(doc: dict) -> tuple[str, list[dict], bool]:
    if isinstance(doc.get("themes"), list):
        subject = _clean_inline(doc.get("subject", ""))
        year = doc.get("year", "")
        title = f"{subject} {year}".strip() if subject and subject.lower() not in {"neuvedeno"} else f"Výpisky {year}".strip()
        themes = [t for t in doc["themes"] if isinstance(t, dict)]
        return title, themes, True
    title = _clean_inline(doc.get("theme") or doc.get("title") or "Výpisky")
    return title, [doc], False


def _theme_sections(theme: dict) -> list[dict]:
    out = []
    for sec in theme.get("sections") or []:
        if not isinstance(sec, dict):
            continue
        heading = _clean_inline(sec.get("heading", ""))
        bullets = []
        for b in sec.get("bullets") or []:
            if isinstance(b, dict) and _clean_inline(b.get("text", "")):
                bullets.append(
                    {
                        "text": _clean_inline(b.get("text", "")),
                        "subbullets": [_clean_inline(s) for s in (b.get("subbullets") or []) if _clean_inline(s)],
                    }
                )
        if heading and bullets:
            out.append({"heading": heading, "bullets": bullets})
    return out


def _exam_groups(theme: dict) -> tuple[list[dict], list[dict]]:
    exam = theme.get("exam") if isinstance(theme.get("exam"), dict) else {}
    will = [x for x in (exam.get("will") or []) if isinstance(x, dict) and _clean_inline(x.get("topic", ""))]
    wont = [x for x in (exam.get("wont") or []) if isinstance(x, dict) and _clean_inline(x.get("topic", ""))]
    return will, wont


# ---------------------------------------------------------------------------
# Markdown / HTML
# ---------------------------------------------------------------------------

def build_markdown(doc: dict) -> str:
    title, themes, multi = _doc_structure(doc)
    lines = [f"# {title}", ""]
    for theme in themes:
        if multi:
            lines += [f"## {_clean_inline(theme.get('theme', ''))}", ""]
            h = "###"
        else:
            h = "##"
        for sec in _theme_sections(theme):
            lines += [f"{h} {sec['heading']}", ""]
            for b in sec["bullets"]:
                lines.append(f"- {b['text']}")
                for sub in b["subbullets"]:
                    lines.append(f"  - {sub}")
            lines.append("")
        summary = [_clean_inline(x) for x in (theme.get("summary") or []) if _clean_inline(x)]
        if summary:
            lines += [f"{h} Shrnutí", ""]
            lines += [f"- {x}" for x in summary]
            lines.append("")
        will, wont = _exam_groups(theme)
        if will or wont:
            lines += [f"{h} K testu", ""]
            if will:
                lines.append("- **bude u testu**")
                lines += [f"  - {_exam_line(it)}" for it in will]
            if wont:
                lines.append("- **nebude u testu**")
                lines += [f"  - {_exam_line(it)}" for it in wont]
            lines.append("")
    return "\n".join(lines).rstrip() + "\n"


HTML_STYLE = """
:root { --ink: #111; --muted: #555; --rule: #ddd; }
* { box-sizing: border-box; }
body {
  margin: 0; padding: 24px 12px 64px; background: #efefef; color: var(--ink);
  font-family: "Comfortaa", "Segoe UI", system-ui, -apple-system, sans-serif;
  font-size: 17px; line-height: 1.55;
}
.page { max-width: 820px; margin: 0 auto; background: #fff; padding: 48px 56px 56px; box-shadow: 0 2px 14px rgba(0,0,0,.10); }
h1 { font-size: 2.1rem; font-weight: 400; text-align: center; margin: 0 0 1.6rem; line-height: 1.25; }
h2 { font-size: 1.55rem; font-weight: 700; text-decoration: underline; text-underline-offset: 4px; margin: 2.2rem 0 .8rem; line-height: 1.3; }
h3 { font-size: 1.25rem; font-weight: 700; margin: 1.8rem 0 .6rem; line-height: 1.3; }
ul { list-style: none; margin: 0; padding: 0 0 0 1.35rem; }
li { position: relative; padding-left: 1.05rem; margin: .3rem 0; }
li::before { content: "-"; position: absolute; left: 0; }
li ul { padding-left: 1.1rem; margin: .2rem 0; }
strong { font-weight: 700; }
@media (max-width: 640px) {
  body { padding: 0 0 40px; background: #fff; font-size: 16px; }
  .page { padding: 28px 20px 36px; box-shadow: none; }
  h1 { font-size: 1.7rem; }
  h2 { font-size: 1.3rem; }
  h3 { font-size: 1.1rem; }
}
@media print {
  body { background: #fff; padding: 0; font-size: 12pt; }
  .page { box-shadow: none; margin: 0; max-width: none; padding: 0; }
  @page { size: A4; margin: 2.5cm 2.8cm; }
}
"""


def build_html(doc: dict) -> str:
    title, themes, multi = _doc_structure(doc)
    out: list[str] = []
    add = out.append
    add("<!doctype html>")
    add('<html lang="cs">')
    add("<head>")
    add('<meta charset="utf-8">')
    add('<meta name="viewport" content="width=device-width, initial-scale=1">')
    add(f"<title>{html.escape(title)}</title>")
    add('<link rel="preconnect" href="https://fonts.googleapis.com">')
    add('<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>')
    add('<link href="https://fonts.googleapis.com/css2?family=Comfortaa:wght@400;700&display=swap" rel="stylesheet">')
    add(f"<style>{HTML_STYLE}</style>")
    add("</head>")
    add("<body>")
    add('<main class="page">')
    add(f"<h1>{html.escape(title)}</h1>")
    for theme in themes:
        if multi:
            add(f"<h2>{_html_inline(theme.get('theme', ''))}</h2>")
            htag = "h3"
        else:
            htag = "h2"
        for sec in _theme_sections(theme):
            add(f"<{htag}>{_html_inline(sec['heading'])}</{htag}>")
            add("<ul>")
            for b in sec["bullets"]:
                if b["subbullets"]:
                    add(f"<li>{_html_inline(b['text'])}<ul>")
                    for sub in b["subbullets"]:
                        add(f"<li>{_html_inline(sub)}</li>")
                    add("</ul></li>")
                else:
                    add(f"<li>{_html_inline(b['text'])}</li>")
            add("</ul>")
        summary = [_clean_inline(x) for x in (theme.get("summary") or []) if _clean_inline(x)]
        if summary:
            add(f"<{htag}>Shrnutí</{htag}>")
            add("<ul>")
            for x in summary:
                add(f"<li>{_html_inline(x)}</li>")
            add("</ul>")
        will, wont = _exam_groups(theme)
        if will or wont:
            add(f"<{htag}>K testu</{htag}>")
            add("<ul>")
            if will:
                add("<li><strong>bude u testu</strong><ul>")
                for it in will:
                    add(f"<li>{_html_inline(_exam_line(it))}</li>")
                add("</ul></li>")
            if wont:
                add("<li><strong>nebude u testu</strong><ul>")
                for it in wont:
                    add(f"<li>{_html_inline(_exam_line(it))}</li>")
                add("</ul></li>")
            add("</ul>")
    add("</main>")
    add("</body>")
    add("</html>")
    return "\n".join(out) + "\n"


# ---------------------------------------------------------------------------
# DOCX
# ---------------------------------------------------------------------------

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
    for i, part in enumerate(text.split("**")):
        if not part:
            continue
        run = paragraph.add_run(part)
        _set_run_font(run, size=size, bold=bold or (i % 2 == 1))


def _title(doc: Document, text: str) -> None:
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(20)
    r = p.add_run(_clean_inline(text))
    _set_run_font(r, size=TITLE_PT, bold=False)


def _h1(doc: Document, text: str) -> None:
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(18)
    p.paragraph_format.space_after = Pt(8)
    p.paragraph_format.keep_with_next = True
    r = p.add_run(_clean_inline(text))
    _set_run_font(r, size=H1_PT, bold=True, underline=True)


def _h2(doc: Document, text: str) -> None:
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(12)
    p.paragraph_format.space_after = Pt(4)
    p.paragraph_format.keep_with_next = True
    r = p.add_run(_clean_inline(text))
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


def build_docx(doc_data: dict, out_path: Path) -> None:
    title, themes, multi = _doc_structure(doc_data)
    doc = Document()
    section = doc.sections[0]
    section.page_width = Cm(21.0)
    section.page_height = Cm(29.7)
    section.left_margin = Cm(3.1)
    section.right_margin = Cm(2.8)
    section.top_margin = Cm(2.8)
    section.bottom_margin = Cm(2.5)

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

    doc.core_properties.title = title
    doc.core_properties.subject = str(doc_data.get("subject", ""))
    doc.core_properties.author = str(doc_data.get("teacher", ""))

    _title(doc, title)

    for theme in themes:
        if multi:
            _h1(doc, theme.get("theme", ""))
            head = _h2
        else:
            head = _h1
        for sec in _theme_sections(theme):
            head(doc, sec["heading"])
            for b in sec["bullets"]:
                _bullet(doc, b["text"])
                for sub in b["subbullets"]:
                    _bullet(doc, sub, level=1)
        summary = [_clean_inline(x) for x in (theme.get("summary") or []) if _clean_inline(x)]
        if summary:
            head(doc, "Shrnutí")
            for x in summary:
                _bullet(doc, x)
        will, wont = _exam_groups(theme)
        if will or wont:
            head(doc, "K testu")
            if will:
                _bullet(doc, "**bude u testu**")
                for it in will:
                    _bullet(doc, _exam_line(it), level=1)
            if wont:
                _bullet(doc, "**nebude u testu**")
                for it in wont:
                    _bullet(doc, _exam_line(it), level=1)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    doc.save(out_path)


# ---------------------------------------------------------------------------
# PDF / entry point
# ---------------------------------------------------------------------------

def docx_to_pdf(docx_path: Path, pdf_path: Path | None = None, timeout: int = 180) -> Path | None:
    exe = shutil.which("soffice") or shutil.which("libreoffice")
    if not exe:
        print("LibreOffice not found; skipping PDF (DOCX and HTML still written)")
        return None
    out_dir = docx_path.parent
    with tempfile.TemporaryDirectory(prefix="lo-profile-") as profile_dir:
        cmd = [
            exe,
            f"-env:UserInstallation={Path(profile_dir).resolve().as_uri()}",
            "--headless",
            "--norestore",
            "--convert-to",
            "pdf",
            "--outdir",
            str(out_dir),
            str(docx_path),
        ]
        try:
            p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
        except subprocess.TimeoutExpired:
            print("LibreOffice PDF conversion timed out; skipping PDF")
            return None
    produced = out_dir / (docx_path.stem + ".pdf")
    if p.returncode != 0 or not produced.exists():
        print(f"LibreOffice PDF conversion failed ({p.returncode}): {p.stderr[-300:]}")
        return None
    target = pdf_path or produced
    if produced != target:
        if target.exists():
            target.unlink()
        produced.replace(target)
    return target


def render_notes(
    notes_path: Path,
    out_dir: Path,
    *,
    md_name: str = "notes.md",
    docx_name: str = "notes.docx",
    html_name: str = "notes.html",
    pdf_name: str = "notes.pdf",
    make_pdf: bool = True,
) -> tuple[Path, Path, Path, Path | None]:
    doc = read_json(notes_path)
    out_dir.mkdir(parents=True, exist_ok=True)
    md_path = out_dir / md_name
    docx_path = out_dir / docx_name
    html_path = out_dir / html_name
    md_path.write_text(build_markdown(doc), encoding="utf-8")
    html_path.write_text(build_html(doc), encoding="utf-8")
    build_docx(doc, docx_path)
    pdf_path = docx_to_pdf(docx_path, out_dir / pdf_name) if make_pdf else None
    if make_pdf and pdf_path is None:
        # Never leave a stale PDF from a previous render when LibreOffice is missing/failed.
        stale_pdf = out_dir / pdf_name
        if stale_pdf.exists():
            stale_pdf.unlink()
    written = [str(md_path), str(html_path), str(docx_path)]
    if pdf_path:
        written.append(str(pdf_path))
    print("wrote " + ", ".join(written))
    return md_path, docx_path, html_path, pdf_path


def main() -> None:
    ap = argparse.ArgumentParser(description="Phase 0: render pure notes")
    ap.add_argument("notes", type=Path)
    ap.add_argument("--out-dir", type=Path, default=ROOT / "samples" / "phase0-output")
    ap.add_argument("--md-name", default="notes.md")
    ap.add_argument("--docx-name", default="notes.docx")
    ap.add_argument("--html-name", default="notes.html")
    ap.add_argument("--pdf-name", default="notes.pdf")
    ap.add_argument("--no-pdf", action="store_true")
    args = ap.parse_args()
    render_notes(
        args.notes,
        args.out_dir,
        md_name=args.md_name,
        docx_name=args.docx_name,
        html_name=args.html_name,
        pdf_name=args.pdf_name,
        make_pdf=not args.no_pdf,
    )


if __name__ == "__main__":
    main()
