#!/usr/bin/env bash
# Turn off every app on a Wear OS watch that neither OpenWatch nor the watch
# itself needs, so nothing else wakes the watch or spends its battery in the
# background. Nothing is uninstalled: each app is disabled for the user
# (pm disable-user), keeps its data, and comes back with --restore.
#
#   scripts/wear-debloat.sh [--serial <ip:port>] [options]
#
#   --dry-run             show what would be turned off; change nothing
#   --keep <package>      leave this app on (repeatable)
#   --also <package>      turn this app off too (repeatable)
#   --status              list the apps this script turned off
#   --restore [<pkg>...]  turn back on every app this script turned off, or only those named
#   -y, --yes             do not ask before changing anything
#
# Turned off: every app in the watch's app list, every app installed from
# outside the system image, and a few known background services. Left on:
# OpenWatch, settings, the home screen and watch faces, keyboards, Play services
# and the Play Store, phone, messages and emergency, alarms and timers,
# accessibility, device admins, Health Services and the Samsung Health Platform
# OpenWatch reads from. The plan is shown, and asked for, before anything changes.
#
# The apps it turned off are listed on the watch in /data/local/tmp/openwatch-debloat.txt,
# so --restore works from any computer until a factory reset.
# Guide: docs/how-to/wear-os-sideload.md
set -euo pipefail
# shellcheck source=lib/wear-adb.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib/wear-adb.sh"

# Never turned off, whatever asks. The home screens, watch faces, keyboards and
# the rest found on the watch join this list at run time (collect_needed).
declare -A NEEDED=(
    [android]="the system"
    [com.android.shell]="adb itself"
    [com.android.vending]="Play Store, which keeps Play services current"
    [com.google.android.gms]="Play services"
    [com.google.android.gsf]="Play services"
    [com.samsung.android.service.health]="the Health Platform OpenWatch reads"
    [tech.mmarca.openwatch]="OpenWatch"
    [tech.mmarca.openwatch.debug]="OpenWatch"
)

# Names that read as part of the watch: settings, the home screen and watch faces,
# the radios, calls and emergency, alarms, input, accessibility, installers,
# providers, setup and pairing. A match stays on unless --also names it.
PART_OF_THE_WATCH='setting|systemui|sysui|launcher|home|recent|watchface|bluetooth|nfc|wifi|phone|dialer|telecom|telephony|emergency|safety|alarm|clock|timer|stopwatch|keyboard|inputmethod|honeyboard|accessibility|talkback|packageinstaller|permissioncontroller|provider|setupwizard|healthservices|companion|wearable\.app$'

# Run in the background with no icon in the app list. Turned off when present.
# Software updates (com.wssyncmldm, com.sec.android.soagent), Find My Watch, Modes
# and Routines and the safety assistance stay on.
BACKGROUND=(
    com.google.android.googlequicksearchbox    # the Google app, and "Hey Google" with it
    com.android.hotwordenrollment.okgoogle     # "OK Google" enrollment
    com.android.hotwordenrollment.xgoogle
    com.google.android.apps.wearable.retailattractloop # the shop demo
    com.samsung.android.bixby.agent            # Bixby
    com.samsung.android.bixby.wakeup           # "Hi Bixby"
    com.samsung.android.intellivoiceservice    # Bixby's voice wake-up
    com.samsung.android.dqagent                # device quality telemetry
    com.sec.android.diagmonagent               # diagnostics upload
    com.samsung.android.watch.runestone.app    # Samsung's personalisation service
    com.samsung.android.scloud                 # Samsung Cloud backup
    com.sec.android.app.samsungapps            # Galaxy Store and its update jobs
    com.samsung.android.spay                   # Samsung Pay's framework
    com.samsung.android.wear.smartswitchassistant # Smart Switch
    com.sec.android.easyMover
    com.samsung.android.wear.musictransfer     # music sync from the phone
)

DRY_RUN=no
MODE=debloat
KEEP=()
ALSO=()
RESTORE_ONLY=()

valid_package() { [[ "$1" =~ ^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$ ]]; }

while [ $# -gt 0 ]; do
    case "$1" in
        -s|--serial) SERIAL="$2"; shift 2 ;;
        --dry-run) DRY_RUN=yes; shift ;;
        --keep) valid_package "${2:-}" || die "--keep needs a package name"; KEEP+=("$2"); shift 2 ;;
        --also) valid_package "${2:-}" || die "--also needs a package name"; ALSO+=("$2"); shift 2 ;;
        --status) MODE=status; shift ;;
        --restore)
            MODE=restore; shift
            while [ $# -gt 0 ] && [[ "$1" != -* ]]; do
                valid_package "$1" || die "not a package name: $1"
                RESTORE_ONLY+=("$1"); shift
            done ;;
        -y|--yes) YES=yes; shift ;;
        -h|--help) sed -n '2,25p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) die "unknown argument $1" ;;
    esac
done

# Package names from `pm list packages`, and from the component lines
# (`pkg/.Class`) that `--brief` queries and `ime list -s` print.
listed_packages() { sed -n 's/^package://p'; }
component_packages() { sed -n 's#^[[:space:]]*\([A-Za-z][A-Za-z0-9_.]*\)/.*#\1#p'; }
sorted_keys() { local -n map="$1"; [ ${#map[@]} -eq 0 ] || printf '%s\n' "${!map[@]}" | sort; }

# Every package read from stdin joins NEEDED with the given reason.
add_needed() {
    local why="$1" pkg
    while read -r pkg; do
        valid_package "$pkg" || continue
        [ -n "${NEEDED[$pkg]:-}" ] || NEEDED[$pkg]="$why"
    done
}

collect_needed() {
    add_needed "home screen" < <(shell cmd package query-activities --brief \
        -a android.intent.action.MAIN -c android.intent.category.HOME | component_packages)
    add_needed "watch face" < <(shell cmd package query-services --brief \
        -a android.service.wallpaper.WallpaperService | component_packages)
    add_needed "keyboard" < <(shell ime list -a -s | component_packages)
    add_needed "accessibility service in use" < <(shell settings get secure enabled_accessibility_services \
        | tr ':' '\n' | component_packages)
    add_needed "device admin" < <(shell dumpsys device_policy | grep -o 'ComponentInfo{[^/}]*' \
        | sed 's/ComponentInfo{//')
    local role
    for role in HOME DIALER SMS EMERGENCY; do
        add_needed "${role,,} app" < <(shell cmd role get-role-holders "android.app.role.$role")
    done
    local pkg
    for pkg in ${KEEP[@]+"${KEEP[@]}"}; do NEEDED[$pkg]="--keep"; done
}

declare -A ENABLED=() RECORDED=() PLAN=() KEPT=()

read_record() {
    local pkg
    while read -r pkg; do
        valid_package "$pkg" && RECORDED[$pkg]=1
    done < <(shell cat "$DEBLOAT_RECORD" 2>/dev/null || true)
}

write_record() {
    if [ $# -eq 0 ]; then
        shell rm -f "$DEBLOAT_RECORD"
    else
        shell "printf '%s\n' $* > $DEBLOAT_RECORD"
    fi
}

# Puts an enabled package in PLAN, or in KEPT with the reason it stays on.
consider() {
    local pkg="$1" why="$2" forced="${3:-no}"
    [ -n "${ENABLED[$pkg]:-}" ] || return 0
    [ -z "${PLAN[$pkg]:-}" ] || return 0
    if [ -n "${NEEDED[$pkg]:-}" ]; then
        KEPT[$pkg]="${NEEDED[$pkg]}"
    elif [ "$forced" = no ] && [[ "$pkg" =~ $PART_OF_THE_WATCH ]]; then
        KEPT[$pkg]="part of the watch (--also turns it off)"
    else
        PLAN[$pkg]="$why"
    fi
}

build_plan() {
    local pkg
    while read -r pkg; do ENABLED[$pkg]=1; done < <(shell pm list packages -e | listed_packages)
    [ ${#ENABLED[@]} -gt 0 ] || die "the watch listed no packages; is it still awake?"
    collect_needed
    while read -r pkg; do consider "$pkg" "app list"; done < <(shell cmd package query-activities --brief \
        -a android.intent.action.MAIN -c android.intent.category.LAUNCHER | component_packages | sort -u)
    while read -r pkg; do consider "$pkg" "installed"; done < <(shell pm list packages -3 -e | listed_packages)
    for pkg in "${BACKGROUND[@]}"; do consider "$pkg" "background"; done
    for pkg in ${ALSO[@]+"${ALSO[@]}"}; do
        if [ -z "${ENABLED[$pkg]:-}" ]; then
            note "--also $pkg: not installed, or already off"
        else
            consider "$pkg" "--also" yes
        fi
    done
    # A persistent app is part of the system, and one with no code (a watch face
    # in the Watch Face Format, an overlay) never runs, so turning it off saves nothing.
    local flags
    for pkg in $(sorted_keys PLAN); do
        flags="$(shell dumpsys package "$pkg" | grep 'pkgFlags=' || true)"
        if [ -z "$flags" ]; then
            unset "PLAN[$pkg]"; KEPT[$pkg]="its flags could not be read"
        elif [[ "$flags" == *PERSISTENT* ]]; then
            unset "PLAN[$pkg]"; KEPT[$pkg]="persistent system app"
        elif [[ "$flags" != *HAS_CODE* ]]; then
            unset "PLAN[$pkg]"
        fi
    done
}

show_plan() {
    local pkg
    say "Turn off (${#PLAN[@]})"
    [ ${#PLAN[@]} -gt 0 ] || note "nothing: every app left is one the watch or OpenWatch needs."
    for pkg in $(sorted_keys PLAN); do printf '  %-52s %s\n' "$pkg" "${PLAN[$pkg]}"; done
    say "Left on (${#KEPT[@]})"
    for pkg in $(sorted_keys KEPT); do printf '  %-52s %s\n' "$pkg" "${KEPT[$pkg]}"; done
    if [ -n "${PLAN[com.samsung.android.wear.shealth]:-}" ]; then
        echo
        note "Samsung Health goes off with its own tracking, sync and alerts. OpenWatch reads the"
        note "Health Platform, which stays on; check its SpO2 and skin temperature afterwards."
    fi
}

turn_off() {
    local pkg out off=0 failed=0
    for pkg in $(sorted_keys PLAN); do
        out="$(shell pm disable-user --user 0 "$pkg" 2>&1 || true)"
        if [[ "$out" == *disabled-user* ]]; then
            [ -n "${RECORDED[$pkg]:-}" ] || shell "echo $pkg >> $DEBLOAT_RECORD"
            RECORDED[$pkg]=1
            note "off  $pkg"
            off=$((off + 1))
        else
            warn "$pkg stayed on: ${out:-no answer}"
            failed=$((failed + 1))
        fi
    done
    if [ "$failed" -gt 0 ]; then
        say "$off turned off, $failed refused"
    else
        say "$off turned off"
    fi
}

status() {
    read_record
    say "Turned off by this script (${#RECORDED[@]})"
    [ ${#RECORDED[@]} -gt 0 ] || { note "none."; return; }
    local -A disabled=()
    local pkg
    while read -r pkg; do disabled[$pkg]=1; done < <(shell pm list packages -d | listed_packages)
    for pkg in $(sorted_keys RECORDED); do
        if [ -n "${disabled[$pkg]:-}" ]; then
            printf '  %-52s %s\n' "$pkg" "off"
        else
            printf '  %-52s %s\n' "$pkg" "on again"
        fi
    done
}

restore() {
    read_record
    local targets=() pkg
    if [ ${#RESTORE_ONLY[@]} -gt 0 ]; then
        for pkg in "${RESTORE_ONLY[@]}"; do
            # Only what this script turned off: the setup wizard that
            # wear-skip-onboarding.sh disabled must stay off.
            [ -n "${RECORDED[$pkg]:-}" ] || die "$pkg was not turned off by this script (--status lists those)."
            targets+=("$pkg")
        done
    else
        mapfile -t targets < <(sorted_keys RECORDED)
    fi
    [ ${#targets[@]} -gt 0 ] || { note "nothing to turn back on."; return; }
    say "Turn back on (${#targets[@]})"
    printf '  %s\n' "${targets[@]}"
    confirm "Turn these apps back on?" || die "aborted."
    local out
    for pkg in "${targets[@]}"; do
        out="$(shell pm enable --user 0 "$pkg" 2>&1 || true)"
        if [[ "$out" == *"new state: enabled"* ]]; then
            unset "RECORDED[$pkg]"
            note "on   $pkg"
        elif ! shell pm list packages "$pkg" | grep -qx "package:$pkg"; then
            unset "RECORDED[$pkg]"
            note "gone $pkg (no longer installed)"
        else
            warn "$pkg stayed off: ${out:-no answer}"
        fi
    done
    write_record $(sorted_keys RECORDED)
}

require_watch

case "$MODE" in
    status) status; exit 0 ;;
    restore) restore; exit 0 ;;
esac

read_record
build_plan
show_plan
[ ${#PLAN[@]} -gt 0 ] || exit 0
if [ "$DRY_RUN" = yes ]; then
    note "dry run: nothing changed."
    exit 0
fi
cat <<TEXT

  Each app is disabled, not uninstalled: it keeps its data and stops running.
  Undo all: scripts/wear-debloat.sh --restore
  Undo one: scripts/wear-debloat.sh --restore <package>

TEXT
confirm "Turn off these ${#PLAN[@]} apps?" || die "aborted."
turn_off
note "next: scripts/wear-install.sh --status, to check the OpenWatch link is still up."
