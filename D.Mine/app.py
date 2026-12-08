from __future__ import annotations

import io
import ipaddress
import socket
import urllib.error
import urllib.parse
import urllib.request
import json
import os
import re
import secrets
import shutil
import smtplib
import sqlite3
import subprocess
import sys
import threading
import time
import zipfile
from collections import deque
from datetime import datetime
from email.message import EmailMessage
from functools import wraps
from pathlib import Path
from typing import Any
from uuid import uuid4

import psutil
from cryptography.fernet import Fernet, InvalidToken
from flask import (Flask, abort, flash, jsonify, redirect, render_template,
                   request, send_file, session, url_for)
from werkzeug.security import check_password_hash, generate_password_hash
from werkzeug.utils import secure_filename

APP_DIR = Path(__file__).resolve().parent
INSTANCE_DIR = APP_DIR / "instance"
INSTANCE_DIR.mkdir(exist_ok=True)
DB_PATH = INSTANCE_DIR / "dmine.sqlite3"
KEY_PATH = INSTANCE_DIR / "mail.key"

if os.name == "nt":
    DEFAULT_SERVERS_ROOT = Path(r"C:\MinecraftHosting\Servers")
    DEFAULT_BACKUPS_ROOT = Path(r"C:\MinecraftHosting\Backups")
    DEFAULT_JAVA = r"C:\Program Files\Amazon Corretto\jdk21.0.13_1\bin\java.exe"
else:
    DEFAULT_SERVERS_ROOT = APP_DIR / "runtime" / "Servers"
    DEFAULT_BACKUPS_ROOT = APP_DIR / "runtime" / "Backups"
    DEFAULT_JAVA = "java"

SERVERS_ROOT = Path(os.environ.get("DMINE_SERVERS_DIR", str(DEFAULT_SERVERS_ROOT))).expanduser().resolve()
BACKUPS_ROOT = Path(os.environ.get("DMINE_BACKUPS_DIR", str(DEFAULT_BACKUPS_ROOT))).expanduser().resolve()
SERVERS_ROOT.mkdir(parents=True, exist_ok=True)
BACKUPS_ROOT.mkdir(parents=True, exist_ok=True)

app = Flask(__name__)
app.config.update(
    SECRET_KEY=os.environ.get("DMINE_SECRET_KEY") or secrets.token_urlsafe(48),
    SESSION_COOKIE_HTTPONLY=True,
    SESSION_COOKIE_SAMESITE="Lax",
    SESSION_COOKIE_SECURE=False,  # Localhost HTTP only; do not expose this app to the Internet.
    MAX_CONTENT_LENGTH=256 * 1024 * 1024,
    PERMANENT_SESSION_LIFETIME=60 * 60 * 12,
)

# Persist the session secret so sessions survive a normal restart.
SECRET_PATH = INSTANCE_DIR / "session.key"
if not os.environ.get("DMINE_SECRET_KEY"):
    if SECRET_PATH.exists():
        app.secret_key = SECRET_PATH.read_text(encoding="utf-8").strip()
    else:
        SECRET_PATH.write_text(app.secret_key, encoding="utf-8")

DEFAULT_SETTINGS = {
    "accent": "#35c98b", "accent2": "#1d8d72", "bg": "#10151d",
    "panel": "#171f2a", "radius": "18", "theme": "dark",
    "backup_interval_hours": "24", "max_backups": "10",
    "notify_email": "", "smtp_host": "smtp.gmail.com", "smtp_port": "465",
    "smtp_user": "", "smtp_password_enc": "", "backup_email_enabled": "0",
}


def db() -> sqlite3.Connection:
    con = sqlite3.connect(DB_PATH, timeout=15)
    con.row_factory = sqlite3.Row
    con.execute("PRAGMA foreign_keys = ON")
    return con


def init_db() -> None:
    with db() as con:
        con.executescript("""
        CREATE TABLE IF NOT EXISTS users (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            email TEXT NOT NULL UNIQUE,
            password_hash TEXT NOT NULL,
            created_at TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS settings (
            key TEXT PRIMARY KEY,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS servers (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            software TEXT NOT NULL DEFAULT 'Paper',
            version TEXT NOT NULL DEFAULT '',
            rel_dir TEXT NOT NULL,
            jar_name TEXT NOT NULL DEFAULT 'server.jar',
            java_path TEXT NOT NULL DEFAULT 'java',
            min_ram INTEGER NOT NULL DEFAULT 2,
            max_ram INTEGER NOT NULL DEFAULT 4,
            created_at TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS backups (
            id TEXT PRIMARY KEY,
            server_id TEXT NOT NULL,
            filename TEXT NOT NULL,
            size INTEGER NOT NULL,
            created_at TEXT NOT NULL,
            auto INTEGER NOT NULL DEFAULT 0,
            FOREIGN KEY(server_id) REFERENCES servers(id) ON DELETE CASCADE
        );
        CREATE TABLE IF NOT EXISTS scheduler_state (
            server_id TEXT PRIMARY KEY,
            last_backup REAL NOT NULL DEFAULT 0,
            FOREIGN KEY(server_id) REFERENCES servers(id) ON DELETE CASCADE
        );
        """)
        for k, v in DEFAULT_SETTINGS.items():
            con.execute("INSERT OR IGNORE INTO settings(key,value) VALUES(?,?)", (k, v))
        count = con.execute("SELECT COUNT(*) FROM servers").fetchone()[0]
        if count == 0:
            sid = str(uuid4())
            con.execute("""INSERT INTO servers
                (id,name,software,version,rel_dir,jar_name,java_path,min_ram,max_ram,created_at)
                VALUES(?,?,?,?,?,?,?,?,?,?)""",
                (sid, "Мой сервер", "Paper", "", "server-main", "server.jar", DEFAULT_JAVA, 2, 4, now_text()))
            con.execute("INSERT OR IGNORE INTO scheduler_state(server_id,last_backup) VALUES(?,?)", (sid, time.time()))
        # Optional binding to the existing TerraMine server; no copying or moving worlds.
        configured_server = os.environ.get("DMINE_SERVER_PATH", "").strip().strip('"')
        if configured_server:
            target = Path(configured_server).expanduser()
            if target.is_dir():
                first = con.execute("SELECT id,rel_dir FROM servers ORDER BY created_at LIMIT 1").fetchone()
                if first and first["rel_dir"] == "server-main":
                    con.execute("UPDATE servers SET rel_dir=?,jar_name='paper.jar',software='Paper',version='1.20.1',java_path='java',min_ram=2,max_ram=6 WHERE id=?",
                                (str(target.resolve()), first["id"]))


def now_text() -> str:
    return datetime.now().astimezone().strftime("%d.%m.%Y %H:%M:%S %Z")


def settings_all() -> dict[str, str]:
    with db() as con:
        result = {row["key"]: row["value"] for row in con.execute("SELECT key,value FROM settings")}
    for key, value in DEFAULT_SETTINGS.items():
        result.setdefault(key, value)
    return result


def set_settings(values: dict[str, Any]) -> None:
    with db() as con:
        for key, value in values.items():
            con.execute("INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                        (key, str(value)))


def user_count() -> int:
    with db() as con:
        return int(con.execute("SELECT COUNT(*) FROM users").fetchone()[0])


def csrf_token() -> str:
    token = session.get("csrf_token")
    if not token:
        token = secrets.token_urlsafe(32)
        session["csrf_token"] = token
    return token


@app.before_request
def security_checks():
    csrf_token()
    if request.method in {"POST", "PUT", "PATCH", "DELETE"}:
        supplied = request.headers.get("X-CSRF-Token") or request.form.get("_csrf", "")
        if not secrets.compare_digest(str(supplied), str(session.get("csrf_token", ""))):
            if request.path.startswith("/api/"):
                return jsonify(error="Сессия устарела. Обнови страницу и попробуй снова."), 400
            abort(400)


def login_required(fn):
    @wraps(fn)
    def wrapped(*args, **kwargs):
        if not session.get("user_id"):
            if request.path.startswith("/api/"):
                return jsonify(error="Нужно войти в D.Mine заново."), 401
            return redirect(url_for("login"))
        return fn(*args, **kwargs)
    return wrapped


def json_error(message: str, code: int = 400):
    return jsonify(error=message), code


def get_server(server_id: str | None):
    with db() as con:
        if server_id:
            row = con.execute("SELECT * FROM servers WHERE id=?", (server_id,)).fetchone()
        else:
            row = con.execute("SELECT * FROM servers ORDER BY created_at LIMIT 1").fetchone()
    return row


def server_dir(server_row) -> Path:
    if not server_row:
        raise ValueError("Сервер не найден")
    configured = Path(str(server_row["rel_dir"])).expanduser()
    # Absolute paths are allowed only when explicitly saved in this local owner panel.
    # This lets D.Mine control an existing server without moving its world folder.
    candidate = configured.resolve() if configured.is_absolute() else (SERVERS_ROOT / configured).resolve()
    if not configured.is_absolute() and candidate != SERVERS_ROOT and SERVERS_ROOT not in candidate.parents:
        raise ValueError("Недопустимый путь папки сервера")
    if configured.is_absolute() and not candidate.is_dir():
        raise ValueError("Указанная папка существующего сервера не найдена")
    candidate.mkdir(parents=True, exist_ok=True)
    return candidate


def safe_child(base: Path, relative: str) -> Path:
    relative = (relative or "").replace("\\", "/")
    p = Path(relative)
    if p.is_absolute() or any(part in {"..", ""} for part in p.parts if part != "."):
        raise ValueError("Недопустимый путь")
    candidate = (base / relative).resolve()
    if candidate != base.resolve() and base.resolve() not in candidate.parents:
        raise ValueError("Путь выходит за пределы папки сервера")
    # Do not follow symlinks outside of the server folder.
    current = base.resolve()
    for part in p.parts:
        if part in {"", "."}:
            continue
        current = current / part
        if current.is_symlink():
            raise ValueError("Символические ссылки запрещены")
    return candidate


class ServerProcess:
    def __init__(self):
        self.process: subprocess.Popen | None = None
        self.logs = deque(maxlen=10000)
        self.lock = threading.RLock()
        self.started_at: float | None = None
        self.cpu: float = 0.0
        self.state: str = "stopped"
        self.last_error: str = ""
        self.logfile: Path | None = None
        self.reader_thread: threading.Thread | None = None

    def _append_log(self, line: str, logfile: Path | None = None):
        line = line.rstrip("\r\n")
        if not line:
            return
        timestamp = datetime.now().strftime("%H:%M:%S")
        with self.lock:
            self.logs.append({"time": timestamp, "line": line})
        if logfile:
            try:
                logfile.parent.mkdir(parents=True, exist_ok=True)
                with logfile.open("a", encoding="utf-8", errors="replace") as f:
                    f.write(f"[{timestamp}] {line}\n")
            except OSError:
                pass

    def _reader(self, proc: subprocess.Popen, logfile: Path):
        try:
            assert proc.stdout is not None
            for line in iter(proc.stdout.readline, ""):
                self._append_log(line, logfile)
                if "Done (" in line or "For help, type" in line:
                    with self.lock:
                        if self.process is proc and proc.poll() is None and self.state == "starting":
                            self.state = "running"
        except Exception as exc:
            self._append_log(f"[D.Mine] Ошибка чтения консоли: {exc}")
        finally:
            with self.lock:
                if self.process is proc:
                    code = proc.poll()
                    if self.state != "stopping":
                        self.state = "stopped" if code == 0 else "error"
                        if code not in (0, None):
                            self.last_error = f"Процесс завершился с кодом {code}"

    def running(self) -> bool:
        with self.lock:
            return self.process is not None and self.process.poll() is None

    def start(self, row) -> tuple[bool, str]:
        with self.lock:
            if self.running():
                return False, "Сервер уже запущен."
            folder = server_dir(row)
            # Restore recent console history from disk so the panel does not start blank.
            if not self.logs:
                for history_file in (folder / "logs" / "latest.log", folder / "logs" / "dmine-console.log"):
                    try:
                        if history_file.is_file():
                            lines = history_file.read_text(encoding="utf-8", errors="replace").splitlines()[-4000:]
                            for old_line in lines:
                                self.logs.append({"time": "история", "line": old_line})
                    except OSError:
                        pass
            jar = row["jar_name"]
            if not jar.lower().endswith(".jar") or Path(jar).name != jar:
                return False, "Укажи корректное имя JAR-файла в настройках сервера."
            jar_path = folder / jar
            if jar_path.is_symlink():
                return False, "Файл ядра не должен быть символической ссылкой. Загрузи обычный JAR-файл в папку сервера."
            if not jar_path.is_file():
                return False, f"Не найден {jar}. Сначала загрузи файл ядра сервера в разделе «Серверы»."
            eula = folder / "eula.txt"
            if eula.exists() and not re.search(r"(?m)^\s*eula\s*=\s*true\s*$", eula.read_text(encoding="utf-8", errors="ignore")):
                return False, "В eula.txt пока нет eula=true. Ознакомься с лицензией Minecraft и только после собственного решения измени значение вручную. Если файл ещё не создан, первый запуск ядра создаст его автоматически."
            java = row["java_path"].strip() or "java"
            if Path(java).is_absolute() and not Path(java).is_file():
                return False, "Не найден java.exe по указанному пути. Проверь путь в настройках сервера."
            min_ram, max_ram = int(row["min_ram"]), int(row["max_ram"])
            if min_ram < 1 or max_ram < min_ram or max_ram > 24:
                return False, "Проверь лимиты RAM: минимум от 1 ГБ, максимум не меньше минимума и не больше 24 ГБ."
            cmd = [java, f"-Xms{min_ram}G", f"-Xmx{max_ram}G", "-jar", jar, "nogui"]
            flags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
            try:
                proc = subprocess.Popen(
                    cmd, cwd=str(folder), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace",
                    bufsize=1, creationflags=flags,
                )
            except FileNotFoundError:
                return False, "Java не найдена. Укажи путь к java.exe в настройках сервера."
            except OSError as exc:
                return False, f"Не удалось запустить сервер: {exc}"
            self.process = proc
            self.started_at = time.time()
            self.state = "starting"
            self.last_error = ""
            self._append_log("[D.Mine] Запускаем Minecraft-сервер…")
            logfile = folder / "logs" / "dmine-console.log"
            self.logfile = logfile
            self.reader_thread = threading.Thread(target=self._reader, args=(proc, logfile), daemon=True)
            self.reader_thread.start()
            return True, "Команда запуска отправлена. Подожди, пока сервер завершит загрузку."

    def stop(self) -> tuple[bool, str]:
        with self.lock:
            proc = self.process
            if not proc or proc.poll() is not None:
                self.state = "stopped"
                return False, "Сервер уже остановлен."
            if self.state == "stopping":
                return True, "Сервер уже останавливается…"
            self.state = "stopping"
            self._append_log("[D.Mine] Останавливаем сервер…")
            try:
                if proc.stdin:
                    proc.stdin.write("stop\n")
                    proc.stdin.flush()
            except (BrokenPipeError, OSError):
                pass

        def finish_stop():
            try:
                proc.wait(timeout=45)
            except subprocess.TimeoutExpired:
                self._append_log("[D.Mine] Сервер долго не завершался. Отправляем мягкое завершение процесса…")
                proc.terminate()
                try:
                    proc.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    self._append_log("[D.Mine] Процесс не ответил. Принудительно завершаем его.")
                    proc.kill()
                    proc.wait(timeout=5)
            finally:
                with self.lock:
                    if self.process is proc:
                        self.state = "stopped"
                        self.started_at = None
                        self._append_log("[D.Mine] Сервер остановлен.", self.logfile)
                reader = self.reader_thread
                if reader and reader.is_alive():
                    reader.join(timeout=5)
                if self.logfile and self.logfile.is_file():
                    try:
                        archive = self.logfile.parent / f"console-{datetime.now().strftime('%Y%m%d-%H%M%S')}.txt"
                        shutil.copy2(self.logfile, archive)
                        self._append_log(f"[D.Mine] Архив консоли сохранён: {archive.name}")
                    except OSError as exc:
                        self._append_log(f"[D.Mine] Не удалось создать TXT-архив консоли: {exc}")
        threading.Thread(target=finish_stop, daemon=True).start()
        return True, "Сервер останавливается. Панель сообщит, когда процесс завершится."

    def send(self, command: str) -> tuple[bool, str]:
        command = command.strip()
        if not command or len(command) > 500 or "\n" in command or "\r" in command:
            return False, "Команда пустая или слишком длинная."
        with self.lock:
            if not self.running() or not self.process or not self.process.stdin:
                return False, "Сервер сейчас не запущен."
            try:
                self._append_log(f"[D.Mine] > {command}", self.logfile)
                self.process.stdin.write(command + "\n")
                self.process.stdin.flush()
                return True, "Команда отправлена в консоль. Ответ сервера появится в журнале."
            except (BrokenPipeError, OSError):
                return False, "Не удалось отправить команду: процесс уже завершает работу."

    def get_logs(self, limit: int = 250):
        with self.lock:
            return list(self.logs)[-limit:]

    def status(self):
        with self.lock:
            proc = self.process
            alive = bool(proc and proc.poll() is None)
            if not alive and self.state not in {"stopped", "error"}:
                self.state = "stopped"
                self.started_at = None
            current_state = self.state
            running = alive and current_state == "running"
            pid = proc.pid if alive else None
            uptime = int(time.time() - self.started_at) if alive and self.started_at else 0
        memory_mb = 0
        cpu_percent = 0.0
        if pid:
            try:
                p = psutil.Process(pid)
                memory_mb = round(p.memory_info().rss / 1024 / 1024)
                cpu_percent = round(p.cpu_percent(interval=0.05), 1)
            except (psutil.Error, OSError):
                pass
        online, maximum = None, None
        for item in reversed(self.get_logs(400)):
            match = re.search(r"There are\s+(\d+)\s+of a max of\s+(\d+)\s+players online", item["line"], re.I)
            if match:
                online, maximum = int(match.group(1)), int(match.group(2))
                break
        labels = {"starting": "Запускаем…", "running": "Работает", "stopping": "Останавливаем…", "stopped": "Остановлен", "error": "Ошибка запуска"}
        return {"running": running, "alive": alive, "state": current_state,
                "state_label": labels.get(current_state, current_state), "last_error": self.last_error,
                "pid": pid, "uptime": uptime, "memory_mb": memory_mb, "cpu_percent": cpu_percent,
                "players": online, "max_players": maximum}


PROCESS: dict[str, ServerProcess] = {}
PROCESS_LOCK = threading.Lock()


def manager(server_id: str) -> ServerProcess:
    with PROCESS_LOCK:
        return PROCESS.setdefault(server_id, ServerProcess())


def server_payload(row):
    folder = server_dir(row)
    jar_exists = (folder / row["jar_name"]).is_file()
    eula_path = folder / "eula.txt"
    eula_ok = eula_path.exists() and bool(re.search(r"(?m)^\s*eula\s*=\s*true\s*$", eula_path.read_text(encoding="utf-8", errors="ignore")))
    return {"id": row["id"], "name": row["name"], "software": row["software"],
            "version": row["version"], "rel_dir": row["rel_dir"], "jar_name": row["jar_name"],
            "java_path": row["java_path"], "min_ram": row["min_ram"], "max_ram": row["max_ram"],
            "jar_exists": jar_exists, "eula_ok": eula_ok, "folder": str(folder)}


def fernet() -> Fernet:
    if not KEY_PATH.exists():
        KEY_PATH.write_bytes(Fernet.generate_key())
    return Fernet(KEY_PATH.read_bytes())


def decrypt_secret(value: str) -> str:
    if not value:
        return ""
    try:
        return fernet().decrypt(value.encode("ascii")).decode("utf-8")
    except (InvalidToken, ValueError):
        return ""


def send_backup_email(backup_path: Path, server_name: str) -> tuple[bool, str]:
    cfg = settings_all()
    if cfg.get("backup_email_enabled") != "1":
        return True, ""
    recipient = cfg.get("notify_email", "").strip()
    username = cfg.get("smtp_user", "").strip()
    password = decrypt_secret(cfg.get("smtp_password_enc", ""))
    host = cfg.get("smtp_host", "smtp.gmail.com").strip()
    port = int(cfg.get("smtp_port", "465"))
    if not all([recipient, username, password, host]):
        return False, "Почта не отправлена: заполни адрес получателя, SMTP-логин и пароль приложения."
    msg = EmailMessage()
    msg["Subject"] = f"D.Mine — резервная копия: {server_name}"
    msg["From"] = username
    msg["To"] = recipient
    size = backup_path.stat().st_size
    if size <= 20 * 1024 * 1024:
        msg.set_content(f"Резервная копия сервера «{server_name}» создана {now_text()}. Архив прикреплён к письму.")
        msg.add_attachment(backup_path.read_bytes(), maintype="application", subtype="zip",
                           filename=backup_path.name)
    else:
        msg.set_content(f"Резервная копия сервера «{server_name}» создана {now_text()}, но архив слишком большой для вложения. Он сохранён локально: {backup_path}")
    try:
        with smtplib.SMTP_SSL(host, port, timeout=25) as smtp:
            smtp.login(username, password)
            smtp.send_message(msg)
        return True, "Письмо отправлено."
    except Exception as exc:
        return False, f"Ошибка отправки почты: {exc}"


def create_backup(row, automatic: bool = False, protect_backup_id: str | None = None) -> dict:
    folder = server_dir(row)
    # Ask a running Minecraft process to flush world data before archiving it.
    proc_manager = manager(row["id"])
    if proc_manager.running():
        proc_manager.send("save-all flush")
        time.sleep(2)
    BACKUPS_ROOT.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S") + "-" + uuid4().hex[:4]
    filename = f"dmine_{secure_filename(row['name']) or 'server'}_{stamp}.zip"
    target = BACKUPS_ROOT / filename
    skipped = {".git", "cache", ".cache", "crash-reports"}
    with zipfile.ZipFile(target, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=5, allowZip64=True) as archive:
        for path in folder.rglob("*"):
            if path.is_symlink() or not path.is_file():
                continue
            rel = path.relative_to(folder)
            if any(part in skipped for part in rel.parts):
                continue
            archive.write(path, rel.as_posix())
    size = target.stat().st_size
    backup_id = str(uuid4())
    with db() as con:
        con.execute("INSERT INTO backups(id,server_id,filename,size,created_at,auto) VALUES(?,?,?,?,?,?)",
                    (backup_id, row["id"], filename, size, now_text(), int(automatic)))
        if automatic:
            con.execute("INSERT INTO scheduler_state(server_id,last_backup) VALUES(?,?) ON CONFLICT(server_id) DO UPDATE SET last_backup=excluded.last_backup",
                        (row["id"], time.time()))
    cleanup_backups(protect_ids={backup_id, protect_backup_id} - {None})
    mail_ok, mail_msg = send_backup_email(target, row["name"])
    return {"id": backup_id, "filename": filename, "size": size, "mail_ok": mail_ok, "mail_message": mail_msg}


def cleanup_backups(protect_ids: set[str] | None = None):
    cfg = settings_all()
    protected = protect_ids or set()
    keep = max(1, min(100, int(cfg.get("max_backups", "10"))))
    with db() as con:
        server_ids = [r[0] for r in con.execute("SELECT DISTINCT server_id FROM backups")]
        for server_id in server_ids:
            rows = con.execute("SELECT id,filename FROM backups WHERE server_id=? ORDER BY created_at DESC", (server_id,)).fetchall()
            kept = 0
            for row in rows:
                if row["id"] in protected or kept < keep:
                    kept += 1
                    continue
                path = BACKUPS_ROOT / row["filename"]
                try:
                    if path.parent.resolve() == BACKUPS_ROOT.resolve() and path.is_file():
                        path.unlink()
                except OSError:
                    pass
                con.execute("DELETE FROM backups WHERE id=?", (row["id"],))


def scheduler_loop():
    while True:
        try:
            cfg = settings_all()
            interval = max(1, min(720, int(cfg.get("backup_interval_hours", "24")))) * 3600
            with db() as con:
                rows = con.execute("SELECT * FROM servers").fetchall()
            for row in rows:
                with db() as con:
                    state = con.execute("SELECT last_backup FROM scheduler_state WHERE server_id=?", (row["id"],)).fetchone()
                last = float(state["last_backup"]) if state else 0
                if time.time() - last >= interval and server_dir(row).exists():
                    try:
                        create_backup(row, automatic=True)
                    except Exception as exc:
                        print(f"[D.Mine scheduler] Backup failed: {exc}", file=sys.stderr)
        except Exception as exc:
            print(f"[D.Mine scheduler] {exc}", file=sys.stderr)
        time.sleep(60)


@app.context_processor
def inject_globals():
    return {"csrf": csrf_token(), "current_email": session.get("email", "")}


@app.route("/")
def home():
    if user_count() == 0:
        return redirect(url_for("register"))
    if not session.get("user_id"):
        return redirect(url_for("login"))
    cfg = settings_all()
    return render_template("app.html", settings=cfg)


@app.route("/register", methods=["GET", "POST"])
def register():
    if user_count() > 0:
        return redirect(url_for("login"))
    if request.method == "POST":
        email = request.form.get("email", "").strip().lower()
        password = request.form.get("password", "")
        confirm = request.form.get("confirm", "")
        if not re.fullmatch(r"[^\s@]+@[^\s@]+\.[^\s@]+", email):
            flash("Укажи корректный адрес электронной почты.", "error")
        elif len(password) < 10:
            flash("Пароль должен содержать не менее 10 символов.", "error")
        elif password != confirm:
            flash("Пароли не совпадают.", "error")
        else:
            try:
                with db() as con:
                    con.execute("INSERT INTO users(email,password_hash,created_at) VALUES(?,?,?)",
                                (email, generate_password_hash(password), now_text()))
                session.clear()
                session["user_id"] = 1
                session["email"] = email
                session["csrf_token"] = secrets.token_urlsafe(32)
                session.permanent = True
                return redirect(url_for("home"))
            except sqlite3.IntegrityError:
                flash("Этот адрес уже зарегистрирован.", "error")
    return render_template("auth.html", mode="register")


@app.route("/login", methods=["GET", "POST"])
def login():
    if user_count() == 0:
        return redirect(url_for("register"))
    if request.method == "POST":
        tries = int(session.get("login_tries", 0))
        if tries >= 8:
            flash("Слишком много попыток. Перезапусти локальную панель и попробуй снова позже.", "error")
        else:
            email = request.form.get("email", "").strip().lower()
            password = request.form.get("password", "")
            with db() as con:
                user = con.execute("SELECT * FROM users WHERE email=?", (email,)).fetchone()
            if user and check_password_hash(user["password_hash"], password):
                session.clear()
                session["user_id"] = user["id"]
                session["email"] = user["email"]
                session["csrf_token"] = secrets.token_urlsafe(32)
                session.permanent = True
                return redirect(url_for("home"))
            session["login_tries"] = tries + 1
            flash("Неверная почта или пароль.", "error")
    return render_template("auth.html", mode="login")


@app.post("/logout")
@login_required
def logout():
    session.clear()
    return redirect(url_for("login"))


@app.get("/api/overview")
@login_required
def api_overview():
    with db() as con:
        rows = con.execute("SELECT * FROM servers ORDER BY created_at").fetchall()
        backup_count = con.execute("SELECT COUNT(*) FROM backups").fetchone()[0]
    servers = []
    for row in rows:
        item = server_payload(row)
        item["status"] = manager(row["id"]).status()
        servers.append(item)
    return jsonify(servers=servers, backup_count=backup_count,
                   java_available=bool(shutil.which("java") or Path(DEFAULT_JAVA).is_file()),
                   servers_root=str(SERVERS_ROOT), backups_root=str(BACKUPS_ROOT))


@app.get("/api/servers")
@login_required
def api_servers():
    with db() as con:
        rows = con.execute("SELECT * FROM servers ORDER BY created_at").fetchall()
    return jsonify(servers=[server_payload(r) for r in rows])


@app.post("/api/servers")
@login_required
def api_add_server():
    data = request.get_json(silent=True) or {}
    name = str(data.get("name", "")).strip()[:40]
    software = str(data.get("software", "Paper"))
    if not name:
        return json_error("Введи название сервера.")
    if software not in {"Paper", "Purpur", "Vanilla", "Fabric", "Forge", "Quilt"}:
        return json_error("Неизвестный тип сервера.")
    sid = str(uuid4())
    rel = "server-" + sid[:8]
    (SERVERS_ROOT / rel).mkdir(parents=True, exist_ok=True)
    with db() as con:
        con.execute("INSERT INTO servers(id,name,software,rel_dir,jar_name,java_path,min_ram,max_ram,created_at) VALUES(?,?,?,?,?,?,?,?,?)",
                    (sid, name, software, rel, "server.jar", DEFAULT_JAVA, 2, 4, now_text()))
        con.execute("INSERT INTO scheduler_state(server_id,last_backup) VALUES(?,?)", (sid, time.time()))
    return jsonify(ok=True, server=server_payload(get_server(sid)))


@app.patch("/api/servers/<server_id>")
@login_required
def api_update_server(server_id):
    row = get_server(server_id)
    if not row:
        return json_error("Сервер не найден.", 404)
    if manager(server_id).running():
        return json_error("Сначала останови сервер, затем меняй параметры запуска.")
    data = request.get_json(silent=True) or {}
    name = str(data.get("name", row["name"])).strip()[:40]
    software = str(data.get("software", row["software"]))
    version = str(data.get("version", row["version"]))[:30]
    jar = str(data.get("jar_name", row["jar_name"])).strip()
    java = str(data.get("java_path", row["java_path"])).strip()[:260]
    folder_value = str(data.get("folder", row["rel_dir"])).strip().strip('"')
    folder_path = Path(folder_value).expanduser()
    if folder_path.is_absolute():
        folder_path = folder_path.resolve()
        if not folder_path.is_dir():
            return json_error("Папка сервера не существует. Укажи уже созданную папку.")
        rel_dir = str(folder_path)
    else:
        rel_dir = row["rel_dir"]
    try:
        min_ram = int(data.get("min_ram", row["min_ram"]))
        max_ram = int(data.get("max_ram", row["max_ram"]))
    except (TypeError, ValueError):
        return json_error("Значения RAM должны быть числами.")
    if not name or software not in {"Paper", "Purpur", "Vanilla", "Fabric", "Forge", "Quilt"}:
        return json_error("Проверь название и тип сервера.")
    if Path(jar).name != jar or not jar.lower().endswith(".jar"):
        return json_error("Имя JAR должно быть простым именем файла, например server.jar.")
    if min_ram < 1 or max_ram < min_ram or max_ram > 24:
        return json_error("RAM: минимум от 1 ГБ, максимум не меньше минимума и не больше 24 ГБ.")
    with db() as con:
        con.execute("UPDATE servers SET name=?,software=?,version=?,rel_dir=?,jar_name=?,java_path=?,min_ram=?,max_ram=? WHERE id=?",
                    (name, software, version, rel_dir, jar, java, min_ram, max_ram, server_id))
    return jsonify(ok=True, server=server_payload(get_server(server_id)))


@app.delete("/api/servers/<server_id>")
@login_required
def api_delete_server(server_id):
    row = get_server(server_id)
    if not row:
        return json_error("Сервер не найден.", 404)
    with db() as con:
        count = con.execute("SELECT COUNT(*) FROM servers").fetchone()[0]
    if count <= 1:
        return json_error("Нельзя удалить последний сервер из панели.")
    if manager(server_id).running():
        return json_error("Сначала останови сервер.")
    # Profile deletion does not delete the user's Minecraft files.
    with db() as con:
        con.execute("DELETE FROM servers WHERE id=?", (server_id,))
    return jsonify(ok=True, message="Профиль удалён. Файлы сервера сохранены на диске.")


@app.post("/api/servers/<server_id>/start")
@login_required
def api_start(server_id):
    row = get_server(server_id)
    if not row:
        return json_error("Сервер не найден.", 404)
    ok, message = manager(server_id).start(row)
    return (jsonify(ok=ok, message=message) if ok else json_error(message, 409))


@app.post("/api/servers/<server_id>/stop")
@login_required
def api_stop(server_id):
    row = get_server(server_id)
    if not row:
        return json_error("Сервер не найден.", 404)
    ok, message = manager(server_id).stop()
    return (jsonify(ok=ok, message=message) if ok else json_error(message, 409))


@app.get("/api/servers/<server_id>/status")
@login_required
def api_status(server_id):
    row = get_server(server_id)
    if not row:
        return json_error("Сервер не найден.", 404)
    return jsonify(server=server_payload(row), status=manager(server_id).status())


@app.get("/api/servers/<server_id>/logs")
@login_required
def api_logs(server_id):
    if not get_server(server_id):
        return json_error("Сервер не найден.", 404)
    return jsonify(lines=manager(server_id).get_logs(400))


@app.post("/api/servers/<server_id>/command")
@login_required
def api_command(server_id):
    if not get_server(server_id):
        return json_error("Сервер не найден.", 404)
    data = request.get_json(silent=True) or {}
    ok, message = manager(server_id).send(str(data.get("command", "")))
    return jsonify(ok=ok, message=message) if ok else json_error(message, 409)


@app.post("/api/servers/<server_id>/player-action")
@login_required
def api_player_action(server_id):
    if not get_server(server_id):
        return json_error("Сервер не найден.", 404)
    data = request.get_json(silent=True) or {}
    name = str(data.get("player", "")).strip()
    action = str(data.get("action", ""))
    if not re.fullmatch(r"[A-Za-z0-9_]{3,16}", name):
        return json_error("Ник должен содержать 3–16 латинских букв, цифр или _.")
    commands = {"whitelist_add": "whitelist add", "whitelist_remove": "whitelist remove",
                "op": "op", "deop": "deop", "ban": "ban", "pardon": "pardon"}
    if action not in commands:
        return json_error("Неизвестное действие.")
    ok, message = manager(server_id).send(f"{commands[action]} {name}")
    return jsonify(ok=ok, message=message) if ok else json_error(message, 409)


@app.get("/api/files")
@login_required
def api_files():
    row = get_server(request.args.get("server_id"))
    if not row:
        return json_error("Сервер не найден.", 404)
    try:
        folder = server_dir(row)
        rel = request.args.get("path", "")
        target = safe_child(folder, rel)
        if not target.exists() or not target.is_dir():
            return json_error("Папка не найдена.", 404)
        entries = []
        for item in sorted(target.iterdir(), key=lambda p: (not p.is_dir(), p.name.lower()))[:300]:
            if item.is_symlink():
                continue
            st = item.stat()
            entries.append({"name": item.name, "is_dir": item.is_dir(), "size": st.st_size,
                            "modified": datetime.fromtimestamp(st.st_mtime).strftime("%d.%m.%Y %H:%M")})
        return jsonify(path=rel, entries=entries)
    except ValueError as exc:
        return json_error(str(exc))


@app.get("/api/files/read")
@login_required
def api_read_file():
    row = get_server(request.args.get("server_id"))
    if not row:
        return json_error("Сервер не найден.", 404)
    try:
        path = safe_child(server_dir(row), request.args.get("path", ""))
        allowed = {".txt", ".yml", ".yaml", ".properties", ".json", ".toml", ".cfg", ".conf", ".md"}
        if path.suffix.lower() not in allowed or not path.is_file() or path.stat().st_size > 1_000_000:
            return json_error("Можно открывать только небольшие текстовые конфиги (до 1 МБ).")
        return jsonify(path=request.args.get("path", ""), content=path.read_text(encoding="utf-8", errors="replace"))
    except (ValueError, OSError) as exc:
        return json_error(str(exc))


@app.put("/api/files/write")
@login_required
def api_write_file():
    data = request.get_json(silent=True) or {}
    row = get_server(data.get("server_id"))
    if not row:
        return json_error("Сервер не найден.", 404)
    try:
        path = safe_child(server_dir(row), str(data.get("path", "")))
        allowed = {".txt", ".yml", ".yaml", ".properties", ".json", ".toml", ".cfg", ".conf", ".md"}
        content = str(data.get("content", ""))
        if path.suffix.lower() not in allowed or len(content.encode("utf-8")) > 1_000_000:
            return json_error("Недопустимый формат или размер файла.")
        if manager(row["id"]).running():
            return json_error("Для изменения конфигов сначала останови сервер.")
        path.write_text(content, encoding="utf-8")
        return jsonify(ok=True, message="Файл сохранён.")
    except (ValueError, OSError) as exc:
        return json_error(str(exc))


@app.post("/api/upload/<kind>")
@login_required
def api_upload(kind):
    if kind not in {"server", "plugins", "mods"}:
        return json_error("Неизвестный тип загрузки.")
    row = get_server(request.form.get("server_id"))
    if not row:
        return json_error("Сервер не найден.", 404)
    file = request.files.get("file")
    if not file or not file.filename:
        return json_error("Выбери файл.")
    if kind in {"plugins", "mods"} and manager(row["id"]).status()["state"] in {"starting", "running", "stopping"}:
        return json_error("Сначала полностью останови сервер, затем устанавливай расширения.")
    filename = secure_filename(file.filename)
    if not filename or not filename.lower().endswith(".jar"):
        return json_error("Разрешены только JAR-файлы.")
    if kind == "server":
        if manager(row["id"]).running():
            return json_error("Сначала останови сервер, затем замени ядро.")
        folder = server_dir(row)
    else:
        try:
            folder = safe_child(server_dir(row), kind)
        except ValueError as exc:
            return json_error(str(exc))
        folder.mkdir(parents=True, exist_ok=True)
    target = folder / filename
    file.save(target)
    if kind == "server":
        with db() as con:
            con.execute("UPDATE servers SET jar_name=? WHERE id=?", (filename, row["id"]))
    return jsonify(ok=True, message=f"Файл {filename} загружен.", filename=filename)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, "Redirect is not allowed for safety; use a direct .jar download URL", headers, fp)


def validate_public_https_url(value: str) -> urllib.parse.ParseResult:
    parsed = urllib.parse.urlparse(value.strip())
    if parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password:
        raise ValueError("Нужна прямая HTTPS-ссылка на JAR-файл.")
    if not parsed.path.lower().endswith(".jar"):
        raise ValueError("Ссылка должна вести непосредственно на файл .jar (без страницы загрузки).")
    try:
        addresses = socket.getaddrinfo(parsed.hostname, 443, type=socket.SOCK_STREAM)
    except OSError:
        raise ValueError("Не удалось определить адрес сайта.")
    for item in addresses:
        ip = ipaddress.ip_address(item[4][0])
        if not ip.is_global:
            raise ValueError("Ссылки на локальные и приватные адреса запрещены.")
    return parsed


@app.post("/api/extensions/download")
@login_required
def api_download_extension():
    data = request.get_json(silent=True) or {}
    kind = str(data.get("kind", "plugins"))
    if kind not in {"plugins", "mods"}:
        return json_error("Неизвестный тип расширения.")
    row = get_server(data.get("server_id"))
    if not row:
        return json_error("Сервер не найден.", 404)
    if manager(row["id"]).status()["state"] in {"starting", "running", "stopping"}:
        return json_error("Для установки расширения сначала полностью останови сервер.")
    try:
        parsed = validate_public_https_url(str(data.get("url", "")))
        request_obj = urllib.request.Request(data["url"].strip(), headers={"User-Agent": "D.Mine-Panel/2.1", "Accept": "application/java-archive, application/octet-stream, */*"})
        opener = urllib.request.build_opener(NoRedirect())
        with opener.open(request_obj, timeout=25) as response:
            if response.status != 200:
                return json_error(f"Сайт вернул HTTP {response.status}.")
            length = int(response.headers.get("Content-Length", "0") or 0)
            if length > 100 * 1024 * 1024:
                return json_error("Файл больше допустимых 100 МБ.")
            content = response.read(100 * 1024 * 1024 + 1)
        if len(content) > 100 * 1024 * 1024 or not content.startswith(b"PK\x03\x04"):
            return json_error("Ответ сайта не похож на корректный JAR/ZIP-файл.")
        filename = secure_filename(Path(urllib.parse.unquote(parsed.path)).name)
        if not filename.lower().endswith(".jar"):
            return json_error("Не удалось определить имя JAR-файла.")
        folder = safe_child(server_dir(row), kind)
        folder.mkdir(parents=True, exist_ok=True)
        target = safe_child(server_dir(row), f"{kind}/{filename}")
        if target.exists():
            return json_error("Файл с таким именем уже установлен. Удали или переименуй старую версию.", 409)
        target.write_bytes(content)
        return jsonify(ok=True, message=f"{filename} скачан и установлен. Для загрузки сервером нужен перезапуск.", filename=filename)
    except urllib.error.HTTPError as exc:
        return json_error(f"Сайт не отдал прямой файл (HTTP {exc.code}). Используй прямую ссылку на .jar без перенаправлений.")
    except (urllib.error.URLError, TimeoutError, OSError, ValueError) as exc:
        return json_error(str(exc) or "Не удалось скачать файл.")


@app.get("/api/plugins")
@login_required
def api_plugins():
    row = get_server(request.args.get("server_id"))
    if not row:
        return json_error("Сервер не найден.", 404)
    result = {}
    folder = server_dir(row)
    for kind in ("plugins", "mods"):
        try:
            p = safe_child(folder, kind)
        except ValueError as exc:
            return json_error(str(exc))
        p.mkdir(exist_ok=True)
        items = []
        for x in sorted(p.iterdir(), key=lambda x: x.name.lower()):
            if not x.is_file() or x.is_symlink() or not (x.name.lower().endswith(".jar") or x.name.lower().endswith(".jar.disabled")):
                continue
            st = x.stat()
            enabled = x.name.lower().endswith(".jar")
            items.append({"name": x.name, "size": st.st_size, "enabled": enabled,
                          "modified": datetime.fromtimestamp(st.st_mtime).strftime("%d.%m.%Y %H:%M")})
        result[kind] = items
    return jsonify(**result)


@app.post("/api/extensions/<kind>/<filename>/toggle")
@login_required
def api_toggle_extension(kind, filename):
    if kind not in {"plugins", "mods"}:
        return json_error("Неизвестный тип расширения.")
    row = get_server(request.args.get("server_id"))
    if not row:
        return json_error("Сервер не найден.", 404)
    if manager(row["id"]).running() or manager(row["id"]).status()["state"] in {"starting", "stopping"}:
        return json_error("Для включения или отключения расширения сначала полностью останови сервер.")
    safe_name = secure_filename(filename)
    if safe_name != filename or not safe_name.lower().endswith((".jar", ".jar.disabled")):
        return json_error("Недопустимое имя файла.")
    try:
        folder = safe_child(server_dir(row), kind)
        source = safe_child(server_dir(row), f"{kind}/{safe_name}")
        if not source.is_file() or source.is_symlink():
            return json_error("Файл не найден.", 404)
        if safe_name.lower().endswith(".jar.disabled"):
            target_name = safe_name[:-9]
            enabled = True
        else:
            target_name = safe_name + ".disabled"
            enabled = False
        target = folder / target_name
        if target.exists():
            return json_error("Файл с таким именем уже существует.", 409)
        source.rename(target)
        return jsonify(ok=True, enabled=enabled, message=f"{safe_name}: {'включён' if enabled else 'отключён'}. Перезапусти сервер для применения.")
    except (ValueError, OSError) as exc:
        return json_error(str(exc))


@app.delete("/api/extensions/<kind>/<filename>")
@login_required
def api_delete_extension(kind, filename):
    if kind not in {"plugins", "mods"}:
        return json_error("Неизвестный тип расширения.")
    row = get_server(request.args.get("server_id"))
    if not row:
        return json_error("Сервер не найден.", 404)
    if manager(row["id"]).running():
        return json_error("Перед удалением расширения останови сервер.")
    safe_name = secure_filename(filename)
    if safe_name != filename or not safe_name.lower().endswith((".jar", ".jar.disabled")):
        return json_error("Недопустимое имя файла.")
    try:
        target = safe_child(server_dir(row), f"{kind}/{safe_name}")
        if not target.is_file():
            return json_error("Файл не найден.", 404)
        target.unlink()
        return jsonify(ok=True, message=f"{safe_name} удалён.")
    except (ValueError, OSError) as exc:
        return json_error(str(exc))


@app.get("/api/backups")
@login_required
def api_backups():
    server_id = request.args.get("server_id")
    with db() as con:
        if server_id:
            rows = con.execute("SELECT * FROM backups WHERE server_id=? ORDER BY created_at DESC", (server_id,)).fetchall()
        else:
            rows = con.execute("SELECT * FROM backups ORDER BY created_at DESC").fetchall()
    return jsonify(backups=[{"id": r["id"], "server_id": r["server_id"], "filename": r["filename"],
                             "size": r["size"], "created_at": r["created_at"], "auto": bool(r["auto"])} for r in rows])


@app.post("/api/backups")
@login_required
def api_create_backup():
    data = request.get_json(silent=True) or {}
    row = get_server(data.get("server_id"))
    if not row:
        return json_error("Сервер не найден.", 404)
    try:
        result = create_backup(row, automatic=False)
        return jsonify(ok=True, backup=result, message="Резервная копия создана. " + result["mail_message"])
    except Exception as exc:
        return json_error(f"Не удалось создать резервную копию: {exc}", 500)


@app.get("/api/backups/<backup_id>/download")
@login_required
def api_download_backup(backup_id):
    with db() as con:
        row = con.execute("SELECT * FROM backups WHERE id=?", (backup_id,)).fetchone()
    if not row:
        abort(404)
    path = (BACKUPS_ROOT / row["filename"]).resolve()
    if path.parent != BACKUPS_ROOT.resolve() or not path.is_file():
        abort(404)
    return send_file(path, as_attachment=True, download_name=path.name)


@app.post("/api/backups/<backup_id>/restore")
@login_required
def api_restore_backup(backup_id):
    with db() as con:
        backup = con.execute("SELECT * FROM backups WHERE id=?", (backup_id,)).fetchone()
    if not backup:
        return json_error("Резервная копия не найдена.", 404)
    row = get_server(backup["server_id"])
    if not row:
        return json_error("Сервер не найден.", 404)
    if manager(row["id"]).running():
        return json_error("Перед восстановлением останови сервер.")
    archive_path = (BACKUPS_ROOT / backup["filename"]).resolve()
    if archive_path.parent != BACKUPS_ROOT.resolve() or not archive_path.is_file():
        return json_error("Архив не найден на диске.", 404)
    folder = server_dir(row)
    try:
        # Preserve the current server state as a safety copy before restoring another archive.
        create_backup(row, automatic=False, protect_backup_id=backup_id)
        # Merge/overwrite files from this locally generated archive; never extract outside the server directory.
        with zipfile.ZipFile(archive_path, "r") as zf:
            for info in zf.infolist():
                rel = Path(info.filename)
                if rel.is_absolute() or ".." in rel.parts:
                    continue
                mode = info.external_attr >> 16
                if mode & 0o170000 == 0o120000:
                    continue
                target = safe_child(folder, info.filename)
                if info.is_dir():
                    target.mkdir(parents=True, exist_ok=True)
                else:
                    target.parent.mkdir(parents=True, exist_ok=True)
                    with zf.open(info) as src, target.open("wb") as dst:
                        shutil.copyfileobj(src, dst)
        return jsonify(ok=True, message="Файлы восстановлены. Текущее состояние предварительно сохранено отдельной копией; лишние файлы не удалялись.")
    except Exception as exc:
        return json_error(f"Не удалось восстановить архив: {exc}", 500)


@app.delete("/api/backups/<backup_id>")
@login_required
def api_delete_backup(backup_id):
    with db() as con:
        row = con.execute("SELECT * FROM backups WHERE id=?", (backup_id,)).fetchone()
        if not row:
            return json_error("Резервная копия не найдена.", 404)
        path = (BACKUPS_ROOT / row["filename"]).resolve()
        if path.parent == BACKUPS_ROOT.resolve() and path.is_file():
            path.unlink()
        con.execute("DELETE FROM backups WHERE id=?", (backup_id,))
    return jsonify(ok=True, message="Резервная копия удалена.")


@app.get("/api/settings")
@login_required
def api_get_settings():
    cfg = settings_all()
    cfg.pop("smtp_password_enc", None)
    cfg["smtp_password_set"] = bool(settings_all().get("smtp_password_enc"))
    cfg["servers_root"] = str(SERVERS_ROOT)
    cfg["backups_root"] = str(BACKUPS_ROOT)
    return jsonify(settings=cfg)


@app.put("/api/settings")
@login_required
def api_save_settings():
    data = request.get_json(silent=True) or {}
    allowed = {"accent", "accent2", "bg", "panel"}
    values = {}
    for key in allowed:
        if key in data and re.fullmatch(r"#[0-9a-fA-F]{6}", str(data[key])):
            values[key] = str(data[key])
    if "radius" in data and str(data["radius"]) in {"12", "18", "24", "30"}:
        values["radius"] = data["radius"]
    if "theme" in data and data["theme"] in {"dark", "light"}:
        values["theme"] = data["theme"]
    for key, low, high in (("backup_interval_hours", 1, 720), ("max_backups", 1, 100), ("smtp_port", 1, 65535)):
        if key in data:
            try:
                values[key] = str(max(low, min(high, int(data[key]))))
            except (TypeError, ValueError):
                return json_error(f"Некорректное значение {key}.")
    for key in ("notify_email", "smtp_host", "smtp_user"):
        if key in data:
            values[key] = str(data[key]).strip()[:254]
    if "backup_email_enabled" in data:
        values["backup_email_enabled"] = "1" if data["backup_email_enabled"] else "0"
    if data.get("smtp_password"):
        password = str(data["smtp_password"])
        if len(password) > 300:
            return json_error("Пароль приложения слишком длинный.")
        values["smtp_password_enc"] = fernet().encrypt(password.encode("utf-8")).decode("ascii")
    set_settings(values)
    return jsonify(ok=True, message="Настройки сохранены.")


@app.post("/api/settings/test-email")
@login_required
def api_test_email():
    cfg = settings_all()
    recipient = cfg.get("notify_email", "").strip()
    username = cfg.get("smtp_user", "").strip()
    password = decrypt_secret(cfg.get("smtp_password_enc", ""))
    if not all([recipient, username, password]):
        return json_error("Сначала сохрани адрес получателя, SMTP-логин и пароль приложения Gmail.")
    try:
        msg = EmailMessage()
        msg["Subject"] = "D.Mine — проверка почты"
        msg["From"] = username
        msg["To"] = recipient
        msg.set_content("Проверка успешна: D.Mine может отправлять уведомления на эту почту.")
        with smtplib.SMTP_SSL(cfg.get("smtp_host", "smtp.gmail.com"), int(cfg.get("smtp_port", "465")), timeout=20) as smtp:
            smtp.login(username, password)
            smtp.send_message(msg)
        return jsonify(ok=True, message="Тестовое письмо отправлено.")
    except Exception as exc:
        return json_error(f"Не удалось отправить письмо: {exc}", 500)


@app.post("/api/account/password")
@login_required
def api_change_password():
    data = request.get_json(silent=True) or {}
    current = str(data.get("current", ""))
    new = str(data.get("new", ""))
    with db() as con:
        user = con.execute("SELECT * FROM users WHERE id=?", (session["user_id"],)).fetchone()
        if not user or not check_password_hash(user["password_hash"], current):
            return json_error("Текущий пароль указан неверно.", 403)
        if len(new) < 10:
            return json_error("Новый пароль должен содержать не менее 10 символов.")
        con.execute("UPDATE users SET password_hash=? WHERE id=?", (generate_password_hash(new), user["id"]))
    return jsonify(ok=True, message="Пароль изменён.")


@app.errorhandler(413)
def too_large(_error):
    if request.path.startswith("/api/"):
        return jsonify(error="Файл слишком большой (максимум 256 МБ)."), 413
    return "Файл слишком большой (максимум 256 МБ).", 413


init_db()

if __name__ == "__main__":
    threading.Thread(target=scheduler_loop, daemon=True, name="dmine-backup-scheduler").start()
    print("\nD.Mine запущен локально: http://127.0.0.1:8000")
    print("Не публикуй веб-панель в Интернет и не меняй адрес 127.0.0.1 на 0.0.0.0.\n")
    app.run(host="127.0.0.1", port=8000, debug=False, threaded=True)
