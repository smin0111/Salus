#!/usr/bin/env python3
"""Check the age and checksum of the newest encrypted MySQL backup."""

import argparse
import hashlib
import os
from pathlib import Path
import re
from stat import S_ISREG
import sys
from time import time


def check_backup(directory: Path, max_age_hours: int) -> str:
    newest = None
    for path in directory.iterdir():
        if not path.match("salus-mysql-*.sql.gz.enc"):
            continue
        try:
            info = path.lstat()
        except FileNotFoundError:
            continue  # Retention may remove an older archive during the scan.
        if S_ISREG(info.st_mode):
            candidate = (info.st_mtime, path, info.st_size)
            if newest is None or candidate > newest:
                newest = candidate
    if newest is None:
        raise ValueError("확인할 암호화 백업이 없습니다.")

    modified_at, archive, size = newest
    age_hours = (time() - modified_at) / 3600
    if not 0 <= age_hours <= max_age_hours:
        raise ValueError(f"최신 백업 시각이 점검 범위를 벗어났습니다. 경과 {age_hours:.1f}시간, 허용 {max_age_hours}시간.")
    if size == 0:
        raise ValueError("최신 백업 파일이 비어 있습니다.")

    checksum = archive.with_suffix(".enc.sha256")
    if not S_ISREG(checksum.lstat().st_mode):
        raise ValueError("최신 백업의 체크섬이 일반 파일이 아닙니다.")
    with checksum.open("rb") as source:
        expected = source.read(66).removesuffix(b"\n")
    if not re.fullmatch(rb"[0-9a-f]{64}", expected):
        raise ValueError("최신 백업의 체크섬 형식이 올바르지 않습니다.")

    digest = hashlib.sha256()
    with archive.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    if digest.hexdigest().encode("ascii") != expected:
        raise ValueError("최신 백업의 체크섬이 일치하지 않습니다.")
    return f"{archive.name} 체크섬 일치, 파일 수정 후 {age_hours:.1f}시간"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--max-age-hours", type=int, default=24)
    args = parser.parse_args()
    if args.max_age_hours < 1:
        parser.error("--max-age-hours must be at least 1")

    directory = Path(os.environ.get("BACKUP_DIR") or Path.home() / "salus-backups")
    try:
        result = check_backup(directory, args.max_age_hours)
    except FileNotFoundError:
        print("[중단] 백업 디렉터리 또는 최신 백업의 파일 쌍이 없습니다.", file=sys.stderr)
        return 1
    except OSError as error:
        print(f"[중단] 백업 파일을 읽지 못했습니다. {error.strerror}", file=sys.stderr)
        return 1
    except ValueError as error:
        print(f"[중단] {error}", file=sys.stderr)
        return 1
    print(f"[확인] {result}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
