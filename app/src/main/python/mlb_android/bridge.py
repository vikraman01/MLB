"""Minimal Android entry point for the MLTB-compatible Telegram runtime.

This deliberately starts with the same Pyrogram-compatible client family used
by upstream MLTB (Kurigram). The Android UI calls these functions directly;
there is no Telegram bot command server.
"""
import asyncio
import json
import logging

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
    import re
    parsed = urlparse(link.strip())
    if parsed.scheme not in ("http", "https") or parsed.netloc.lower() not in ("t.me", "www.t.me", "telegram.me", "www.telegram.me"):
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


def download_telegram_message(raw_json, link, destination):
    """Port of MLTB's Telegram download path using the embedded client."""
    try:
        api_id, api_hash, session = _session_config(raw_json)
        chat_id, message_id = _parse_telegram_message_link(link)
        import os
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
                result = await client.download_media(message, file_name=os.path.join(destination, ""))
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


def upload_to_saved_messages(raw_json, file_path):
    """Leech a local file to the authenticated user's Saved Messages."""
    try:
        api_id, api_hash, session = _session_config(raw_json)
        import os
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
                sent = await client.send_document(me.id, file_path)
                return {"ok": True, "message_id": sent.id, "file_name": os.path.basename(file_path)}
            finally:
                if client.is_connected:
                    await client.stop()

        return json.dumps(asyncio.run(_upload()))
    except Exception as exc:
        log.exception("Telegram upload failed")
        return json.dumps({"ok": False, "error": str(exc)})
