"""Mock OpenAI-compatible server on :8000 for on-device tests.

Chat turns containing "think" stream reasoning first; "error" returns an in-stream
API error. `stream: false` requests (summarizer, memory pass) get one JSON reply:
the memory prompt (mentions FACTS) yields QUERIES/FACTS, anything else a summary.
POST /embeddings answers with deterministic bag-of-words vectors (64 dims) so
matching text scores higher than unrelated text.
Set MOCK_DUMP=/path/file.json to save each request body."""
import hashlib, json, os, re, sys, time

DUMP = os.environ.get("MOCK_DUMP")
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TEXT = ("The lantern swung as Mira stepped onto the dock — 猫 watched from a crate. "
        "\"You're late,\" she said, smiling anyway. ") * 3

MEMORY_REPLY = "QUERIES:\n- lantern\n- Mira\nFACTS:\n- Mira keeps the lantern in the boathouse."
SUMMARY_REPLY = "Mira arrived at the dock with the lantern and met the others."

def embed(text):
    vec = [0.0] * 64
    for word in re.findall(r"\w+", text.lower()):
        h = int(hashlib.md5(word.encode()).hexdigest(), 16)
        vec[h % 64] += 1.0
    norm = sum(v * v for v in vec) ** 0.5
    return [v / norm for v in vec] if norm else vec

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, fmt, *a): sys.stderr.write("mock: " + fmt % a + "\n")

    def send_json(self, obj):
        body = json.dumps(obj).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body))); self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self.send_json({"data": [{"id": "mock-1"}]})

    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}"
        req = json.loads(raw)
        system = " ".join(m.get("content", "") for m in req.get("messages", []) if m.get("role") == "system")
        if DUMP:
            target = DUMP if req.get("stream") is not False else DUMP + (".memory" if "FACTS" in system else ".summary")
            open(target, "wb").write(raw)

        if self.path.rstrip("/").endswith("/embeddings"):
            texts = req.get("input")
            if isinstance(texts, str):
                texts = [texts]
            self.send_json({"data": [
                {"index": i, "embedding": embed(t)} for i, t in enumerate(texts or [])
            ]})
            return

        if req.get("stream") is False:
            content = MEMORY_REPLY if "FACTS" in system else SUMMARY_REPLY
            sys.stderr.write(f"mock: json model={req.get('model')!r} memory={'FACTS' in system}\n")
            self.send_json({"choices": [{"message": {"content": content}}]})
            return

        last = next((m["content"] for m in reversed(req.get("messages", [])) if m["role"] == "user"), "")
        sys.stderr.write(f"mock: model={req.get('model')!r} turns={len(req.get('messages', []))} last={last!r}\n")
        self.send_response(200); self.send_header("Content-Type", "text/event-stream")
        self.send_header("Cache-Control", "no-cache"); self.send_header("Connection", "close"); self.end_headers()
        def ev(obj):
            self.wfile.write(b"data: " + json.dumps(obj).encode() + b"\n\n"); self.wfile.flush()
        try:
            if "think" in last.lower():
                for w in "Let me consider the scene first.".split(" "):
                    ev({"choices": [{"delta": {"reasoning_content": w + " "}}]}); time.sleep(0.05)
            if "error" in last.lower():
                ev({"error": {"message": "mock overloaded"}}); return
            for w in TEXT.split(" "):
                ev({"choices": [{"delta": {"content": w + " "}}]}); time.sleep(0.04)
            self.wfile.write(b"data: [DONE]\n\n"); self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            sys.stderr.write("mock: client disconnected (stop works)\n")
        self.close_connection = True

ThreadingHTTPServer(("0.0.0.0", 8000), H).serve_forever()
