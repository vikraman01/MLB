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
