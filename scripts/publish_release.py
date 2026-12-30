#!/usr/bin/env python3
"""Publish a signed OgnenkoBaza.apk release to GitHub Releases.

Usage:
    python scripts/publish_release.py v1.0.1 "Краткое описание изменений"
"""
import json
import os
import subprocess
import sys
import urllib.error
import urllib.request
from pathlib import Path

OWNER = "winwisdomav-oss"
REPO = "ognenko-baza"
ROOT = Path(__file__).resolve().parent.parent
APK_RELEASE = ROOT / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
APK_APP_COPY = Path(r"D:\Ognenko\00_Система\App\OgnenkoBaza.apk")


def get_github_token() -> str:
    env_tok = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if env_tok:
        return env_tok.strip()
    p = subprocess.run(
        ["git", "credential", "fill"],
        input="protocol=https\nhost=github.com\n\n",
        text=True,
        capture_output=True,
        check=True,
    )
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1].strip()
    raise RuntimeError("GitHub token not found in git credential manager or GITHUB_TOKEN")


def gh_request(method: str, url: str, token: str, data: bytes | None = None, content_type: str = "application/json"):
    headers = {
        "Authorization": f"Bearer {token}",
        "Accept": "application/vnd.github+json",
        "User-Agent": "ognenko-baza-publisher",
        "Content-Type": content_type,
    }
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=60) as resp:
        raw = resp.read().decode("utf-8")
        return json.loads(raw) if raw else {}


def publish_release(tag: str, notes: str, apk_path: Path) -> str:
    if not apk_path.is_file():
        raise FileNotFoundError(f"APK not found: {apk_path}")
    token = get_github_token()

    # Check if release already exists for tag
    rel = None
    try:
        rel = gh_request("GET", f"https://api.github.com/repos/{OWNER}/{REPO}/releases/tags/{tag}", token)
    except urllib.error.HTTPError as e:
        if e.code != 404:
            raise

    if rel is None:
        payload = json.dumps({
            "tag_name": tag,
            "name": f"Ognenko База {tag}",
            "body": notes,
            "draft": False,
            "prerelease": False,
        }).encode("utf-8")
        rel = gh_request("POST", f"https://api.github.com/repos/{OWNER}/{REPO}/releases", token, payload)

    # Remove existing OgnenkoBaza.apk asset if re-uploading
    for asset in rel.get("assets", []):
        if asset.get("name") == "OgnenkoBaza.apk":
            gh_request("DELETE", asset["url"], token)

    upload_url = rel["upload_url"].split("{", 1)[0] + "?name=OgnenkoBaza.apk"
    apk_bytes = apk_path.read_bytes()
    asset_res = gh_request("POST", upload_url, token, apk_bytes, content_type="application/vnd.android.package-archive")
    return asset_res.get("browser_download_url", rel.get("html_url", ""))


def main():
    if len(sys.argv) < 2:
        print("Usage: publish_release.py <tag> [notes]", file=sys.stderr)
        sys.exit(2)
    tag = sys.argv[1].strip()
    if not tag.startswith("v"):
        tag = "v" + tag
    notes = sys.argv[2] if len(sys.argv) > 2 else f"Релиз {tag}"
    apk = APK_RELEASE if APK_RELEASE.is_file() else APK_APP_COPY
    url = publish_release(tag, notes, apk)
    print(f"RELEASE_PUBLISHED: {tag} -> {url}")


if __name__ == "__main__":
    main()
