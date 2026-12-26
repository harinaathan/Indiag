"""Fail if tracked files include private data or Markdown has broken local links."""
import pathlib
import re
import subprocess
import sys

FORBIDDEN_DIRS = {"data", "inventory"}
FORBIDDEN_SUFFIXES = {".wav", ".flac", ".chunk", ".pem", ".key", ".jks", ".keystore", ".apk", ".env"}
LINK = re.compile(r"\]\(([^)\s]+)\)")


def forbidden(path):
    p = pathlib.PurePosixPath(path)
    return (bool(FORBIDDEN_DIRS & set(p.parts[:-1]))
            or p.suffix in FORBIDDEN_SUFFIXES or p.name == ".env")


def broken_links(markdown):
    for target in LINK.findall(markdown.read_text(encoding="utf-8")):
        if "://" in target or target.startswith(("#", "mailto:")):
            continue
        if not (markdown.parent / target.split("#")[0]).exists():
            yield target


def main():
    tracked = subprocess.run(["git", "ls-files"], capture_output=True, text=True,
                             check=True).stdout.splitlines()
    problems = [f"must not be committed: {f}" for f in tracked if forbidden(f)]
    problems += [f"{f}: broken link {t}" for f in tracked if f.endswith(".md")
                 for t in broken_links(pathlib.Path(f))]
    print("\n".join(problems) or f"{len(tracked)} tracked files OK")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
