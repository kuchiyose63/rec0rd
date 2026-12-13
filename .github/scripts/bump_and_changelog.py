#!/usr/bin/env python3
import os
import re
import subprocess
from datetime import datetime, timezone, timedelta
from pathlib import Path

GRADLE_FILE = Path("app/build.gradle.kts")
CHANGELOG_MD = Path("CHANGELOG.md")
APP_CHANGELOG_KT = Path("app/src/main/java/com/rec0rd/app/util/AppChangelog.kt")
RELEASE_NOTES_MD = Path("release_notes.md")

PREFIX_PATTERN = re.compile(
    r"^\s*(?P<type>feat|feature|new|fitur|add|tambah|buat|"
    r"fix|bugfix|hotfix|perbaikan|perbaiki|benerin|"
    r"perf|refactor|update|improve|optimasi|ubah|ganti|upgrade|ui|style|"
    r"chore|docs|ci|build|test|hapus|remove)"
    r"(?:\((?P<scope>[^)]+)\))?"
    r"(?P<breaking>!)?"
    r"\s*(?::|-|\s)\s*(?P<desc>.+)$",
    re.IGNORECASE,
)

FEAT_TYPES = {"feat", "feature", "new", "fitur", "add", "tambah", "buat"}
FIX_TYPES = {"fix", "bugfix", "hotfix", "perbaikan", "perbaiki", "benerin"}
IMPROVE_TYPES = {"perf", "refactor", "update", "improve", "optimasi", "ubah", "ganti", "upgrade", "ui", "style"}


def run_git(args: list[str]) -> str:
    res = subprocess.run(["git", *args], capture_output=True, text=True, check=False)
    return res.stdout.strip()


def parse_semver(tag_str: str) -> tuple[int, int, int] | None:
    m = re.match(r"^v?(\d+)\.(\d+)\.(\d+)$", tag_str.strip())
    if not m:
        return None
    return int(m.group(1)), int(m.group(2)), int(m.group(3))


def get_latest_git_tag() -> str:
    tags_raw = run_git(["tag", "--list", "v*", "--sort=-v:refname"])
    for line in tags_raw.splitlines():
        if parse_semver(line.strip()):
            return line.strip()
    return ""


def read_gradle_version() -> tuple[int, str]:
    content = GRADLE_FILE.read_text(encoding="utf-8")
    code_match = re.search(r"versionCode\s*=\s*(\d+)", content)
    name_match = re.search(r'versionName\s*=\s*"([^"]+)"', content)
    v_code = int(code_match.group(1)) if code_match else 1
    v_name = name_match.group(1) if name_match else "2.0.0"
    return v_code, v_name


def get_commits_since(last_tag: str) -> list[tuple[str, str]]:
    log_range = f"{last_tag}..HEAD" if last_tag else "-n 30"
    args = ["log", "--no-merges", "--pretty=format:%h\t%s"]
    if last_tag:
        args.insert(1, log_range)
    else:
        args.extend(["-n", "30"])

    raw = run_git(args)
    commits: list[tuple[str, str]] = []
    for line in raw.splitlines():
        if "\t" not in line:
            continue
        short_hash, subject = line.split("\t", 1)
        subject = subject.strip()
        if not subject or "[skip ci]" in subject.lower() or subject.lower().startswith("chore(release):"):
            continue
        commits.append((short_hash.strip(), subject))
    return commits


def classify_commits(commits: list[tuple[str, str]]) -> dict[str, list[str]]:
    buckets: dict[str, list[str]] = {
        "feat": [],
        "fix": [],
        "improve": [],
        "other": [],
    }
    for short_hash, subject in commits:
        m = PREFIX_PATTERN.match(subject)
        if m:
            ctype = m.group("type").lower()
            scope = m.group("scope")
            desc = m.group("desc").strip()
            desc = desc[0].upper() + desc[1:] if desc else subject
            label = f"[{scope}] {desc}" if scope else desc
            entry = f"{label} (`{short_hash}`)"
            if ctype in FEAT_TYPES:
                buckets["feat"].append(entry)
            elif ctype in FIX_TYPES:
                buckets["fix"].append(entry)
            elif ctype in IMPROVE_TYPES:
                buckets["improve"].append(entry)
            else:
                buckets["other"].append(entry)
        else:
            clean = subject[0].upper() + subject[1:]
            buckets["other"].append(f"{clean} (`{short_hash}`)")
    return buckets


def determine_next_version(
    base_semver: tuple[int, int, int],
    commits: list[tuple[str, str]],
    bump_mode: str,
    custom_tag: str,
) -> tuple[int, int, int]:
    if custom_tag:
        parsed = parse_semver(custom_tag)
        if parsed:
            return parsed

    major, minor, patch = base_semver
    mode = bump_mode.strip().lower()

    if mode == "major":
        return major + 1, 0, 0
    if mode == "minor":
        return major, minor + 1, 0
    if mode == "patch":
        return major, minor, patch + 1

    # Mode 'auto': inspeksi pesan commit
    has_breaking = False
    has_feat = False
    for _, subj in commits:
        if "BREAKING CHANGE" in subj:
            has_breaking = True
        m = PREFIX_PATTERN.match(subj)
        if m:
            if m.group("breaking") == "!":
                has_breaking = True
            if m.group("type").lower() in FEAT_TYPES:
                has_feat = True

    if has_breaking:
        return major + 1, 0, 0
    if has_feat:
        return major, minor + 1, 0
    return major, minor, patch + 1


def update_gradle_file(new_code: int, new_version_name: str) -> None:
    content = GRADLE_FILE.read_text(encoding="utf-8")
    content = re.sub(r"(versionCode\s*=\s*)\d+", rf"\g<1>{new_code}", content, count=1)
    content = re.sub(r'(versionName\s*=\s*")[^"]+(")', rf'\g<1>{new_version_name}\g<2>', content, count=1)
    GRADLE_FILE.write_text(content, encoding="utf-8")


def build_section_markdown(new_tag: str, date_str: str, buckets: dict[str, list[str]]) -> str:
    lines = [f"## [{new_tag}] - {date_str}", ""]
    has_any = False

    if buckets["feat"]:
        has_any = True
        lines.append("### ✨ Fitur Baru")
        for item in buckets["feat"]:
            lines.append(f"- {item}")
        lines.append("")

    if buckets["fix"]:
        has_any = True
        lines.append("### 🐛 Perbaikan Bug")
        for item in buckets["fix"]:
            lines.append(f"- {item}")
        lines.append("")

    if buckets["improve"]:
        has_any = True
        lines.append("### ⚡ Peningkatan & Optimasi")
        for item in buckets["improve"]:
            lines.append(f"- {item}")
        lines.append("")

    if buckets["other"]:
        has_any = True
        lines.append("### 🔧 Pemeliharaan & Lainnya")
        for item in buckets["other"]:
            lines.append(f"- {item}")
        lines.append("")

    if not has_any:
        lines.append("### 🔧 Pemeliharaan & Rilis")
        lines.append("- Pembaruan kompilasi rilis dan optimasi stabilitas aplikasi.")
        lines.append("")

    return "\n".join(lines).strip() + "\n"


def update_changelog_md(new_section: str) -> str:
    header = "# Changelog rec0rd!\n\nDaftar perubahan otomatis berdasarkan riwayat commit.\n\n"
    if CHANGELOG_MD.exists():
        old_text = CHANGELOG_MD.read_text(encoding="utf-8")
        first_release_idx = old_text.find("## [")
        body = old_text[first_release_idx:].strip() if first_release_idx != -1 else ""
        full_text = header + new_section + ("\n" + body + "\n" if body else "")
    else:
        full_text = header + new_section

    CHANGELOG_MD.write_text(full_text, encoding="utf-8")
    return full_text


def escape_kotlin_string(text: str) -> str:
    return (
        text.replace("\\", "\\\\")
        .replace('"', '\\"')
        .replace("$", "\\$")
    )


def update_app_changelog_kt(new_tag: str, full_changelog_md: str) -> None:
    sections = re.split(r"(?=^## \[)", full_changelog_md, flags=re.MULTILINE)
    release_sections = [s.strip() for s in sections if s.strip().startswith("## [")][:10]

    display_blocks: list[str] = []
    for sec in release_sections:
        clean_lines: list[str] = []
        for raw_line in sec.splitlines():
            line = raw_line.strip()
            if line.startswith("## ["):
                clean_lines.append(line.replace("## ", "📌 "))
            elif line.startswith("### "):
                clean_lines.append("  " + line.replace("### ", ""))
            elif line.startswith("- "):
                # Hapus backtick hash agar rapi di UI HP
                no_hash = re.sub(r"\s*\(`[0-9a-f]+`\)$", "", line[2:])
                clean_lines.append("   • " + no_hash)
        display_blocks.append("\n".join(clean_lines))

    joined_history = "\n\n────────────────────────\n\n".join(display_blocks)
    escaped_history = escape_kotlin_string(joined_history)

    APP_CHANGELOG_KT.parent.mkdir(parents=True, exist_ok=True)
    kt_source = f"""package com.rec0rd.app.util

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.widget.ScrollView
import android.widget.TextView

object AppChangelog {{

    const val CURRENT_VERSION = "{escape_kotlin_string(new_tag)}"

    private val CHANGELOG_TEXT = \"\"\"
{escaped_history}
    \"\"\".trimIndent()

    fun showDialog(context: Context) {{
        val scrollView = ScrollView(context).apply {{
            setBackgroundColor(Color.parseColor("#181A22"))
            setPadding(42, 32, 42, 32)
        }}

        val tv = TextView(context).apply {{
            text = CHANGELOG_TEXT
            textSize = 13f
            setLineSpacing(6f, 1f)
            setTextColor(Color.parseColor("#E0E6ED"))
            typeface = Typeface.SANS_SERIF
        }}

        scrollView.addView(tv)

        AlertDialog.Builder(context)
            .setTitle("Riwayat Versi rec0rd! ($CURRENT_VERSION)")
            .setView(scrollView)
            .setPositiveButton("Tutup", null)
            .show()
    }}
}}
"""
    APP_CHANGELOG_KT.write_text(kt_source, encoding="utf-8")


def main() -> None:
    bump_mode = os.getenv("INPUT_BUMP_TYPE", "auto")
    custom_tag = os.getenv("INPUT_CUSTOM_TAG", "").strip()

    last_tag = get_latest_git_tag()
    gradle_code, gradle_name = read_gradle_version()

    tag_semver = parse_semver(last_tag) or (0, 0, 0)
    gradle_semver = parse_semver(gradle_name) or (2, 0, 0)
    base_semver = max(tag_semver, gradle_semver)

    commits = get_commits_since(last_tag)
    next_semver = determine_next_version(base_semver, commits, bump_mode, custom_tag)

    new_version_name = f"{next_semver[0]}.{next_semver[1]}.{next_semver[2]}"
    new_tag = f"v{new_version_name}"
    new_code = gradle_code + 1

    wib = timezone(timedelta(hours=7))
    date_str = datetime.now(wib).strftime("%Y-%m-%d %H:%M WIB")

    buckets = classify_commits(commits)
    section_md = build_section_markdown(new_tag, date_str, buckets)

    update_gradle_file(new_code, new_version_name)
    full_changelog = update_changelog_md(section_md)
    update_app_changelog_kt(new_tag, full_changelog)

    release_body = (
        f"{section_md}\n"
        f"---\n"
        f"**Info Build:** `versionCode {new_code}` • R8 Shrinked • ARM64-v8a Signed APK\n"
    )
    RELEASE_NOTES_MD.write_text(release_body, encoding="utf-8")

    github_output = os.getenv("GITHUB_OUTPUT")
    if github_output:
        with open(github_output, "a", encoding="utf-8") as fh:
            fh.write(f"new_tag={new_tag}\n")
            fh.write(f"new_version_name={new_version_name}\n")
            fh.write(f"new_version_code={new_code}\n")

    print(f"Auto-bumped: {last_tag or gradle_name} -> {new_tag} (versionCode={new_code})")


if __name__ == "__main__":
    main()
