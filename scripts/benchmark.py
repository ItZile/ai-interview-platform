"""Isolated Windows benchmark. Run after mvn test -Dtest=Ai*Test. No paid API."""
import base64
import concurrent.futures as cf
import contextlib
import http.client
import http.server
import json
import math
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess as sp
import tempfile
import threading
import time
import urllib.parse
import xml.etree.ElementTree as ET

from benchmark_model import Model, SCORE

ROOT = Path(__file__).resolve().parents[1]
HOST = "127.0.0.1"
password = secrets.token_hex(20)
login_password = secrets.token_hex(24)
jwt_secret = base64.b64encode(secrets.token_bytes(32)).decode()


def port():
    with socket.socket() as sock:
        sock.bind((HOST, 0))
        return sock.getsockname()[1]


def request(server, path, token="", form=None):
    con = http.client.HTTPConnection(HOST, server, timeout=30)
    try:
        con.request("POST" if form else "GET", path, urllib.parse.urlencode(form) if form else None,
                    {"Authorization": "Bearer " + token, "Content-Type": "application/x-www-form-urlencoded"})
        response = con.getresponse()
        return response.status, response.read().decode(), response.getheader("X-Trace-Id")
    finally:
        con.close()


def wait_ready(proc, server, log):
    for _ in range(200):
        if proc.poll() is not None:
            break
        try:
            with socket.create_connection((HOST, server), .3):
                return
        except OSError:
            time.sleep(.3)
    detail = log.read_text(errors="replace")
    for value in (password, jwt_secret, login_password):
        detail = detail.replace(value, "***")
    raise RuntimeError(f"exit {proc.poll()}: " + detail[-2500:])


@contextlib.contextmanager
def process(folder, name, args, server, env=None):
    log = folder / (name + ".log")
    with log.open("wb") as out:
        proc = sp.Popen(args, cwd=folder, env=env, stdout=out, stderr=sp.STDOUT,
                        creationflags=getattr(sp, "CREATE_NO_WINDOW", 0))
        try:
            wait_ready(proc, server, log)
            print(name, "ready", flush=True)
            yield proc
        finally:
            if proc.poll() is None:
                proc.terminate()
            proc.wait(timeout=15)
            time.sleep(1)


def measure(app, token, session, question, count, stream=False, *,
            call_count=lambda: Model.calls, after_submit=None):
    gate = threading.Barrier(count, timeout=15)

    def call(index):
        gate.wait()
        start = time.perf_counter()
        status, body, trace = request(app[index % len(app)], "/interview/evaluate" + ("/stream" if stream else ""), token,
                                     dict(sessionId=session, question=question, userAnswer="demo"))
        elapsed = (time.perf_counter() - start) * 1000
        if status == 200:
            if stream:
                assert "event:delta" in body and "event:done" in body, body[:400]
                result = json.loads(body.split("event:done")[-1].split("data:", 1)[1])
            else:
                envelope = json.loads(body)
                assert envelope["code"] == 200 and envelope["traceId"] == trace, body[:400]
                result = json.loads(envelope["data"])
            assert result == SCORE, result
        elif status != 429:
            raise RuntimeError((status, body[:300]))
        return start, elapsed, status, trace

    before = call_count()
    with cf.ThreadPoolExecutor(count) as pool:
        futures = [pool.submit(call, index) for index in range(count)]
        if after_submit:
            after_submit()
        rows = [future.result() for future in futures]
    starts, times, statuses, traces = zip(*rows)
    assert all(traces) and len(set(traces)) == count
    ok = sorted(t for t, status in zip(times, statuses) if status == 200)
    assert ok, f"All {count} requests rejected"
    return dict(session=session, requests=count, ok=len(ok), rejected=statuses.count(429),
                model_calls=call_count()-before, launch_ms=round((max(starts)-min(starts))*1000, 2),
                **{f"p{p}_ms": round(ok[math.ceil(len(ok)*p/100)-1], 2) for p in (50, 95, 99)})


def metrics(servers, token):
    values = {}
    for server in servers:
        for key, value in scrape(server, token).items():
            values[key] = values.get(key, 0) + value
    return values


def scrape(app, token, *, allow_empty=False):
    status, body, _ = request(app, "/actuator/prometheus", token)
    assert status == 200, status
    values = {}
    for line in body.splitlines():
        if line.startswith(("ai_call_attempts_total", "ai_lock_attempts_total", "ai_cache_total", "ai_singleflight_total",
                            "interview_save_total", "ai_call_total")):
            key, val = line.split()[:2]
            values[key] = float(val)
    assert values or allow_empty, "Missing Prometheus counters"
    return values


def binary_dir(variable, *programs):
    configured = os.getenv(variable)
    if configured:
        directory = Path(configured).resolve()
    else:
        found = shutil.which(programs[0])
        if not found:
            raise SystemExit(f"Set {variable} or add {programs[0]} to PATH.")
        directory = Path(found).resolve().parent
    if not all((directory / exe).is_file() for exe in programs):
        raise SystemExit(f"Set {variable} to the directory containing {', '.join(programs)}.")
    return directory


def run(folder, model):
    mysql_bin = binary_dir("DEMO_MYSQL_BIN", "mysqld.exe", "mysql.exe")
    redis_bin = binary_dir("DEMO_REDIS_BIN", "redis-server.exe")
    db, redis = port(), port()
    data = folder / "data"
    common = [mysql_bin / "mysqld.exe", "--no-defaults", "--basedir=" + str(mysql_bin.parent),
              "--datadir=" + str(data), "--innodb-buffer-pool-size=32M", "--console"]
    sp.run(common + ["--initialize-insecure"], cwd=folder, check=True, timeout=90)
    init = folder / "init.sql"
    init.write_text(f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{password}';\n", encoding="ascii")
    client = [mysql_bin / "mysql.exe", "--no-defaults", "-h", HOST, "-P", str(db), "-uroot",
              "--default-character-set=utf8mb4", "-BN"]
    def sql(query):
        return sp.check_output(client, input=query.encode(), env=dict(os.environ, MYSQL_PWD=password),
                               timeout=20).decode().strip()
    redis_conf = folder / "redis.conf"
    redis_conf.write_text(f'bind {HOST}\nport {redis}\nrequirepass {password}\nsave ""\n')
    report = ET.parse(ROOT / "target/surefire-reports/TEST-com.example.guard.AiCallGuardServiceTest.xml")
    cp = report.find(".//property[@name='java.class.path']").get("value")
    results = []
    with process(folder, "mysql", common + ["--no-monitor", "--bind-address="+HOST, "--port="+str(db), "--mysqlx=OFF",
                 "--skip-log-bin", "--init-file="+str(init)], db), process(folder, "redis",
                 [redis_bin / "redis-server.exe", redis_conf.name], redis):
        sql((ROOT / "src/main/resources/sql/schema.sql").read_text(encoding="utf-8-sig"))
        for limited in (False, True):
            app = port()
            url = f"http://{HOST}:{model.server_port}"
            args = ["java", "-Xmx512m", "-cp", cp, "com.example.DemoApplication",
                    "--server.address="+HOST, "--server.port="+str(app),
                    f"--spring.datasource.url=jdbc:mysql://{HOST}:{db}/interview_platform?allowPublicKeyRetrieval=true&useSSL=false",
                    "--spring.datasource.username=root", "--spring.data.redis.host="+HOST,
                    "--spring.data.redis.port="+str(redis), "--spring.ai.openai.base-url="+url,
                    "--spring.ai.openai.chat.base-url="+url, "--spring.ai.openai.api-key=local-test",
                    "--ai.guard.rate-limit.enable="+str(limited).lower()]
            env = dict(os.environ, SPRING_DATASOURCE_PASSWORD=password, SPRING_DATA_REDIS_PASSWORD=password,
                       DEEPSEEK_API_KEY="local-test", DEMO_LOGIN_PASSWORD=login_password,
                       JWT_SECRET_BASE64=jwt_secret)
            with contextlib.ExitStack() as stack, process(folder, "limited" if limited else "app", args, app, env):
                status, body, _ = request(app, "/user/login", form=dict(username="admin", password=login_password))
                assert status == 200 and "Token:" in body, status
                token = body.split("Token:")[-1].strip()
                warm = "warm" + str(limited)
                measure([app], token, warm, warm, 1)
                cases = [("limited", "limited", 100, False)] if limited else [
                    ("cold1","a",100,False), ("cold2","b",100,False), ("cold3","c",100,False),
                    ("reuse","a",100,False), ("stream","stream",1,True), ("dual","dual",100,False)]
                for session, question, count, stream in cases:
                    servers = [app]
                    if session == "dual":
                        second = port()
                        other = [f"--server.port={second}" if arg.startswith("--server.port=") else arg for arg in args]
                        stack.enter_context(process(folder, "second", other, second, env))
                        measure([second], token, "warm2", "warm2", 1)
                        servers.append(second)
                    before = metrics(servers, token)
                    if limited:
                        time.sleep(1.2)
                    row = measure(servers, token, session, question, count, stream)
                    if limited:
                        time.sleep(1.2)
                    after = metrics(servers, token)
                    row["counters"] = {k: int(v-before.get(k,0)) for k,v in after.items() if v != before.get(k,0)}
                    row["db_rows"] = int(sql("SELECT COUNT(*) FROM interview_platform.interview_record "
                        f"WHERE session_id='{session}';"))
                    print(session, row["ok"], row["model_calls"], row["p95_ms"], flush=True)
                    expected = 0 if session == "reuse" else 1
                    def delta(prefix, tag=""):
                        return sum(v for k,v in row["counters"].items() if k.startswith(prefix) and tag in k)
                    assert row["db_rows"] == delta("interview_save_total","inserted") == 1
                    assert delta("interview_save_total","duplicate") == row["ok"]-1
                    assert row["model_calls"] == delta("ai_call_attempts_total") == expected
                    assert delta("ai_singleflight_total") == row["ok"]
                    assert row["ok"] == (10 if limited else count)
                    if session == "dual":
                        assert delta("ai_cache_total","lock_hit") == 1, row
                    if session == "reuse":
                        assert delta("ai_cache_total","hit") >= 1, row
                    results.append(row)
    (ROOT / "target/benchmark.json").write_text(json.dumps(results, indent=2), encoding="utf-8")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Assertions required")
    if not (ROOT / "target/surefire-reports/TEST-com.example.guard.AiCallGuardServiceTest.xml").is_file():
        raise SystemExit('Run mvn test "-Dtest=Ai*Test" first to generate the test classpath.')
    with tempfile.TemporaryDirectory(dir=ROOT / "target", prefix="bench-") as tmp, \
            http.server.ThreadingHTTPServer((HOST, 0), Model) as model:
        threading.Thread(target=model.serve_forever, daemon=True).start()
        try:
            run(Path(tmp), model)
        finally:
            model.shutdown()
