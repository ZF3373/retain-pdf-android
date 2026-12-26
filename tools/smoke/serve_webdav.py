"""冒烟测试用 WebDAV 服务:GET/HEAD/PUT/MKCOL/MOVE/DELETE/PROPFIND,支持 Range。

用法: python serve_webdav.py <根目录> [端口]
模拟器经 http://10.0.2.2:<端口>/ 访问;Rust sync-webdav 也指向同一地址。
"""
import os
import sys
import shutil
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = os.path.abspath(sys.argv[1])
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 8765


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (self.command, self.path))

    def resolve(self):
        path = urllib.parse.unquote(urllib.parse.urlsplit(self.path).path).lstrip("/")
        full = os.path.abspath(os.path.join(ROOT, path))
        if not full.startswith(ROOT):
            return None
        return full

    def reply(self, code, body=b"", headers=None, length=None):
        self.send_response(code)
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.send_header("Content-Length", str(len(body) if length is None else length))
        self.end_headers()
        if body and self.command != "HEAD":
            self.wfile.write(body)

    def do_GET(self):
        full = self.resolve()
        if full is None or not os.path.isfile(full):
            return self.reply(404)
        size = os.path.getsize(full)
        rng = self.headers.get("Range")
        if rng and rng.startswith("bytes="):
            start = int(rng[6:].split("-")[0] or 0)
            if start >= size:
                return self.reply(416, headers={"Content-Range": "bytes */%d" % size})
            with open(full, "rb") as handle:
                handle.seek(start)
                body = handle.read()
            return self.reply(206, body, {
                "Content-Range": "bytes %d-%d/%d" % (start, size - 1, size),
                "Accept-Ranges": "bytes",
            })
        with open(full, "rb") as handle:
            body = handle.read()
        self.reply(200, body, {"Accept-Ranges": "bytes"})

    def do_HEAD(self):
        full = self.resolve()
        if full is None or not os.path.isfile(full):
            return self.reply(404)
        self.reply(200, length=os.path.getsize(full))

    def do_PUT(self):
        full = self.resolve()
        if full is None:
            return self.reply(403)
        parent = os.path.dirname(full)
        if not os.path.isdir(parent):
            self.skip_body()
            return self.reply(409)
        length = int(self.headers.get("Content-Length", 0))
        with open(full, "wb") as handle:
            remaining = length
            while remaining > 0:
                chunk = self.rfile.read(min(remaining, 1 << 20))
                if not chunk:
                    break
                handle.write(chunk)
                remaining -= len(chunk)
        self.reply(201)

    def skip_body(self):
        remaining = int(self.headers.get("Content-Length", 0))
        while remaining > 0:
            chunk = self.rfile.read(min(remaining, 1 << 20))
            if not chunk:
                break
            remaining -= len(chunk)

    def do_MKCOL(self):
        full = self.resolve()
        if full is None:
            return self.reply(403)
        if os.path.exists(full):
            return self.reply(405)
        if not os.path.isdir(os.path.dirname(full)):
            return self.reply(409)
        os.mkdir(full)
        self.reply(201)

    def do_MOVE(self):
        full = self.resolve()
        dest_header = self.headers.get("Destination", "")
        dest_path = urllib.parse.unquote(urllib.parse.urlsplit(dest_header).path).lstrip("/")
        dest = os.path.abspath(os.path.join(ROOT, dest_path))
        if full is None or not dest.startswith(ROOT) or not os.path.exists(full):
            return self.reply(400)
        if not os.path.isdir(os.path.dirname(dest)):
            return self.reply(409)
        existed = os.path.exists(dest)
        if existed:
            if os.path.isdir(dest):
                shutil.rmtree(dest)
            else:
                os.remove(dest)
        shutil.move(full, dest)
        self.reply(204 if existed else 201)

    def do_DELETE(self):
        full = self.resolve()
        if full is None or not os.path.exists(full):
            return self.reply(404)
        if os.path.isdir(full):
            shutil.rmtree(full)
        else:
            os.remove(full)
        self.reply(204)

    def do_PROPFIND(self):
        self.skip_body()
        full = self.resolve()
        if full is None or not os.path.isdir(full):
            return self.reply(404)
        base = "/" + urllib.parse.unquote(urllib.parse.urlsplit(self.path).path).strip("/")
        base = base.rstrip("/")
        parts = ['<?xml version="1.0"?><D:multistatus xmlns:D="DAV:">']

        def entry(href, is_dir):
            kind = "<D:collection/>" if is_dir else ""
            parts.append(
                "<D:response><D:href>%s</D:href><D:propstat><D:prop>"
                "<D:resourcetype>%s</D:resourcetype></D:prop>"
                "<D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>" % (href, kind)
            )

        entry(base + "/", True)
        for name in sorted(os.listdir(full)):
            child = os.path.join(full, name)
            entry(base + "/" + urllib.parse.quote(name) + ("/" if os.path.isdir(child) else ""), os.path.isdir(child))
        parts.append("</D:multistatus>")
        body = "".join(parts).encode("utf-8")
        self.reply(207, body, {"Content-Type": "application/xml"})


if __name__ == "__main__":
    os.makedirs(ROOT, exist_ok=True)
    print("serving %s at :%d" % (ROOT, PORT), flush=True)
    ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
