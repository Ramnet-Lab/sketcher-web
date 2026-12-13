"""Private local .env loader (gitignored). Never logs or prints secret values."""
from __future__ import annotations

import os
from pathlib import Path


def get_gemini_api_key(explicit_key: str | None = None) -> str | None:
    if explicit_key:
        return explicit_key
    env_val = os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY")
    if env_val:
        return env_val.strip()

    # Check gitignored repo-root .env only
    repo_env = Path(__file__).resolve().parent.parent / ".env"
    if not repo_env.exists():
        return None
    for raw_line in repo_env.read_text(encoding="utf-8-sig").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        k = k.strip()
        if k in ("GEMINI_API_KEY", "GOOGLE_API_KEY"):
            val = v.strip().strip('"').strip("'")
            if val:
                return val
    return None
