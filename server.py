"""Private note library for the Android companion."""
import argparse
import hashlib
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import time
from urllib.parse import unquote
import zipfile

MAX_UPLOAD = 64 * 1024 * 1024
HEX = r"[0-9a-f]{64}"


def import_note(root, renderer, stream, size, name):
    note_id = hashlib.sha256(name.encode()).hexdigest()
    with tempfile.TemporaryDirectory(dir=root) as directory:
        stage = Path(directory)
        original = stage / "note.sdocx"
        digest = hashlib.sha256()
        with original.open("wb") as out:
            remaining = size
            while remaining:
                chunk = stream.read(min(remaining, 1024 * 1024))
                if not chunk:
                    raise ValueError("Incomplete upload")
                out.write(chunk)
                digest.update(chunk)
                remaining -= len(chunk)
        version = digest.hexdigest()
        destination = root / version
        if not destination.is_dir():
            with zipfile.ZipFile(original) as archive:
                members = archive.infolist()
                if (len(members) > 4096 or sum(x.file_size for x in members) > 256 * 1024 * 1024
                        or not any(x.filename.endswith(".page") for x in members)):
                    raise ValueError("Unsupported Samsung Notes archive")
            preview = stage / "note.pdf"
            with (stage / "renderer.log").open("wb") as log:
                subprocess.run([str(renderer), str(original), "-o", str(preview)],
                               stdout=log, stderr=log, timeout=120, check=True)
            if not preview.is_file() or not preview.stat().st_size:
                raise ValueError("Renderer produced no preview")
            (stage / "renderer.log").unlink()
            try:
                stage.rename(destination)
            except OSError:
                if not destination.is_dir():
                    raise
        metadata = {"id": note_id, "version": version, "name": name, "updated": int(time.time())}
        with tempfile.NamedTemporaryFile(mode="w", dir=root, delete=False) as temp:
            json.dump(metadata, temp)
        os.replace(temp.name, root / (note_id + ".json"))
        return metadata


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        self.request.settimeout(30)
        super().setup()

    def authorized(self, write=False):
        authorization = self.headers.get("Authorization", "").encode()
        if hmac.compare_digest(authorization, self.server.writer):
            return True
        if hmac.compare_digest(authorization, self.server.reader):
            if not write:
                return True
            self.reply(403, {"error": "This device is read-only. Use the import code on your tablet."})
            return False
        self.reply(401, {"error": "Check your access code"})
        return False

    def reply(self, status, value):
        data = json.dumps(value).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if not self.authorized():
            return
        root = self.server.library
        if self.path == "/notes":
            notes = [json.loads(path.read_text()) for path in root.glob("*.json")]
            notes.sort(key=lambda item: (item["updated"], item["name"]), reverse=True)
            self.reply(200, notes)
            return
        match = re.fullmatch(r"/notes/(" + HEX + r")/(preview|original)", self.path)
        if not match:
            self.reply(404, {"error": "Note not found"})
            return
        version, kind = match.groups()
        path = root / version / ("note.pdf" if kind == "preview" else "note.sdocx")
        if not path.is_file():
            self.reply(404, {"error": "Note not found"})
            return
        with path.open("rb") as data:
            self.send_response(200)
            self.send_header("Content-Type", "application/pdf" if kind == "preview" else "application/octet-stream")
            self.send_header("Content-Length", str(path.stat().st_size))
            self.end_headers()
            shutil.copyfileobj(data, self.wfile)

    def do_POST(self):
        if not self.authorized(write=True):
            return
        if self.path != "/notes":
            self.reply(404, {"error": "Unknown path"})
            return
        name = unquote(self.headers.get("X-Note-Name", ""))
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= MAX_UPLOAD:
                raise ValueError("The file must be under 64 MB")
            if not name.lower().endswith(".sdocx") or len(name) > 250 or any(ord(c) < 32 for c in name):
                raise ValueError("Share the note as a Samsung Notes (.sdocx) file")
            metadata = import_note(self.server.library, self.server.renderer, self.rfile, size, name)
        except (ValueError, zipfile.BadZipFile) as exc:
            self.reply(422, {"error": str(exc)})
            return
        except (OSError, subprocess.SubprocessError):
            self.reply(422, {"error": "The server couldn't render this note"})
            return
        self.reply(201, metadata)


def access_code(path):
    try:
        descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "w") as token_file:
            token_file.write(secrets.token_urlsafe(24))
    except FileExistsError:
        pass
    return path.read_text().strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--data", type=Path, default=Path(__file__).parent / "library")
    parser.add_argument("--renderer", type=Path, default=Path(__file__).resolve().parents[1] /
                        "sdocx-sdocx-wasm-v1.2.0/target/debug/sdocx-cli")
    args = parser.parse_args()
    renderer = args.renderer.resolve()
    if not os.access(renderer, os.X_OK):
        parser.error(f"Renderer is not executable: {renderer}")
    args.data.mkdir(mode=0o700, parents=True, exist_ok=True)
    writer = access_code(args.data / "access-code")
    reader = access_code(args.data / "read-code")
    if not writer or not reader or writer == reader:
        parser.error("Import and read-only codes must be distinct and nonempty")
    with ThreadingHTTPServer((args.bind, args.port), Handler) as server:
        server.writer = ("Bearer " + writer).encode()
        server.reader = ("Bearer " + reader).encode()
        server.library = args.data.resolve()
        server.renderer = renderer
        print(f"Listening on {args.bind}:{args.port}\nImport code: {writer}\nRead-only code: {reader}", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
