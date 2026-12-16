#!/usr/bin/env python3
"""Publish a TIA HRMS Android release through the Google Play Developer API.

One edit: the signed AAB and a track release with notes from the top
CHANGELOG.md entry; then commit and read the track back. The store listing is
left as it is.

  scripts/play_release.py --status                      # read the tracks
  scripts/play_release.py --owner                       # prove the corporate account
  scripts/play_release.py --track production --dry-run  # validate, don't commit
  scripts/play_release.py --track production            # release

Uses the shared service account (~/.config/tertiary/play-publisher.json). The
package lives on the corporate account (sales@tertiarycourses.com.sg) only.
"""
import argparse, json, os, re, sys

from google.oauth2 import service_account
from googleapiclient.discovery import build
from googleapiclient.errors import HttpError
from googleapiclient.http import MediaFileUpload

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KEY = os.path.expanduser(os.environ.get("SUPPLY_JSON_KEY", "~/.config/tertiary/play-publisher.json"))
CORPORATE = "6132721113732535566"   # Tertiary Infotech Academy Pte Ltd (sales@tertiarycourses.com.sg)
PERSONAL = "4722227264647952214"    # never publish here
NOTES_LIMIT = 495                   # Play's limit is 500


def gradle(pattern):
    return re.search(pattern, open(os.path.join(ROOT, "app/build.gradle.kts")).read()).group(1)


def package_name():
    return gradle(r'applicationId\s*=\s*"([^"]+)"')


def version_code():
    return int(gradle(r"versionCode\s*=\s*(\d+)"))


def version_name():
    return gradle(r'versionName\s*=\s*"([^"]+)"')


def release_notes():
    """The "- " bullets of the top CHANGELOG entry, above its "### Play submission" record."""
    text = open(os.path.join(ROOT, "CHANGELOG.md")).read()
    block = re.split(r"(?m)^##\s+", text)[1]
    if not block.startswith(f"[{version_name()}]"):
        sys.exit(f"top CHANGELOG entry is not {version_name()}: {block.splitlines()[0]}")
    block = re.split(r"(?m)^###\s+Play submission", block)[0]
    bullets = [l.strip()[2:] for l in block.splitlines() if l.strip().startswith("- ")]
    notes = "\n".join("• " + re.sub(r"[*`]", "", b) for b in bullets)
    if not bullets:
        sys.exit("top CHANGELOG entry has no '- ' bullets")
    if len(notes) > NOTES_LIMIT:
        sys.exit(f"release notes are {len(notes)} characters (limit {NOTES_LIMIT}): shorten the bullets")
    return notes


def service():
    import google_auth_httplib2, httplib2
    creds = service_account.Credentials.from_service_account_file(
        KEY, scopes=["https://www.googleapis.com/auth/androidpublisher"])
    raw = httplib2.Http(timeout=900)
    raw.redirect_codes = raw.redirect_codes - {308}   # resumable uploads answer 308 "Resume Incomplete"
    return build("androidpublisher", "v3", http=google_auth_httplib2.AuthorizedHttp(creds, http=raw),
                 cache_discovery=False), creds.service_account_email


def owner(svc, email):
    """The service account is a user of the corporate account and refused on the personal one."""
    users = svc.users().list(parent=f"developers/{CORPORATE}", pageSize=-1).execute().get("users", [])
    listed = any(u.get("email") == email for u in users)
    try:
        svc.users().list(parent=f"developers/{PERSONAL}", pageSize=-1).execute()
        personal = "ALLOWED"
    except HttpError as e:
        personal = f"refused ({e.resp.status})"
    print(f"corporate {CORPORATE}: service account {'listed' if listed else 'NOT LISTED'}; personal {PERSONAL}: {personal}")
    if not listed or personal == "ALLOWED":
        sys.exit("ownership not proven: stop, do not publish")


def status(svc, pkg):
    edit = svc.edits().insert(packageName=pkg, body={}).execute()
    for t in svc.edits().tracks().list(packageName=pkg, editId=edit["id"]).execute().get("tracks", []):
        for r in t.get("releases", []):
            print(t["track"], r.get("status"), r.get("versionCodes"), r.get("name"))
    svc.edits().delete(packageName=pkg, editId=edit["id"]).execute()


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--track", default="production")
    p.add_argument("--aab", default=os.path.join(ROOT, "app/build/outputs/bundle/release/app-release.aab"))
    p.add_argument("--dry-run", action="store_true")
    p.add_argument("--status", action="store_true")
    p.add_argument("--owner", action="store_true")
    a = p.parse_args()

    (svc, email), pkg = service(), package_name()
    if a.status:
        return status(svc, pkg)
    owner(svc, email)
    if a.owner:
        return

    vc, notes = version_code(), release_notes()
    eid = svc.edits().insert(packageName=pkg, body={}).execute()["id"]
    lang = svc.edits().details().get(packageName=pkg, editId=eid).execute().get("defaultLanguage", "en-US")
    print(f"{pkg}: edit {eid}, language {lang}")

    bundle = svc.edits().bundles().upload(
        packageName=pkg, editId=eid,
        media_body=MediaFileUpload(a.aab, mimetype="application/octet-stream", resumable=True,
                                   chunksize=4 * 1024 * 1024)).execute()
    if bundle["versionCode"] != vc:
        sys.exit(f"AAB versionCode {bundle['versionCode']} != build.gradle {vc}")
    print(f"bundle uploaded: versionCode {vc}")

    svc.edits().tracks().update(packageName=pkg, editId=eid, track=a.track, body={
        "track": a.track,
        "releases": [{"name": f"{version_name()} ({vc})", "versionCodes": [str(vc)], "status": "completed",
                      "releaseNotes": [{"language": lang, "text": notes}]}]}).execute()
    print(f"{a.track} release staged ({len(notes)} characters):\n{notes}")

    if a.dry_run:
        svc.edits().validate(packageName=pkg, editId=eid).execute()
        svc.edits().delete(packageName=pkg, editId=eid).execute()
        print("dry run: validated, not committed")
        return
    svc.edits().commit(packageName=pkg, editId=eid).execute()
    print("committed")
    status(svc, pkg)


if __name__ == "__main__":
    main()
