#!/system/bin/sh

# Clear active persistent overrides before deleting the backend and its saved configuration.
MODDIR="${0%/*}"
slot=0
while [ "$slot" -le 3 ]; do
  "$MODDIR/nrfrctl" reset "$slot" >/dev/null 2>&1 || true
  slot=$((slot + 1))
done

rm -rf /data/adb/nrfr
