from __future__ import annotations

import os
import re
import subprocess
from pathlib import Path
from typing import Any

IGNORED_DIRS = {
    ".git",
    ".gradle",
    ".idea",
    ".kotlin",
    "build",
    "__pycache__",
    "node_modules",
    "store-assets",
}

BLOCKED_READ_NAMES = {
    "local.properties",
    "promotion_codes.gsheet",
}

BLOCKED_EXTENSIONS = {
    ".jks",
    ".keystore",
    ".pem",
    ".p12",
    ".key",
    ".jar",
    ".png",
    ".jpg",
    ".jpeg",
    ".webp",
    ".aab",
    ".apk",
}

BLOCKED_WRITE_PREFIXES = (
    ".github/",
    "scripts/issue_automation/",
    ".git/",
)


class WorkspaceTools:
    """Sandboxed local file & Gradle tools exposed to the Gemini agent."""

    def __init__(self, repo_root: Path | str, allow_write: bool = False) -> None:
        self.repo_root = Path(repo_root).resolve()
        self.allow_write = allow_write
        self.gradle_runs = 0
        self.last_gradle_ok: bool | None = None
        self.last_gradle_summary: str = ""

    def _resolve_relative(self, raw_path: str) -> tuple[Path, str]:
        cleaned = (raw_path or ".").replace("\\", "/").strip()
        if cleaned.startswith("/"):
            raise PermissionError(f"Absolute paths are not allowed: {raw_path}")
        candidate = (self.repo_root / cleaned).resolve()
        try:
            rel = candidate.relative_to(self.repo_root).as_posix()
        except ValueError as exc:
            raise PermissionError(f"Path escapes repository root: {raw_path}") from exc
        return candidate, rel

    def is_secret_or_binary(self, rel_posix: str) -> bool:
        parts = rel_posix.split("/")
        name = parts[-1].lower()
        if name in BLOCKED_READ_NAMES or name == ".env" or name.startswith(".env."):
            return True
        if any(part in IGNORED_DIRS for part in parts[:-1]):
            return True
        ext = Path(name).suffix.lower()
        return ext in BLOCKED_EXTENSIONS

    def is_write_allowed(self, rel_posix: str) -> bool:
        if not rel_posix or rel_posix == ".":
            return False
        if self.is_secret_or_binary(rel_posix):
            return False
        lower = rel_posix.lower()
        for prefix in BLOCKED_WRITE_PREFIXES:
            if lower.startswith(prefix):
                return False
        if lower in {"gradlew", "gradlew.bat"}:
            return False
        return True

    def list_files(self, path: str = ".") -> str:
        target, _ = self._resolve_relative(path)
        if not target.exists():
            return f"Path not found: {path}"
        if target.is_file():
            rel = target.relative_to(self.repo_root).as_posix()
            return rel if not self.is_secret_or_binary(rel) else f"Access denied: {path}"

        results: list[str] = []
        for root, dirs, files in os.walk(target):
            dirs[:] = sorted(d for d in dirs if d not in IGNORED_DIRS)
            for fname in sorted(files):
                full = Path(root) / fname
                rel = full.relative_to(self.repo_root).as_posix()
                if self.is_secret_or_binary(rel):
                    continue
                results.append(rel)
                if len(results) >= 300:
                    results.append("... (truncated at 300 files)")
                    return "\n".join(results)
        return "\n".join(results) if results else "(no files found)"

    def read_file(self, path: str, start_line: int = 1, end_line: int = 250) -> str:
        target, rel = self._resolve_relative(path)
        if self.is_secret_or_binary(rel):
            raise PermissionError(f"Reading sensitive or binary file is forbidden: {rel}")
        if not target.is_file():
            raise FileNotFoundError(f"File not found: {rel}")

        start = max(1, int(start_line))
        end = max(start, min(int(end_line), start + 399))
        lines = target.read_text(encoding="utf-8", errors="replace").splitlines()
        total = len(lines)
        selected = lines[start - 1 : end]
        numbered = [f"{idx}: {line}" for idx, line in enumerate(selected, start=start)]
        header = f"File: {rel} (lines {start}-{min(end, total)} of {total})"
        return header + "\n" + "\n".join(numbered)

    def search_code(self, query: str, path: str = ".") -> str:
        if not query or not query.strip():
            return "Empty query."
        target, _ = self._resolve_relative(path)
        if not target.exists():
            return f"Path not found: {path}"
        try:
            pattern = re.compile(query, re.IGNORECASE)
        except re.error:
            pattern = re.compile(re.escape(query), re.IGNORECASE)

        matches: list[str] = []
        for root, dirs, files in os.walk(target):
            dirs[:] = sorted(d for d in dirs if d not in IGNORED_DIRS)
            for fname in sorted(files):
                full = Path(root) / fname
                rel = full.relative_to(self.repo_root).as_posix()
                if self.is_secret_or_binary(rel):
                    continue
                try:
                    content = full.read_text(encoding="utf-8", errors="ignore")
                except OSError:
                    continue
                for line_no, line in enumerate(content.splitlines(), start=1):
                    if pattern.search(line):
                        matches.append(f"{rel}:{line_no}: {line.strip()[:160]}")
                        if len(matches) >= 80:
                            matches.append("... (truncated at 80 matches)")
                            return "\n".join(matches)
        return "\n".join(matches) if matches else f"No matches for '{query}'."

    def edit_file(self, path: str, target_text: str, replacement_text: str) -> str:
        if not self.allow_write:
            raise PermissionError("Write tools are disabled in planning mode.")
        target, rel = self._resolve_relative(path)
        if not self.is_write_allowed(rel):
            raise PermissionError(f"Editing protected path is forbidden: {rel}")
        if not target.is_file():
            raise FileNotFoundError(f"File not found: {rel}")

        original = target.read_text(encoding="utf-8")
        occurrences = original.count(target_text)
        if occurrences == 0:
            raise ValueError(f"Target text not found in {rel}. Read the file and pass exact matching text.")
        if occurrences > 1:
            raise ValueError(
                f"Target text matched {occurrences} times in {rel}. Include more surrounding lines for a unique match."
            )
        updated = original.replace(target_text, replacement_text, 1)
        target.write_text(updated, encoding="utf-8")
        return f"Updated {rel} successfully."

    def write_file(self, path: str, content: str) -> str:
        if not self.allow_write:
            raise PermissionError("Write tools are disabled in planning mode.")
        target, rel = self._resolve_relative(path)
        if not self.is_write_allowed(rel):
            raise PermissionError(f"Writing to protected path is forbidden: {rel}")
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
        return f"Wrote {rel} ({len(content)} chars)."

    def run_gradle(self) -> str:
        if not self.allow_write:
            raise PermissionError("Gradle execution is disabled in planning mode.")
        self.gradle_runs += 1
        gradlew = self.repo_root / ("gradlew.bat" if os.name == "nt" else "gradlew")
        cmd = [str(gradlew), "testDebugUnitTest", "lintDebug", "assembleDebug", "--no-daemon", "--console=plain"]
        proc = subprocess.run(
            cmd,
            cwd=str(self.repo_root),
            capture_output=True,
            text=True,
            timeout=300,
            check=False,
        )
        combined = (proc.stdout or "") + "\n" + (proc.stderr or "")
        tail_lines = combined.strip().splitlines()[-120:]
        summary = "\n".join(tail_lines)
        self.last_gradle_ok = proc.returncode == 0
        self.last_gradle_summary = summary
        status = "PASSED" if proc.returncode == 0 else f"FAILED (exit code {proc.returncode})"
        return f"Gradle verification {status}:\n{summary}"

    def tool_declarations(self) -> list[dict[str, Any]]:
        tools: list[dict[str, Any]] = [
            {
                "type": "function",
                "name": "list_files",
                "description": "List repository files under a relative path (defaults to repo root '.').",
                "parameters": {
                    "type": "object",
                    "properties": {
                        "path": {"type": "string", "description": "Relative directory path (default '.')."},
                    },
                },
            },
            {
                "type": "function",
                "name": "read_file",
                "description": "Read a line range from a repository file with line numbers.",
                "parameters": {
                    "type": "object",
                    "properties": {
                        "path": {"type": "string", "description": "Relative file path."},
                        "start_line": {"type": "integer", "description": "1-based start line (default 1)."},
                        "end_line": {"type": "integer", "description": "1-based inclusive end line (default 250)."},
                    },
                    "required": ["path"],
                },
            },
            {
                "type": "function",
                "name": "search_code",
                "description": "Search code across repository text files by keyword or regex.",
                "parameters": {
                    "type": "object",
                    "properties": {
                        "query": {"type": "string", "description": "Keyword or regex to search for."},
                        "path": {"type": "string", "description": "Relative directory to narrow search (default '.')."},
                    },
                    "required": ["query"],
                },
            },
        ]

        if self.allow_write:
            tools.extend(
                [
                    {
                        "type": "function",
                        "name": "edit_file",
                        "description": "Replace a unique exact snippet inside an existing allowed repository file.",
                        "parameters": {
                            "type": "object",
                            "properties": {
                                "path": {"type": "string", "description": "Relative file path."},
                                "target_text": {"type": "string", "description": "Exact existing snippet to replace (must occur once)."},
                                "replacement_text": {"type": "string", "description": "Replacement snippet."},
                            },
                            "required": ["path", "target_text", "replacement_text"],
                        },
                    },
                    {
                        "type": "function",
                        "name": "write_file",
                        "description": "Create or overwrite an allowed repository file with full content.",
                        "parameters": {
                            "type": "object",
                            "properties": {
                                "path": {"type": "string", "description": "Relative file path."},
                                "content": {"type": "string", "description": "Full file content."},
                            },
                            "required": ["path", "content"],
                        },
                    },
                    {
                        "type": "function",
                        "name": "run_gradle",
                        "description": "Run './gradlew testDebugUnitTest lintDebug assembleDebug --no-daemon --console=plain' to validate changes.",
                        "parameters": {
                            "type": "object",
                            "properties": {},
                        },
                    },
                ]
            )
        return tools

    def dispatch(self, name: str, arguments: dict[str, Any]) -> tuple[str, bool]:
        try:
            if name == "list_files":
                return self.list_files(path=str(arguments.get("path", "."))), False
            if name == "read_file":
                return (
                    self.read_file(
                        path=str(arguments["path"]),
                        start_line=int(arguments.get("start_line", 1)),
                        end_line=int(arguments.get("end_line", 250)),
                    ),
                    False,
                )
            if name == "search_code":
                return (
                    self.search_code(
                        query=str(arguments["query"]),
                        path=str(arguments.get("path", ".")),
                    ),
                    False,
                )
            if name == "edit_file":
                return (
                    self.edit_file(
                        path=str(arguments["path"]),
                        target_text=str(arguments["target_text"]),
                        replacement_text=str(arguments["replacement_text"]),
                    ),
                    False,
                )
            if name == "write_file":
                return (
                    self.write_file(
                        path=str(arguments["path"]),
                        content=str(arguments["content"]),
                    ),
                    False,
                )
            if name == "run_gradle":
                result = self.run_gradle()
                return result, (self.last_gradle_ok is False)
            return f"Unknown tool: {name}", True
        except Exception as exc:  # noqa: BLE001
            return f"Tool error ({type(exc).__name__}): {exc}", True
