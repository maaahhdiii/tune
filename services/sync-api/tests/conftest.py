import os

# Settings the app reads lazily; tests never talk to a real server with these.
os.environ.setdefault("DATABASE_URL", "postgresql://unused/unused")
os.environ.setdefault("SPOTIFY_CLIENT_ID", "test-client")
os.environ.setdefault("PUBLIC_URL", "https://music.example.ts.net")
os.environ.setdefault("TOKEN_ENCRYPTION_KEY", "Zm9vYmFyYmF6cXV4MTIzNDU2Nzg5MDEyMzQ1Njc4OTA=")
