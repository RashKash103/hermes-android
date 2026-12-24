import unittest
import urllib.error

import pull_requests

SHA = "a" * 40


def github(pr=None, runs=(), statuses=(), fail=None):
    seen = []

    def get(path):
        seen.append(path)
        if fail:
            raise fail
        if path.endswith("/check-runs?per_page=100"):
            return {"check_runs": list(runs)}
        if path.endswith("/status"):
            return {"statuses": list(statuses)}
        return pr
    return get, seen


class PullRequestTest(unittest.TestCase):
    def setUp(self):
        pull_requests._cache.clear()

    def test_reads_the_pull_request_and_counts_its_checks(self):
        get, seen = github(
            {"title": "Add PR cards", "state": "open", "draft": False, "merged_at": None, "user": {"login": "sam"},
             "additions": 120, "deletions": 4, "changed_files": 6, "comments": 1, "review_comments": 2,
             "updated_at": "2026-12-23T10:00:00Z", "head": {"sha": SHA}},
            runs=[{"status": "completed", "conclusion": "success"}, {"status": "completed", "conclusion": "failure"}, {"status": "in_progress"}],
            statuses=[{"state": "success"}],
        )
        out = pull_requests.pull_request({"url": "https://github.com/Owner/repo/pull/26"}, get=get)
        self.assertEqual(out["state"], "open")
        self.assertEqual(out["title"], "Add PR cards")
        self.assertEqual(out["comments"], 3)
        self.assertEqual(out["checks"], {"passed": 2, "failed": 1, "running": 1})
        self.assertEqual(seen[0], "/repos/Owner/repo/pulls/26")
        # Only GitHub's API paths for this pull request and its head commit.
        self.assertTrue(all(p.startswith("/repos/Owner/repo/") for p in seen))

    def test_merged_and_draft(self):
        get, _ = github({"state": "closed", "merged_at": "2026-12-20T00:00:00Z", "head": {}})
        self.assertEqual(pull_requests.pull_request({"url": "https://github.com/o/r/pull/1"}, get=get)["state"], "merged")
        get, _ = github({"state": "open", "draft": True, "head": {}})
        self.assertEqual(pull_requests.pull_request({"url": "https://github.com/o/r/pull/2"}, get=get)["state"], "draft")

    def test_refuses_anything_but_a_github_pull_request_url(self):
        for url in ("https://github.com/o/r/issues/1", "http://github.com/o/r/pull/1", "https://evil.example/o/r/pull/1",
                    "https://github.com/o/r/pull/1?x=../../user", "https://github.com/../r/pull/1", "https://github.com/o/../pull/1", None, 5):
            get, seen = github({})
            self.assertIn("error", pull_requests.pull_request({"url": url}, get=get), url)
            self.assertEqual(seen, [])

    def test_answers_are_kept_a_minute(self):
        clock = [0.0]
        get, seen = github({"state": "open", "head": {}})
        url = {"url": "https://github.com/o/r/pull/3"}
        pull_requests.pull_request(url, get=get, now=lambda: clock[0])
        pull_requests.pull_request(url, get=get, now=lambda: clock[0])
        self.assertEqual(len(seen), 1)
        clock[0] = 61
        pull_requests.pull_request(url, get=get, now=lambda: clock[0])
        self.assertEqual(len(seen), 2)

    def test_a_failure_says_what_to_do_and_no_more(self):
        err = urllib.error.HTTPError("u", 404, "nf", {}, None)
        get, _ = github(fail=err)
        out = pull_requests.pull_request({"url": "https://github.com/o/r/pull/4"}, get=get)
        self.assertIn("no such pull request", out["error"])


if __name__ == "__main__":
    unittest.main()
