"""Signs the assistant eval in to a Venusta server, for `bench/run.py --server-session`.

Use a test account on your own server, not your personal account: the eval opens chat sessions
with a made-up ledger. The password is read without echo and is not stored. The file keeps the
server address and a refresh token, which the eval replaces on each use.
"""

from __future__ import annotations

import argparse
import getpass
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_FILE = ROOT / "var/bench/server-session.json"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("server", help="the server address, for example https://venusta.your-tailnet.ts.net")
    parser.add_argument("username")
    parser.add_argument("--out", type=Path, default=DEFAULT_FILE)
    args = parser.parse_args()

    server = args.server.rstrip("/")
    if not server.startswith("https://") and not server.startswith(("http://127.0.0.1", "http://localhost")):
        sys.exit("Use the server's https:// address. Plain http is allowed only on this computer.")
    password = getpass.getpass(f"Password for {args.username}: ")
    body = json.dumps({"username": args.username, "password": password, "deviceName": "Venusta eval"}).encode()
    request = urllib.request.Request(f"{server}/v1/auth/login", data=body, method="POST",
                                     headers={"Content-Type": "application/json", "Accept": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=15) as response:
            tokens = json.load(response)
    except urllib.error.HTTPError as error:
        sys.exit(f"Sign-in failed: HTTP {error.code} {error.read().decode(errors='replace')[:200]}")
    except urllib.error.URLError as error:
        sys.exit(f"The server did not answer: {error.reason}")

    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps({"server": server, "refreshToken": tokens["refreshToken"]}))
    os.chmod(args.out, 0o600)
    print(f"Signed in as {tokens['user']['username']}. Saved {args.out.relative_to(ROOT) if args.out.is_relative_to(ROOT) else args.out}.")


if __name__ == "__main__":
    main()
