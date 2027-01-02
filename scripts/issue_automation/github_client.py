from __future__ import annotations

import os
import re
from typing import Any, Iterable

try:
    import requests
except ImportError:  # pragma: no cover - allows running pure unit tests without requests installed
    requests = None  # type: ignore[assignment]

PLAN_MARKER = "<!-- fix-plan -->"
OVERLAP_MARKER = "<!-- fix-plan-overlap -->"

COVERED_ISSUES_RE = re.compile(r"<!--\s*covered-issues:\s*([0-9,\s]+)\s*-->", re.IGNORECASE)
LINKED_ISSUES_RE = re.compile(r"<!--\s*linked-issues?:\s*([0-9,\s]+)\s*-->", re.IGNORECASE)
REFS_ISSUE_RE = re.compile(r"\brefs\s+#(\d+)\b", re.IGNORECASE)

APPROVAL_RE = re.compile(r"\b(aprovado|pode\s+corrigir|lgtm)\b", re.IGNORECASE)
MODEL_DIRECTIVE_RE = re.compile(r"\bmodel\s*:\s*([a-z0-9._-]+)", re.IGNORECASE)
FENCED_CODE_RE = re.compile(r"```.*?```", re.DOTALL)

MODEL_ALLOWLIST: dict[str, str] = {
    "helium": "gemini-helium",
    "gemini-helium": "gemini-helium",
    "neon": "gemini-4-neon",
    "gemini-4-neon": "gemini-4-neon",
    "carbon": "gemini-4-carbon",
    "gemini-4-carbon": "gemini-4-carbon",
    "hydrogen": "gemini-4-hydrogen",
    "gemini-4-hydrogen": "gemini-4-hydrogen",
    "flash-lite": "gemini-3.5-flash-lite",
    "gemini-3.5-flash-lite": "gemini-3.5-flash-lite",
}


def normalize_status(issue: dict[str, Any]) -> str:
    """Return lowercase whitespace-stripped native GitHub issue status name."""
    status = issue.get("status")
    if isinstance(status, dict):
        raw = str(status.get("name") or "")
    elif isinstance(status, str):
        raw = status
    else:
        raw = ""
    return re.sub(r"\s+", "", raw).lower()


def is_todo_status(issue: dict[str, Any]) -> bool:
    return normalize_status(issue) == "todo"


def strip_quotes_and_code(text: str) -> str:
    """Remove fenced code blocks and markdown blockquotes before scanning directives."""
    without_code = FENCED_CODE_RE.sub(" ", text or "")
    lines = [
        line for line in without_code.splitlines()
        if not line.lstrip().startswith(">")
    ]
    return "\n".join(lines)


def is_approval_comment(body: str) -> bool:
    cleaned = strip_quotes_and_code(body)
    return bool(APPROVAL_RE.search(cleaned))


def parse_model_directive(text: str) -> str | None:
    """Parse the last valid `model:<alias>` directive from non-quoted text."""
    cleaned = strip_quotes_and_code(text)
    matches = MODEL_DIRECTIVE_RE.findall(cleaned)
    for raw_alias in reversed(matches):
        canonical = MODEL_ALLOWLIST.get(raw_alias.strip().lower())
        if canonical:
            return canonical
    return None


def parse_model_from_labels(issue: dict[str, Any]) -> str | None:
    """Extract an allowed model override from `model:<alias>` issue labels."""
    labels = issue.get("labels") or []
    for label in labels:
        name = label.get("name", "") if isinstance(label, dict) else str(label)
        match = re.fullmatch(r"model\s*:\s*([a-z0-9._-]+)", name.strip(), re.IGNORECASE)
        if match:
            canonical = MODEL_ALLOWLIST.get(match.group(1).lower())
            if canonical:
                return canonical
    return None


def resolve_model_for_issue(
    issue: dict[str, Any],
    comments: Iterable[dict[str, Any]],
    approval_comment: dict[str, Any] | None,
    maintainer_login: str,
    default_model: str,
) -> str:
    """Resolve Gemini model with strict maintainer-only precedence.

    Precedence:
      1. `model:<alias>` in maintainer's approval comment
      2. `model:<alias>` label on the issue (only maintainer/triage can edit labels)
      3. Latest `model:<alias>` directive in a non-bot comment by maintainer
      4. `model:<alias>` in issue body (ONLY if opened by maintainer)
      5. Default model
    """
    maintainer = maintainer_login.strip().lower()

    if approval_comment:
        author = str((approval_comment.get("user") or {}).get("login") or "").lower()
        if author == maintainer:
            chosen = parse_model_directive(str(approval_comment.get("body") or ""))
            if chosen:
                return chosen

    label_model = parse_model_from_labels(issue)
    if label_model:
        return label_model

    for comment in reversed(list(comments)):
        body = str(comment.get("body") or "")
        if PLAN_MARKER in body or OVERLAP_MARKER in body:
            continue
        author = str((comment.get("user") or {}).get("login") or "").lower()
        if author == maintainer:
            chosen = parse_model_directive(body)
            if chosen:
                return chosen

    issue_author = str((issue.get("user") or {}).get("login") or "").lower()
    if issue_author == maintainer:
        body_model = parse_model_directive(str(issue.get("body") or ""))
        if body_model:
            return body_model

    return default_model


def has_marker(comments: Iterable[dict[str, Any]], marker: str) -> bool:
    return any(marker in str(c.get("body") or "") for c in comments)


def find_latest_plan_comment(comments: Iterable[dict[str, Any]]) -> dict[str, Any] | None:
    latest: dict[str, Any] | None = None
    for comment in comments:
        if PLAN_MARKER in str(comment.get("body") or ""):
            latest = comment
    return latest


def format_covered_issues_marker(issue_numbers: Iterable[int]) -> str:
    ordered: list[int] = []
    for num in issue_numbers:
        if num not in ordered:
            ordered.append(num)
    return f"<!-- covered-issues: {','.join(str(n) for n in ordered)} -->"


def extract_covered_issues(plan_body: str, primary_issue_number: int) -> list[int]:
    ordered: list[int] = [primary_issue_number]
    match = COVERED_ISSUES_RE.search(plan_body or "")
    if match:
        for token in match.group(1).split(","):
            token = token.strip()
            if token.isdigit():
                num = int(token)
                if num not in ordered:
                    ordered.append(num)
    return ordered


def extract_linked_issues(pr_body: str) -> list[int]:
    ordered: list[int] = []
    text = pr_body or ""
    for match in LINKED_ISSUES_RE.finditer(text):
        for token in match.group(1).split(","):
            token = token.strip()
            if token.isdigit():
                num = int(token)
                if num not in ordered:
                    ordered.append(num)
    for match in REFS_ISSUE_RE.finditer(text):
        num = int(match.group(1))
        if num not in ordered:
            ordered.append(num)
    return ordered


class GitHubClient:
    """Thin GitHub REST API v3 wrapper for issues, comments, statuses, and PRs."""

    def __init__(self, repo: str, token: str | None = None) -> None:
        if requests is None:
            raise RuntimeError("The 'requests' package is required to call the GitHub API.")
        self.repo = repo
        self.token = token or os.environ["GITHUB_TOKEN"]
        self.base_url = f"https://api.github.com/repos/{repo}"
        self.session = requests.Session()
        self.session.headers.update(
            {
                "Authorization": f"Bearer {self.token}",
                "Accept": "application/vnd.github+json",
                "X-GitHub-Api-Version": "2022-11-28",
            }
        )

    def _request(self, method: str, path: str, **kwargs: Any) -> Any:
        url = path if path.startswith("http") else f"{self.base_url}{path}"
        resp = self.session.request(method, url, timeout=30, **kwargs)
        resp.raise_for_status()
        if resp.status_code == 204 or not resp.text:
            return None
        return resp.json()

    def list_open_issues(self) -> list[dict[str, Any]]:
        issues: list[dict[str, Any]] = []
        page = 1
        while True:
            batch = self._request(
                "GET",
                "/issues",
                params={"state": "open", "per_page": 100, "page": page, "sort": "created", "direction": "asc"},
            )
            if not batch:
                break
            for item in batch:
                if "pull_request" not in item:
                    issues.append(item)
            if len(batch) < 100:
                break
            page += 1
        return issues

    def get_issue(self, issue_number: int) -> dict[str, Any]:
        return self._request("GET", f"/issues/{issue_number}")

    def list_comments(self, issue_number: int) -> list[dict[str, Any]]:
        comments: list[dict[str, Any]] = []
        page = 1
        while True:
            batch = self._request(
                "GET",
                f"/issues/{issue_number}/comments",
                params={"per_page": 100, "page": page},
            )
            if not batch:
                break
            comments.extend(batch)
            if len(batch) < 100:
                break
            page += 1
        return comments

    def post_comment(self, issue_number: int, body: str) -> dict[str, Any]:
        return self._request("POST", f"/issues/{issue_number}/comments", json={"body": body})

    def update_issue_status(self, issue_number: int, status_name: str) -> dict[str, Any]:
        return self._request("PATCH", f"/issues/{issue_number}", json={"status": status_name})

    def list_open_prs(self) -> list[dict[str, Any]]:
        return self._request("GET", "/pulls", params={"state": "open", "per_page": 100})

    def find_open_pr_for_issue(self, issue_number: int) -> dict[str, Any] | None:
        branch_name = f"fix/issue-{issue_number}"
        for pr in self.list_open_prs():
            head_ref = str((pr.get("head") or {}).get("ref") or "")
            if head_ref == branch_name:
                return pr
            linked = extract_linked_issues(str(pr.get("body") or ""))
            if issue_number in linked:
                return pr
        return None

    def create_pull_request(
        self,
        title: str,
        body: str,
        head: str,
        base: str = "main",
    ) -> dict[str, Any]:
        return self._request(
            "POST",
            "/pulls",
            json={"title": title, "body": body, "head": head, "base": base},
        )
