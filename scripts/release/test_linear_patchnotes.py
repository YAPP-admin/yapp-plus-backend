import json
import unittest
from unittest.mock import Mock

from linear_patchnotes import (
    DISCORD_GUILD, MANUAL_V2, MANUAL_V2_DEPLOY, Blocked, Entry, Pending, REPO,
    Release, command, entries, next_version, render,
)


class ReleaseNotesTest(unittest.TestCase):
    def test_commands_require_exact_repo_and_explicit_action(self):
        pr = f"https://github.com/{REPO}/pull/321"
        run = f"https://github.com/{REPO}/actions/runs/654"
        self.assertEqual(command(f"패치노트 게시 [{run}](<{run}>)"), ("publish", 654, None))
        self.assertEqual(command(run), ("publish", 654, None))
        self.assertEqual(command(f"운영 반영 확인 v2.1.0 {run}"), ("finish", 654, "2.1.0"))
        self.assertIsNone(command(f"패치노트 게시 {pr}"))
        self.assertIsNone(command(f"패치노트 게시 {pr}/files"))
        self.assertIsNone(command(f"패치노트 게시 {pr.replace(REPO, 'fork/yapp-plus-backend')}"))
        self.assertIsNone(command(f"운영 반영 확인 v2.1.0 {run} 다시 확인"))

    def test_linear_angle_bracket_markdown_preserves_confirmed_destination(self):
        url = f"https://github.com/{REPO}/actions/runs/48795295560"
        self.assertEqual(command(f"운영 반영 확인 v2.0.0 [{url}](<{url}>)"),
                         ("finish", 48795295560, "2.0.0"))
        self.assertIsNone(command(f"운영 반영 확인 v2.0.0 [{url}](<{url}0>)"))

    def test_manual_release_is_imported_once_for_the_verified_deploy(self):
        release = object.__new__(Release)
        release.channel = "patchnotes"
        release.successful_run = Mock(return_value={
            "head_sha": "3" * 40, "html_url": f"https://github.com/{REPO}/actions/runs/{MANUAL_V2_DEPLOY}",
        })
        release.git = Mock(return_value="same-tree")
        release.discord = Mock(return_value={
            "guild_id": DISCORD_GUILD, "parent_id": release.channel, "name": "패치노트 v2.0.0",
        })
        release.issue_done = Mock(return_value=None)
        release.linear = Mock()
        release.thread_history = Mock(return_value=[])
        release.send = Mock()
        release.record = Mock()

        with self.assertRaises(Blocked):
            release.finish("release-id", 123, "2.0.0", "comment-id", [])
        release.successful_run.assert_not_called()
        release.record.assert_not_called()

        release.finish("release-id", MANUAL_V2_DEPLOY, "2.0.0", "comment-id", [])
        release.discord.assert_called_once_with(f"channels/{MANUAL_V2['thread']}")
        self.assertEqual(release.record.call_args_list[0].args[1], MANUAL_V2)
        self.assertIn("이미 Done: YAP-60, YAP-79, YAP-96", release.record.call_args.args[2])
        release.send.assert_called_once()
        release.linear.assert_not_called()
        self.assertEqual(release.latest_version([{"id": MANUAL_V2["thread"], "content": ""}]), "2.0.0")

        finished = release.record.call_args.args[1]
        release.finish("release-id", MANUAL_V2_DEPLOY, "2.0.0", "second-comment", [MANUAL_V2, finished])
        release.send.assert_called_once()
        release.discord.assert_called_once()

    def test_classification_and_client_rendering(self):
        note = {"surface": "app", "level": "minor", "summary": "기수 조회 API 추가",
                "issues": ["YAP-62"], "done": ["YAP-62"]}
        changes = entries("```patchnote\n" + json.dumps([note]) + "\n```", 321)
        self.assertEqual(next_version("2.0.4", changes), "2.1.0")
        major = Entry("admin", "major", "응답 변경", ("YAP-63",), (), 322)
        self.assertEqual(next_version("2.0.4", changes + [major]), "3.0.0")
        output = "\n".join(render("3.0.0", "1" * 40, "2" * 40, 330, changes + [major]))
        for token in ("## 앱", "## 어드민", "### 마이너 변경 사항", "### 메이저 변경 사항",
                      "[YAP-62]", "[PR #321]", "기수 조회 API 추가"):
            self.assertIn(token, output)
        self.assertEqual(entries("```patchnote\n[]\n```", 323), [])
        with self.assertRaises(Blocked):
            entries("분류 미정", 324)
        note["done"] = ["YAP-64"]
        with self.assertRaises(Blocked):
            entries("```patchnote\n" + json.dumps([note]) + "\n```", 321)

    def test_build_only_or_in_progress_run_does_not_confirm_deployment(self):
        release = object.__new__(Release)
        run = {"path": ".github/workflows/deploy.yml", "head_branch": "main", "run_attempt": 2,
               "head_repository": {"full_name": REPO}, "status": "completed", "conclusion": "success"}
        release.gh = Mock(side_effect=[run, {"jobs": [{"name": "build", "conclusion": "success"}]}])
        with self.assertRaises(Blocked):
            release.successful_run(654, "main", "deploy-operating")
        release.gh = Mock(return_value={**run, "status": "in_progress"})
        with self.assertRaises(Pending):
            release.successful_run(654, "main", "deploy-operating")

    def test_production_baseline_skips_artifact_only_runs_and_rejects_stale_sha(self):
        release = object.__new__(Release)
        deployed = {"run_number": 112, "head_sha": "a" * 40, "created_at": "2026-12-11T13:40:00Z"}
        release.gh = Mock(return_value={"workflow_runs": [
            {"id": 654, "run_number": 114}, {"id": 653, "run_number": 112},
        ]})
        release.successful_run = Mock(side_effect=[deployed, Blocked("publish only")])
        self.assertEqual(release.operating_baseline(653), "a" * 40)
        release.successful_run = Mock(side_effect=[deployed, {"head_sha": "b" * 40}])
        with self.assertRaisesRegex(Blocked, "654"):
            release.operating_baseline(653)

    def test_main_promotion_expands_to_dev_prs_and_keeps_main_hotfixes(self):
        release = object.__new__(Release)
        promotion = {"number": 289, "head": {"ref": "dev"}}
        hotfix = {"number": 290, "head": {"ref": "hotfix/yap109"}}
        work_pr = {"number": 285}
        release.git = Mock(side_effect=[
            "promotion\nhotfix", "promotion deployed dev", "work", "hotfix promotion hotfix-head",
        ])
        release.merged_pr = Mock(side_effect=[promotion, work_pr, hotfix])
        self.assertEqual(list(release.release_commits("deployed", "hotfix")),
                         [("work", work_pr), ("hotfix", hotfix)])

    def test_identical_operating_and_main_trees_do_not_create_a_patchnote(self):
        release = object.__new__(Release)
        release.operating_baseline = Mock(return_value="a" * 40)
        release.main_head = Mock(return_value="b" * 40)
        release.git = Mock(side_effect=["b" * 40 + "\n" + "a" * 40, ""])
        release.history = Mock()
        release.send = Mock()
        with self.assertRaisesRegex(Blocked, "게시할"):
            release.publish("issue-id", 123, "comment-id", [])
        release.history.assert_not_called()
        release.send.assert_not_called()

    def test_successful_production_run_checks_tree_before_issue_updates(self):
        release = object.__new__(Release)
        release.successful_run = Mock(return_value={"head_sha": "3" * 40,
                                                   "html_url": f"https://github.com/{REPO}/actions/runs/654"})
        release.git = Mock(side_effect=["tree-a", "tree-b"])
        release.linear = Mock(return_value={"issueUpdate": {"success": True}})
        release.issue_done = Mock(return_value=("issue-id", "state-id"))
        release.thread_history = Mock(return_value=[])
        release.send = Mock()
        release.record = Mock()
        records = [{"kind": "published", "version": "2.1.0", "head": "2" * 40,
                    "thread": "thread-id", "done": ["YAP-62"]}]
        with self.assertRaises(Blocked):
            release.finish("release-id", 654, "2.1.0", "comment-id", records)
        release.issue_done.assert_not_called()
        release.send.assert_not_called()
        release.linear.assert_not_called()

        release.git = Mock(return_value="tree")
        release.finish("release-id", 654, "2.1.0", "comment-id", records)
        release.successful_run.assert_called_with(654, "main", "deploy-operating")
        release.issue_done.assert_called_once_with("YAP-62")
        release.linear.assert_called_once()
        self.assertEqual(release.record.call_args.args[1]["kind"], "finished")

    def test_comments_from_other_users_are_rejected_before_external_actions(self):
        release = object.__new__(Release)
        release.viewer = "bot-id"
        release.author_ids = {"owner-id"}
        release.linear = Mock(return_value={"issue": {"id": "release-id", "identifier": "YAP-109"}})
        release.comments = Mock(return_value=[{"id": "input", "user": {"id": "other-id"},
                                               "body": f"패치노트 게시 https://github.com/{REPO}/pull/321"}])
        release.publish = Mock()
        with self.assertRaises(Blocked):
            release.process("input")
        release.publish.assert_not_called()
