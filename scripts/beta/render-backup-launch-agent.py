#!/usr/bin/env python3
"""Print the macOS LaunchAgent plist for a daily Salus MySQL backup."""

import argparse
from datetime import datetime
import os
from pathlib import Path
import plistlib
import sys


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--at", default="03:00", metavar="HH:MM", help="Local time (default: 03:00)")
    args = parser.parse_args()
    try:
        run_at = datetime.strptime(args.at, "%H:%M").time()
    except ValueError:
        parser.error("--at must be a valid local time in HH:MM format")

    home = Path.home()
    support = home / "Library/Application Support/Salus"
    logs = home / "Library/Logs/Salus"
    key = Path(os.environ.get("BACKUP_KEY_FILE") or home / ".salus-backup.key").expanduser().absolute()
    backups = Path(os.environ.get("BACKUP_DIR") or home / "salus-backups").expanduser().absolute()
    plistlib.dump({
        "Label": "com.salus.mysql-backup",
        "ProgramArguments": ["/bin/bash", str(support / "backup-mysql.sh")],
        "StartCalendarInterval": {"Hour": run_at.hour, "Minute": run_at.minute},
        "EnvironmentVariables": {
            "PATH": "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin",
            "DOCKER_CONTEXT": "desktop-linux",
            "BACKUP_KEY_FILE": str(key),
            "BACKUP_DIR": str(backups),
        },
        "Umask": 0o077,
        "StandardOutPath": str(logs / "mysql-backup.log"),
        "StandardErrorPath": str(logs / "mysql-backup-error.log"),
    }, sys.stdout.buffer)


if __name__ == "__main__":
    main()
