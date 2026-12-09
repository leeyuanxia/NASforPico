#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
HomeNAS Spatial Cinema - Standalone Cross-Platform PC Server (Python 3 stdlib)
Zero external pip dependencies required (uses Pillow automatically if installed).
100% read-only LAN media server for PICO HomeNAS Spatial Cinema.
"""

from __future__ import annotations

import datetime
import hashlib
import hmac
import io
import json
import mimetypes
import os
import platform
import random
import re
import secrets
import shutil
import socket
import string
import sys
import time
import urllib.parse
from http import cookies
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

try:
    from PIL import Image, ImageOps
    HAS_PIL = True
except Exception:
    HAS_PIL = False

SERVER_VERSION = "1.0"
DEFAULT_PORT = 8080
BASE_DIR = Path(__file__).resolve().parent
CONFIG_FILE = BASE_DIR / "homenas_config.json"

VIDEO_EXTS = {
    "mp4", "mkv", "mov", "avi", "wmv", "flv", "webm", "m4v", "ts", "m2ts", "mts", "mpg", "mpeg", "3gp", "rmvb",
}
IMAGE_EXTS = {"jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "avif", "tif", "tiff"}
AUDIO_EXTS = {"mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "wma", "ape", "alac", "aiff"}
TEXT_EXTS = {
    "txt", "md", "markdown", "json", "xml", "yaml", "yml", "ini", "cfg", "conf", "log", "csv",
    "srt", "ass", "ssa", "vtt", "lrc", "nfo", "py", "kt", "java", "js", "ts", "html", "css", "sh", "bat",
}
PDF_EXTS = {"pdf"}

EXTRA_MIME = {
    ".mkv": "video/x-matroska",
    ".mp4": "video/mp4",
    ".m4v": "video/mp4",
    ".mov": "video/quicktime",
    ".webm": "video/webm",
    ".ts": "video/mp2t",
    ".m2ts": "video/mp2t",
    ".avi": "video/x-msvideo",
    ".flv": "video/x-flv",
    ".flac": "audio/flac",
    ".opus": "audio/opus",
    ".m4a": "audio/mp4",
    ".webp": "image/webp",
    ".srt": "application/x-subrip",
    ".ass": "text/x-ssa",
    ".ssa": "text/x-ssa",
    ".vtt": "text/vtt",
}


def load_or_create_config() -> dict:
    if CONFIG_FILE.is_file():
        try:
            data = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
            changed = False
            if not data.get("password"):
                data["password"] = "".join(secrets.choice(string.digits) for _ in range(6))
                changed = True
            if not data.get("secret"):
                data["secret"] = secrets.token_hex(32)
                changed = True
            if not isinstance(data.get("port"), int):
                data["port"] = DEFAULT_PORT
                changed = True
            if changed:
                CONFIG_FILE.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
            return data
        except Exception:
            pass
    data = {
        "port": DEFAULT_PORT,
        "password": "".join(secrets.choice(string.digits) for _ in range(6)),
        "secret": secrets.token_hex(32),
        "readonly": True,
    }
    try:
        CONFIG_FILE.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    except Exception:
        pass
    return data


CONFIG = load_or_create_config()
PASSWORD = str(CONFIG["password"])
SECRET = str(CONFIG["secret"]).encode("utf-8")
PORT = int(os.environ.get("HOMENAS_PORT") or CONFIG.get("port") or DEFAULT_PORT)


def format_bytes(n: int) -> str:
    if n < 1024:
        return f"{n} B"
    for unit in ("KB", "MB", "GB", "TB"):
        n_f = n / 1024.0
        if n_f < 1024.0 or unit == "TB":
            return f"{n_f:.1f} {unit}" if n_f < 100 else f"{n_f:.0f} {unit}"
        n = n_f  # type: ignore
    return f"{n} B"


def classify_kind(name: str, is_dir: bool) -> tuple[str, str]:
    if is_dir:
        return "dir", ""
    ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    if ext in VIDEO_EXTS:
        return "video", ext
    if ext in IMAGE_EXTS:
        return "image", ext
    if ext in AUDIO_EXTS:
        return "audio", ext
    if ext in TEXT_EXTS:
        return "text", ext
    if ext in PDF_EXTS:
        return "pdf", ext
    return "file", ext


def sign_token(kind: str, payload: str, ttl_sec: int) -> str:
    exp = int(time.time()) + ttl_sec
    msg = f"{kind}|{exp}|{payload}".encode("utf-8")
    sig = hmac.new(SECRET, msg, hashlib.sha256).hexdigest()[:32]
    return f"{exp}.{sig}"


def verify_token(kind: str, payload: str, token: str) -> bool:
    if not token or "." not in token:
        return False
    parts = token.split(".", 1)
    try:
        exp = int(parts[0])
    except ValueError:
        return False
    if exp < int(time.time()):
        return False
    expected = hmac.new(SECRET, f"{kind}|{exp}|{payload}".encode("utf-8"), hashlib.sha256).hexdigest()[:32]
    return hmac.compare_digest(parts[1], expected)


def list_drives_and_quick() -> tuple[list[dict], list[dict]]:
    drives: list[dict] = []
    system = platform.system()
    if system == "Windows":
        import ctypes
        bitmask = ctypes.windll.kernel32.GetLogicalDrives()
        for idx in range(26):
            if not (bitmask & (1 << idx)):
                continue
            letter = chr(ord("A") + idx)
            root = f"{letter}:\\"
            if not os.path.exists(root):
                continue
            try:
                usage = shutil.disk_usage(root)
                total, free = int(usage.total), int(usage.free)
            except Exception:
                total, free = 0, 0
            label = ""
            try:
                buf = ctypes.create_unicode_buffer(261)
                if ctypes.windll.kernel32.GetVolumeInformationW(root, buf, 261, None, None, None, None, 0):
                    label = buf.value.strip()
            except Exception:
                pass
            drives.append({
                "name": f"{letter}:",
                "label": label or f"本地磁盘 ({letter}:)",
                "path": root,
                "total": total,
                "free": free,
            })
    else:
        for mount, lbl in [("/", "系统根目录"), (str(Path.home()), "用户主目录")]:
            if os.path.isdir(mount):
                try:
                    u = shutil.disk_usage(mount)
                    total, free = int(u.total), int(u.free)
                except Exception:
                    total, free = 0, 0
                drives.append({"name": os.path.basename(mount) or "/", "label": lbl, "path": mount, "total": total, "free": free})
        for extra_root in ("/Volumes", "/media", "/mnt"):
            if os.path.isdir(extra_root):
                try:
                    for item in sorted(os.listdir(extra_root)):
                        full = os.path.join(extra_root, item)
                        if os.path.isdir(full) and not os.path.islink(full):
                            try:
                                u = shutil.disk_usage(full)
                                total, free = int(u.total), int(u.free)
                            except Exception:
                                total, free = 0, 0
                            drives.append({"name": item, "label": item, "path": full, "total": total, "free": free})
                except Exception:
                    pass

    home = Path.home()
    quick_candidates = [
        ("视频", home / "Videos"),
        ("影片", home / "Movies"),
        ("下载", home / "Downloads"),
        ("图片", home / "Pictures"),
        ("音乐", home / "Music"),
        ("桌面", home / "Desktop"),
        ("文档", home / "Documents"),
    ]
    quick: list[dict] = []
    seen_q = set()
    for label, p in quick_candidates:
        if p.is_dir():
            sp = str(p.resolve())
            if sp.lower() not in seen_q:
                seen_q.add(sp.lower())
                quick.append({"name": label, "path": sp})
    return drives, quick


def build_crumbs(target: Path) -> tuple[list[dict], str]:
    resolved = target.resolve()
    parts = resolved.parts
    crumbs: list[dict] = []
    acc: Path | None = None
    for part in parts:
        acc = Path(part) if acc is None else (acc / part)
        name = part.rstrip("\\/") or part
        crumbs.append({"name": name, "path": str(acc)})
    parent = ""
    if resolved.parent != resolved:
        parent = str(resolved.parent)
    return crumbs, parent


def is_hidden_entry(entry: os.DirEntry) -> bool:
    if entry.name.startswith("."):
        return True
    if platform.system() == "Windows":
        try:
            st = entry.stat(follow_symlinks=False)
            attrs = getattr(st, "st_file_attributes", 0)
            if attrs & 0x2 or attrs & 0x4:  # FILE_ATTRIBUTE_HIDDEN | SYSTEM
                return True
        except Exception:
            pass
    return False


def get_lan_ips() -> list[str]:
    ips: list[str] = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("192.168.1.1", 80))
        primary = s.getsockname()[0]
        s.close()
        if primary and not primary.startswith("127."):
            ips.append(primary)
    except Exception:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip.startswith(("192.168.", "10.", "172.")) and ip not in ips:
                ips.append(ip)
    except Exception:
        pass
    return ips or ["127.0.0.1"]


def guess_mime(path: Path) -> str:
    ext = path.suffix.lower()
    if ext in EXTRA_MIME:
        return EXTRA_MIME[ext]
    mt, _ = mimetypes.guess_type(str(path))
    return mt or "application/octet-stream"


class HomeNasHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt: str, *args) -> None:
        ts = datetime.datetime.now().strftime("%H:%M:%S")
        sys.stdout.write(f"[{ts}] {self.client_address[0]} {fmt % args}\n")
        sys.stdout.flush()

    def _send_json(self, code: int, obj: dict, extra_headers: dict[str, str] | None = None) -> None:
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def _is_authed(self) -> bool:
        raw = self.headers.get("Cookie", "")
        if not raw:
            return False
        c = cookies.SimpleCookie()
        try:
            c.load(raw)
        except Exception:
            return False
        morsel = c.get("nas_session")
        if not morsel:
            return False
        return verify_token("session", "homenas", morsel.value)

    def _require_auth(self) -> bool:
        if self._is_authed():
            return True
        self._send_json(401, {"error": "未登录或会话已过期，请重新输入访问密码"})
        return False

    def do_HEAD(self) -> None:
        self._handle_get(head_only=True)

    def do_GET(self) -> None:
        self._handle_get(head_only=False)

    def do_POST(self) -> None:
        parsed = urllib.parse.urlsplit(self.path)
        route = parsed.path
        if route == "/api/login":
            length = int(self.headers.get("Content-Length") or "0")
            if length > 65536:
                self._send_json(413, {"error": "请求过大"})
                return
            raw = self.rfile.read(length) if length > 0 else b"{}"
            try:
                body = json.loads(raw.decode("utf-8"))
            except Exception:
                self._send_json(400, {"error": "JSON 格式错误"})
                return
            pwd = str(body.get("password", "")).strip()
            if not hmac.compare_digest(pwd, PASSWORD):
                self._send_json(401, {"error": "访问密码错误，请核对电脑端窗口显示的 6 位密码"})
                return
            token = sign_token("session", "homenas", 30 * 86400)
            cookie_val = f"nas_session={token}; Path=/; Max-Age={30 * 86400}; HttpOnly; SameSite=Lax"
            self._send_json(200, {"ok": True, "readonly": True}, {"Set-Cookie": cookie_val})
            return

        if route == "/api/logout":
            self._send_json(200, {"ok": True}, {"Set-Cookie": "nas_session=; Path=/; Max-Age=0; HttpOnly"})
            return

        self._send_json(404, {"error": "未知接口"})

    def _handle_get(self, head_only: bool) -> None:
        parsed = urllib.parse.urlsplit(self.path)
        route = parsed.path
        qs = urllib.parse.parse_qs(parsed.query, keep_blank_values=True)

        if route == "/":
            ips = get_lan_ips()
            urls_html = "".join(f"<li><code>http://{ip}:{PORT}</code></li>" for ip in ips)
            html = (
                "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
                "<title>HomeNAS 空间影院 · 电脑端服务</title>"
                "<style>body{font-family:'Microsoft YaHei',system-ui,sans-serif;background:#0d1320;color:#eef2ff;"
                "display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0}"
                ".card{background:#151e30;border:1px solid #2b3a58;border-radius:18px;padding:28px 34px;max-width:520px}"
                "h1{margin:0 0 8px;font-size:22px}code{background:#0b101b;padding:3px 8px;border-radius:6px;color:#7cc4ff}"
                ".ok{color:#5be49b;font-weight:600}</style></head><body><div class='card'>"
                "<h1>HomeNAS 空间影院 · 电脑端服务</h1>"
                "<p class='ok'>● 服务运行正常（只读局域网共享 · 支持 4K HTTP Range 流式播放）</p>"
                f"<p>主机名：<code>{socket.gethostname()}</code> · 监听端口：<code>{PORT}</code></p>"
                f"<p>请在 PICO 头显中输入以下任意局域网地址：</p><ul>{urls_html}</ul>"
                "<p style='color:#9fb0cf;font-size:13px'>访问密码请查看电脑端黑色启动窗口，或编辑同目录 <code>homenas_config.json</code>。</p>"
                "</div></body></html>"
            ).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(html)))
            self.end_headers()
            if not head_only:
                self.wfile.write(html)
            return

        if route == "/api/ping":
            self._send_json(200, {"ok": True, "version": SERVER_VERSION, "host": socket.gethostname()})
            return

        if route == "/api/me":
            self._send_json(200, {"authed": self._is_authed(), "readonly": True})
            return

        if route == "/api/roots":
            if not self._require_auth():
                return
            drives, quick = list_drives_and_quick()
            self._send_json(200, {
                "drives": drives,
                "quick": quick,
                "host": socket.gethostname(),
                "readonly": True,
            })
            return

        if route == "/api/list":
            if not self._require_auth():
                return
            req_path = (qs.get("path") or [""])[0]
            sort_by = (qs.get("sort") or ["name"])[0]
            desc = (qs.get("desc") or ["0"])[0] == "1"
            show_hidden = (qs.get("hidden") or ["0"])[0] == "1"
            if not req_path:
                drives, _ = list_drives_and_quick()
                req_path = drives[0]["path"] if drives else str(Path.home())
            target = Path(req_path)
            if not target.is_dir():
                self._send_json(404, {"error": f"目录不存在：{req_path}"})
                return
            entries = []
            total_size = 0
            try:
                with os.scandir(target) as it:
                    for de in it:
                        if not show_hidden and is_hidden_entry(de):
                            continue
                        try:
                            is_dir = de.is_dir(follow_symlinks=True)
                            st = de.stat(follow_symlinks=True)
                            sz = 0 if is_dir else int(st.st_size)
                            mtime = int(st.st_mtime)
                        except Exception:
                            continue
                        kind, ext = classify_kind(de.name, is_dir)
                        total_size += sz
                        entries.append({
                            "name": de.name,
                            "path": de.path,
                            "dir": is_dir,
                            "size": sz,
                            "sizeText": "" if is_dir else format_bytes(sz),
                            "mtime": mtime,
                            "kind": kind,
                            "ext": ext,
                            "rel": "",
                        })
            except PermissionError:
                self._send_json(403, {"error": "没有权限访问该目录"})
                return
            except Exception as e:
                self._send_json(500, {"error": f"读取目录失败：{e}"})
                return

            def sort_key(item: dict):
                if sort_by == "size":
                    val = item["size"]
                elif sort_by == "mtime":
                    val = item["mtime"]
                else:
                    val = item["name"].lower()
                return val

            dirs = sorted([e for e in entries if e["dir"]], key=sort_key, reverse=desc)
            files = sorted([e for e in entries if not e["dir"]], key=sort_key, reverse=desc)
            ordered = dirs + files
            crumbs, parent = build_crumbs(target)
            self._send_json(200, {
                "path": str(target.resolve()),
                "parent": parent,
                "crumbs": crumbs,
                "entries": ordered,
                "count": len(ordered),
                "totalSize": total_size,
                "totalSizeText": format_bytes(total_size),
                "readonly": True,
            })
            return

        if route == "/api/search":
            if not self._require_auth():
                return
            req_path = (qs.get("path") or [""])[0]
            q = (qs.get("q") or [""])[0].strip().lower()
            if not req_path or not q:
                self._send_json(200, {"results": [], "count": 0, "truncated": False})
                return
            root = Path(req_path)
            if not root.is_dir():
                self._send_json(404, {"error": "搜索目录不存在"})
                return
            results = []
            truncated = False
            deadline = time.monotonic() + 8.0
            root_str = str(root.resolve())
            for cur_dir, subdirs, filenames in os.walk(root_str):
                if time.monotonic() > deadline or len(results) >= 300:
                    truncated = True
                    break
                subdirs[:] = [d for d in subdirs if not d.startswith(".") and d not in ("$RECYCLE.BIN", "System Volume Information")]
                for name in list(subdirs) + list(filenames):
                    if q not in name.lower():
                        continue
                    full = os.path.join(cur_dir, name)
                    is_dir = os.path.isdir(full)
                    try:
                        st = os.stat(full)
                        sz = 0 if is_dir else int(st.st_size)
                        mtime = int(st.st_mtime)
                    except Exception:
                        continue
                    kind, ext = classify_kind(name, is_dir)
                    rel = os.path.relpath(cur_dir, root_str)
                    if rel == ".":
                        rel = ""
                    results.append({
                        "name": name,
                        "path": full,
                        "dir": is_dir,
                        "size": sz,
                        "sizeText": "" if is_dir else format_bytes(sz),
                        "mtime": mtime,
                        "kind": kind,
                        "ext": ext,
                        "rel": rel,
                    })
                    if len(results) >= 300:
                        truncated = True
                        break
            self._send_json(200, {"results": results, "count": len(results), "truncated": truncated})
            return

        if route == "/api/text":
            if not self._require_auth():
                return
            req_path = (qs.get("path") or [""])[0]
            p = Path(req_path)
            if not p.is_file():
                self._send_json(404, {"error": "文件不存在"})
                return
            max_bytes = 512 * 1024
            try:
                sz = p.stat().st_size
                with p.open("rb") as f:
                    raw = f.read(max_bytes)
                text = None
                for enc in ("utf-8-sig", "utf-8", "gb18030", "latin-1"):
                    try:
                        text = raw.decode(enc)
                        break
                    except Exception:
                        continue
                self._send_json(200, {"text": text or "", "truncated": sz > max_bytes})
            except Exception as e:
                self._send_json(500, {"error": f"读取文本失败：{e}"})
            return

        if route == "/api/share":
            if not self._require_auth():
                return
            req_path = (qs.get("path") or [""])[0]
            if not req_path or not Path(req_path).is_file():
                self._send_json(404, {"error": "文件不存在"})
                return
            sig = sign_token("share", req_path, 24 * 3600)
            self._send_json(200, {"sig": sig})
            return

        if route == "/api/thumb":
            if not self._require_auth():
                return
            req_path = (qs.get("path") or [""])[0]
            width = max(64, min(1024, int((qs.get("w") or ["320"])[0] or "320")))
            p = Path(req_path)
            if not p.is_file():
                self._send_json(404, {"error": "文件不存在"})
                return
            ext = p.suffix.lower().lstrip(".")
            if ext not in IMAGE_EXTS:
                self.send_response(204)
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            if HAS_PIL:
                try:
                    with Image.open(p) as im:
                        im = ImageOps.exif_transpose(im)
                        im.thumbnail((width, width), Image.Resampling.LANCZOS)
                        if im.mode not in ("RGB", "L"):
                            im = im.convert("RGB")
                        buf = io.BytesIO()
                        im.save(buf, format="JPEG", quality=82)
                        data = buf.getvalue()
                    self.send_response(200)
                    self.send_header("Content-Type", "image/jpeg")
                    self.send_header("Content-Length", str(len(data)))
                    self.send_header("Cache-Control", "private, max-age=3600")
                    self.end_headers()
                    if not head_only:
                        self.wfile.write(data)
                    return
                except Exception:
                    pass
            # Stdlib fallback: serve modest-sized JPEGs/PNGs directly
            try:
                sz = p.stat().st_size
                if sz <= 8 * 1024 * 1024:
                    data = p.read_bytes()
                    self.send_response(200)
                    self.send_header("Content-Type", guess_mime(p))
                    self.send_header("Content-Length", str(len(data)))
                    self.end_headers()
                    if not head_only:
                        self.wfile.write(data)
                    return
            except Exception:
                pass
            self.send_response(204)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return

        if route == "/api/raw":
            req_path = (qs.get("path") or [""])[0]
            sig = (qs.get("sig") or [""])[0]
            dl = (qs.get("dl") or ["0"])[0] == "1"
            if not self._is_authed() and not verify_token("share", req_path, sig):
                self._send_json(401, {"error": "未授权访问"})
                return
            p = Path(req_path)
            if not p.is_file():
                self._send_json(404, {"error": "文件不存在"})
                return
            file_size = p.stat().st_size
            mime = guess_mime(p)
            range_hdr = self.headers.get("Range")
            start, end = 0, max(0, file_size - 1)
            status = 200
            if range_hdr and file_size > 0:
                m = re.match(r"bytes=(\d*)-(\d*)", range_hdr.strip())
                if m:
                    s_str, e_str = m.group(1), m.group(2)
                    if s_str and e_str:
                        start, end = int(s_str), min(int(e_str), file_size - 1)
                    elif s_str:
                        start, end = int(s_str), file_size - 1
                    elif e_str:
                        suffix = int(e_str)
                        start, end = max(0, file_size - suffix), file_size - 1
                    if start > end or start >= file_size:
                        self.send_response(416)
                        self.send_header("Content-Range", f"bytes */{file_size}")
                        self.send_header("Content-Length", "0")
                        self.end_headers()
                        return
                    status = 206

            length = 0 if file_size == 0 else (end - start + 1)
            self.send_response(status)
            self.send_header("Content-Type", mime)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(length))
            if status == 206:
                self.send_header("Content-Range", f"bytes {start}-{end}/{file_size}")
            if dl:
                quoted = urllib.parse.quote(p.name)
                self.send_header("Content-Disposition", f"attachment; filename*=UTF-8''{quoted}")
            self.end_headers()
            if head_only or length == 0:
                return
            try:
                with p.open("rb") as f:
                    f.seek(start)
                    remaining = length
                    while remaining > 0:
                        chunk = f.read(min(131072, remaining))
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        remaining -= len(chunk)
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                pass
            return

        self._send_json(404, {"error": "未知接口"})


def main() -> None:
    ips = get_lan_ips()
    print("=" * 62)
    print("  HomeNAS 空间影院 · 电脑端局域网服务端 (Python 引擎)")
    print("=" * 62)
    print(f"  主机名称 : {socket.gethostname()}")
    print(f"  监听端口 : {PORT}  (只读共享 · 支持 4K HTTP Range 流式播放)")
    print(f"  访问密码 : {PASSWORD}")
    print("  请在 PICO 头显【HomeNAS 空间影院】中输入以下局域网地址：")
    for ip in ips:
        print(f"    -> http://{ip}:{PORT}")
    print("-" * 62)
    print(f"  配置文件 : {CONFIG_FILE}")
    print("  提示：保持本窗口打开即可观影，按 Ctrl+C 可随时停止服务。")
    print("=" * 62)
    sys.stdout.flush()

    server = ThreadingHTTPServer(("0.0.0.0", PORT), HomeNasHandler)
    server.daemon_threads = True
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n服务已安全停止。")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
