"""Android-local transfer bridge for the MLTB-compatible Telegram runtime.

All work executes inside the Android app process. No remote application server is used.
"""
import asyncio
import json
import logging
import os
import re
from email.message import Message
from urllib.parse import unquote, urlsplit
from urllib.request import Request, urlopen

log = logging.getLogger("MLB")


def _session_config(raw_json):
    data = json.loads(raw_json)
    if not isinstance(data, dict):
        raise ValueError("Session JSON must be an object.")

    session = (data.get("USER_SESSION_STRING") or data.get("user_session_string")
               or data.get("session_string") or data.get("session") or "")
    api_id = data.get("TELEGRAM_API") or data.get("api_id") or data.get("telegram_api")
    api_hash = data.get("TELEGRAM_HASH") or data.get("api_hash") or data.get("telegram_hash")
    if not session:
        raise ValueError("JSON must contain a Pyrogram/Kurigram session string.")
    if not api_id or not api_hash:
        raise ValueError("JSON must contain api_id and api_hash (or TELEGRAM_API and TELEGRAM_HASH).")
    return int(api_id), str(api_hash), str(session)


def _progress_callback(progress_listener):
    def progress(current, total, *_args):
        if progress_listener is None:
            return
        progress_listener.onProgress(int(current), int(total))
        if progress_listener.isCancelled():
            raise RuntimeError("Transfer cancelled by user.")
    return progress


def check_session(raw_json):
    """Authenticate the imported session and return a JSON result."""
    try:
        api_id, api_hash, session = _session_config(raw_json)
        from pyrogram import Client

        async def _check():
            client = Client(
                name="mlb_android_user",
                api_id=api_id,
                api_hash=api_hash,
                session_string=session,
                in_memory=True,
                no_updates=True,
                max_concurrent_transmissions=2,
            )
            try:
                await client.start()
                me = await client.get_me()
                return {
                    "ok": True,
                    "id": me.id,
                    "username": me.username or me.first_name or "user",
                    "is_premium": bool(getattr(me, "is_premium", False)),
                }
            finally:
                if client.is_connected:
                    await client.stop()

        return json.dumps(asyncio.run(_check()))
    except Exception as exc:
        log.exception("Telegram session check failed")
        return json.dumps({"ok": False, "error": str(exc)})


def _parse_telegram_message_link(link):
    """Return (chat_id, message_id) for public and /c/ Telegram message URLs."""
    from urllib.parse import urlparse

    parsed = urlparse(link.strip())
    if parsed.scheme not in ("http", "https") or parsed.netloc.lower() not in (
        "t.me", "www.t.me", "telegram.me", "www.telegram.me"
    ):
        raise ValueError("Enter a Telegram message URL such as https://t.me/channel/123.")
    parts = [p for p in parsed.path.split("/") if p]
    if parts and parts[0] == "s":
        parts = parts[1:]
    if len(parts) >= 3 and parts[0] == "c":
        internal_id, message_id = parts[1], parts[2]
        if not internal_id.isdigit() or not message_id.isdigit():
            raise ValueError("The Telegram message link is invalid.")
        return int("-100" + internal_id), int(message_id)
    if len(parts) >= 2 and re.fullmatch(r"[A-Za-z0-9_]{4,}", parts[0]) and parts[1].isdigit():
        return parts[0], int(parts[1])
    raise ValueError("This link does not identify a Telegram channel message.")


def download_telegram_message(raw_json, link, destination, progress_listener=None):
    """Download media from a Telegram message using the imported user session."""
    try:
        api_id, api_hash, session = _session_config(raw_json)
        chat_id, message_id = _parse_telegram_message_link(link)
        from pyrogram import Client
        os.makedirs(destination, exist_ok=True)

        async def _download():
            client = Client(
                name="mlb_android_user", api_id=api_id, api_hash=api_hash,
                session_string=session, in_memory=True, no_updates=True,
                max_concurrent_transmissions=2,
            )
            try:
                await client.start()
                message = await client.get_messages(chat_id, message_id)
                if not message or not message.media:
                    raise ValueError("No downloadable media was found in that message.")
                result = await client.download_media(
                    message,
                    file_name=os.path.join(destination, ""),
                    progress=_progress_callback(progress_listener),
                )
                if not result:
                    raise RuntimeError("Telegram did not return a downloaded file path.")
                return {"ok": True, "path": result, "file_name": os.path.basename(result)}
            finally:
                if client.is_connected:
                    await client.stop()

        return json.dumps(asyncio.run(_download()))
    except Exception as exc:
        log.exception("Telegram download failed")
        return json.dumps({"ok": False, "error": str(exc)})


def _safe_filename(name):
    name = os.path.basename(name.replace("\\", "/")).strip()
    name = re.sub(r"[^A-Za-z0-9._ -]", "_", name)
    name = name.strip(" .")
    return (name or "download.bin")[:180]


def download_direct_url(url, destination, progress_listener=None):
    """Stream an HTTP(S) URL to app storage without buffering the entire file."""
    temporary_path = None
    try:
        parsed = urlsplit(url.strip())
        if parsed.scheme not in ("http", "https") or not parsed.hostname:
            raise ValueError("Enter a direct HTTP or HTTPS download URL.")
        os.makedirs(destination, exist_ok=True)
        request = Request(url.strip(), headers={"User-Agent": "MLB-Android/0.4"})
        with urlopen(request, timeout=30) as response:
            disposition = Message()
            disposition["content-disposition"] = response.headers.get("Content-Disposition", "")
            filename = disposition.get_filename()
            if not filename:
                filename = unquote(os.path.basename(urlsplit(response.geturl()).path))
            filename = _safe_filename(filename or "download.bin")
            target_path = os.path.join(destination, filename)
            temporary_path = target_path + ".part"
            total = int(response.headers.get("Content-Length") or 0)
            current = 0
            if progress_listener is not None:
                progress_listener.onProgress(0, total)
            with open(temporary_path, "wb") as output:
                while True:
                    chunk = response.read(256 * 1024)
                    if not chunk:
                        break
                    output.write(chunk)
                    current += len(chunk)
                    if progress_listener is not None:
                        progress_listener.onProgress(current, total)
                        if progress_listener.isCancelled():
                            raise RuntimeError("Transfer cancelled by user.")
            os.replace(temporary_path, target_path)
            return json.dumps({
                "ok": True,
                "path": target_path,
                "file_name": os.path.basename(target_path),
                "bytes": current,
            })
    except Exception as exc:
        if temporary_path and os.path.exists(temporary_path):
            try:
                os.remove(temporary_path)
            except OSError:
                pass
        log.exception("Direct URL download failed")
        return json.dumps({"ok": False, "error": str(exc)})


def upload_to_saved_messages(raw_json, file_path, progress_listener=None):
    """Upload a local file to the authenticated user's Saved Messages."""
    try:
        api_id, api_hash, session = _session_config(raw_json)
        if not os.path.isfile(file_path):
            raise ValueError("The selected local file does not exist.")
        from pyrogram import Client

        async def _upload():
            client = Client(
                name="mlb_android_user", api_id=api_id, api_hash=api_hash,
                session_string=session, in_memory=True, no_updates=True,
                max_concurrent_transmissions=2,
            )
            try:
                await client.start()
                me = await client.get_me()
                sent = await client.send_document(
                    me.id,
                    file_path,
                    progress=_progress_callback(progress_listener),
                )
                return {
                    "ok": True,
                    "message_id": sent.id,
                    "file_name": os.path.basename(file_path),
                }
            finally:
                if client.is_connected:
                    await client.stop()

        return json.dumps(asyncio.run(_upload()))
    except Exception as exc:
        log.exception("Telegram upload failed")
        return json.dumps({"ok": False, "error": str(exc)})
