"""Android-local transfer bridge for the MLTB-compatible Telegram runtime.

All work executes inside the Android app process. No remote application server is used.
"""
import asyncio
import json
import logging
import math
import os
import re
import tempfile
from email.message import Message
from urllib.parse import unquote, urlsplit
from urllib.error import HTTPError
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
    """Stream an HTTP(S) URL to app storage and resume a partial file using HTTP Range."""
    try:
        original_url = url.strip()
        parsed = urlsplit(original_url)
        if parsed.scheme not in ("http", "https") or not parsed.hostname:
            raise ValueError("Enter a direct HTTP or HTTPS download URL.")
        os.makedirs(destination, exist_ok=True)
        request = Request(original_url, headers={"User-Agent": "MLB-Android/0.4"})

        # Get the output name from a metadata-only request when possible. If HEAD
        # is unsupported, the GET response below supplies the filename.
        filename = unquote(os.path.basename(parsed.path)) or "download.bin"
        target_path = os.path.join(destination, _safe_filename(filename))
        partial_path = target_path + ".part"
        metadata_path = partial_path + ".json"

        metadata = {}
        if os.path.isfile(metadata_path):
            try:
                with open(metadata_path, "r", encoding="utf-8") as meta_file:
                    metadata = json.load(meta_file)
            except Exception:
                metadata = {}

        offset = 0
        if os.path.isfile(partial_path) and metadata.get("url") == original_url:
            offset = os.path.getsize(partial_path)
        else:
            if os.path.exists(partial_path):
                os.remove(partial_path)
            if os.path.exists(metadata_path):
                os.remove(metadata_path)

        headers = {"User-Agent": "MLB-Android/0.4"}
        if offset > 0:
            headers["Range"] = "bytes={}-".format(offset)
            validator = metadata.get("etag") or metadata.get("last_modified")
            if validator:
                headers["If-Range"] = validator

        request = Request(original_url, headers=headers)
        try:
            response_context = urlopen(request, timeout=30)
        except HTTPError as http_error:
            if http_error.code == 416 and offset > 0:
                unsatisfied_range = re.fullmatch(
                    r"bytes \\*/(\\d+)",
                    http_error.headers.get("Content-Range", "").strip(),
                )
                remote_size = int(unsatisfied_range.group(1)) if unsatisfied_range else -1
                remote_etag = http_error.headers.get("ETag")
                remote_modified = http_error.headers.get("Last-Modified")
                validator_matches = (
                    bool(metadata.get("etag")) and remote_etag == metadata.get("etag")
                ) or (
                    bool(metadata.get("last_modified"))
                    and remote_modified == metadata.get("last_modified")
                )
                http_error.close()
                if remote_size == offset and validator_matches:
                    os.replace(partial_path, target_path)
                    if os.path.exists(metadata_path):
                        os.remove(metadata_path)
                    return json.dumps({
                        "ok": True,
                        "path": target_path,
                        "file_name": os.path.basename(target_path),
                        "bytes": offset,
                        "resumed_from": offset,
                    })

                # An unvalidated or stale partial must never be reported as complete.
                if os.path.exists(partial_path):
                    os.remove(partial_path)
                if os.path.exists(metadata_path):
                    os.remove(metadata_path)
                return download_direct_url(original_url, destination, progress_listener)
            raise

        with response_context as response:
            status = getattr(response, "status", response.getcode())
            content_range = response.headers.get("Content-Range", "")
            range_match = re.match(r"bytes (\d+)-(\d+)/(\d+|\*)", content_range)

            # The server may ignore Range and return a fresh 200 response.
            if offset > 0 and status != 206:
                offset = 0
            elif offset > 0 and (not range_match or int(range_match.group(1)) != offset):
                raise RuntimeError("Server returned an invalid byte range; partial download was kept.")

            disposition = Message()
            disposition["content-disposition"] = response.headers.get("Content-Disposition", "")
            response_filename = disposition.get_filename()
            if response_filename:
                new_name = _safe_filename(response_filename)
                if new_name != os.path.basename(target_path):
                    target_path = os.path.join(destination, new_name)
                    partial_path = target_path + ".part"
                    metadata_path = partial_path + ".json"
                    # A resumed response must not silently change its destination name.
                    if offset > 0:
                        raise RuntimeError("Server filename changed during a resumed download.")

            if range_match and range_match.group(3) != "*":
                total = int(range_match.group(3))
            else:
                content_length = int(response.headers.get("Content-Length") or 0)
                total = offset + content_length if content_length > 0 else 0

            new_metadata = {
                "url": original_url,
                "etag": response.headers.get("ETag"),
                "last_modified": response.headers.get("Last-Modified"),
            }
            with open(metadata_path, "w", encoding="utf-8") as meta_file:
                json.dump(new_metadata, meta_file)

            current = offset
            if progress_listener is not None:
                progress_listener.onProgress(current, total)

            mode = "ab" if offset > 0 else "wb"
            with open(partial_path, mode) as output:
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

            if total > 0 and current != total:
                raise RuntimeError(
                    "Download ended at {} of {} bytes. Partial data is saved for retry.".format(current, total)
                )

        os.replace(partial_path, target_path)
        if os.path.exists(metadata_path):
            os.remove(metadata_path)
        return json.dumps({
            "ok": True,
            "path": target_path,
            "file_name": os.path.basename(target_path),
            "bytes": current,
            "resumed_from": offset,
        })
    except Exception as exc:
        log.exception("Direct URL download failed")
        return json.dumps({"ok": False, "error": str(exc)})


def upload_to_saved_messages(raw_json, file_path, progress_listener=None):
    """Upload a file to Saved Messages, splitting files over 1800 MiB into parts."""
    try:
        api_id, api_hash, session = _session_config(raw_json)
        if not os.path.isfile(file_path):
            raise ValueError("The selected local file does not exist.")
        from pyrogram import Client

        file_size = os.path.getsize(file_path)
        part_size = 1800 * 1024 * 1024
        filename = os.path.basename(file_path)

        async def _upload():
            client = Client(
                name="mlb_android_user", api_id=api_id, api_hash=api_hash,
                session_string=session, in_memory=True, no_updates=True,
                max_concurrent_transmissions=2,
            )
            try:
                await client.start()
                me = await client.get_me()

                if file_size <= part_size:
                    sent = await client.send_document(
                        me.id,
                        file_path,
                        progress=_progress_callback(progress_listener),
                    )
                    return {
                        "ok": True,
                        "message_id": sent.id,
                        "file_name": filename,
                        "parts": 1,
                    }

                total_parts = int(math.ceil(file_size / float(part_size)))
                sent_bytes = 0
                sent_message_ids = []
                with tempfile.TemporaryDirectory(prefix="mlb_upload_parts_") as temp_dir:
                    with open(file_path, "rb") as source:
                        for part_number in range(1, total_parts + 1):
                            part_path = os.path.join(
                                temp_dir, "{}.part{:03d}".format(filename, part_number)
                            )
                            remaining = part_size
                            written = 0
                            with open(part_path, "wb") as part_file:
                                while remaining > 0:
                                    if progress_listener is not None and progress_listener.isCancelled():
                                        raise RuntimeError("Transfer cancelled by user.")
                                    chunk = source.read(min(1024 * 1024, remaining))
                                    if not chunk:
                                        break
                                    part_file.write(chunk)
                                    written += len(chunk)
                                    remaining -= len(chunk)

                            if written == 0:
                                break

                            base_offset = sent_bytes

                            def part_progress(current, total, *_args):
                                if progress_listener is not None:
                                    progress_listener.onProgress(base_offset + int(current), file_size)
                                    if progress_listener.isCancelled():
                                        raise RuntimeError("Transfer cancelled by user.")

                            caption = "{} — part {}/{}".format(filename, part_number, total_parts)
                            sent = await client.send_document(
                                me.id,
                                part_path,
                                caption=caption,
                                progress=part_progress,
                            )
                            sent_message_ids.append(sent.id)
                            sent_bytes += written
                            if progress_listener is not None:
                                progress_listener.onProgress(sent_bytes, file_size)

                if sent_bytes != file_size:
                    raise RuntimeError("Multipart upload ended before all bytes were sent.")
                return {
                    "ok": True,
                    "message_id": sent_message_ids[-1] if sent_message_ids else None,
                    "file_name": filename,
                    "parts": len(sent_message_ids),
                    "message_ids": sent_message_ids,
                }
            finally:
                if client.is_connected:
                    await client.stop()

        return json.dumps(asyncio.run(_upload()))
    except Exception as exc:
        log.exception("Telegram upload failed")
        return json.dumps({"ok": False, "error": str(exc)})
