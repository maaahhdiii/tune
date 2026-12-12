"""Structured, secret-free logging.

Every log line is one JSON object (time, level, logger, message, plus extras). A filter masks
anything that looks like a credential before it is written: Subsonic tokens/salts and passwords
in query strings, API keys, bearer tokens, refresh tokens and cookies.
"""
import json
import logging
import re

_PATTERNS = [
    (re.compile(r"(?i)([?&;\s](?:t|s|p|token|apikey|api_key|password|refresh_token|access_token|code|code_verifier)=)[^&\s\"']+"), r"\1***"),
    (re.compile(r"(?i)(bearer\s+)[a-z0-9._~+/=-]+"), r"\1***"),
    (re.compile(r"(?i)(x-api-key['\"]?\s*[:=]\s*['\"]?)[a-z0-9]+"), r"\1***"),
    (re.compile(r"(?i)((?:\"|')?(?:refreshToken|accessToken|refresh_token|access_token|password|apikey)(?:\"|')?\s*[:=]\s*(?:\"|'))[^\"']+"), r"\1***"),
    (re.compile(r"(?i)(tune_sid=)[^;\s]+"), r"\1***"),
    (re.compile(r"\beyJ[a-zA-Z0-9_-]{8,}\.[a-zA-Z0-9_-]{8,}\.[a-zA-Z0-9_-]{8,}\b"), "***jwt***"),
]


def redact(text: str) -> str:
    for pattern, repl in _PATTERNS:
        text = pattern.sub(repl, text)
    return text


class JsonFormatter(logging.Formatter):
    _std = set(vars(logging.LogRecord("", 0, "", 0, "", (), None))) | {"message", "asctime"}

    def format(self, record: logging.LogRecord) -> str:
        out = {"time": self.formatTime(record, "%Y-%m-%dT%H:%M:%S%z"), "level": record.levelname,
               "logger": record.name, "message": redact(record.getMessage())}
        for k, v in vars(record).items():
            if k not in self._std and not k.startswith("_"):
                out[k] = redact(str(v)) if not isinstance(v, (int, float, bool)) else v
        if record.exc_info:
            out["error"] = redact(self.formatException(record.exc_info))[-4000:]
        return json.dumps(out, ensure_ascii=False, default=str)


def setup() -> None:
    handler = logging.StreamHandler()
    handler.setFormatter(JsonFormatter())
    root = logging.getLogger()
    root.handlers[:] = [handler]
    root.setLevel(logging.INFO)
    for name in ("uvicorn", "uvicorn.error", "uvicorn.access"):
        lg = logging.getLogger(name)
        lg.handlers[:] = []
        lg.propagate = True
    # httpx logs full request URLs (which can hold Subsonic tokens); keep it quiet anyway.
    logging.getLogger("httpx").setLevel(logging.WARNING)
    logging.getLogger("httpcore").setLevel(logging.WARNING)
    logging.getLogger("apscheduler").setLevel(logging.WARNING)
