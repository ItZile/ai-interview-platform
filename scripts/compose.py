"""Start a local interview demo, create real-mode settings or test an isolated stack."""
import argparse
import base64
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import time
import urllib.parse
import uuid

ROOT = Path(__file__).resolve().parents[1]
DEMO_VARS = ("MYSQL_ROOT_PASSWORD", "SPRING_DATASOURCE_PASSWORD", "JWT_SECRET_BASE64",
             "DEMO_LOGIN_PASSWORD", "APP_PORT")


def settings():
    return {
        "MYSQL_ROOT_PASSWORD": secrets.token_hex(24),
        "SPRING_DATASOURCE_PASSWORD": secrets.token_hex(24),
        "JWT_SECRET_BASE64": base64.b64encode(secrets.token_bytes(32)).decode(),
        "DEMO_LOGIN_PASSWORD": secrets.token_urlsafe(18),
    }


def initialize(filename=".env"):
    template = (ROOT / ".env.example").read_text(encoding="utf-8")
    values = settings()
    for name, value in values.items():
        template = template.replace(f"{name}=\n", f"{name}={value}\n")
    if filename == ".env.mock":
        template = template.replace("APP_PORT=\n", "APP_PORT=18080\n")
    try:
        with open(ROOT / filename, "x", encoding="utf-8",
                  opener=lambda path, flags: os.open(path, flags, 0o600)) as env:
            env.write(template)
    except FileExistsError:
        raise SystemExit(f"Existing {filename} was left unchanged. Edit it directly.")
    if filename == ".env":
        print("Created .env. Set DEEPSEEK_API_KEY before starting Compose.")


def demo(stop=False):
    if not (ROOT / ".env.mock").exists():
        if stop:
            raise SystemExit("Missing .env.mock. No containers were changed.")
        initialize(".env.mock")
    # The user's real model key and database configuration must stay outside the demo.
    env = os.environ.copy()
    for name in DEMO_VARS:
        env.pop(name, None)
    env.update(SPRING_PROFILES_ACTIVE="mock", DEEPSEEK_API_KEY="")
    cmd = ["docker", "compose", "-p", "interview-mock", "-f", "docker-compose.yml",
           "--env-file", ".env.mock"]
    if stop:
        subprocess.run(cmd + ["down"], cwd=ROOT, env=env, check=True)
        return
    subprocess.run(cmd + ["up", "--build", "--wait", "--wait-timeout", "180"],
                   cwd=ROOT, env=env, check=True)
    address = subprocess.check_output(cmd + ["port", "app", "8080"], cwd=ROOT, env=env, text=True)
    print(f"Mock interview: http://{address.strip()}/index.html")
    print("Login as admin with DEMO_LOGIN_PASSWORD in .env.mock")


def check_http(port, login_password, mock):
    def request(path, expected=200, *, form=None, token=None, pdf=None, binary=False,
                workspace=None, report=None, method=None):
        client = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        headers = {"Authorization": "Bearer " + token} if token else {}
        if workspace:
            headers["X-Workspace"] = workspace
        body = None
        if report:
            headers["Content-Type"] = "application/json"
            body = json.dumps(report).encode()
        if form:
            headers["Content-Type"] = "application/x-www-form-urlencoded"
            body = urllib.parse.urlencode(form)
        if pdf is not None:
            headers["Content-Type"] = "multipart/form-data; boundary=demo-boundary"
            body = (b'--demo-boundary\r\nContent-Disposition: form-data; name="file"; '
                    b'filename="resume.pdf"\r\nContent-Type: application/pdf\r\n\r\n'
                    + pdf + b'\r\n--demo-boundary--\r\n')
        try:
            client.request(method or ("POST" if body is not None else "GET"), path, body, headers)
            response = client.getresponse()
            data = response.read()
            if response.status != expected or not response.getheader("X-Trace-Id"):
                raise RuntimeError(f"{path}: unexpected status or missing trace ID ({response.status})")
            return data if binary else data.decode()
        finally:
            client.close()

    if json.loads(request("/actuator/health")) != {"status": "UP"}:
        raise RuntimeError("Expected only an aggregate UP status")
    page = request("/index.html")
    assets = re.findall(r'(?:href|src)="(/assets/[^"]+)"', page)
    if 'id="app"' not in page or not any(a.endswith(".js") for a in assets):
        raise RuntimeError("Missing compiled Vue page")
    for asset in assets + ["/assets/interviewer.svg", "/assets/upload.svg"]:
        if not request(asset):
            raise RuntimeError(f"Missing interview asset: {asset}")
    for path in ("/hello", "/actuator/metrics", "/actuator/prometheus",
                 "/interview/metrics", "/interview/reports"):
        request(path, 401)
    login = request("/user/login", form={"username": "admin", "password": login_password})
    token = login.partition("Token:")[2].strip()
    if not token or "jvm_memory_used_bytes" not in request("/actuator/prometheus", token=token):
        raise RuntimeError("Login or metrics check failed")
    request("/hello", token=token)
    if json.loads(request("/ai/mode")) != ("MOCK" if mock else "REAL"):
        raise RuntimeError("Unexpected model mode")
    if not mock:
        return
    sample = request("/demo/resume.pdf", token=token, binary=True)
    request("/resume/upload", 400, token=token, pdf=b"invalid")
    question = request("/resume/upload", token=token, pdf=sample)
    if "Redis" not in question or "3." not in question:
        raise RuntimeError("PDF upload did not produce Redis interview questions")
    form = dict(question=question.splitlines()[0], userAnswer="A lock avoids 100 repeated requests",
                sessionId="session_" + str(uuid.uuid4()))
    path = "/interview/evaluate"
    stream = request(path + "/stream", token=token, form=form).replace("\r\n", "\n")
    frames = [f.split("\ndata:", 1) for f in stream.strip().split("\n\n")]
    if (len(frames) < 3 or frames[-1][0] != "event:done"
            or any(f[0] != "event:delta" for f in frames[:-1])):
        raise RuntimeError("Expected several deltas followed by done")
    score = json.loads(frames[-1][1])
    preview = "".join(json.loads(f[1])["text"] for f in frames[:-1])
    repeated = json.loads(request(path, token=token, form=form))
    if json.loads(preview) != score or json.loads(repeated["data"]) != score:
        raise RuntimeError("Streaming and saved scores differ")
    cached = request(path + "/stream", token=token, form=form).replace("\r\n", "\n")
    if not cached.startswith("event:done\ndata:") or json.loads(cached.split("data:", 1)[1]) != score:
        raise RuntimeError("Expected only the saved score on a cache hit")
    metrics = request("/actuator/prometheus", token=token).splitlines()
    # This stack starts empty. Count only scoring attempts, excluding question generation.
    attempts = sum(float(line.split()[1]) for line in metrics
                   if line.startswith("ai_call_attempts_total{") and 'stage="ANSWER_EVALUATE"' in line)
    if attempts != 1:
        raise RuntimeError(f"Expected one scoring attempt across three submissions, got {attempts}")
    chat = request("/ai/stream?sessionId=test&message=Redis", token=token)
    if "data:" not in chat or "Redis" not in chat.replace("data:", "").replace("\n", ""):
        raise RuntimeError("Missing mock follow-up")
    # Stay within the normal ten requests per second when exercising the extended UI.
    time.sleep(1.1)
    dashboard = json.loads(request("/interview/metrics", token=token))
    if dashboard["score"]["calls"] != 1 or dashboard["duplicate"] != 2:
        raise RuntimeError("Dashboard must reflect the actual attempts and writes")
    workspace = secrets.token_hex(32)
    archive = "/interview/reports"
    report = dict(session=form["sessionId"], started=1, entries=[
        dict(index=0, question=form["question"], answer=form["userAnswer"], date=2, favorite=True)])
    request(archive, token=token, workspace=workspace, report=report)
    saved = json.loads(request(archive, token=token, workspace=workspace))["reports"]
    if len(saved) != 1 or saved[0]["entries"][0]["score"] != score:
        raise RuntimeError("Report must use the saved score")
    another = secrets.token_hex(32)
    if json.loads(request(archive, token=token, workspace=another))["reports"]:
        raise RuntimeError("Unexpected report in an empty workspace")
    if not json.loads(request(archive + "/" + form["sessionId"], token=token,
                              workspace=workspace, method="DELETE")):
        raise RuntimeError("Report not deleted")
    if "Redis" not in json.loads(request("/resume/analyze", token=token, pdf=sample))["skills"]:
        raise RuntimeError("Local analysis did not extract Redis")
    follow = dict(sessionId=form["sessionId"], question=form["question"],
                  answer=form["userAnswer"], message="Redis")
    for turn in range(2):
        response = request("/ai/follow-up", token=token, form=follow)
        reply = "".join(json.loads(line[5:])["text"] for line in response.splitlines()
                        if line.startswith("data:"))
        if "event:done" not in response or ("上一轮" in reply) != bool(turn):
            raise RuntimeError("Unexpected follow-up history")
    print("Dashboard, private report, analysis and two-turn follow-up passed.", flush=True)


def smoke(action):
    mock = action == "test"
    dual = action in ("test-dual", "test-recovery")
    # Ignore the user's .env, override files and project name. Docker chooses a free port.
    project = "interview-check-" + secrets.token_hex(8)
    env = dict(os.environ, **settings(), APP_PORT="0",
               SPRING_PROFILES_ACTIVE="mock" if mock else "default",
               DEEPSEEK_API_KEY="" if mock else "local-smoke-only")
    command = ["docker", "compose", "-p", project, "-f", "docker-compose.yml",
               "--env-file", ".env.example"]
    if dual:
        if not __debug__:
            raise RuntimeError(f"Run {action} with Python assertions enabled")
        command.extend(["-f", "scripts/compose.dual.yml"])

    def compose(*args, capture=False):
        result = subprocess.run(command + list(args), cwd=ROOT, env=env, check=True,
                                stdout=subprocess.PIPE if capture else None, text=True)
        return result.stdout

    def local_port(service, internal, index=1):
        address = compose("port", "--index", str(index), service, str(internal), capture=True).strip()
        host, port = address.rsplit(":", 1)
        if host != "127.0.0.1":
            raise RuntimeError("Expected loopback port binding")
        return int(port)

    def sql(query):
        return compose("exec", "-T", "mysql", "sh", "-c",
                       'MYSQL_PWD="$MYSQL_PASSWORD" mysql -BN --default-character-set=utf8mb4 '
                       '-u "$MYSQL_USER" -D "$MYSQL_DATABASE" -e "$1"', "mysql", query,
                       capture=True).strip()

    compose("config", "--quiet")
    try:
        scale = ["--scale", "app=2"] if dual else []
        compose("up", "--build", "--wait", "--wait-timeout", "180", *scale)
        if dual:
            from test_dual import ScoringStack, check_dual
            apps = [local_port("app", 8080, index) for index in (1, 2)]
            stack = ScoringStack(apps, local_port("model", 8081), env["DEMO_LOGIN_PASSWORD"], sql)
            if action == "test-recovery":
                from test_recovery import check_recovery

                def redis_keys():
                    return compose("exec", "-T", "redis", "redis-cli", "--scan", "--pattern",
                                   "*:ANSWER_EVALUATE:*", capture=True).splitlines()

                check_recovery(stack, redis_keys)
            else:
                check_dual(stack)
            return
        check_http(local_port("app", 8080), env["DEMO_LOGIN_PASSWORD"], mock)
        if mock:
            if sql("SELECT COUNT(*) FROM interview_record") != "1":
                raise RuntimeError("Expected one saved interview record")
            print("Three submissions, one scoring attempt and one saved record.", flush=True)
        print("Compose smoke test passed. No external model request sent.", flush=True)
    finally:
        # This project and its named volume belong exclusively to this test.
        compose("down", "--volumes", "--rmi", "local")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["init", "demo", "stop", "test", "test-real",
                                           "test-dual", "test-recovery"])
    action = parser.parse_args().action
    if action == "init":
        initialize()
    elif action in ("demo", "stop"):
        demo(stop=action == "stop")
    else:
        smoke(action)
