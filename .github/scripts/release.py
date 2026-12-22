#!/usr/bin/env python3
"""Публикует собранный мод в GitHub Releases и на CurseForge; запускает .github/workflows/release.yml, настройки - .github/release.json."""
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

API = "https://minecraft.curseforge.com/api"
ROOT = Path(__file__).resolve().parents[2]
RELATIONS = {"requiredDependency", "optionalDependency", "embeddedLibrary", "incompatible", "tool"}


def read_version(key):
    for line in (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines():
        name, _, value = line.partition("=")
        if name.strip() == key:
            return value.strip()
    raise SystemExit(f"ERROR: gradle.properties has no {key}")


def changelog_section(path, version):
    """Текст раздела ## [version] или None, если его нет или он пуст."""
    file = ROOT / path
    text = file.read_text(encoding="utf-8") if file.is_file() else ""
    match = re.search(rf"^## \[{re.escape(version)}\][^\n]*\n(.*?)(?=^## \[|\Z)", text, re.M | re.S)
    return (match.group(1).strip() or None) if match else None


def release_type(version):
    lowered = version.lower()
    if "alpha" in lowered:
        return "alpha"
    return "beta" if re.search(r"beta|-rc|-pre", lowered) else "release"


def gh(*args, check=True):
    return subprocess.run(["gh", *args], cwd=ROOT, check=check, text=True, encoding="utf-8", capture_output=True)


def github_release(tag):
    """None - релиза нет, иначе "draft" или "published"."""
    result = gh("release", "view", tag, "--repo", os.environ["GITHUB_REPOSITORY"], "--json", "isDraft", check=False)
    if result.returncode == 0:
        return "draft" if json.loads(result.stdout)["isDraft"] else "published"
    if "not found" in result.stderr:
        return None
    raise SystemExit(f"ERROR: gh release view: {result.stderr.strip()}")


def call(method, path, token, body=None, content_type=None):
    headers = {"X-Api-Token": token, "User-Agent": "mod-release"}
    if content_type:
        headers["Content-Type"] = content_type
    # Загрузка после 5xx или обрыва не повторяется: файл мог уже дойти, и на сайте станет два.
    retry_codes = {429, 500, 502, 503, 504} if method == "GET" else {429}
    for delay in (5, 15, 45, None):
        try:
            request = urllib.request.Request(API + path, data=body, method=method, headers=headers)
            with urllib.request.urlopen(request, timeout=600) as response:
                return json.load(response)
        except urllib.error.HTTPError as error:
            if error.code not in retry_codes or delay is None:
                detail = error.read().decode("utf-8", "replace")[:1000]
                raise RuntimeError(f"HTTP {error.code}: {detail}") from error
            print(f"  HTTP {error.code}, retrying in {delay}s")
            time.sleep(delay)


def upload(project, token, entry, jar, config, version, changelog):
    relations = entry.get("relations", config.get("relations", {}))
    metadata = {
        "changelog": changelog,
        "changelogType": "markdown",
        "displayName": entry.get("name", "{version}").format(version=version),
        "gameVersionNames": entry["versions"],
        "releaseType": release_type(version),
    }
    if relations:
        metadata["relations"] = {"projects": [{"slug": s, "type": t} for t, slugs in relations.items() for s in slugs]}
    boundary = uuid.uuid4().hex
    head = (
        f'--{boundary}\r\nContent-Disposition: form-data; name="metadata"\r\n'
        f"Content-Type: application/json\r\n\r\n{json.dumps(metadata)}\r\n"
        f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{jar.name}"\r\n'
        "Content-Type: application/java-archive\r\n\r\n"
    ).encode("utf-8")
    body = head + jar.read_bytes() + f"\r\n--{boundary}--\r\n".encode("utf-8")
    return call("POST", f"/projects/{project}/upload-file", token, body, f"multipart/form-data; boundary={boundary}")["id"]


def main():
    built = sys.argv[1:] == ["publish"]
    token = os.environ.get("CURSEFORGE_TOKEN", "")
    tag, to = os.environ["TAG"], os.environ["TO"]
    only = {t.strip() for t in os.environ.get("ONLY", "").split(",") if t.strip()}
    config = json.loads((ROOT / ".github" / "release.json").read_text(encoding="utf-8"))
    version = read_version(config["versionKey"])
    expected_tag = config["tag"].format(version=version)
    changelog = changelog_section(config["changelog"], version)

    def path(pattern):
        return ROOT / pattern.format(version=version)

    entries = [e for e in config["files"] if not only or e["id"] in only]
    jars = [path(e["jar"]) for e in config["files"]] + [path(p) for p in config.get("githubOnly", [])]

    # При check запускают и с ветки, до подготовки версии, поэтому тег и ченджлог там только предупреждают.
    release_problems, errors = [], []
    if tag != expected_tag:
        release_problems.append(f"tag '{tag}' does not match {config['versionKey']}: expected {expected_tag}")
    if changelog is None:
        release_problems.append(f"{config['changelog']} has no text in section [{version}]")
    errors += [f"unknown file id in ONLY: {i}" for i in sorted(only - {e["id"] for e in config["files"]})]
    if built:
        errors += [f"jar not found: {jar.relative_to(ROOT)}" for jar in jars if not jar.is_file()]
    used = [config.get("relations", {})] + [e.get("relations", {}) for e in config["files"]]
    errors += [f"unknown relation type: {t}" for r in used for t in r if t not in RELATIONS]
    if to != "github":
        if not token:
            errors.append("secret CURSEFORGE_TOKEN is not set")
        else:
            known = {v["name"] for v in call("GET", "/game/versions", token)}
            errors += [f"{e['id']}: CurseForge has no game version '{v}'" for e in entries for v in e["versions"] if v not in known]

    state = None if to == "check" else github_release(tag)
    # Релиз появляется раньше загрузки на CurseForge, так что его наличие значит: файлы могли уже уйти.
    if to == "both" and state:
        errors.append(f"release {tag} already exists ({state}); run the workflow by hand with to=github or to=curseforge")
    if to == "github" and state == "published":
        errors.append(f"release {tag} is already published on GitHub")

    if to == "check":
        for problem in release_problems:
            print(f"WARNING: {problem}")
    else:
        errors = release_problems + errors
    if errors:
        for error in errors:
            print(f"ERROR: {error}")
        return 1
    if to == "check" or not built:
        print(f"Check OK: {version}, {release_type(version)}, CurseForge files: {', '.join(e['id'] for e in entries)}")
        return 0

    repo = ["--repo", os.environ["GITHUB_REPOSITORY"]]
    if to in ("both", "github") and not state:
        with tempfile.TemporaryDirectory() as folder:
            notes = Path(folder) / "notes.md"
            notes.write_text(changelog, encoding="utf-8")
            prerelease = [] if release_type(version) == "release" else ["--prerelease"]
            gh("release", "create", tag, *repo, "--draft", "--verify-tag", "--title", config["title"].format(version=version),
               "--notes-file", str(notes), *prerelease, *map(str, jars))
        state = "draft"
        print(f"GitHub: draft release {tag}, {len(jars)} files")

    if to in ("both", "curseforge"):
        failed = []
        for entry in entries:
            jar = path(entry["jar"])
            print(f"CurseForge: {entry['id']}, {jar.name} -> {entry['versions']}, {release_type(version)}")
            try:
                print(f"  uploaded, file id {upload(config['curseforge'], token, entry, jar, config, version, changelog)}")
            except (RuntimeError, OSError) as error:
                print(f"  FAILED: {error}")
                failed.append(entry["id"])
        if failed:
            print(f"ERROR: {len(failed)} of {len(entries)} files failed. Make sure they are not on CurseForge, then run the workflow "
                  f"by hand with ref={tag}, to=curseforge, only={','.join(failed)}")
            return 1

    if state == "draft":
        gh("release", "edit", tag, *repo, "--draft=false", *(["--latest"] if release_type(version) == "release" else []))
        print(f"GitHub: published https://github.com/{os.environ['GITHUB_REPOSITORY']}/releases/tag/{tag}")
    print(f"Released {version}")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except subprocess.CalledProcessError as error:
        print(f"ERROR: {' '.join(map(str, error.cmd[:4]))}: {error.stderr.strip()}")
        sys.exit(1)
