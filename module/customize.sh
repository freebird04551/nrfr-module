#!/system/bin/sh

ui_print "***************************************"
ui_print " Nrfr Root v0.4.8"
ui_print " KernelSU / APatch CarrierConfig module"
ui_print "***************************************"

API_LEVEL="$(getprop ro.build.version.sdk)"
if [ -z "$API_LEVEL" ] || [ "$API_LEVEL" -lt 30 ]; then
  abort "! Nrfr Root requires Android 11 (API 30) or newer"
fi

if [ "$KSU" != "true" ] && [ "$APATCH" != "true" ]; then
  abort "! This build supports KernelSU and APatch only"
fi

mkdir -p /data/adb/nrfr
chmod 700 /data/adb/nrfr

set_perm "$MODPATH/nrfrctl" 0 0 0755
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm "$MODPATH/bin/nrfr.dex" 0 0 0644

ui_print "- Root backend installed"
ui_print "- Open WebUI after reboot to configure each SIM"
