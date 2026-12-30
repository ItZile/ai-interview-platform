"""Deterministic cold-cache and cross-session checks for compose.py test-dual."""
import json
import time

from benchmark import ROOT, SCORE, measure, request, scrape


def counters(port, token):
    values = scrape(port, token, allow_empty=True)

    def count(name, tag=""):
        total = sum(value for key, value in values.items()
                    if key.startswith(name + "{") and tag in key
                    and (name == "interview_save_total" or 'stage="ANSWER_EVALUATE"' in key))
        assert total == int(total), (name, total)
        return int(total)

    return {
        "leader": count("ai_singleflight_total", 'role="leader"'),
        "follower": count("ai_singleflight_total", 'role="follower"'),
        "lock_attempts": count("ai_lock_attempts_total"),
        "miss": count("ai_cache_total", 'result="miss"'),
        "lock_hit": count("ai_cache_total", 'result="lock_hit"'),
        "hit": count("ai_cache_total", 'result="hit"'),
        "attempts": count("ai_call_attempts_total"),
        "inserted": count("interview_save_total", 'result="inserted"'),
        "duplicate": count("interview_save_total", 'result="duplicate"'),
        "failed": count("interview_save_total", 'result="failed"'),
    }


class ScoringStack:
    def __init__(self, apps, model, password, sql):
        assert len(set(apps)) == 2, "Expected two distinct application ports"
        self.apps = apps
        self.model = model
        self.sql = sql
        status, login, _ = request(apps[0], "/user/login", form=dict(username="admin", password=password))
        self.token = login.partition("Token:")[2].strip()
        assert status == 200 and self.token, "Login failed"
        assert not self.saved() and self.calls() == 0, "Expected an empty stack"
        assert all(not any(row.values()) for row in self.snapshot()), "Unexpected initial counters"

    def calls(self):
        status, body, _ = request(self.model, "/calls")
        assert status == 200, status
        return int(body)

    def control(self, path):
        status, _, _ = request(self.model, path, form={"control": "1"})
        assert status == 204, (path, status)

    def saved(self):
        rows = self.sql("SELECT session_id, interview_score, HEX(interview_suggestions) "
                        "FROM interview_record ORDER BY session_id").splitlines()
        sessions = []
        for row in rows:
            session, score, raw = row.split("\t")
            assert score == "8" and json.loads(bytes.fromhex(raw)) == SCORE, session
            sessions.append(session)
        return sessions

    def snapshot(self):
        return [counters(app, self.token) for app in self.apps]


def check_dual(stack):
    def release_when_ready():
        # Both instances must miss the initial Redis read before either can publish.
        deadline = time.monotonic() + 14
        try:
            while True:
                rows = stack.snapshot()
                if all(r["leader"] == 1 and r["follower"] == 49 and r["lock_attempts"] == 1
                       for r in rows) and stack.calls() == 1:
                    return
                if time.monotonic() >= deadline:
                    raise RuntimeError(f"Cold batch did not converge: {rows}, model calls={stack.calls()}")
                time.sleep(.1)
        finally:
            stack.control("/release")

    cold = measure(stack.apps, stack.token, "dual", "dual", 100, call_count=stack.calls,
                   after_submit=release_when_ready)
    assert cold["ok"] == 100 and cold["model_calls"] == 1, cold
    rows = stack.snapshot()
    totals = {key: sum(r[key] for r in rows) for key in rows[0]}
    assert totals == dict(leader=2, follower=98, lock_attempts=2, miss=1, lock_hit=1, hit=0,
                          attempts=1, inserted=1, duplicate=99, failed=0), rows
    cold_sessions = stack.saved()
    assert cold_sessions == ["dual"], cold_sessions
    print("Cold batch passed: 50 + 50 requests, 98 followers, 1 lock hit, 1 model call, 1 row.",
          flush=True)

    # Same question and answer, different record key. Both apps should return only done.
    for app in stack.apps:
        status, body, trace = request(app, "/interview/evaluate/stream", stack.token,
                                      dict(sessionId="reuse", question="dual", userAnswer="demo"))
        prefix = "event:done\ndata:"
        body = body.replace("\r\n", "\n")
        assert status == 200 and trace and body.startswith(prefix), (status, body[:200])
        assert json.loads(body[len(prefix):]) == SCORE

    final = stack.snapshot()
    for before, after, result in zip(rows, final, ("inserted", "duplicate")):
        expected = before.copy()
        for key in ("leader", "hit", result):
            expected[key] += 1
        assert after == expected, (expected, after)
    final_sessions = stack.saved()
    final_calls = stack.calls()
    assert final_calls == 1 and final_sessions == ["dual", "reuse"], (final_calls, final_sessions)
    report = dict(requests=cold["requests"], ok=cold["ok"], model_calls=cold["model_calls"],
                  cold_instances=rows, cold_totals=totals, cold_sessions=cold_sessions,
                  after_session_reuse=final, final_model_calls=final_calls, final_sessions=final_sessions)
    output = ROOT / "target" / "dual-check.json"
    output.parent.mkdir(exist_ok=True)
    output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("Cross-session SSE cache hits passed. Report: target/dual-check.json", flush=True)
