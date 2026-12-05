import base64
import errno
import fcntl
import hmac
import json
import os
import platform
import re
import sys
import tempfile
import struct
import subprocess
import termios
import time
from threading import Lock
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

TOKEN = sys.argv[1]
ROOT = Path.home() / ".dimenlink" / "workspaces"
MAX_TEXT = 12000
FILE_EXTENSIONS = {".txt", ".md", ".csv", ".json", ".log"}
IDENTIFIER = re.compile(r"[A-Za-z0-9_-]{1,100}")
TERMINALS = {}
TERMINAL_LOCK = Lock()


def terminal_size(fd, params):
    rows = max(2, min(400, int(params["rows"])))
    cols = max(2, min(400, int(params["cols"])))
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", rows, cols, 0, 0))


def terminal_close(session):
    fd, process, _ = session
    os.close(fd)
    if process.poll() is None:
        process.terminate()


def terminal(params):
    key = params["session"]
    if not IDENTIFIER.fullmatch(key):
        raise ValueError("Invalid terminal session")
    action = params["action"]
    now = time.monotonic()
    with TERMINAL_LOCK:
        for expired in [key for key, session in TERMINALS.items() if now - session[2] > 600]:
            terminal_close(TERMINALS.pop(expired))
        if action == "open":
            if key in TERMINALS:
                terminal_close(TERMINALS.pop(key))
            fd, slave = os.openpty()
            try:
                terminal_size(slave, params)
                shell = os.environ.get("SHELL") or str(Path(os.environ["PREFIX"]) / "bin/bash")
                env = dict(os.environ, TERM="xterm-256color", COLORTERM="truecolor")
                # Acquire the slave as the controlling terminal before starting job control.
                launch = ("import fcntl,os,sys,termios; "
                          "fcntl.ioctl(0,termios.TIOCSCTTY,0); os.execv(sys.argv[1],[sys.argv[1],'-i'])")
                process = subprocess.Popen([sys.executable, "-c", launch, shell], cwd=Path.home(),
                                           env=env, stdin=slave, stdout=slave, stderr=slave,
                                           start_new_session=True)
            except Exception:
                os.close(fd)
                raise
            finally:
                os.close(slave)
            os.set_blocking(fd, False)
            TERMINALS[key] = (fd, process, now)
            return {}
        if action == "close":
            if key in TERMINALS:
                terminal_close(TERMINALS.pop(key))
            return {}
        if action != "exchange" or key not in TERMINALS:
            raise ValueError("Terminal session expired")
        fd, process, _ = TERMINALS[key]
        TERMINALS[key] = (fd, process, now)
        if "rows" in params:
            terminal_size(fd, params)
        data = base64.b64decode(params.get("input", ""), validate=True)
        written = 0
        output = b""
        eof = False
        try:
            if data:
                written = os.write(fd, data)
        except BlockingIOError:
            pass
        except OSError as error:
            if error.errno != errno.EIO:
                raise
        try:
            output = os.read(fd, 32768)
            eof = not output
        except BlockingIOError:
            pass
        except OSError as error:
            if error.errno != errno.EIO:
                raise
            eof = True
        if eof:
            terminal_close(TERMINALS.pop(key))
        return {"output": base64.b64encode(output).decode("ascii"), "written": written, "closed": eof}


def tool(name, description, properties=None, required=(), read_only=True):
    return {"name": name, "description": description,
            "inputSchema": {"type": "object", "properties": properties or {},
                            "required": list(required), "additionalProperties": False},
            "annotations": {"readOnlyHint": read_only, "destructiveHint": False}}


NAME = {"type": "string", "description": "当前角色工作区内的文件名，例如 笔记.md"}
TEXT = {"type": "string", "maxLength": MAX_TEXT}
TOOLS = [
    tool("linux_info", "读取本机 Linux 用户空间的系统与 Python 版本"),
    tool("text_stats", "统计输入文字的字符、行及空白分隔词数", {"text": TEXT}, ("text",)),
    tool("list_files", "列出当前角色工作区中的文字文件"),
    tool("read_text", "读取当前角色工作区中的文字文件", {"name": NAME}, ("name",)),
    tool("write_text", "在当前角色的工作区保存文字文件。传入 replace=true 可更新同名文件",
         {"name": NAME, "text": TEXT, "replace": {"type": "boolean"}}, ("name", "text"), read_only=False),
]


def workspace(params):
    scope = params.get("_meta", {}).get("dimenlink/workspace", {})
    owner = scope.get("id", "personal")
    task_id = scope.get("task_id", "")
    if owner != "personal" and not (isinstance(owner, str) and owner.startswith("character.")
                                    and IDENTIFIER.fullmatch(owner[len("character."):])):
        raise ValueError("工作区无效")
    if task_id and (not isinstance(task_id, str) or not IDENTIFIER.fullmatch(task_id)):
        raise ValueError("任务编号无效")
    root = ROOT.resolve()
    space = root / owner
    if space.resolve() != space:
        raise ValueError("工作区目录无效")
    return space, task_id


def directory(space, name):
    folder = space / name
    if folder.resolve() != folder:
        raise ValueError("工作区目录无效")
    return folder


def text_file(folder, name):
    if not isinstance(name, str) or not name or name.startswith(".") or len(name.encode()) > 180:
        raise ValueError("请输入有效文件名")
    if "/" in name or "\\" in name or any(ord(char) < 32 for char in name):
        raise ValueError("请使用当前工作区内的文件名")
    file = folder / name
    if file.suffix.lower() not in FILE_EXTENSIONS:
        raise ValueError("请选择 txt、md、csv、json 或 log 文件")
    if file.resolve() != file:
        raise ValueError("该文件不在工作区内")
    return file


def run_tool(space, name, arguments):
    if name == "linux_info":
        return {"kernel": platform.release(), "machine": platform.machine(), "python": platform.python_version()}
    if name == "text_stats":
        text = arguments.get("text")
        if not isinstance(text, str) or len(text) > MAX_TEXT:
            raise ValueError("文字过长或格式无效")
        return {"characters": len(text), "lines": len(text.splitlines()), "words": len(text.split())}
    if name not in {"list_files", "read_text", "write_text"}:
        raise ValueError("工具无效")
    folder = directory(space, "files")
    if name == "list_files":
        items = []
        if folder.exists():
            for file in sorted(folder.iterdir(), key=lambda item: item.name):
                if (file.suffix.lower() in FILE_EXTENSIONS and not file.name.startswith(".")
                        and file.is_file() and file.resolve() == file):
                    items.append({"name": file.name, "bytes": file.stat().st_size})
        return {"files": items}
    file = text_file(folder, arguments.get("name"))
    if name == "read_text":
        if not file.is_file():
            raise ValueError("这个角色的工作区没有该文件")
        with file.open(encoding="utf-8") as reader:
            text = reader.read(MAX_TEXT + 1)
        if len(text) > MAX_TEXT:
            raise ValueError("文件超过可读取的文字长度")
        return {"name": file.name, "text": text}
    text = arguments.get("text")
    replace = arguments.get("replace", False)
    if not isinstance(text, str) or len(text) > MAX_TEXT or not isinstance(replace, bool):
        raise ValueError("文字过长或参数无效")
    folder.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=folder, delete=False) as output:
        temp = Path(output.name)
        try:
            output.write(text)
            output.close()
            if replace:
                temp.replace(file)
            else:
                try:
                    os.link(temp, file)
                except FileExistsError as error:
                    raise ValueError("已有同名文件，请使用新名称或明确请求替换") from error
        finally:
            temp.unlink(missing_ok=True)
    return {"name": file.name, "bytes": file.stat().st_size, "saved": True}


def dispatch(method, params):
    if method == "initialize":
        return {"protocolVersion": "2025-06-18", "capabilities": {"tools": {}},
                "serverInfo": {"name": "DimenLink Linux", "version": "1.2"}}
    if method == "tools/list":
        return {"tools": TOOLS}
    if method != "tools/call":
        raise ValueError("不支持该方法")
    space, task_id = workspace(params)
    arguments = params.get("arguments", {})
    name = params.get("name")
    outcome = "failed"
    try:
        data = run_tool(space, name, arguments)
        outcome = "completed"
        return {"content": [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}],
                "structuredContent": data, "isError": False}
    finally:
        if task_id:
            logs = directory(space, "runs")
            logs.mkdir(parents=True, exist_ok=True)
            path = logs / (task_id + ".jsonl")
            if path.resolve() != path:
                raise ValueError("工作区记录无效")
            event = {"time": datetime.now(timezone.utc).isoformat(), "tool": name, "status": outcome}
            if isinstance(arguments.get("name"), str):
                event["file"] = arguments["name"]
            with path.open("a", encoding="utf-8") as stream:
                stream.write(json.dumps(event, ensure_ascii=False) + "\n")


class Handler(BaseHTTPRequestHandler):
    def log_request(self, code="-", size="-"):
        if self.path != "/terminal":
            super().log_request(code, size)

    def do_POST(self):
        if self.path not in ("/mcp", "/terminal"):
            self.send_error(404)
            return
        if not hmac.compare_digest(self.headers.get("Authorization", ""), "Bearer " + TOKEN):
            self.send_error(401)
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 131072:
                self.send_error(413)
                return
            request = json.loads(self.rfile.read(length))
            if self.path == "/terminal":
                try:
                    body = json.dumps(terminal(request)).encode()
                except (ValueError, KeyError, TypeError, OSError):
                    self.send_error(400)
                    return
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
            identifier = request.get("id")
            if identifier is None:
                self.send_response(202)
                self.end_headers()
                return
            response = {"jsonrpc": "2.0", "id": identifier}
            try:
                response["result"] = dispatch(request.get("method"), request.get("params", {}))
            except (ValueError, UnicodeError) as error:
                response["error"] = {"code": -32602, "message": str(error)}
            except (AttributeError, TypeError, OSError):
                response["error"] = {"code": -32602, "message": "工具或文件操作失败"}
            body = json.dumps(response, ensure_ascii=False).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (AttributeError, ValueError):
            self.send_error(400)


with ThreadingHTTPServer(("127.0.0.1", 17857), Handler) as server:
    print("次元通信 Linux 服务已启动。切换回 App 连接，按 Ctrl+C 停止。", flush=True)
    try:
        server.serve_forever()
    finally:
        with TERMINAL_LOCK:
            for session in TERMINALS.values():
                terminal_close(session)

