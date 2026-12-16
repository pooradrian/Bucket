"""Mock LLM server on :8000 for every supported API type.

Handles OpenAI chat/completions, OpenAI Responses, Anthropic Messages, Gemini
generateContent and Interactions, and Ollama /api/chat (streaming and
non-streaming). Turns containing "think" stream reasoning first; "error"
returns an in-stream API error. Non-streaming requests (summarizer, memory pass)
get one JSON reply: prompts containing FACTS yield QUERIES/FACTS, anything else
a summary. POST /embeddings answers with deterministic bag-of-words vectors (64
dims). Set MOCK_DUMP=/path/file.json to save each request body."""
import hashlib, json, os, re, sys, time

DUMP = os.environ.get("MOCK_DUMP")
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TEXT = ("The lantern swung as Mira stepped onto the dock — 猫 watched from a crate. "
        "\"You're late,\" she said, smiling anyway. ") * 3
REASONING = "Let me consider the scene first."
MEMORY_REPLY = "QUERIES:\n- lantern\n- Mira\nFACTS:\n- Mira keeps the lantern in the boathouse."
SUMMARY_REPLY = "Mira arrived at the dock with the lantern and met the others."

def embed(text):
    vec = [0.0] * 64
    for word in re.findall(r"\w+", text.lower()):
        h = int(hashlib.md5(word.encode()).hexdigest(), 16)
        vec[h % 64] += 1.0
    norm = sum(v * v for v in vec) ** 0.5
    return [v / norm for v in vec] if norm else vec

def text_of(content):
    if isinstance(content, str):
        return content
    if not isinstance(content, list):
        return ""
    out = []
    for part in content:
        if isinstance(part, str):
            out.append(part)
        elif isinstance(part, dict):
            out.append(part.get("text") or part.get("content") or "")
    return "".join(out)

def turns_of(req):
    if "messages" in req:
        return [(m.get("role"), text_of(m.get("content"))) for m in req["messages"]]
    if "contents" in req:
        return [("user" if c.get("role") == "user" else "assistant",
                 "".join(p.get("text", "") for p in c.get("parts", [])))
                for c in req["contents"]]
    if "input" in req:
        inp = req["input"]
        if isinstance(inp, str):
            return [("user", inp)]
        out = []
        for item in inp:
            t = item.get("type")
            role = item.get("role")
            if t == "user_input":
                out.append(("user", text_of(item.get("content"))))
            elif t == "model_output":
                out.append(("assistant", text_of(item.get("content"))))
            elif role == "assistant":
                out.append(("assistant", text_of(item.get("content"))))
            else:
                out.append(("user", text_of(item.get("content"))))
        return out
    return []

def system_of(req):
    parts = []
    if isinstance(req.get("system"), str):
        parts.append(req["system"])
    if isinstance(req.get("instructions"), str):
        parts.append(req["instructions"])
    if isinstance(req.get("system_instruction"), str):
        parts.append(req["system_instruction"])
    si = req.get("systemInstruction")
    if isinstance(si, dict):
        parts += [p.get("text", "") for p in si.get("parts", [])]
    for role, content in turns_of(req):
        if role == "system":
            parts.append(content)
    return " ".join(parts)

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, fmt, *a): sys.stderr.write("mock: " + fmt % a + "\n")

    def send_json(self, obj):
        body = json.dumps(obj).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body))); self.end_headers()
        self.wfile.write(body)

    def start_stream(self, content_type):
        self.send_response(200); self.send_header("Content-Type", content_type)
        self.send_header("Cache-Control", "no-cache"); self.send_header("Connection", "close"); self.end_headers()

    def do_GET(self):
        self.send_json({"data": [{"id": "mock-1"}]})

    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}"
        req = json.loads(raw)
        system = system_of(req)
        turns = turns_of(req)
        last = next((c for r, c in reversed(turns) if r == "user"), "")
        path = self.path.split("?")[0].rstrip("/")
        memory = "FACTS" in raw.decode("utf-8", "ignore")
        want_think = "think" in last.lower()
        want_error = "error" in last.lower()

        out = None
        if DUMP:
            target = DUMP
            if req.get("stream") is False or ":generateContent" in path:
                target += ".memory" if memory else ".summary"
            open(target, "wb").write(raw)

        if path.endswith("/embeddings"):
            texts = req.get("input")
            if isinstance(texts, str):
                texts = [texts]
            self.send_json({"data": [
                {"index": i, "embedding": embed(t)} for i, t in enumerate(texts or [])
            ]})
            return

        if path.endswith("/api/chat"):
            out = "ollama"
        elif path.endswith("/v1/messages") or path.endswith("/messages"):
            out = "anthropic"
        elif path.endswith("/v1/responses") or path.endswith("/responses"):
            out = "responses"
        elif ":streamGenerateContent" in path or ":generateContent" in path:
            out = "gemini"
        elif path.endswith("/interactions"):
            out = "interactions"
        else:
            out = "openai"

        is_gemini_complete = out == "gemini" and ":streamGenerateContent" not in path
        streaming = out == "gemini" and ":streamGenerateContent" in path or req.get("stream") is not False
        if is_gemini_complete:
            streaming = False
        if out == "openai" and req.get("stream") is False:
            streaming = False
        if out in ("anthropic", "responses", "interactions", "ollama") and req.get("stream") is False:
            streaming = False

        if not streaming:
            content = MEMORY_REPLY if memory else SUMMARY_REPLY
            reasoning = REASONING if want_think else ""
            sys.stderr.write(f"mock: {out} complete model={req.get('model')!r} memory={memory}\n")
            if out == "anthropic":
                blocks = ([{"type": "thinking", "thinking": reasoning}] if reasoning else []) + [{"type": "text", "text": content}]
                self.send_json({"content": blocks})
            elif out == "gemini":
                parts = ([{"thought": True, "text": reasoning}] if reasoning else []) + [{"text": content}]
                self.send_json({"candidates": [{"content": {"parts": parts}}]})
            elif out == "interactions":
                steps = ([{"type": "thought", "summary": reasoning}] if reasoning else []) + [
                    {"type": "model_output", "content": [{"type": "text", "text": content}]}
                ]
                self.send_json({"steps": steps})
            elif out == "responses":
                output = ([{"type": "reasoning", "summary": [{"type": "summary_text", "text": reasoning}]}]
                          if reasoning else []) + [
                    {"type": "message", "content": [{"type": "output_text", "text": content}]}
                ]
                self.send_json({"output": output})
            elif out == "ollama":
                msg = {"role": "assistant", "content": content}
                if reasoning: msg["thinking"] = reasoning
                self.send_json({"message": msg, "done": True})
            else:
                msg = {"content": content}
                if reasoning: msg["reasoning_content"] = reasoning
                self.send_json({"choices": [{"message": msg}]})
            return

        sys.stderr.write(f"mock: {out} stream model={req.get('model')!r} turns={len(turns)} last={last!r}\n")
        try:
            if out == "ollama":
                self.start_stream("application/x-ndjson")
                def send(obj):
                    self.wfile.write(json.dumps(obj).encode() + b"\n"); self.wfile.flush()
                if want_think:
                    for w in REASONING.split(" "):
                        send({"message": {"role": "assistant", "thinking": w + " "}, "done": False}); time.sleep(0.02)
                if want_error:
                    send({"error": "mock overloaded"}); return
                for w in TEXT.split(" "):
                    send({"message": {"role": "assistant", "content": w + " "}, "done": False}); time.sleep(0.02)
                send({"message": {"role": "assistant", "content": ""}, "done": True})
                return

            self.start_stream("text/event-stream")
            def ev(obj, event=None):
                if event:
                    self.wfile.write(b"event: " + event.encode() + b"\n")
                self.wfile.write(b"data: " + json.dumps(obj).encode() + b"\n\n"); self.wfile.flush()
            if want_think:
                for w in REASONING.split(" "):
                    if out == "anthropic":
                        ev({"type": "content_block_delta", "index": 0, "delta": {"type": "thinking_delta", "thinking": w + " "}})
                    elif out == "gemini":
                        ev({"candidates": [{"content": {"parts": [{"thought": True, "text": w + " "}]}}]})
                    elif out == "interactions":
                        ev({"event_type": "step.delta", "delta": {"type": "thought_summary", "text": w + " "}})
                    elif out == "responses":
                        ev({"type": "response.reasoning_summary_text.delta", "delta": w + " "})
                    else:
                        ev({"choices": [{"delta": {"reasoning_content": w + " "}}]})
                    time.sleep(0.02)
            if want_error:
                if out == "anthropic":
                    ev({"type": "error", "error": {"type": "overloaded_error", "message": "mock overloaded"}})
                elif out == "gemini":
                    ev({"error": {"code": 503, "message": "mock overloaded"}})
                elif out == "interactions":
                    ev({"event_type": "interaction.error", "error": {"message": "mock overloaded"}})
                elif out == "responses":
                    ev({"type": "response.failed", "response": {"error": {"message": "mock overloaded"}}})
                else:
                    ev({"error": {"message": "mock overloaded"}})
                return
            for w in TEXT.split(" "):
                token = w + " "
                if out == "anthropic":
                    ev({"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": token}})
                elif out == "gemini":
                    ev({"candidates": [{"content": {"parts": [{"text": token}]}}]})
                elif out == "interactions":
                    ev({"event_type": "step.delta", "delta": {"type": "text", "text": token}})
                elif out == "responses":
                    ev({"type": "response.output_text.delta", "delta": token})
                else:
                    ev({"choices": [{"delta": {"content": token}}]})
                time.sleep(0.02)
            if out == "anthropic":
                ev({"type": "message_stop"})
            elif out == "interactions":
                ev({"event_type": "interaction.completed"})
            elif out == "responses":
                ev({"type": "response.completed"})
            elif out == "openai":
                self.wfile.write(b"data: [DONE]\n\n"); self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            sys.stderr.write("mock: client disconnected (stop works)\n")
        self.close_connection = True

ThreadingHTTPServer(("0.0.0.0", 8000), H).serve_forever()
