import json
import shutil

from sqlalchemy import select

from app import pipeline
from app.db import session_scope
from app.models import Job, Lecture, LectureNote, Theme, ThemeVersion, YearDocument
from app import worker

from conftest import auth

FAKE_TRANSCRIPT = {
    "text": "Dziady jsou nejromantičtější dílo. To nemusíte vědět.",
    "duration": 120.0,
    "language": "cs",
    "model": "whisper-large-v3",
    "source_lufs": -31.2,
    "normalized_lufs": -14.8,
    "segments": [
        {"start": 0.0, "end": 10.0, "text": "Dziady jsou nejromantičtější dílo."},
        {"start": 10.0, "end": 20.0, "text": "To nemusíte vědět."},
    ],
}

FAKE_THEME_DOC = {
    "sections": [
        {
            "heading": "Dziady",
            "bullets": [
                {"text": "**Dziady** – nejromantičtější dílo polské literatury", "source": [{"start": 0, "end": 10}]},
                {"text": "obřad vyvolávání duchů", "source": [{"start": 10, "end": 20}], "subbullets": ["duchové"]},
            ],
        }
    ],
    "summary": ["Dziady jsou klíčové dílo.", "Přednáška vysvětluje národní mesianismus."],
    "exam": {"will": [{"topic": "Dziady", "detail": "nejromantičtější dílo"}], "wont": [{"topic": "obřad", "detail": "to nemusíte vědět"}]},
}

FAKE_LECTURE_DOC = {
    "lecture_id": "fake",
    "title": "Polský romantismus",
    "theme": "Romantismus",
    "year": 2026,
    "subject": "Český jazyk a literatura",
    "teacher": "Posoldová Petra",
    "sections": [{"heading": "Dziady", "bullets": [{"text": "**Dziady** – nejromantičtější dílo", "source": []}]}],
    "exam_flags": [
        {"topic": "Dziady", "confidence": 0.9, "reason": "repetition", "quote": "Dziady jsou nejromantičtější dílo.", "source": [{"start": 0, "end": 10}]},
        {"topic": "obřad", "confidence": 0.9, "reason": "exclusion", "quote": "To nemusíte vědět.", "source": [{"start": 10, "end": 20}]},
    ],
}


def _patch_pipeline(monkeypatch, transcript=None, theme_doc=None, lecture_doc=None):
    td = theme_doc or FAKE_THEME_DOC
    ld = lecture_doc or FAKE_LECTURE_DOC

    def fake_transcribe(lecture, segment_paths, work_dir):
        return transcript or FAKE_TRANSCRIPT

    def fake_notes(session, lecture, transcript_obj, work_dir, *, theme):
        ld2 = dict(ld)
        ld2["lecture_id"] = lecture.id
        ld2["title"] = lecture.title or ld2["title"]
        return {
            "theme_doc": td,
            "lecture_doc": ld2,
            "meta": {"model": "deepseek-v4.1-flash", "prompt_hash": "abc"},
            "factcheck": {"enabled": False},
            "notes_out": work_dir / "notes",
        }

    monkeypatch.setattr(pipeline, "transcribe_lecture", fake_transcribe)
    monkeypatch.setattr(pipeline, "run_notes_for_lecture", fake_notes)


def test_api_requires_device_token(client):
    c, _token = client
    assert c.get("/api/lectures").status_code == 401
    assert c.get("/api/subjects").status_code == 401
    assert c.get("/api/health").status_code == 200


def test_subjects_seed_main_teachers_only(client):
    c, token = client
    r = c.get("/api/subjects", headers=auth(token))
    assert r.status_code == 200
    subjects = {s["name"]: s for s in r.json()["subjects"]}
    assert len(subjects) == 14
    assert subjects["Český jazyk a literatura"]["teacher_name"] == "Posoldová Petra"
    assert subjects["Anglický jazyk konverzace"]["teacher_name"] == "Weiglhofer Frederick"
    assert subjects["Chemie"]["teacher_name"] == "Horníková Daniela"
    assert subjects["Biologie"]["teacher_name"] == "Dandová Dagmar"
    assert "Shubart-Knapton" not in json.dumps(r.json(), ensure_ascii=False)


def test_upload_idempotency_and_complete(client, monkeypatch):
    c, token = client
    subjects = c.get("/api/subjects", headers=auth(token)).json()["subjects"]
    subj = subjects[0]
    r = c.post(
        "/api/lectures",
        headers=auth(token),
        json={"year": 2026, "subject_id": subj["id"], "theme": "Romantismus", "title": "Test lecture", "recorded_at": "2026-12-22T08:00:00"},
    )
    assert r.status_code == 200
    lec = r.json()
    lid = lec["id"]
    assert lec["subject_id"] == subj["id"]
    assert lec["theme_name"] == "Romantismus"
    # upload segment
    r = c.put(f"/api/lectures/{lid}/segments/0", headers=auth(token), files={"file": ("seg0.aac", b"FAKEAUDIO", "audio/aac")})
    assert r.status_code == 200, r.text
    assert r.json()["duplicate"] is False
    # same content again -> idempotent
    r = c.put(f"/api/lectures/{lid}/segments/0", headers=auth(token), files={"file": ("seg0.aac", b"FAKEAUDIO", "audio/aac")})
    assert r.status_code == 200
    assert r.json()["duplicate"] is True
    # different content same index -> 409
    r = c.put(f"/api/lectures/{lid}/segments/0", headers=auth(token), files={"file": ("seg0.aac", b"OTHER", "audio/aac")})
    assert r.status_code == 409
    # complete -> queued job
    r = c.post(f"/api/lectures/{lid}/complete", headers=auth(token))
    assert r.status_code == 200
    job_id = r.json()["job_id"]
    assert r.json()["status"] == "queued"
    # run worker with fake pipeline
    _patch_pipeline(monkeypatch)
    assert worker.process_next_job() is True
    # API lecture done
    r = c.get(f"/api/lectures/{lid}", headers=auth(token))
    assert r.json()["status"] == "done"
    assert r.json()["theme_name"] == "Romantismus"
    # transcript
    tr = c.get(f"/api/lectures/{lid}/transcript", headers=auth(token))
    assert tr.status_code == 200
    assert len(tr.json()["segments"]) == 2
    # per-lecture notes: pure notes only (no exam/summary)
    notes = c.get(f"/api/lectures/{lid}/notes", headers=auth(token))
    assert notes.status_code == 200
    body = notes.json()
    assert body["sections"][0]["heading"] == "Dziady"
    assert "exam" not in body and "summary" not in body and "exam_flags" not in body
    assert "bude u testu" not in json.dumps(body, ensure_ascii=False)
    # per-lecture docx
    assert c.get(f"/api/lectures/{lid}/notes.docx", headers=auth(token)).status_code == 200
    # job done
    j = c.get(f"/api/jobs/{job_id}", headers=auth(token)).json()
    assert j["status"] == "done"
    # documents list + detail + download
    docs = c.get("/api/documents?year=2026", headers=auth(token)).json()["documents"]
    doc = next(d for d in docs if d["subject_id"] == subj["id"])
    assert len(doc["themes"]) == 1
    detail = c.get(f"/api/documents/{doc['id']}", headers=auth(token))
    assert detail.status_code == 200
    year_doc = detail.json()
    assert year_doc["year"] == 2026 and year_doc["themes"][0]["theme"] == "Romantismus"
    theme = year_doc["themes"][0]
    assert theme["summary"] and theme["exam"]["will"] and theme["exam"]["wont"]
    assert theme["sections"][0]["heading"] == "Dziady"
    for fmt in ("docx", "md", "html"):
        resp = c.get(f"/api/documents/{doc['id']}/download?format={fmt}", headers=auth(token))
        assert resp.status_code == 200, (fmt, resp.text[:200])
        assert len(resp.content) > 0
    # PDF is rendered only when LibreOffice is available; otherwise skipped gracefully.
    pdf_resp = c.get(f"/api/documents/{doc['id']}/download?format=pdf", headers=auth(token))
    if shutil.which("soffice") or shutil.which("libreoffice"):
        assert pdf_resp.status_code == 200, pdf_resp.text[:200]
        assert len(pdf_resp.content) > 0
    else:
        assert pdf_resp.status_code == 404
    # theme versions + restore
    versions = c.get(f"/api/themes/{theme['lectures'][0]['id'] if False else doc['themes'][0]['id']}/versions", headers=auth(token))
    # theme id is in documents listing
    theme_id = doc["themes"][0]["id"]
    versions = c.get(f"/api/themes/{theme_id}/versions", headers=auth(token)).json()
    assert versions["current_version"] == 1 and len(versions["versions"]) == 1
    r = c.post(f"/api/themes/{theme_id}/restore", headers=auth(token), json={"version": 1})
    assert r.status_code == 200
    assert c.get(f"/api/themes/{theme_id}/versions", headers=auth(token)).json()["current_version"] == 2


def test_hodiny_shows_pure_notes_only_and_previous_link(web, monkeypatch):
    c, token = web
    subjects = c.get("/api/subjects", headers=auth(token)).json()["subjects"]
    subj = subjects[0]
    # create two lectures and process both
    ids = []
    for i, title in enumerate(["První hodina", "Druhá hodina"]):
        r = c.post(
            "/api/lectures",
            headers=auth(token),
            json={"year": 2026, "subject_id": subj["id"], "theme": "Romantismus", "title": title, "recorded_at": f"2026-12-2{i+1}T08:00:00"},
        )
        lid = r.json()["id"]
        ids.append(lid)
        assert c.put(f"/api/lectures/{lid}/segments/0", headers=auth(token), files={"file": ("s.aac", b"AUDIO" + bytes([i]), "audio/aac")}).status_code == 200
        assert c.post(f"/api/lectures/{lid}/complete", headers=auth(token)).status_code == 200
        _patch_pipeline(monkeypatch)
        assert worker.process_next_job() is True
    # hodiny list
    r = c.get(f"/hodiny?subject_id={subj['id']}")
    assert r.status_code == 200
    assert "První hodina" in r.text and "Druhá hodina" in r.text
    # lecture page: pure notes only, no K testu / exam text / summary
    r = c.get(f"/hodiny/{ids[1]}")
    assert r.status_code == 200
    assert "Dziady" in r.text
    assert "bude u testu" not in r.text
    assert "Shrnutí" not in r.text
    assert "to nemusíte vědět" not in r.text
    assert f"/hodiny/{ids[0]}" in r.text  # previous lecture link
    # theme merged doc should have summary + exam
    docs = c.get("/api/documents?year=2026", headers=auth(token)).json()["documents"]
    doc = next(d for d in docs if d["subject_id"] == subj["id"])
    theme_id = doc["themes"][0]["id"]
    theme = c.get(f"/api/themes/{theme_id}", headers=auth(token)).json()
    assert theme["summary"] and theme["exam"]["will"] and len(theme["lectures"]) == 2
    # web documents / theme pages
    assert c.get(f"/documents/{doc['id']}").status_code == 200
    assert c.get(f"/themes/{theme_id}").status_code == 200
    assert c.get("/").status_code == 200
    assert c.get("/lectures").status_code == 200
    assert c.get("/subjects").status_code == 200
    assert c.get("/jobs").status_code == 200
    assert c.get("/settings").status_code == 200


def test_web_login_csrf_and_device_token(web):
    c, _token = web
    # unauthenticated redirect
    anon = c.__class__(c.app)
    r = anon.get("/", follow_redirects=False)
    assert r.status_code == 303 and r.headers["location"] == "/login"
    r = anon.post("/login", data={"username": "admin", "password": "wrong"})
    assert r.status_code == 200 and "Invalid" in r.text
    # get csrf from settings page
    settings = c.get("/settings")
    assert settings.status_code == 200
    import re

    m = re.search(r'name="csrf_token" value="([^"]+)"', settings.text)
    assert m
    csrf = m.group(1)
    r = c.post("/devices", data={"name": "New phone", "csrf_token": csrf}, follow_redirects=False)
    assert r.status_code == 200
    assert "New device token" in r.text and "ar_" in r.text
    # bad csrf rejected
    r = c.post("/devices", data={"name": "Bad", "csrf_token": "nope"})
    assert r.status_code == 400


def test_reprocess_and_theme_move_rebuild_without_duplicates(web, monkeypatch):
    import re

    c, token = web
    subjects = c.get("/api/subjects", headers=auth(token)).json()["subjects"]
    subj = subjects[0]

    def fake_transcribe(lecture, segment_paths, work_dir):
        return FAKE_TRANSCRIPT

    def fake_notes(session, lecture, transcript_obj, work_dir, *, theme, existing_theme_override=None):
        title = lecture.title
        lecture_doc = {
            "lecture_id": lecture.id,
            "title": title,
            "theme": theme.name,
            "year": lecture.year,
            "subject": lecture.subject.name,
            "teacher": lecture.teacher.name if lecture.teacher else "",
            "sections": [{"heading": title, "bullets": [{"text": f"**{title}** – obsah přednášky", "source": []}]}],
            "exam_flags": [],
        }
        existing = existing_theme_override if existing_theme_override is not None else pipeline.existing_theme_doc(session, theme)
        sections = list(existing.get("sections") or [])
        for sec in lecture_doc["sections"]:
            if not any(x.get("heading") == sec.get("heading") for x in sections):
                sections.append(sec)
        theme_doc = {
            "sections": sections,
            "summary": [f"Shrnutí {title}"],
            "exam": {"will": [], "wont": []},
        }
        return {"theme_doc": theme_doc, "lecture_doc": lecture_doc, "meta": {"model": "m", "prompt_hash": "h"}, "factcheck": {}, "notes_out": work_dir / "notes"}

    def fake_merge(*, transcript, lecture_doc, existing_theme, style_path, subject, teacher, theme, year, title="", factcheck_context="", effort="high", max_tokens=96000, stage="edit-merge"):
        sections = list(existing_theme.get("sections") or [])
        for sec in lecture_doc.get("sections") or []:
            if not any(x.get("heading") == sec.get("heading") for x in sections):
                sections.append(sec)
        lectures = list(existing_theme.get("lectures") or [])
        lid = lecture_doc.get("lecture_id")
        if lid and not any(x.get("id") == lid for x in lectures):
            lectures.append({"id": lid, "title": lecture_doc.get("title", ""), "date": "2026-12-22", "theme": theme})
        theme_doc = {
            "sections": sections,
            "summary": [f"Shrnutí tématu {theme} ({len(lectures)} přednášky)"],
            "exam": {"will": [], "wont": []},
            "lectures": lectures,
        }
        return {"theme_doc": theme_doc, "lecture_doc": lecture_doc, "meta": {"model": "m", "prompt_hash": "h"}}

    monkeypatch.setattr(pipeline, "transcribe_lecture", fake_transcribe)
    monkeypatch.setattr(pipeline, "run_notes_for_lecture", fake_notes)
    monkeypatch.setattr(pipeline.p0notes, "merge_lecture_into_theme", fake_merge)

    ids = []
    for i, title in enumerate(["A", "B"]):
        r = c.post(
            "/api/lectures",
            headers=auth(token),
            json={"year": 2026, "subject_id": subj["id"], "theme": "T1", "title": title, "recorded_at": f"2026-12-2{i+1}T08:00:00"},
        )
        lid = r.json()["id"]
        ids.append(lid)
        assert c.put(f"/api/lectures/{lid}/segments/0", headers=auth(token), files={"file": ("s.aac", b"AUD" + bytes([i]), "audio/aac")}).status_code == 200
        assert c.post(f"/api/lectures/{lid}/complete", headers=auth(token)).status_code == 200
        assert worker.process_next_job() is True

    docs = c.get("/api/documents?year=2026", headers=auth(token)).json()["documents"]
    doc = next(d for d in docs if d["subject_id"] == subj["id"])
    t1_id = doc["themes"][0]["id"]
    t1 = c.get(f"/api/themes/{t1_id}", headers=auth(token)).json()
    assert [s["heading"] for s in t1["sections"]] == ["A", "B"]
    assert c.get(f"/api/themes/{t1_id}/versions", headers=auth(token)).json()["current_version"] == 2

    # reprocess A -> theme rebuilt, still only A + B sections
    assert c.post(f"/api/lectures/{ids[0]}/reprocess", headers=auth(token)).status_code == 200
    assert worker.process_next_job() is True
    t1 = c.get(f"/api/themes/{t1_id}", headers=auth(token)).json()
    assert [s["heading"] for s in t1["sections"]] == ["A", "B"]
    assert c.get(f"/api/themes/{t1_id}/versions", headers=auth(token)).json()["current_version"] == 3
    assert len(t1["lectures"]) == 2

    # move B to new theme T2 via web form
    page = c.get(f"/lectures/{ids[1]}")
    csrf = re.search(r'name="csrf_token" value="([^"]+)"', page.text).group(1)
    r = c.post(f"/lectures/{ids[1]}/theme", data={"theme_name": "T2", "csrf_token": csrf}, follow_redirects=False)
    assert r.status_code == 303
    assert worker.process_next_job() is True

    docs = c.get("/api/documents?year=2026", headers=auth(token)).json()["documents"]
    doc = next(d for d in docs if d["subject_id"] == subj["id"])
    themes = {t["name"]: t["id"] for t in doc["themes"]}
    assert "T1" in themes and "T2" in themes
    t1 = c.get(f"/api/themes/{themes['T1']}", headers=auth(token)).json()
    t2 = c.get(f"/api/themes/{themes['T2']}", headers=auth(token)).json()
    assert [s["heading"] for s in t1["sections"]] == ["A"]
    assert [s["heading"] for s in t2["sections"]] == ["B"]
    assert len(t1["lectures"]) == 1 and len(t2["lectures"]) == 1
    lec_b = c.get(f"/api/lectures/{ids[1]}", headers=auth(token)).json()
    assert lec_b["theme_name"] == "T2"


def test_teachers_subjects_style_samples_api(web):
    import re

    c, token = web
    r = c.post("/api/teachers", headers=auth(token), json={"name": "Test Teacher"})
    assert r.status_code == 200
    tid = r.json()["id"]
    r = c.post("/api/subjects", headers=auth(token), json={"name": "Test Subject", "teacher_id": tid, "keyterms": "pojem"})
    assert r.status_code == 200
    sid = r.json()["id"]
    subs = c.get("/api/subjects", headers=auth(token)).json()["subjects"]
    assert any(s["name"] == "Test Subject" and s["teacher_name"] == "Test Teacher" for s in subs)
    # style sample via API
    r = c.post("/api/style-samples", headers=auth(token), files={"file": ("style.txt", b"Moje poznamky", "text/plain")})
    assert r.status_code == 200
    assert r.json()["extracted_chars"] > 0
    samples = c.get("/api/style-samples", headers=auth(token)).json()["samples"]
    assert any(s["filename"] == "style.txt" for s in samples)
    # style sample via web form
    page = c.get("/style-samples")
    csrf = re.search(r'name="csrf_token" value="([^"]+)"', page.text).group(1)
    r = c.post(
        "/style-samples",
        data={"csrf_token": csrf, "subject_id": str(sid)},
        files={"file": ("webstyle.md", b"# Nadpis\n- odrazka", "text/markdown")},
        follow_redirects=False,
    )
    assert r.status_code == 303
    assert "webstyle.md" in c.get("/style-samples").text


def test_lecture_without_theme_uses_suggested_theme(web, monkeypatch):
    c, token = web
    subjects = c.get("/api/subjects", headers=auth(token)).json()["subjects"]
    subj = subjects[1]
    r = c.post(
        "/api/lectures",
        headers=auth(token),
        json={"year": 2026, "subject_id": subj["id"], "title": "Bez tématu", "recorded_at": "2026-12-22T09:00:00"},
    )
    assert r.status_code == 200
    lid = r.json()["id"]
    assert c.put(f"/api/lectures/{lid}/segments/0", headers=auth(token), files={"file": ("s.aac", b"XYZ", "audio/aac")}).status_code == 200
    assert c.post(f"/api/lectures/{lid}/complete", headers=auth(token)).status_code == 200
    _patch_pipeline(monkeypatch)
    assert worker.process_next_job() is True
    lec = c.get(f"/api/lectures/{lid}", headers=auth(token)).json()
    assert lec["status"] == "done"
    assert lec["theme_name"] == "Obecné"
    docs = c.get("/api/documents?year=2026", headers=auth(token)).json()["documents"]
    doc = next(d for d in docs if d["subject_id"] == subj["id"])
    assert any(t["name"] == "Obecné" for t in doc["themes"])


def test_complete_idempotent_empty_upload_web_docx_and_password_change(web, monkeypatch):
    import re

    c, token = web
    subjects = c.get("/api/subjects", headers=auth(token)).json()["subjects"]
    subj = subjects[0]
    r = c.post(
        "/api/lectures",
        headers=auth(token),
        json={"year": 2026, "subject_id": subj["id"], "theme": "Romantismus", "title": "Idempotence", "recorded_at": "2026-12-22T10:00:00"},
    )
    assert r.status_code == 200
    lid = r.json()["id"]
    # empty segment is rejected and does not create a segment row
    r = c.put(f"/api/lectures/{lid}/segments/0", headers=auth(token), files={"file": ("empty.aac", b"", "audio/aac")})
    assert r.status_code == 400
    # valid segment + complete
    assert c.put(f"/api/lectures/{lid}/segments/0", headers=auth(token), files={"file": ("s.aac", b"AUDIO", "audio/aac")}).status_code == 200
    first = c.post(f"/api/lectures/{lid}/complete", headers=auth(token))
    assert first.status_code == 200
    jid = first.json()["job_id"]
    # retry while queued returns the same job instead of creating a duplicate
    again = c.post(f"/api/lectures/{lid}/complete", headers=auth(token))
    assert again.status_code == 200 and again.json()["job_id"] == jid
    _patch_pipeline(monkeypatch)
    assert worker.process_next_job() is True
    # retry after done is idempotent (no extra job)
    done_retry = c.post(f"/api/lectures/{lid}/complete", headers=auth(token))
    assert done_retry.status_code == 200
    assert done_retry.json()["status"] == "done" and done_retry.json()["job_id"] == jid
    # web lecture page links to the session-authenticated web route, not the device API
    page = c.get(f"/lectures/{lid}")
    assert page.status_code == 200
    assert f"/lectures/{lid}/notes.docx" in page.text
    assert f"/api/lectures/{lid}/notes.docx" not in page.text
    docx = c.get(f"/lectures/{lid}/notes.docx")
    assert docx.status_code == 200 and len(docx.content) > 0
    # change admin password via settings form
    settings = c.get("/settings")
    csrf = re.search(r'name="csrf_token" value="([^"]+)"', settings.text).group(1)
    bad = c.post(
        "/settings/password",
        data={"csrf_token": csrf, "current_password": "wrong", "new_password": "newpass123", "confirm_password": "newpass123"},
        follow_redirects=True,
    )
    assert bad.status_code == 200 and "Current password is incorrect" in bad.text
    changed = c.post(
        "/settings/password",
        data={"csrf_token": csrf, "current_password": "testpass", "new_password": "newpass123", "confirm_password": "newpass123"},
        follow_redirects=False,
    )
    assert changed.status_code == 303
    fresh = c.__class__(c.app)
    assert fresh.post("/login", data={"username": "admin", "password": "testpass"}).status_code == 200
    ok = fresh.post("/login", data={"username": "admin", "password": "newpass123"}, follow_redirects=False)
    assert ok.status_code == 303


def test_create_lecture_idempotency_key(client):
    c, token = client
    subjects = c.get("/api/subjects", headers=auth(token)).json()["subjects"]
    subj = subjects[0]
    body = {"year": 2026, "subject_id": subj["id"], "theme": "Romantismus", "title": "Idem", "recorded_at": "2026-12-22T11:00:00"}
    h = {**auth(token), "Idempotency-Key": "lecture-local-123"}
    r1 = c.post("/api/lectures", headers=h, json=body)
    r2 = c.post("/api/lectures", headers=h, json=body)
    assert r1.status_code == 200 and r2.status_code == 200
    assert r1.json()["id"] == r2.json()["id"]
    r3 = c.post("/api/lectures", headers={**auth(token), "Idempotency-Key": "lecture-local-456"}, json=body)
    assert r3.status_code == 200 and r3.json()["id"] != r1.json()["id"]
    lectures = c.get("/api/lectures", headers=auth(token)).json()["lectures"]
    assert len([l for l in lectures if l["title"] == "Idem"]) == 2


def test_move_sole_lecture_out_of_theme_deletes_old_theme(web, monkeypatch):
    import re

    c, token = web
    subjects = c.get("/api/subjects", headers=auth(token)).json()["subjects"]
    subj = subjects[0]

    def fake_transcribe(lecture, segment_paths, work_dir):
        return FAKE_TRANSCRIPT

    def fake_notes(session, lecture, transcript_obj, work_dir, *, theme, existing_theme_override=None):
        title = lecture.title
        lecture_doc = {
            "lecture_id": lecture.id,
            "title": title,
            "theme": theme.name,
            "year": lecture.year,
            "subject": lecture.subject.name,
            "teacher": lecture.teacher.name if lecture.teacher else "",
            "sections": [{"heading": title, "bullets": [{"text": f"**{title}** – obsah", "source": []}]}],
            "exam_flags": [],
        }
        theme_doc = {"sections": lecture_doc["sections"], "summary": [f"Shrnutí {title}"], "exam": {"will": [], "wont": []}}
        return {"theme_doc": theme_doc, "lecture_doc": lecture_doc, "meta": {"model": "m", "prompt_hash": "h"}, "factcheck": {}, "notes_out": work_dir / "notes"}

    monkeypatch.setattr(pipeline, "transcribe_lecture", fake_transcribe)
    monkeypatch.setattr(pipeline, "run_notes_for_lecture", fake_notes)

    r = c.post(
        "/api/lectures",
        headers=auth(token),
        json={"year": 2026, "subject_id": subj["id"], "theme": "Solo1", "title": "Jediná", "recorded_at": "2026-12-22T12:00:00"},
    )
    lid = r.json()["id"]
    assert c.put(f"/api/lectures/{lid}/segments/0", headers=auth(token), files={"file": ("s.aac", b"SOLO", "audio/aac")}).status_code == 200
    assert c.post(f"/api/lectures/{lid}/complete", headers=auth(token)).status_code == 200
    assert worker.process_next_job() is True
    docs = c.get("/api/documents?year=2026", headers=auth(token)).json()["documents"]
    doc = next(d for d in docs if d["subject_id"] == subj["id"])
    assert [t["name"] for t in doc["themes"]] == ["Solo1"]

    page = c.get(f"/lectures/{lid}")
    csrf = re.search(r'name="csrf_token" value="([^"]+)"', page.text).group(1)
    r = c.post(f"/lectures/{lid}/theme", data={"theme_name": "Solo2", "csrf_token": csrf}, follow_redirects=False)
    assert r.status_code == 303
    assert worker.process_next_job() is True
    # old theme is deleted without FK error, lecture moved to Solo2
    lec = c.get(f"/api/lectures/{lid}", headers=auth(token)).json()
    assert lec["status"] == "done", lec
    assert lec["theme_name"] == "Solo2"
    docs = c.get("/api/documents?year=2026", headers=auth(token)).json()["documents"]
    doc = next(d for d in docs if d["subject_id"] == subj["id"])
    names = [t["name"] for t in doc["themes"]]
    assert "Solo2" in names and "Solo1" not in names


def test_health_returns_503_when_db_down(client, monkeypatch):
    from app import db as app_db

    c, _token = client
    monkeypatch.setattr(app_db, "ping_db", lambda: False)
    r = c.get("/api/health")
    assert r.status_code == 503
    assert r.json()["status"] == "degraded" and r.json()["db"] is False
