"""Minimal Spotify Web API client: auth, throttling, retries, pagination."""
import logging
import time
from collections.abc import Iterator

import httpx

from .oauth import API_URL, TokenManager

log = logging.getLogger(__name__)


class SpotifyError(Exception):
    def __init__(self, status: int, url: str, body: str):
        super().__init__(f"Spotify API {status} for {url.split('?')[0]}: {body[:200]}")
        self.status = status
        self.url = url
        try:
            import json
            self.message = (json.loads(body).get("error") or {}).get("message") or ""
        except (ValueError, AttributeError):
            self.message = ""


class SpotifyClient:
    MIN_INTERVAL = 0.35      # ~3 requests/second, well below Spotify's limits
    MAX_ATTEMPTS = 6

    def __init__(self, tokens: TokenManager | None = None):
        self.tokens = tokens or TokenManager()
        self.http = httpx.Client(timeout=30)
        self._last_call = 0.0
        self.calls = 0

    def close(self) -> None:
        self.http.close()

    def _throttle(self) -> None:
        wait = self._last_call + self.MIN_INTERVAL - time.monotonic()
        if wait > 0:
            time.sleep(wait)
        self._last_call = time.monotonic()

    def get(self, url: str, params: dict | None = None) -> dict:
        if not url.startswith("http"):
            url = API_URL + url
        refreshed = False
        for attempt in range(self.MAX_ATTEMPTS):
            self._throttle()
            try:
                r = self.http.get(url, params=params, headers={
                    "Authorization": f"Bearer {self.tokens.access_token(force_refresh=refreshed)}"})
            except httpx.TransportError as e:
                log.warning("network error %s (attempt %d): %s", url, attempt + 1, e)
                time.sleep(2 ** attempt)
                continue
            self.calls += 1
            if r.status_code == 401 and not refreshed:
                refreshed = True
                continue
            if r.status_code == 429:
                wait = min(int(r.headers.get("Retry-After", "5")), 300) + 1
                log.warning("rate limited, sleeping %ss", wait)
                time.sleep(wait)
                continue
            if r.status_code >= 500:
                time.sleep(2 ** attempt)
                continue
            if r.status_code >= 400:
                raise SpotifyError(r.status_code, url, r.text)
            return r.json()
        raise SpotifyError(0, url, "giving up after retries")

    def paginate(self, url: str, params: dict | None = None, key: str | None = None) -> Iterator[dict]:
        """Follows `next` links. `key` selects a wrapped paging object (e.g. 'artists')."""
        while url:
            data = self.get(url, params)
            page = data[key] if key else data
            yield from page.get("items") or []
            url = page.get("next")
            params = None   # `next` already contains the query string
