"""Keep Naver result titles paired with their own detail-page URLs."""

from pathlib import Path


engine = Path("/usr/local/searxng/searx/engines/naver.py")
source = engine.read_text(encoding="utf-8")
first_link = (
    ".//a[starts-with(@href, 'http') and not(contains(@href, 'keep.naver.com'))]/@href"
)
title_link = (
    ".//span[contains(@class, 'sds-comps-text-type-headline1')]"
    "/ancestor::a[starts-with(@href, 'http') and not(contains(@href, 'keep.naver.com'))][1]/@href"
)
# The first link in a result card now points to the publisher's home page.
# The container may restart with the fix already applied.
if source.count(first_link) == 1 and title_link not in source:
    engine.write_text(source.replace(first_link, title_link), encoding="utf-8")
elif first_link in source or source.count(title_link) != 1:
    raise SystemExit("Naver result parser changed. Review the title link selector.")

# The upstream image ships bytecode that Python can load without checking the source.
for cached_engine in (engine.parent / "__pycache__").glob("naver.*.pyc"):
    cached_engine.unlink()
