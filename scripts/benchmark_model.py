"""Local OpenAI-compatible scoring fixture shared by both benchmark runners."""
import http.server
import json
import threading
import time

SCORE = dict(technicalScore=8, expressionScore=7, logicScore=9, suggestion="举例说明")


class Model(http.server.BaseHTTPRequestHandler):
    calls = 0
    lock = threading.Lock()
    fault = None

    def log_message(self, *args):
        pass

    def await_response(self):
        time.sleep(0.5)
        return True

    def do_POST(self):
        if self.path != "/v1/chat/completions":
            return self.send_error(404)
        if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
            data = bytearray()
            while size := int(self.rfile.readline().split(b";")[0], 16):
                data.extend(self.rfile.read(size))
                self.rfile.read(2)
            self.rfile.readline()
            body = json.loads(data)
        else:
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        with Model.lock:
            Model.calls += 1
            # Only the controlled Compose fixture can schedule a one-shot fault.
            self.fault = type(self).fault
            type(self).fault = None
        if not self.await_response():
            return self.send_error(503, "Release timeout")
        if self.fault == "unavailable":
            self.send_response(503)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(b'{"error":{"message":"fixture unavailable"}}')
            return
        score = json.dumps(SCORE, ensure_ascii=False)
        base = dict(id="local", model="deepseek-chat", created=int(time.time()))
        self.send_response(200)
        if body.get("stream"):
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()
            for i, part in enumerate([score[:30], score[30:]]):
                if i:
                    time.sleep(.15)
                chunk = dict(base, object="chat.completion.chunk", choices=[dict(index=0,
                             delta=dict(role="assistant", content=part), finish_reason="stop" if i else None)])
                self.wfile.write(("data: " + json.dumps(chunk) + "\n\n").encode())
                self.wfile.flush()
                if self.fault == "partial":
                    # Close after a real delta, without the remaining JSON or [DONE].
                    return
            self.wfile.write(b"data: [DONE]\n\n")
        else:
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps(dict(base, object="chat.completion", choices=[dict(
                index=0, message=dict(role="assistant", content=score), finish_reason="stop")])).encode())


class GatedModel(Model):
    """Coordinate the two replicas without changing any application timeout."""
    released = threading.Event()

    def await_response(self):
        return self.released.wait(timeout=27 if self.fault == "slow" else 17)

    def do_GET(self):
        if self.path != "/calls":
            return self.send_error(404)
        with Model.lock:
            count = Model.calls
        self.send_response(200)
        self.end_headers()
        self.wfile.write(str(count).encode())

    def do_POST(self):
        if self.path in ("/next/unavailable", "/next/partial", "/next/slow"):
            with Model.lock:
                if GatedModel.fault:
                    return self.send_error(409, "Fault already scheduled")
                GatedModel.fault = self.path.split("/")[-1]
                if GatedModel.fault == "slow":
                    self.released.clear()
            self.send_response(204)
            self.end_headers()
            return
        if self.path == "/release":
            self.released.set()
            self.send_response(204)
            self.end_headers()
            return
        try:
            super().do_POST()
        except (BrokenPipeError, ConnectionResetError):
            # A timed-out caller may have closed its connection before release.
            if self.fault != "slow":
                raise


if __name__ == "__main__":
    with http.server.ThreadingHTTPServer(("0.0.0.0", 8081), GatedModel) as server:
        server.serve_forever()
