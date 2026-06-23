#!/usr/bin/env python3

import json
import sys
from datetime import datetime
from zoneinfo import ZoneInfo


SERVER_INFO = {
    "name": "local-time-server",
    "version": "1.0.0",
}

TOOLS = [
    {
        "name": "get_current_time",
        "description": "Get current time in a specific IANA timezone",
        "inputSchema": {
            "type": "object",
            "properties": {
                "timezone": {
                    "type": "string",
                    "description": "IANA timezone, for example Europe/Moscow or America/New_York",
                }
            },
            "required": ["timezone"],
        },
    },
    {
        "name": "convert_time",
        "description": "Convert time between two IANA timezones",
        "inputSchema": {
            "type": "object",
            "properties": {
                "source_timezone": {"type": "string"},
                "target_timezone": {"type": "string"},
                "time": {
                    "type": "string",
                    "description": "Time in HH:MM 24-hour format",
                },
            },
            "required": ["source_timezone", "target_timezone", "time"],
        },
    },
]


def write_message(message):
    sys.stdout.write(json.dumps(message, ensure_ascii=True) + "\n")
    sys.stdout.flush()


def error_response(request_id, code, message):
    return {
        "jsonrpc": "2.0",
        "id": request_id,
        "error": {
            "code": code,
            "message": message,
        },
    }


def success_response(request_id, result):
    return {
        "jsonrpc": "2.0",
        "id": request_id,
        "result": result,
    }


def format_time(timezone_name):
    zone = ZoneInfo(timezone_name)
    now = datetime.now(zone)
    return {
        "timezone": timezone_name,
        "datetime": now.isoformat(timespec="seconds"),
        "day_of_week": now.strftime("%A"),
        "is_dst": bool(now.dst()),
    }


def convert_time(source_timezone, target_timezone, time_text):
    zone_from = ZoneInfo(source_timezone)
    zone_to = ZoneInfo(target_timezone)
    parsed = datetime.strptime(time_text, "%H:%M")
    now = datetime.now(zone_from)
    source_value = datetime(
        year=now.year,
        month=now.month,
        day=now.day,
        hour=parsed.hour,
        minute=parsed.minute,
        tzinfo=zone_from,
    )
    target_value = source_value.astimezone(zone_to)
    return {
        "source": {
            "timezone": source_timezone,
            "datetime": source_value.isoformat(timespec="seconds"),
            "day_of_week": source_value.strftime("%A"),
            "is_dst": bool(source_value.dst()),
        },
        "target": {
            "timezone": target_timezone,
            "datetime": target_value.isoformat(timespec="seconds"),
            "day_of_week": target_value.strftime("%A"),
            "is_dst": bool(target_value.dst()),
        },
    }


def handle_tool_call(name, arguments):
    if name == "get_current_time":
        timezone_name = arguments.get("timezone")
        if not timezone_name:
            raise ValueError("Missing required argument: timezone")
        result = format_time(timezone_name)
    elif name == "convert_time":
        source_timezone = arguments.get("source_timezone")
        target_timezone = arguments.get("target_timezone")
        time_text = arguments.get("time")
        if not source_timezone or not target_timezone or not time_text:
            raise ValueError("Missing required arguments for convert_time")
        result = convert_time(source_timezone, target_timezone, time_text)
    else:
        raise ValueError(f"Unknown tool: {name}")

    return {
        "content": [
            {
                "type": "text",
                "text": json.dumps(result, ensure_ascii=True, indent=2),
            }
        ],
        "structuredContent": result,
        "isError": False,
    }


def main():
    for raw_line in sys.stdin:
        line = raw_line.strip()
        if not line:
            continue

        try:
            message = json.loads(line)
        except json.JSONDecodeError as exc:
            write_message(error_response(None, -32700, f"Parse error: {exc.msg}"))
            continue

        method = message.get("method")
        request_id = message.get("id")
        params = message.get("params") or {}

        try:
            if method == "initialize":
                protocol_version = params.get("protocolVersion", "2025-06-18")
                write_message(
                    success_response(
                        request_id,
                        {
                            "protocolVersion": protocol_version,
                            "capabilities": {
                                "tools": {},
                            },
                            "serverInfo": SERVER_INFO,
                        },
                    )
                )
            elif method == "tools/list":
                write_message(success_response(request_id, {"tools": TOOLS}))
            elif method == "tools/call":
                result = handle_tool_call(params.get("name"), params.get("arguments") or {})
                write_message(success_response(request_id, result))
            elif method == "ping":
                write_message(success_response(request_id, {}))
            elif method == "notifications/initialized":
                continue
            else:
                write_message(error_response(request_id, -32601, f"Method not found: {method}"))
        except Exception as exc:
            write_message(error_response(request_id, -32603, str(exc)))


if __name__ == "__main__":
    main()
