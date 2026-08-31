#!/system/bin/sh

MODDIR="${0%/*}"
STATE_DIR="/data/adb/nrfr"
LOG_FILE="$STATE_DIR/service.log"

mkdir -p "$STATE_DIR"
chmod 700 "$STATE_DIR"

if [ -f "$LOG_FILE" ] && [ "$(wc -c < "$LOG_FILE")" -gt 262144 ]; then
  mv -f "$LOG_FILE" "$LOG_FILE.old"
fi

exec >>"$LOG_FILE" 2>&1
echo "$(date '+%F %T') Nrfr Root service starting"

until [ "$(getprop sys.boot_completed)" = "1" ]; do
  sleep 5
done

apply_saved_with_retry() {
  attempt=1
  while [ "$attempt" -le 12 ]; do
    if "$MODDIR/nrfrctl" apply-saved; then
      return 0
    fi
    echo "$(date '+%F %T') apply-saved attempt $attempt failed"
    attempt=$((attempt + 1))
    sleep 5
  done
  return 1
}

apply_saved_with_retry
last_signature="$("$MODDIR/nrfrctl" slot-signature 2>/dev/null)"

while true; do
  signature="$("$MODDIR/nrfrctl" slot-signature 2>/dev/null)"
  if [ -n "$signature" ] && [ "$signature" != "$last_signature" ]; then
    echo "$(date '+%F %T') subscription mapping changed: $signature"
    "$MODDIR/nrfrctl" apply-saved
    last_signature="$signature"
  fi
  sleep 60
done
