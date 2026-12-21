#!/usr/bin/env python3
"""Phase 0: render notes JSON to Markdown, HTML and a Comfortaa-styled DOCX."""

from __future__ import annotations

import argparse
import html
import re
import shutil
import subprocess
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


def _html_inline(text) -> str:
    s = html.escape(_clean_inline(text), quote=False)
    parts = s.split("**")
    out = []
    for i, part in enumerate(parts):
        out.append(f"<strong>{part}</strong>" if i % 2 == 1 and part else part)
    return "".join(out)


HTML_STYLE = """
:root { --ink: #111; --muted: #555; --rule: #ddd; }
* { box-sizing: border-box; }
body {
  margin: 0; padding: 24px 12px 64px; background: #efefef; color: var(--ink);
  font-family: "Comfortaa", "Segoe UI", system-ui, -apple-system, sans-serif;
  font-size: 17px; line-height: 1.55;
}
.page {
  max-width: 820px; margin: 0 auto; background: #fff; padding: 48px 56px 56px;
  box-shadow: 0 2px 14px rgba(0,0,0,.10);
}
h1 { font-size: 2.1rem; font-weight: 400; text-align: center; margin: 0 0 .4rem; line-height: 1.25; }
.meta { text-align: center; color: var(--muted); font-size: .9rem; margin: 0 0 2.2rem; }
h2 {
  font-size: 1.4rem; font-weight: 700; text-decoration: underline; text-underline-offset: 4px;
  margin: 2.1rem 0 .8rem; line-height: 1.3;
}
ul { list-style: none; margin: 0; padding: 0 0 0 1.35rem; }
li { position: relative; padding-left: 1.05rem; margin: .3rem 0; }
li::before { content: "-"; position: absolute; left: 0; }
li ul { padding-left: 1.1rem; margin: .2rem 0 .2rem; }
strong { font-weight: 700; }
.quote { color: var(--ink); }
.small { color: var(--muted); font-size: .85rem; }
footer { margin-top: 2.5rem; padding-top: .9rem; border-top: 1px solid var(--rule); color: var(--muted); font-size: .8rem; }
@media (max-width: 640px) {
  body { padding: 0 0 40px; background: #fff; font-size: 16px; }
  .page { padding: 28px 20px 36px; box-shadow: none; }
  h1 { font-size: 1.7rem; }
  h2 { font-size: 1.2rem; }
}
@media print {
  body { background: #fff; padding: 0; font-size: 12pt; }
  .page { box-shadow: none; margin: 0; max-width: none; padding: 0; }
  @page { size: A4; margin: 2.5cm 2.8cm; }
}
"""


def build_html(notes: dict) -> str:
    title = _clean_inline(notes.get("title", "Poznámky"))
    subject = _clean_inline(notes.get("subject", ""))
    teacher = _clean_inline(notes.get("teacher", ""))
    meta_bits = [x for x in (subject, teacher) if x and x.lower() not in {"neuvedeno", "neuvedeno."}]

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
    if meta_bits:
        add(f'<p class="meta">{html.escape(" · ".join(meta_bits))}</p>')
    else:
        add('<p class="meta">Poznámky z přednášky</p>')

    if notes.get("summary"):
        add("<h2>Shrnutí</h2>")
        add("<ul>")
        for item in notes["summary"]:
            add(f"<li>{_html_inline(item)}</li>")
        add("</ul>")

    for sec in notes.get("sections") or []:
        add(f"<h2>{_html_inline(sec.get('heading', ''))}</h2>")
        add("<ul>")
        for b in sec.get("bullets") or []:
            subs = b.get("subbullets") or []
            if subs:
                add(f"<li>{_html_inline(b.get('text', ''))}<ul>")
                for sub in subs:
                    add(f"<li>{_html_inline(sub)}</li>")
                add("</ul></li>")
            else:
                add(f"<li>{_html_inline(b.get('text', ''))}</li>")
        add("</ul>")

    if notes.get("terms"):
        add("<h2>Pojmy</h2>")
        add("<ul>")
        for t in notes["terms"]:
            add(f"<li>{_html_inline(_wrap_bold(t.get('term', '')))} – {_html_inline(t.get('definition', ''))}</li>")
        add("</ul>")

    possible, excluded = _split_flags(notes)
    if possible:
        add("<h2>Možné u testu</h2>")
        add("<ul>")
        for f in possible:
            ts = _first_ts(f.get("source"))
            meta = f"{f.get('reason', '')}, {int(round(float(f.get('confidence', 0)) * 100))} %"
            suffix = f" ({ts}; {meta})" if ts else f" ({meta})"
            add(
                f"<li>{_html_inline(_wrap_bold(f.get('topic', '')))} – "
                f"<span class=\"quote\">„{html.escape(f.get('quote', ''), quote=False)}“</span>"
                f"<span class=\"small\">{html.escape(suffix)}</span></li>"
            )
        add("</ul>")
    if excluded:
        add("<h2>Co u testu nebude</h2>")
        add("<ul>")
        for f in excluded:
            ts = _first_ts(f.get("source"))
            suffix = f" ({ts})" if ts else ""
            add(
                f"<li>{_html_inline(_wrap_bold(f.get('topic', '')))} – "
                f"<span class=\"quote\">„{html.escape(f.get('quote', ''), quote=False)}“</span>"
                f"<span class=\"small\">{html.escape(suffix)}</span></li>"
            )
        add("</ul>")

    if notes.get("qa"):
        add("<h2>Otázky a vyjasnění</h2>")
        add("<ul>")
        for q in notes["qa"]:
            ts = _first_ts(q.get("source"))
            suffix = f" ({ts})" if ts else ""
            add(
                f"<li>{_html_inline(q.get('question', ''))} – "
                f"{_html_inline(q.get('answer_summary', ''))}"
                f"<span class=\"small\">{html.escape(suffix)}</span></li>"
            )
        add("</ul>")

    if notes.get("questions_for_teacher"):
        add("<h2>Na co se zeptat</h2>")
        add("<ul>")
        for q in notes["questions_for_teacher"]:
            add(f"<li>{_html_inline(q)}</li>")
        add("</ul>")

    add('<footer>Vygenerováno z přepisu přednášky. Zkontroluj pojmy a označení u testu.</footer>')
    add("</main>")
    add("</body>")
    add("</html>")
    return "\n".join(out) + "\n"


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


def docx_to_pdf(docx_path: Path, pdf_path: Path | None = None, timeout: int = 180) -> Path | None:
    """Convert with LibreOffice if available; PDF opens on any device."""
    exe = shutil.which("soffice") or shutil.which("libreoffice")
    if not exe:
        print("LibreOffice not found; skipping PDF (DOCX and HTML still written)")
        return None
    out_dir = docx_path.parent
    cmd = [
        exe,
        "-env:UserInstallation=file:///tmp/lo-profile-action-recorder",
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
    notes = read_json(notes_path)
    out_dir.mkdir(parents=True, exist_ok=True)
    md_path = out_dir / md_name
    docx_path = out_dir / docx_name
    html_path = out_dir / html_name
    md_path.write_text(build_markdown(notes), encoding="utf-8")
    html_path.write_text(build_html(notes), encoding="utf-8")
    build_docx(notes, docx_path)
    pdf_path = docx_to_pdf(docx_path, out_dir / pdf_name) if make_pdf else None
    written = [str(md_path), str(html_path), str(docx_path)]
    if pdf_path:
        written.append(str(pdf_path))
    print("wrote " + ", ".join(written))
    return md_path, docx_path, html_path, pdf_path


def main() -> None:
    ap = argparse.ArgumentParser(description="Phase 0: render notes")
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
