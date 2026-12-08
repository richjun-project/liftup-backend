#!/usr/bin/env python3
"""경쟁 앱 공개 데이터 스냅샷(플랜핏 vs LiftUp) — 2026-12-09 대표 요청 '플랜핏 대비 부족한 점 리포트, 자동 업데이트'.

  python3 growth/competitors/snapshot.py            # 오늘 스냅샷을 저장하고 직전 스냅샷과의 차이를 출력
  python3 growth/competitors/snapshot.py --json     # 차이를 JSON 으로(자동 갱신 작업이 읽음)

공개 자료만 쓴다: iTunes Lookup/Search API, App Store 리뷰 RSS, Play 스토어 공개 페이지. 리뷰 작성자 이름은 저장하지 않는다.
저장: growth/competitors/snapshots/<YYYY-MM-DD>.json (스크린샷은 URL 과 해시만, 이미지는 받지 않는다)
"""
import datetime as dt
import hashlib
import json
import re
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
SNAP = HERE / "snapshots"
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"
APPS = {
    "planfit": {"ios": 1511876936, "android": "com.mih.planfit"},
    "liftup": {"ios": 6752910787, "android": "com.richjun.liftupai"},
}
COUNTRIES = ["kr", "us", "jp"]
REVIEW_PAGES = 10  # 50건씩, 최근순(최대 500)


def get(url, tries=3, timeout=25):
    last = None
    for i in range(tries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "ko-KR,ko;q=0.9"})
            with urllib.request.urlopen(req, timeout=timeout) as r:
                return r.read().decode("utf-8", "replace")
        except Exception as e:  # 네트워크 흔들림은 다시
            last = e
            time.sleep(2 * (i + 1))
    raise last


def lookup(app_id, country):
    d = json.loads(get(f"https://itunes.apple.com/lookup?id={app_id}&country={country}"))
    if not d.get("results"):
        return None
    r = d["results"][0]
    shots = r.get("screenshotUrls", [])
    return {
        "name": r.get("trackName"), "version": r.get("version"), "released": r.get("currentVersionReleaseDate"),
        "notes": r.get("releaseNotes"), "rating": r.get("averageUserRating"), "ratings": r.get("userRatingCount"),
        "rating_current_version": r.get("averageUserRatingForCurrentVersion"), "ratings_current_version": r.get("userRatingCountForCurrentVersion"),
        "price": r.get("formattedPrice"), "size_mb": round(int(r.get("fileSizeBytes") or 0) / 1e6, 1), "min_os": r.get("minimumOsVersion"),
        "description": r.get("description"), "genres": r.get("genres"), "content_rating": r.get("contentAdvisoryRating"),
        "screenshots": shots, "ipad_screenshots": r.get("ipadScreenshotUrls", []),
        "screenshots_hash": hashlib.sha1("\n".join(shots).encode()).hexdigest()[:12],
    }


def reviews(app_id, country="kr"):
    out = []
    for page in range(1, REVIEW_PAGES + 1):
        try:
            d = json.loads(get(f"https://itunes.apple.com/{country}/rss/customerreviews/page={page}/id={app_id}/sortby=mostrecent/json"))
        except Exception:
            break
        entries = d.get("feed", {}).get("entry", [])
        if isinstance(entries, dict):
            entries = [entries]
        items = [e for e in entries if "im:rating" in e]
        if not items:
            break
        for e in items:
            out.append({
                "id": e.get("id", {}).get("label"), "rating": int(e["im:rating"]["label"]),
                "title": e.get("title", {}).get("label"), "content": e.get("content", {}).get("label"),
                "version": e.get("im:version", {}).get("label"), "date": e.get("updated", {}).get("label"),
            })
    return out


def play(pkg):
    try:
        html = get(f"https://play.google.com/store/apps/details?id={pkg}&hl=ko&gl=KR")
    except Exception as e:
        return {"error": str(e)[:200]}
    def find(pat):
        m = re.search(pat, html)
        return m.group(1) if m else None
    return {
        "rating": find(r'"ratingValue":"?([0-9.]+)'),
        "ratings": find(r'"ratingCount":"?([0-9]+)'),
        "installs": find(r'>([0-9,.]+[만천억]?\+?)</div><div[^>]*>다운로드'),
        "updated": find(r'업데이트 날짜</div><div[^>]*>([^<]+)<'),
        "title": find(r'<title>([^<]+)</title>'),
    }


def take():
    snap = {"date": dt.date.today().isoformat(), "taken_at": dt.datetime.now().isoformat(timespec="seconds"), "apps": {}}
    for name, ids in APPS.items():
        a = {"ios": {}, "android": play(ids["android"])}
        for c in COUNTRIES:
            try:
                a["ios"][c] = lookup(ids["ios"], c)
            except Exception as e:
                a["ios"][c] = {"error": str(e)[:200]}
        try:
            a["reviews_kr"] = reviews(ids["ios"], "kr")
        except Exception as e:
            a["reviews_kr"] = []
            a["reviews_error"] = str(e)[:200]
        snap["apps"][name] = a
    return snap


def summarize_reviews(rs, since=None):
    rs = [r for r in rs if not since or (r.get("date") or "") > since]
    dist = {i: sum(1 for r in rs if r["rating"] == i) for i in range(1, 6)}
    return {"n": len(rs), "dist": dist, "avg": round(sum(r["rating"] for r in rs) / len(rs), 2) if rs else None}


def diff(prev, cur):
    out = {"date": cur["date"], "prev": prev["date"] if prev else None, "apps": {}}
    for name, a in cur["apps"].items():
        p = (prev or {}).get("apps", {}).get(name, {})
        d = {}
        for c, x in a["ios"].items():
            px = (p.get("ios", {}) or {}).get(c) or {}
            if not x or "error" in x:
                continue
            ch = {}
            if px.get("version") != x.get("version"):
                ch["version"] = [px.get("version"), x.get("version")]
                ch["notes"] = x.get("notes")
            if px.get("ratings") is not None and x.get("ratings") is not None:
                ch["ratings_delta"] = x["ratings"] - px["ratings"]
                ch["rating"] = [px.get("rating"), x.get("rating")]
            if px.get("screenshots_hash") and px.get("screenshots_hash") != x.get("screenshots_hash"):
                ch["screenshots_changed"] = True
            if px.get("description") and px.get("description") != x.get("description"):
                ch["description_changed"] = True
            if ch:
                d[f"ios_{c}"] = ch
        seen = {r["id"] for r in p.get("reviews_kr", [])}
        new = [r for r in a.get("reviews_kr", []) if r["id"] not in seen]
        d["new_reviews_kr"] = summarize_reviews(new)
        d["new_reviews_kr_samples"] = [{k: r[k] for k in ("rating", "title", "content", "version")} for r in new[:20]]
        if p.get("android") != a.get("android"):
            d["android"] = [p.get("android"), a.get("android")]
        out["apps"][name] = d
    return out


def main():
    SNAP.mkdir(parents=True, exist_ok=True)
    prev_files = sorted(SNAP.glob("*.json"))
    cur = take()
    path = SNAP / f"{cur['date']}.json"
    prev = None
    for f in reversed(prev_files):
        if f.name != path.name:
            prev = json.loads(f.read_text())
            break
    path.write_text(json.dumps(cur, ensure_ascii=False, indent=1))
    d = diff(prev, cur)
    if "--json" in sys.argv:
        print(json.dumps(d, ensure_ascii=False, indent=1))
        return
    print(f"snapshot {path.relative_to(HERE.parent.parent)} (prev {d['prev']})")
    for name, a in cur["apps"].items():
        kr = a["ios"].get("kr") or {}
        rv = summarize_reviews(a.get("reviews_kr", []))
        print(f"- {name}: iOS kr v{kr.get('version')} ★{kr.get('rating')} ({kr.get('ratings')}) · Play {a['android'].get('rating')} ({a['android'].get('ratings')}) · "
              f"최근 리뷰 {rv['n']}건 평균 {rv['avg']} 분포 {rv['dist']}")
    for name, x in d["apps"].items():
        keys = [k for k in x if k not in ("new_reviews_kr_samples",)]
        print(f"  변화 {name}: " + ", ".join(f"{k}={json.dumps(x[k], ensure_ascii=False)[:120]}" for k in keys))


if __name__ == "__main__":
    main()
