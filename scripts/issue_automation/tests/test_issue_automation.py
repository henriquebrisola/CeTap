from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

AUTOMATION_DIR = Path(__file__).resolve().parents[1]
if str(AUTOMATION_DIR) not in sys.path:
    sys.path.insert(0, str(AUTOMATION_DIR))

from github_client import (  # noqa: E402
    OVERLAP_MARKER,
    PLAN_MARKER,
    extract_covered_issues,
    extract_linked_issues,
    find_latest_plan_comment,
    format_covered_issues_marker,
    is_approval_comment,
    is_todo_status,
    normalize_status,
    parse_model_directive,
    resolve_model_for_issue,
)
from plan_issues import normalize_triage_result  # noqa: E402
from workspace_tools import WorkspaceTools  # noqa: E402


class GitHubHelpersTest(unittest.TestCase):
    def test_status_normalization_matches_todo_variants(self) -> None:
        self.assertTrue(is_todo_status({"status": {"name": "To Do"}}))
        self.assertTrue(is_todo_status({"status": {"name": "Todo"}}))
        self.assertTrue(is_todo_status({"status": {"name": " to  do "}}))
        self.assertFalse(is_todo_status({"status": {"name": "In progress"}}))
        self.assertFalse(is_todo_status({"status": {"name": "In review"}}))
        self.assertFalse(is_todo_status({"status": None}))
        self.assertEqual("inreview", normalize_status({"status": {"name": "In Review"}}))

    def test_approval_detection_ignores_quotes_and_code_blocks(self) -> None:
        self.assertTrue(is_approval_comment("Aprovado!"))
        self.assertTrue(is_approval_comment("pode corrigir model:carbon"))
        self.assertTrue(is_approval_comment("LGTM"))
        self.assertFalse(is_approval_comment("Vou revisar depois"))
        self.assertFalse(is_approval_comment("> responda com `aprovado` ou `LGTM`\nTenho uma dúvida antes."))
        self.assertFalse(is_approval_comment("```\naprovado\n```\nAinda não."))

    def test_model_resolution_precedence_and_security(self) -> None:
        # External user puts model:carbon in issue body -> MUST be ignored
        ext_issue = {
            "user": {"login": "random_user"},
            "body": "Bug report model:carbon",
            "labels": [],
        }
        self.assertEqual(
            "gemini-helium",
            resolve_model_for_issue(ext_issue, [], None, "henriquebrisola", "gemini-helium"),
        )

        # Maintainer puts model:neon in issue body -> allowed
        own_issue = {
            "user": {"login": "henriquebrisola"},
            "body": "Fix this model:neon",
            "labels": [],
        }
        self.assertEqual(
            "gemini-4-neon",
            resolve_model_for_issue(own_issue, [], None, "henriquebrisola", "gemini-helium"),
        )

        # Label overrides issue body & maintainer comments
        labeled_issue = {
            "user": {"login": "random_user"},
            "body": "Bug report",
            "labels": [{"name": "bug"}, {"name": "model:carbon"}],
        }
        self.assertEqual(
            "gemini-4-carbon",
            resolve_model_for_issue(labeled_issue, [], None, "henriquebrisola", "gemini-helium"),
        )

        # Maintainer approval comment overrides label
        approval = {"user": {"login": "henriquebrisola"}, "body": "aprovado model:helium"}
        self.assertEqual(
            "gemini-helium",
            resolve_model_for_issue(labeled_issue, [], approval, "henriquebrisola", "gemini-4-neon"),
        )

        # Non-maintainer approval comment is ignored
        spoof_approval = {"user": {"login": "attacker"}, "body": "aprovado model:helium"}
        self.assertEqual(
            "gemini-4-carbon",
            resolve_model_for_issue(labeled_issue, [], spoof_approval, "henriquebrisola", "gemini-4-neon"),
        )

        # Deprecated / invalid models are rejected
        self.assertIsNone(parse_model_directive("model:gemini-2.5-pro"))
        self.assertIsNone(parse_model_directive("model:gpt-5"))
        self.assertEqual("gemini-4-carbon", parse_model_directive("model:carbon"))

    def test_covered_and_linked_issues_extraction(self) -> None:
        marker = format_covered_issues_marker([10, 12, 10, 15])
        self.assertEqual("<!-- covered-issues: 10,12,15 -->", marker)
        self.assertEqual([10, 12, 15], extract_covered_issues(f"{PLAN_MARKER}\n{marker}", 10))
        self.assertEqual([10], extract_covered_issues(PLAN_MARKER, 10))

        pr_body = "<!-- linked-issues: 10,12 -->\n- Refs #10\n- Refs #12\n- Refs #15"
        self.assertEqual([10, 12, 15], extract_linked_issues(pr_body))

    def test_find_latest_plan_comment(self) -> None:
        comments = [
            {"id": 1, "body": f"{PLAN_MARKER}\nv1"},
            {"id": 2, "body": "ajuste o plano"},
            {"id": 3, "body": f"{PLAN_MARKER}\nv2"},
            {"id": 4, "body": f"{OVERLAP_MARKER}\nignored"},
        ]
        latest = find_latest_plan_comment(comments)
        self.assertIsNotNone(latest)
        assert latest is not None
        self.assertEqual(3, latest["id"])


class TriageNormalizationTest(unittest.TestCase):
    def test_consolidates_duplicates_and_prevents_invalid_assignments(self) -> None:
        raw = {
            "existing_overlaps": [
                {"issue": 11, "covered_by": 5, "kind": "overlap", "reason": "Já resolvido em #5"},
                {"issue": 12, "covered_by": 999, "kind": "duplicate", "reason": "Invalid ref"},
            ],
            "plan_groups": [
                {
                    "primary_issue": 10,
                    "secondary_issues": [12, 11],  # 11 already assigned above -> must be ignored
                    "relationship": "duplicate",
                    "reason": "Mesmo bug",
                }
            ],
        }
        overlaps, groups = normalize_triage_result(
            candidate_numbers=[10, 11, 12, 13],  # 13 omitted by LLM -> fallback standalone
            reference_numbers={5},
            raw_triage=raw,
        )
        self.assertEqual(1, len(overlaps))
        self.assertEqual(11, overlaps[0]["issue"])
        self.assertEqual(5, overlaps[0]["covered_by"])

        self.assertEqual(2, len(groups))
        self.assertEqual(10, groups[0]["primary_issue"])
        self.assertEqual([12], groups[0]["secondary_issues"])
        self.assertEqual("duplicate", groups[0]["relationship"])

        self.assertEqual(13, groups[1]["primary_issue"])
        self.assertEqual([], groups[1]["secondary_issues"])
        self.assertEqual("standalone", groups[1]["relationship"])


class WorkspaceSandboxTest(unittest.TestCase):
    def test_blocks_secrets_protected_paths_and_traversal(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "app" / "src").mkdir(parents=True)
            (root / "app" / "src" / "Main.kt").write_text("fun main() {}\n", encoding="utf-8")
            (root / "local.properties").write_text("admob.app.id=secret\n", encoding="utf-8")
            (root / ".github" / "workflows").mkdir(parents=True)
            (root / ".github" / "workflows" / "ci-cd.yml").write_text("name: CI\n", encoding="utf-8")

            ro = WorkspaceTools(root, allow_write=False)
            self.assertIn("app/src/Main.kt", ro.list_files())
            self.assertNotIn("local.properties", ro.list_files())
            with self.assertRaises(PermissionError):
                ro.read_file("local.properties")
            with self.assertRaises(PermissionError):
                ro.read_file("../outside.txt")
            with self.assertRaises(PermissionError):
                ro.edit_file("app/src/Main.kt", "fun main()", "fun test()")

            rw = WorkspaceTools(root, allow_write=True)
            with self.assertRaises(PermissionError):
                rw.edit_file(".github/workflows/ci-cd.yml", "CI", "PWN")
            with self.assertRaises(PermissionError):
                rw.write_file("scripts/issue_automation/evil.py", "print(1)")
            with self.assertRaises(PermissionError):
                rw.write_file("release.jks", "binary")

            msg = rw.edit_file("app/src/Main.kt", "fun main() {}", "fun main() { println(1) }")
            self.assertIn("Updated", msg)
            self.assertIn("println(1)", (root / "app" / "src" / "Main.kt").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
