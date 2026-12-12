"""Postgres connection pool + tiny forward-only migration runner."""
import logging
from contextlib import contextmanager
from pathlib import Path

from psycopg.rows import dict_row
from psycopg_pool import ConnectionPool

log = logging.getLogger(__name__)
MIGRATIONS_DIR = Path(__file__).parent / "migrations"
_pool: ConnectionPool | None = None


def init(dsn: str) -> None:
    global _pool
    _pool = ConnectionPool(dsn, min_size=1, max_size=4,
                           kwargs={"row_factory": dict_row}, open=True)
    _pool.wait(timeout=30)
    migrate()


def close() -> None:
    if _pool is not None:
        _pool.close()


@contextmanager
def conn():
    """One transaction: commits on success, rolls back on exception."""
    assert _pool is not None, "db.init() not called"
    with _pool.connection() as c:
        yield c


def migrate() -> None:
    with conn() as c:
        c.execute("SELECT pg_advisory_xact_lock(724001)")
        c.execute("""CREATE TABLE IF NOT EXISTS schema_migrations (
                       name TEXT PRIMARY KEY,
                       applied_at TIMESTAMPTZ NOT NULL DEFAULT now())""")
        done = {r["name"] for r in c.execute("SELECT name FROM schema_migrations")}
        for f in sorted(MIGRATIONS_DIR.glob("*.sql")):
            if f.name in done:
                continue
            log.info("applying migration %s", f.name)
            c.execute(f.read_text(encoding="utf-8"))
            c.execute("INSERT INTO schema_migrations(name) VALUES (%s)", (f.name,))
