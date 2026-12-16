#!/bin/sh
# Menjadwalkan backup.sh dengan supercronic (BACKUP_CRON, bawaan 02:30 WIB = 19:30 UTC).
# Berjalan sebagai uid 1000 (bukan root). supercronic meneruskan environment container ke job,
# jadi tidak ada salinan PG*/BACKUP_* di berkas; crontab ditulis ke /tmp.
set -eu
SCHEDULE="${BACKUP_CRON:-30 19 * * *}"
CRONTAB=/tmp/backup.crontab
echo "$SCHEDULE /usr/local/bin/backup.sh" > "$CRONTAB"
echo "Cadangan dijadwalkan: $SCHEDULE (UTC)"
exec supercronic -passthrough-logs "$CRONTAB"
