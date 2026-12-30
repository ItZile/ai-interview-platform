"""Failure and recovery checks against a fresh two-replica Compose stack."""
import json
import time
from concurrent.futures import ThreadPoolExecutor

from benchmark import ROOT, SCORE, request


def wait_until(condition, label):
    deadline = time.monotonic() + 12
    while not condition():
        if time.monotonic() >= deadline:
            raise RuntimeError(f"Timed out waiting for {label}")
        time.sleep(.1)


def check_recovery(stack, redis_keys):
    first, second = stack.apps
    report = {}
    previous = stack.snapshot()
    previous_calls = stack.calls()
    sessions = []
    cached = set()
    traces = set()
    observed = []

    def submit(app, case, stream=False):
        path = "/interview/evaluate" + ("/stream" if stream else "")
        return request(app, path, stack.token, dict(sessionId=case, question=case, userAnswer="demo"))

    def verify(response, expected, *, stream=False, preview=False):
        status, body, trace = response
        assert trace and trace not in traces, trace
        traces.add(trace)
        observed.append(dict(http=status))
        if not stream:
            data = json.loads(body)
            assert status == data["code"] == expected, (status, data)
            assert data["traceId"] == trace
            if status == 200:
                assert json.loads(data["data"]) == SCORE, data
            else:
                assert data.get("data") is None, data
            return
        frames = body.replace("\r\n", "\n").strip().split("\n\n")
        assert status == 200 and (len(frames) > 1) == preview, (status, frames)
        for frame in frames[:-1]:
            assert frame.startswith("event:delta\ndata:") and json.loads(frame.split("data:", 1)[1])["text"]
        event, payload = frames[-1].split("\ndata:", 1)
        observed[-1].update(deltas=len(frames) - 1, terminal=event.removeprefix("event:"))
        if expected == "done":
            assert event == "event:done" and json.loads(payload) == SCORE, frames
        else:
            assert event == "event:error" and json.loads(payload)["code"] == expected, frames
            observed[-1]["error"] = json.loads(payload)["code"]

    def checkpoint(name, *, inserted=None, published=False, **expected):
        nonlocal previous, previous_calls, cached
        current = stack.snapshot()
        calls = stack.calls()
        delta = {key: sum(after[key] - before[key] for before, after in zip(previous, current))
                 for key in current[0]}
        changed = {k: v for k, v in delta.items() if v}
        if inserted:
            sessions.append(inserted)
            expected["inserted"] = 1
        assert changed == expected, (name, expected, changed)
        assert calls - previous_calls == delta["attempts"], (name, calls, previous_calls)
        saved = stack.saved()
        assert saved == sorted(sessions), (name, saved)
        keys = set(redis_keys())
        assert not any(k.startswith("lock:") for k in keys), (name, "lock still held")
        results = {k for k in keys if k.startswith("result:")}
        assert cached <= results and len(results - cached) == int(published), (name, len(results))
        report[name] = dict(responses=observed.copy(), counters=changed,
                            model_calls=calls - previous_calls, cached_scores=len(results),
                            saved_sessions=saved)
        observed.clear()
        previous, previous_calls, cached = current, calls, results
        print(f"{name} passed: {calls} total model calls, {len(results)} cached, {len(saved)} rows",
              flush=True)

    # Hold A's request while three local followers join and B misses the same key.
    stack.control("/next/unavailable")
    with ThreadPoolExecutor(5) as pool:
        leader = pool.submit(submit, first, "handoff")
        try:
            wait_until(lambda: stack.calls() == 1, "first model request")
            followers = [pool.submit(submit, first, "handoff") for _ in range(3)]
            other = pool.submit(submit, second, "handoff")

            def joined():
                a, b = stack.snapshot()
                return a["follower"] == 3 and b["lock_attempts"] == 1

            wait_until(joined, "followers and second replica")
            assert stack.calls() == 1
        finally:
            stack.control("/release")
        responses = [future.result() for future in (leader, *followers, other)]
        replicas = stack.snapshot()
        assert [r["attempts"] for r in replicas] == [1, 1], (replicas, stack.calls())
        assert [r["inserted"] for r in replicas] == [0, 1], replicas
        for response in responses[:-1]:
            verify(response, 502)
        verify(responses[-1], 200)
    checkpoint("handoff", leader=2, follower=3, lock_attempts=2, miss=2, attempts=2,
               published=True, inserted="handoff")
    report["handoff"]["replicas"] = replicas
    verify(submit(first, "handoff", True), "done", stream=True)
    checkpoint("original_replica_reuse", leader=1, hit=1, duplicate=1)

    stack.control("/next/partial")
    verify(submit(first, "partial", True), "AI_UNAVAILABLE", stream=True, preview=True)
    checkpoint("stream_cut", leader=1, lock_attempts=1, miss=1, attempts=1)
    verify(submit(second, "partial", True), "done", stream=True, preview=True)
    checkpoint("stream_recovery", leader=1, lock_attempts=1, miss=1, attempts=1,
               published=True, inserted="partial")

    stack.control("/next/slow")
    start = time.monotonic()
    try:
        verify(submit(first, "slow"), 504)
        elapsed = time.monotonic() - start
    finally:
        stack.control("/release")
    checkpoint("timeout", leader=1, lock_attempts=1, miss=1, attempts=1)
    report["timeout"]["elapsed_ms"] = round(elapsed * 1000)
    verify(submit(second, "slow"), 200)
    checkpoint("timeout_recovery", leader=1, lock_attempts=1, miss=1, attempts=1,
               published=True, inserted="slow")

    # Only the disposable database rejects this session. Model completion still succeeds.
    stack.sql("ALTER TABLE interview_record ADD CONSTRAINT test_reject_save "
              "CHECK (session_id <> 'save')")
    try:
        verify(submit(first, "save", True), "SAVE_UNCONFIRMED", stream=True, preview=True)
        checkpoint("write_rejected", leader=1, lock_attempts=1, miss=1, attempts=1,
                   failed=1, published=True)
    finally:
        stack.sql("ALTER TABLE interview_record DROP CHECK test_reject_save")
    verify(submit(second, "save", True), "done", stream=True)
    checkpoint("write_recovery", leader=1, hit=1, inserted="save")
    verify(submit(first, "save"), 200)
    checkpoint("write_replay", leader=1, hit=1, duplicate=1)

    output = ROOT / "target" / "recovery-check.json"
    output.parent.mkdir(exist_ok=True)
    output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("Recovery checks passed. Report: target/recovery-check.json", flush=True)
