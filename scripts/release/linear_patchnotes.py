"""Publish client release notes from explicit, authorized Linear comments."""

import hashlib
import json
import os
import re
import subprocess
import sys
from dataclasses import dataclass
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

REPO = "YAPP-admin/yapp-plus-backend"
ISSUE = r"YAP-[1-9][0-9]*"
SHA = r"[0-9a-f]{40}"
VERSION = r"[0-9]+\.[0-9]+\.[0-9]+"
PR = rf"https://github\.com/{REPO}/pull/([1-9][0-9]*)"
RUN = rf"https://github\.com/{REPO}/actions/runs/([1-9][0-9]*)"
RELEASE_ISSUE = "YAP-109"
DISCORD_GUILD = "1017275030180212916"
# v2.0.0 was posted manually before the Linear receipt existed.
MANUAL_V2 = {
    "kind": "published", "source": "manual-v2.0.0", "version": "2.0.0",
    "pull": 282, "head": "dd2fcaad56c8b55f079aad49d2bb28876942c3c5",
    "thread": "1580938742749728862", "done": ("YAP-60", "YAP-79", "YAP-96"),
}
MANUAL_V2_DEPLOY = 48795295560
DEPLOY_JOB = "deploy-operating"
TITLE = rf"패치노트 v({VERSION})"
LEVELS = {"major": "메이저 변경 사항", "minor": "마이너 변경 사항", "patch": "패치 사항"}
SURFACES = {"app": "앱", "admin": "어드민"}
RECEIPT = "patchnote-receipt-v1"
IGNORE = re.compile(r"(?:\.github/|docs/|scripts/|(?:api|application|domain|infra)/src/test/|(?:AGENTS|APIDOC|CHANGELOG|DATA_DESIGN|DOMAIN_GLOSSARY|DOMAIN_RULES|SYSTEM_DESIGN)\.md$)")
DETAIL = rf"후보 커밋 `({SHA})` · (?:{PR}|{RUN})"


class Blocked(Exception):
    """The command needs a new decision or a corrected input."""


class Pending(Exception):
    """An upstream deployment is not ready yet."""


class ApiFailure(Exception):
    """An external service failure that allows the same command to be retried."""


@dataclass(frozen=True)
class Entry:
    surface: str
    level: str
    summary: str
    issues: tuple[str, ...]
    done: tuple[str, ...]
    pr: int


def require(condition, message):
    if not condition:
        raise Blocked(message)


def command(body):
    body = body.strip()
    body = re.sub(r"\[(https://github\.com/[^\s\]]+)\]\((?:\1|<\1>)\)|<(https://github\.com/[^\s>]+)>",
                  lambda m: m[1] or m[2], body)
    if m := re.fullmatch(rf"(?:패치노트 게시\s+)?{RUN}", body):
        return ("publish", int(m[1]), None)
    if m := re.fullmatch(rf"운영 반영 확인\s+v({VERSION})\s+{RUN}", body):
        return ("finish", int(m[2]), m[1])
    return None


def entries(body, number):
    blocks = re.findall(r"```patchnote[ \t]*\r?\n(.*?)\r?\n```", body or "", re.S)
    require(len(blocks) == 1, f"PR #{number}에 클라이언트 영향 분류가 필요합니다.")
    try:
        data = json.loads(blocks[0])
    except json.JSONDecodeError as exc:
        raise Blocked(f"PR #{number}의 patchnote JSON 형식을 확인해 주세요.") from exc
    require(isinstance(data, list), f"PR #{number}의 patchnote 값은 배열이어야 합니다.")
    result = []
    for e in data:
        require(isinstance(e, dict), f"PR #{number}의 patchnote 항목 형식이 잘못됐습니다.")
        surface, level, summary = (e.get(k) for k in ("surface", "level", "summary"))
        ids, done = (e.get(k, []) for k in ("issues", "done"))
        require(isinstance(surface, str) and surface in SURFACES and isinstance(level, str) and level in LEVELS
                and isinstance(summary, str) and 0 < len(summary.strip()) <= 450
                and "\n" not in summary and "\r" not in summary,
                f"PR #{number}의 대상, 종류 또는 한 줄 요약을 확인해 주세요.")
        require(isinstance(ids, list) and bool(ids) and isinstance(done, list)
                and all(isinstance(i, str) and re.fullmatch(ISSUE, i) for i in ids + done)
                and set(done) <= set(ids), f"PR #{number}의 issues와 done 목록을 확인해 주세요.")
        result.append(Entry(surface, level, summary.strip(), tuple(dict.fromkeys(ids)),
                            tuple(dict.fromkeys(done)), number))
    return result


def next_version(version, changes):
    major, minor, patch = map(int, version.split("."))
    levels = {item.level for item in changes}
    if "major" in levels:
        return f"{major + 1}.0.0"
    if "minor" in levels:
        return f"{major}.{minor + 1}.0"
    return f"{major}.{minor}.{patch + 1}"


def render(version, previous, head, number, changes):
    messages = [f"**운영 반영 예정** · v{version}\n기준 커밋 `{previous}`\n"
                f"후보 커밋 `{head}` · https://github.com/{REPO}/actions/runs/{number}"]
    for surface, surface_name in SURFACES.items():
        messages.append(f"## {surface_name}")
        for level, level_name in LEVELS.items():
            group = [e for e in changes if (e.surface, e.level) == (surface, level)]
            block = f"### {level_name}"
            if not group:
                messages.append(block + "\n* 해당 없음")
                continue
            for e in group:
                links = " · ".join(f"[{i}](https://linear.app/yappplus/issue/{i})" for i in e.issues)
                row = f"* {e.summary} · {links} · [PR #{e.pr}](https://github.com/{REPO}/pull/{e.pr})"
                require(len(row.encode("utf-16-le")) <= 3500, f"PR #{e.pr}의 패치노트 항목이 너무 깁니다.")
                if len((block + row).encode("utf-16-le")) > 3700:
                    messages.append(block)
                    block = f"### {level_name} (계속)"
                block += "\n" + row
            messages.append(block)
    return messages


def receipt(body):
    if match := re.fullmatch(rf"```{RECEIPT}\n(.*)\n```(?:\n.*)?", body, re.S):
        # The JSON line stands alone. The remainder is the human-readable result.
        return json.loads(match[1].splitlines()[0])
    return None


def request(url, token, data=None, method=None):
    headers = {"Authorization": token, "Accept": "application/json", "User-Agent": "YAPPPlusReleaseNotes/1"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = Request(url, None if data is None else json.dumps(data).encode(), headers, method=method)
    try:
        with urlopen(req, timeout=20) as response:
            return json.load(response)
    except HTTPError as exc:
        raise ApiFailure(f"{req.host} HTTP {exc.code}") from exc
    except (URLError, TimeoutError, OSError) as exc:
        raise ApiFailure(f"{req.host} connection failed") from exc


class Release:
    def __init__(self):
        for name in ("GITHUB_TOKEN", "LINEAR_API_KEY", "DISCORD_BOT_TOKEN", "DISCORD_CHANNEL_ID"):
            if not os.environ.get(name):
                raise ValueError(f"Configure {name}")
        self.gh_token = os.environ["GITHUB_TOKEN"]
        self.linear_token = os.environ["LINEAR_API_KEY"]
        self.discord_token = os.environ["DISCORD_BOT_TOKEN"]
        self.channel = os.environ["DISCORD_CHANNEL_ID"]
        self.author_ids = set(os.environ["LINEAR_RELEASE_AUTHOR_IDS"].split())
        if not self.author_ids:
            raise ValueError("Configure LINEAR_RELEASE_AUTHOR_IDS")
        self.viewer = self.linear("{ viewer { id } }")["viewer"]["id"]

    def gh(self, path):
        return request(f"https://api.github.com/repos/{REPO}/{path}", f"Bearer {self.gh_token}")

    def discord(self, path, data=None):
        return request(f"https://discord.com/api/v10/{path}", f"Bot {self.discord_token}", data)

    def linear(self, query, **variables):
        result = request("https://api.linear.app/graphql", self.linear_token, {"query": query, "variables": variables})
        if result.get("errors"):
            raise ApiFailure("Linear GraphQL rejected the operation")
        return result["data"]

    def graph_pages(self, fetch):
        cursor = None
        while True:
            page = fetch(cursor)
            yield from page["nodes"]
            if not page["pageInfo"]["hasNextPage"]:
                return
            cursor = page["pageInfo"]["endCursor"]

    def comments(self, issue):
        return list(self.graph_pages(lambda cursor: self.linear(
            """query($id:String!, $cursor:String) {
              issue(id:$id){comments(first:50,after:$cursor) {
                nodes { id body createdAt user { id } parent { id } }
                pageInfo { hasNextPage endCursor }
              }}
            }""", id=issue, cursor=cursor)["issue"]["comments"]))

    def record(self, issue, data, message):
        body = f"```{RECEIPT}\n{json.dumps(data, ensure_ascii=False, separators=(',', ':'))}\n```\n{message}"
        result = self.linear(
            "mutation($id:String!, $body:String!){commentCreate(input:{issueId:$id,body:$body}){success}}",
            id=issue, body=body)
        if not result["commentCreate"]["success"]:
            raise ApiFailure("Could not record the result in Linear")

    def successful_run(self, number, branch, job):
        run = self.gh(f"actions/runs/{number}")
        require(run["path"].split("@")[0] == ".github/workflows/deploy.yml" and run["head_branch"] == branch,
                f"Deploy 실행 #{number}의 워크플로 또는 브랜치를 확인해 주세요.")
        require((run.get("head_repository") or {}).get("full_name", "").lower() == REPO.lower(),
                "Deploy 실행의 원본 저장소가 일치하지 않습니다.")
        if run["status"] != "completed":
            raise Pending()
        require(run["conclusion"] == "success", f"Deploy 실행 #{number}가 성공하지 않았습니다.")
        jobs = self.gh(f"actions/runs/{number}/attempts/{run['run_attempt']}/jobs?per_page=100")["jobs"]
        require(any(j["name"] == job and j["conclusion"] == "success" for j in jobs),
                f"Deploy 실행 #{number}에 성공한 {job} 작업이 없습니다.")
        return run

    def operating_baseline(self, number):
        selected = self.successful_run(number, "main", DEPLOY_JOB)
        filters = urlencode({"branch": "main", "status": "success", "per_page": 100,
                             "created": f">={selected['created_at']}"})
        for run in self.gh(f"actions/workflows/deploy.yml/runs?{filters}")["workflow_runs"]:
            if run["run_number"] <= selected["run_number"]:
                continue
            try:
                newer = self.successful_run(run["id"], "main", DEPLOY_JOB)
            except Blocked:
                continue
            require(newer["head_sha"] == selected["head_sha"],
                    f"더 최근에 반영된 운영 Deploy #{run['id']} 링크를 사용해 주세요.")
        return selected["head_sha"]

    def main_head(self):
        return self.gh("branches/main")["commit"]["sha"]

    def git(self, *args):
        result = subprocess.run(("git", *args), text=True, capture_output=True)
        if result.returncode:
            raise ApiFailure("Git commit comparison failed")
        return result.stdout.strip()

    def release_commits(self, previous, head):
        branch_commits = self.git("rev-list", "--first-parent", "--reverse", f"{previous}..{head}").splitlines()
        for sha in branch_commits:
            main_pr = self.merged_pr(sha, "main")
            parents = self.git("rev-list", "--parents", "-n", "1", sha).split()[1:]
            if main_pr and main_pr["head"]["ref"] == "dev" and len(parents) == 2:
                # A promotion merge contributes dev PRs since the previous main parent.
                interval = f"{parents[0]}..{parents[1]}"
                for dev_sha in self.git("rev-list", "--first-parent", "--reverse", interval).splitlines():
                    # Synchronizing main back to dev can bring in already assigned main changes.
                    yield dev_sha, self.merged_pr(dev_sha, "dev") or self.merged_pr(dev_sha, "main")
            else:
                yield sha, main_pr

    def merged_pr(self, sha, branch):
        matches = [p for p in self.gh(f"commits/{sha}/pulls") if p.get("merged_at")
                   and p["base"]["ref"] == branch and p.get("merge_commit_sha") == sha]
        require(len(matches) <= 1, f"커밋 {sha[:12]}의 {branch} PR을 하나로 특정할 수 없습니다.")
        return matches[0] if matches else None

    def changes(self, previous, head):
        if previous not in self.git("rev-list", "--first-parent", head).splitlines():
            raise Blocked("운영 Deploy 커밋이 현재 main 이력에 없습니다. 비교 범위를 확인해 주세요.")
        changed_files = set(self.git("diff", "--name-only", previous, head).splitlines())
        if not changed_files:
            return []
        result, seen = [], set()
        for sha, pr in self.release_commits(previous, head):
            paths = self.git("diff", "--name-only", f"{sha}^", sha).splitlines()
            if not changed_files.intersection(paths):
                continue
            if not pr and all(IGNORE.match(p) for p in paths):
                continue
            require(pr, f"커밋 {sha[:12]}와 연결된 병합 PR을 확인해 주세요.")
            number = pr["number"]
            if number in seen:
                continue
            seen.add(number)
            body = pr.get("body")
            if not re.search(r"(?m)^```patchnote\s*$", body or "") and all(IGNORE.match(p) for p in paths):
                continue
            result.extend(entries(body, number))
        return result

    def history(self):
        return self.discord(f"channels/{self.channel}/messages?limit=100")

    def thread_history(self, thread):
        return self.discord(f"channels/{thread}/messages?limit=100")

    def published_candidate(self, parent):
        if not parent.get("thread"):
            return None
        for m in self.thread_history(parent["thread"]["id"]):
            if match := re.search(DETAIL, m["content"]):
                if m.get("author", {}).get("bot") and m["author"]["id"] == parent["author"]["id"]:
                    return match[1], int(match[2] or match[3])
        return None

    def latest_version(self, messages):
        releases = []
        for parent in messages:
            if parent["id"] == MANUAL_V2["thread"]:
                releases.append(((2, 0, 0), parent, MANUAL_V2["version"]))
            elif m := re.fullmatch(TITLE, parent["content"]):
                releases.append((tuple(map(int, m[1].split("."))), parent, m[1]))
        if releases:
            return max(releases, key=lambda item: item[0])[2]
        version = os.environ["PATCHNOTES_BASELINE_VERSION"]
        require(re.fullmatch(VERSION, version), "최초 패치노트의 기준 버전을 확인해 주세요.")
        return version

    def send(self, channel, content, key):
        nonce = hashlib.sha256(key.encode()).hexdigest()[:24]
        return self.discord(f"channels/{channel}/messages",
                            {"content": content, "nonce": nonce, "enforce_nonce": True,
                             "allowed_mentions": {"parse": []}})

    def publish(self, issue, number, source, records):
        previous = self.operating_baseline(number)
        head = self.main_head()
        require(re.fullmatch(SHA, previous) and re.fullmatch(SHA, head), "배포 및 main 커밋을 확인할 수 없습니다.")
        existing = next((r for r in records if r["kind"] == "published"
                         and r.get("previous") == previous and r["head"] == head), None)
        if existing:
            self.record(issue, {**existing, "source": source}, "이 main 비교 범위의 패치노트가 이미 게시되었습니다.")
            return
        plan = next((r for r in records if r["kind"] == "plan" and r.get("baseline_run") == number
                     and (r["source"] == source or r["head"] == head)), None)
        if plan:
            require((previous, head) == (plan["previous"], plan["head"]),
                    "게시 준비 이후 운영 기준이나 main 후보가 바뀌었습니다. 새 댓글로 다시 확인해 주세요.")
        changes = self.changes(previous, head)
        require(bool(changes), "게시할 클라이언트 변경 사항이 없습니다.")
        messages = self.history()
        version = plan["version"] if plan else next_version(self.latest_version(messages), changes)
        content = render(version, previous, head, number, changes)
        done = sorted({i for e in changes for i in e.done})
        digest = hashlib.sha256(json.dumps([content, done], ensure_ascii=False).encode()).hexdigest()
        require(self.main_head() == head and self.operating_baseline(number) == previous,
                "검증 중 main HEAD 또는 운영 기준이 바뀌었습니다.")
        title = f"패치노트 v{version}"
        parent = next((m for m in messages if m["content"] == title), None)
        if plan:
            require(digest == plan["digest"], "게시 준비 이후 PR 요약이 달라졌습니다. 기존 게시물을 검토해 주세요.")
        else:
            require(not parent, "이 버전으로 작성된 기존 Discord 메시지가 있습니다.")
            self.record(issue, {"kind": "plan", "source": source, "version": version, "baseline_run": number,
                                "head": head, "previous": previous, "digest": digest},
                        f"{title} 게시 후보를 확정했습니다.")
        if parent:
            me = self.discord("users/@me")
            require(parent["author"]["id"] == me["id"], "이 버전으로 작성된 기존 Discord 메시지가 있습니다.")
            known = self.published_candidate(parent)
            require(not known or known == (head, number), "기존 Discord 메시지의 후보가 일치하지 않습니다.")
        else:
            parent = self.send(self.channel, title, f"title:{version}:{head}")
        thread = parent.get("thread")
        if not thread:
            try:
                thread = self.discord(f"channels/{self.channel}/messages/{parent['id']}/threads", {"name": title})
            except ApiFailure:
                thread = self.discord(f"channels/{parent['id']}")
        sent = {m["content"] for m in self.thread_history(thread["id"])}
        for index, text in enumerate(content):
            if text not in sent:
                self.send(thread["id"], text, f"note:{version}:{head}:{index}")
        data = {"kind": "published", "source": source, "version": version, "baseline_run": number,
                "previous": previous, "head": head, "thread": thread["id"], "done": done}
        self.record(issue, data, f"{title}가 Discord에 게시되었습니다. https://discord.com/channels/1017275030180212916/{thread['id']}")

    def issue_done(self, identifier):
        issue = self.linear(
            """query($id:String!){issue(id:$id){id state{name type}
              team{states(filter:{name:{eq:"Done"},type:{eq:"completed"}}){nodes{id}}}}}""",
            id=identifier)["issue"]
        require(issue is not None, f"{identifier} 이슈를 찾을 수 없습니다.")
        if issue["state"]["name"] == "Done":
            return None
        if issue["state"]["name"] != "In Review":
            return False
        states = issue["team"]["states"]["nodes"]
        require(len(states) == 1, f"{identifier} 팀의 Done 상태를 확인해 주세요.")
        return issue["id"], states[0]["id"]

    def finish(self, issue, number, version, source, records):
        published = {(r["version"], r["head"]): r for r in records
                     if r["kind"] == "published" and (not version or r["version"] == version)}
        import_manual = not published and version == MANUAL_V2["version"] and number == MANUAL_V2_DEPLOY
        require(import_manual or len(published) == 1,
                "이 운영 실행에 대응하는 게시된 패치노트 버전을 명시해 주세요.")
        note = MANUAL_V2 if import_manual else next(iter(published.values()))
        run = self.successful_run(number, "main", DEPLOY_JOB)
        actual = run["head_sha"]
        require(re.fullmatch(SHA, actual), "운영 배포 SHA를 확인할 수 없습니다.")
        require(self.git("rev-parse", f"{note['head']}^{{tree}}") == self.git("rev-parse", f"{actual}^{{tree}}"),
                "실제 운영 배포의 코드가 공지 후보와 다릅니다. 반영 범위를 검토해 주세요.")
        if any(r["kind"] == "finished" and r["version"] == note["version"] for r in records):
            self.record(issue, {"kind": "finished", "version": note["version"], "source": source, "run": number},
                        "이 버전의 운영 반영을 이미 확인했습니다.")
            return
        if import_manual:
            thread = self.discord(f"channels/{note['thread']}")
            require(thread["guild_id"] == DISCORD_GUILD and thread["parent_id"] == self.channel
                    and thread["name"] == "패치노트 v2.0.0", "기존 v2.0.0 Discord 스레드가 일치하지 않습니다.")
            self.record(issue, note, f"기존 v2.0.0 패치노트를 연결했습니다. "
                                    f"https://discord.com/channels/{DISCORD_GUILD}/{note['thread']}")
        candidates = {i: self.issue_done(i) for i in note["done"]}
        notice = (f"**운영 반영 완료** · v{note['version']}\n"
                  f"배포 커밋 `{actual}` · [Deploy #{number}]({run['html_url']})")
        if not any(m["content"] == notice and m.get("author", {}).get("bot")
                   for m in self.thread_history(note["thread"])):
            self.send(note["thread"], notice, f"finish:{note['version']}:{number}")
        updated, already_done, skipped = [], [], []
        for i, target in candidates.items():
            if target is False:
                skipped.append(i)
            elif target:
                result = self.linear(
                    "mutation($id:String!, $state:String!){issueUpdate(id:$id,input:{stateId:$state}){success}}",
                    id=target[0], state=target[1])
                if not result["issueUpdate"]["success"]:
                    raise ApiFailure("Linear rejected an issue state update")
                updated.append(i)
            else:
                already_done.append(i)
        tail = (f"Done 전환: {', '.join(updated) or '없음'}. "
                f"이미 Done: {', '.join(already_done) or '없음'}. "
                f"In Review 이외로 전환 제외: {', '.join(skipped) or '없음'}.")
        self.record(issue, {"kind": "finished", "version": note["version"], "source": source, "run": number},
                    f"운영 배포 #{number}를 확인했습니다. {tail}")

    def process(self, source):
        issue = self.linear("query($id:String!){issue(id:$id){id identifier}}", id=RELEASE_ISSUE)["issue"]
        require(issue and issue["identifier"] == RELEASE_ISSUE, "릴리스 이슈를 확인할 수 없습니다.")
        issue_id = issue["id"]
        comments = self.comments(issue_id)
        records = [r for c in comments if (c.get("user") or {}).get("id") == self.viewer
                   if (r := receipt(c["body"]))]
        c = next((c for c in comments if c["id"] == source), None)
        require(c and not c.get("parent") and (c.get("user") or {}).get("id") in self.author_ids,
                f"{RELEASE_ISSUE}의 허용된 작성자가 남긴 최상위 댓글이 필요합니다.")
        cmd = command(c["body"])
        require(cmd, "릴리스 댓글 형식을 확인해 주세요.")
        outcome = next((r for r in records if r["source"] == source and r["kind"] != "plan"), None)
        if outcome:
            require(outcome["kind"] != "blocked", "이 댓글은 처리할 수 없습니다. Linear의 결과를 확인해 주세요.")
            print("This Linear command was already completed.")
            return
        try:
            kind, number, version = cmd
            if kind == "publish":
                self.publish(issue_id, number, source, records)
            else:
                self.finish(issue_id, number, version, source, records)
        except Blocked as exc:
            self.record(issue_id, {"kind": "blocked", "source": source}, str(exc))
            raise


if __name__ == "__main__":
    try:
        Release().process(os.environ["LINEAR_COMMENT_ID"])
    except Pending:
        print("대상 배포가 아직 확인되지 않았습니다. 배포가 끝나면 같은 댓글로 Build를 다시 실행하세요.", file=sys.stderr)
        sys.exit(1)
    except (ApiFailure, Blocked, KeyError, ValueError) as error:
        print(f"Release automation: {type(error).__name__}: {error}", file=sys.stderr)
        sys.exit(1)
