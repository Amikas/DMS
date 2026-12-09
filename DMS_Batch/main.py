import argparse
from dataclasses import dataclass
from datetime import datetime
from fnmatch import fnmatchcase
import logging
import os
from pathlib import Path
import shutil
import signal
from uuid import uuid4
from zoneinfo import ZoneInfo

from apscheduler.schedulers.blocking import BlockingScheduler
from apscheduler.triggers.cron import CronTrigger
from lxml import etree
import psycopg

LOGGER = logging.getLogger(__name__)
SCHEMA = etree.XMLSchema(etree.parse(str(Path(__file__).with_name("access-logs.xsd"))))
IMPORT_LOCK = 617237006

CREATE_TABLE = """
    CREATE TABLE IF NOT EXISTS external_access_logs (
        source text NOT NULL,
        event_id text NOT NULL,
        document_ref text NOT NULL,
        action text NOT NULL,
        occurred_at timestamptz NOT NULL,
        source_file text NOT NULL,
        PRIMARY KEY (source, event_id)
    )
"""
INSERT_EVENT = """
    INSERT INTO external_access_logs
        (source, event_id, document_ref, action, occurred_at, source_file)
    VALUES (%s, %s, %s, %s, %s, %s)
    ON CONFLICT (source, event_id) DO NOTHING
"""


@dataclass(frozen=True)
class Settings:
    input_dir: Path
    archive_dir: Path
    pattern: str
    disposition: str

    @classmethod
    def from_env(cls):
        settings = cls(
            Path(os.getenv("BATCH_INPUT_DIR", "/batch/inbox")).resolve(),
            Path(os.getenv("BATCH_ARCHIVE_DIR", "/batch/archive")).resolve(),
            os.getenv("BATCH_FILENAME_PATTERN", "access-*.xml"),
            os.getenv("BATCH_PROCESSED_FILES", "archive"),
        )
        if settings.disposition not in {"archive", "delete"}:
            raise ValueError("BATCH_PROCESSED_FILES must be archive or delete")
        if not settings.pattern or "/" in settings.pattern:
            raise ValueError("BATCH_FILENAME_PATTERN must be a non-empty filename glob")
        if settings.disposition == "archive" and settings.input_dir == settings.archive_dir:
            raise ValueError("Input and archive directories must differ")
        settings.input_dir.mkdir(parents=True, exist_ok=True)
        if settings.disposition == "archive":
            settings.archive_dir.mkdir(parents=True, exist_ok=True)
        return settings


def read_events(path):
    parser = etree.XMLParser(resolve_entities=False, load_dtd=False, no_network=True)
    tree = etree.parse(str(path), parser)
    if tree.docinfo.doctype:
        raise ValueError("Document type declarations are not allowed")
    SCHEMA.assertValid(tree)
    root = tree.getroot()
    source = root.attrib["source"].strip()
    events = []
    for access in root:
        if access.tag != "access":
            continue
        timestamp = datetime.fromisoformat(access.attrib["occurred-at"].strip())
        if timestamp.utcoffset() is None:
            raise ValueError("occurred-at must include Z or a UTC offset")
        events.append((
            source, access.attrib["id"].strip(), access.attrib["document-ref"].strip(),
            access.attrib["action"].strip(), timestamp, path.name,
        ))
    return events


def finish_file(path, settings):
    if settings.disposition == "delete":
        path.unlink()
        return
    destination = settings.archive_dir / path.name
    if destination.exists():
        # Keep both originals when a source reuses a filename.
        revision_dir = settings.archive_dir / uuid4().hex
        revision_dir.mkdir()
        destination = revision_dir / path.name
    shutil.move(path, destination)


def import_files(settings):
    failures = 0
    with psycopg.connect(autocommit=True, connect_timeout=10) as connection:
        # The session lock covers file handling in scheduled and manual runs.
        connection.execute("SELECT pg_advisory_lock(%s)", (IMPORT_LOCK,))
        connection.execute(CREATE_TABLE)
        for path in sorted(settings.input_dir.iterdir()):
            if not fnmatchcase(path.name, settings.pattern) or path.is_symlink() or not path.is_file():
                continue
            try:
                events = read_events(path)
                with connection.transaction(), connection.cursor() as cursor:
                    cursor.executemany(INSERT_EVENT, events)
                    inserted = cursor.rowcount
                finish_file(path, settings)
                LOGGER.info("%s: %d inserted, %d already present", path.name, inserted, len(events) - inserted)
            except (OSError, etree.LxmlError, ValueError, psycopg.Error) as error:
                failures += 1
                LOGGER.error("%s: %s", path.name, error)
    return failures


def main():
    parser = argparse.ArgumentParser(description="Import external XML access logs into PostgreSQL")
    parser.add_argument("--once", action="store_true", help="Run the same import immediately and exit")
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    settings = Settings.from_env()
    if args.once:
        return int(import_files(settings) > 0)

    timezone = ZoneInfo(os.getenv("BATCH_TIMEZONE", "Europe/Vienna"))
    schedule = os.getenv("BATCH_CRON", "0 1 * * *")
    trigger = CronTrigger.from_crontab(schedule, timezone=timezone)
    scheduler = BlockingScheduler(timezone=timezone)
    scheduler.add_job(import_files, trigger, args=[settings], max_instances=1)
    signal.signal(signal.SIGTERM, lambda *_: scheduler.shutdown())
    LOGGER.info("Scheduled import for %s (%s), matching %s in %s",
                schedule, timezone, settings.pattern, settings.input_dir)
    try:
        scheduler.start()
    except KeyboardInterrupt:
        scheduler.shutdown()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
