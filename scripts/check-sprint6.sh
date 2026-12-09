#!/bin/sh
set -eu
cd "$(dirname "$0")/.."

base_url=${1:-http://localhost}
timeout=${SPRINT6_TIMEOUT_SECONDS:-300}
pdf='Test Artifacts/pdf-test.pdf'
title='Sprint 6 integration test'
stage='validate test configuration'
id=''

trap 'result=$?; if [ "$result" -ne 0 ]; then
    printf "FAIL: %s (document ID: %s).\n" "$stage" "${id:-unknown}" >&2
fi' EXIT

case "$timeout" in
    ''|*[!0-9]*) exit 1 ;;
esac
test "$timeout" -gt 0

api() {
    curl -fsS --max-time 10 "$@"
}

stage='wait for the API behind nginx'
curl -fsS --max-time 10 --retry 60 --retry-delay 2 --retry-max-time 120 \
    --retry-connrefused "$base_url/api/health" >/dev/null

stage='upload the PDF and verify its metadata'
upload=$(api -F "title=$title" -F "file=@$pdf;type=application/pdf" "$base_url/api/documents")
id=$(printf '%s' "$upload" | jq -er '.id | select(type == "number" and . > 0)')
size=$(wc -c < "$pdf" | tr -d '[:space:]')
key=$(printf '%s' "$upload" | jq -er --arg title "$title" --argjson size "$size" '
    select(.title == $title and .fileName == "pdf-test.pdf" and
           .fileSize == $size and .contentType == "application/pdf")
    | .filePath | select(type == "string" and length > 0)
')

stage='verify that libreFS contains the original PDF bytes'
docker compose exec -T dms-ocr-worker python -c '
import sys
from main import STORAGE_BUCKET, storage

with storage.get_object(Bucket=STORAGE_BUCKET, Key=sys.argv[1])["Body"] as stored_pdf:
    if stored_pdf.read() != sys.stdin.buffer.read():
        sys.exit("Stored PDF differs from the original")
' "$key" < "$pdf"

stage='wait for OCR, the exact search hit, and a summary'
deadline=$(($(date +%s) + timeout))
while :; do
    detail=$(api "$base_url/api/documents/$id")
    matches=$(api "$base_url/api/documents/search?q=Yukon")
    if printf '%s' "$detail" | jq -e --argjson id "$id" --arg key "$key" '
        .id == $id and .filePath == $key and .status == "SUMMARY_GENERATED" and
        ((.ocrText // "") | test("Yukon"; "i")) and
        ((.summary // "") | test("\\S"))
    ' >/dev/null && printf '%s' "$matches" | jq -e --argjson id "$id" '
        any(.[]; .id == $id)
    ' >/dev/null; then
        break
    fi
    if [ "$(date +%s)" -ge "$deadline" ]; then
        printf 'Last document status: %s\n' "$(printf '%s' "$detail" | jq -r '.status')" >&2
        exit 1
    fi
    sleep 2
done

stage='verify that PostgreSQL stores the same summary returned by the API'
saved_summary=$(docker compose exec -T postgres psql -X -U dms -d dms -At \
    -v ON_ERROR_STOP=1 -v "doc_id=$id" <<'SQL'
SELECT to_json(summary) FROM documents WHERE id = :'doc_id';
SQL
)
printf '%s' "$detail" | jq -e --argjson saved "$saved_summary" '.summary == $saved' >/dev/null

stage='delete the successfully tested document'
api -X DELETE "$base_url/api/documents/$id" >/dev/null
printf 'PASS: document %s passed upload, storage, OCR, search, and summary persistence checks.\n' "$id"
