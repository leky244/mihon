#!/usr/bin/env bash
#
# Walks through experience mode on a running emulator and saves what it saw.
#
#   experience-test.sh <x86_64 debug apk> [output folder]
#
# SECTIONS, when set, names the sections to run, separated by spaces: SECTIONS='reading anime'.
#
# It replaces the debug app and its data on the emulator. The screen is opened by ExperienceTestActivity with generated
# pages. Every panel on them has its own colour, which is how a screenshot tells which panel is shown.
#
# No `set -e`: it is off inside conditions, where most of this runs, so every step reports its own failure.
set -uo pipefail

# What to look for on the screen: Python regular expressions for the text or the description of an element
SEL_CLOSE='^Zavřít$'
SEL_MUSIC='^Hudba'
SEL_READING='^Čtení'
SEL_IS_ON='ano$'
SEL_VOICE_DECLINE='^Teď ne$'
SEL_READING_ON='^Čtení: ano$'
SEL_MORE='^Víc$'
SEL_VOICE_DOWNLOAD='^Stáhnout lepší hlas \('
SEL_SUBTITLES='^(Vypnout|Zapnout) titulky$'
SEL_DIRECTOR_ON='^AI režisér: zapnutý$'
SEL_DIRECTOR_OFF='^AI režisér: hlasy postav$'
SEL_DIRECTOR_KEY='^Klíč Gemini API$'
SEL_SAVE='^Uložit$'
SEL_CAST='^Hlasy postav$'
SEL_DONE='^Hotovo$'
SEL_VOICE_SPEED='^Hlas vzniká [0-9]+,[0-9]× (rychleji|pomaleji), než mluví$'
SEL_PANELS='^Hledání oken: [0-9]+ ms na stránku$'
SEL_DETECTION='^Hledání bublin: [0-9]+ ms na stránku$'
SEL_COUNTER='^%s ?/ ?%s$' # printf format: page, number of pages
SEL_WORD_DIALOG='^Tohle znám$'
SEL_WORD_DEFINITION='^[a-z ]+: .'
SEL_WORD_TRANSLATE='^Česky$'
SEL_WORD_TRANSLATED='Česky: (?!překlád|překlad se)' # neither in progress nor failed
SEL_PAGE_ERROR='nepodařilo načíst'
# What the app logs when it can't read aloud
LOG_NO_VOICE='text-to-speech is unavailable'

# Set by ExperienceTestActivity and its pages
SEL_OPEN_AGAIN='^Open again$'
HARD_WORD='benevolent'
STRIP_HARD_WORD='labyrinth'
STRIP_HARD_WORD_PANEL=11 # counted from 0 across all pages

PACKAGE='app.mihon.dev'
TEST_ACTIVITY='eu.kanade.tachiyomi.ui.reader.experience.ExperienceTestActivity'
MAIN_ACTIVITY='eu.kanade.tachiyomi.ui.main.MainActivity'

APK=${1:?Usage: $0 <x86_64 debug apk> [output folder]}
OUT=${2:-experience-test-results}
LOGCAT="$OUT/logcat.txt"
UI="$OUT/last-ui.xml"

PACKAGE_REGEX=${PACKAGE//./\\.}
# In order: a Kotlin or Java crash, a native crash, a frozen app, and a death for another reason, such as no memory left
CRASH="AndroidRuntime: Process: ${PACKAGE_REGEX}[,:]"
CRASH+="|>>> $PACKAGE_REGEX(:[a-z_]+)? <<<"
CRASH+="|ANR in $PACKAGE_REGEX"
CRASH+="|Process $PACKAGE_REGEX \(pid [0-9]+\) has died"

# Prints "x y label" of the first element matching a pattern
FIND_LABEL=$(
    cat <<'PYTHON'
import re, sys
import xml.etree.ElementTree as ElementTree

try:
    root = ElementTree.parse(sys.argv[1]).getroot()
except (ElementTree.ParseError, OSError):
    sys.exit(1)
for node in root.iter("node"):
    for label in (node.get("text"), node.get("content-desc")):
        if not label or not re.search(sys.argv[2], label):
            continue
        left, top, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds")))
        if right > left and bottom > top:
            print((left + right) // 2, (top + bottom) // 2, " ".join(label.split()))
            sys.exit()
sys.exit(1)
PYTHON
)

# Prints the index of the only panel colour on a raw screenshot, or -1 for none or several, as on a whole page
FIND_PANEL=$(
    cat <<'PYTHON'
import struct, sys

colors = [bytes.fromhex(color) for color in sys.argv[1:]]
data = sys.stdin.buffer.read()
if len(data) < 16:
    print(-1)
    sys.exit()
width, height = struct.unpack("<II", data[:8])
start = len(data) - width * height * 4
step = max(1, width // 120)
counts = [0] * len(colors)
total = 0
for y in range(height // 20, height * 9 // 10, step):
    for x in range(0, width, step):
        offset = start + (y * width + x) * 4
        red, green, blue = data[offset:offset + 3]
        total += 1
        for index, color in enumerate(colors):
            if abs(red - color[0]) <= 8 and abs(green - color[1]) <= 8 and abs(blue - color[2]) <= 8:
                counts[index] += 1
                break
visible = [index for index, count in enumerate(counts) if count > total * 0.005]
print(visible[0] if len(visible) == 1 and counts[visible[0]] > total * 0.05 else -1)
PYTHON
)

# Turns a raw screenshot into a PNG with every n-th pixel, small enough to be printed into the log
SMALL_PNG=$(
    cat <<'PYTHON'
import struct, sys, zlib

step = int(sys.argv[1])
data = sys.stdin.buffer.read()
if len(data) < 16:
    sys.exit(1)
width, height = struct.unpack("<II", data[:8])
start = len(data) - width * height * 4
rows = []
for y in range(0, height, step):
    row = data[start + y * width * 4:start + (y + 1) * width * 4]
    pixels = zip(row[0::4 * step], row[1::4 * step], row[2::4 * step])
    rows.append(b"\x00" + bytes(value for pixel in pixels for value in pixel))

def chunk(kind, body):
    return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

header = struct.pack(">IIBBBBB", (len(rows[0]) - 1) // 3, len(rows), 8, 2, 0, 0, 0)
picture = zlib.compress(b"".join(rows), 9)
sys.stdout.buffer.write(
    b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", picture) + chunk(b"IEND", b"")
)
PYTHON
)

log() {
    printf '%(%H:%M:%S)T %s\n' -1 "$*" | tee -a "$OUT/steps.txt"
}

warn() {
    log "WARNING: $*"
    echo "- Warning ($SECTION): $*" >> "$OUT/summary.md"
}

fail() {
    log "FAILED: $* (panel on screen: $SHOWN)"
    # What the test screen and the app said last, and how old the end of the log is: a log that lags behind looks
    # like a step that didn't happen
    section_log | grep -a 'ExperienceTest: ' | tail -n 6 | sed 's/^/    /' | tee -a "$OUT/steps.txt"
    section_log | grep -a " $(device pidof "$PACKAGE" | tr -d '\r\n') " | tail -n 20 | cut -c1-200 | sed 's/^/    /' |
        tee -a "$OUT/steps.txt"
    tail -n 2 "$LOGCAT" | cut -c1-120 | sed 's/^/    the log ends with: /' | tee -a "$OUT/steps.txt"
    echo "- **Failed** ($SECTION): $*" >> "$OUT/summary.md"
    snap failed
    exit 1
}

skip() {
    log "NOT TESTED: $*"
    echo "- Not tested ($SECTION): $*" >> "$OUT/summary.md"
    snap skipped
    exit "$SKIPPED"
}

device() {
    adb shell "$@" < /dev/null
}

# The log since the current section started. Read it to the end, as a closed pipe would count as a failure
section_log() {
    tail -n +"$SECTION_START" "$LOGCAT"
}

log_count() {
    section_log | grep -caE "$1"
}

log_has() {
    (($(log_count "$1") >= ${2:-1}))
}

fail_on_crash() {
    local crash
    crash=$(section_log | grep -aE "$CRASH" | head -n 1)
    [[ -z $crash ]] || fail "The app crashed or froze: $crash"
}

# until_true <seconds> <command...>
until_true() {
    local deadline=$((SECONDS + $1))
    shift
    until "$@"; do
        fail_on_crash
        ((SECONDS < deadline)) || return 1
        sleep 0.3
    done
    fail_on_crash
}

# wait_for <seconds> <description> <command...>
wait_for() {
    local seconds=$1 what=$2
    shift 2
    until_true "$seconds" "$@" || fail "Waited $seconds s for $what"
}

dump_ui() {
    # The old file would otherwise be taken for the result when a dump fails, as it does while the screen keeps changing
    device 'rm -f /data/local/tmp/ui.xml
        uiautomator dump /data/local/tmp/ui.xml > /dev/null 2>&1
        cat /data/local/tmp/ui.xml 2> /dev/null' > "$UI"
}

shot() {
    SHOTS=$((SHOTS + 1))
    SHOT_NAME="$OUT/$SECTION-$(printf '%02d' "$SHOTS")-$1"
    adb exec-out screencap -p < /dev/null > "$SHOT_NAME.png"
    # The uploaded files can't be read through the API, the log can
    if [[ $SECTION == anime || $1 == failed ]]; then
        adb exec-out screencap < /dev/null | python3 -c "$SMALL_PNG" 3 > "$SHOT_NAME.small.png"
    fi
}

snap() {
    shot "$1"
    dump_ui
    cp "$UI" "$SHOT_NAME.xml"
}

see() {
    dump_ui
    FOUND=$(python3 -c "$FIND_LABEL" "$UI" "$1")
}

tap_found() {
    local x y
    read -r x y _ <<< "$FOUND"
    device input tap "$x" "$y"
}

# tap_label <seconds> <description> <pattern>
tap_label() {
    wait_for "$1" "$2" see "$3"
    log "Tapping $FOUND"
    tap_found
}

look_for_panel() {
    SHOWN=$(adb exec-out screencap < /dev/null | python3 -c "$FIND_PANEL" "${COLORS[@]}")
}

panel_is() {
    look_for_panel
    [[ $SHOWN == "$1" ]]
}

panel_is_at_least() {
    look_for_panel
    ((SHOWN >= $1))
}

expect_page() {
    local counter
    # shellcheck disable=SC2059 # the format is the selector
    counter=$(printf "$SEL_COUNTER" "$1" "$PAGE_COUNT")
    wait_for 20 "page $1 to be reported" log_has "ExperienceTest: page $1/$PAGE_COUNT shown"
    wait_for 20 "the counter $1/$PAGE_COUNT" see "$counter"
}

expect_panel() {
    local previous_page=$PAGE
    CURRENT=$1
    PAGE=${PAGES[$1]}
    wait_for 30 "panel $1 (page $PAGE, colour ${COLORS[$1]})" panel_is "$1"
    sleep 0.5 # the last bit of the movement, for the screenshot
    if [[ $PAGE != "$previous_page" ]]; then expect_page "$PAGE"; fi
    log "Panel $1 on page $PAGE"
}

tap_forward() {
    device input tap $((SCREEN_WIDTH / 2)) "$TAP_Y"
}

tap_back() {
    device input tap "$BACK_X" "$TAP_Y"
}

go_to() {
    while ((CURRENT < $1)); do
        tap_forward
        expect_panel $((CURRENT + 1))
        shot "panel-$CURRENT"
    done
    while ((CURRENT > $1)); do
        tap_back
        expect_panel $((CURRENT - 1))
        shot "back-to-panel-$CURRENT"
    done
}

# open_test_screen <page> [am start arguments...]
open_test_screen() {
    local page=$1 panels
    shift
    device am force-stop "$PACKAGE"
    SECTION_START=$(($(wc -l < "$LOGCAT") + 1))
    device am start -W -n "$PACKAGE/$TEST_ACTIVITY" --ei page "$page" "$@" >> "$OUT/steps.txt"
    wait_for 120 'the test pages' log_has 'ExperienceTest: page [0-9]+/[0-9]+ shown'

    # One line for each panel, in reading order: page and colour
    mapfile -t panels < <(
        section_log | sed -nE 's/.*ExperienceTest: page ([0-9]+) panel [0-9a-f]{2}([0-9a-f]{6}).*/\1 \2/p'
    )
    PAGES=("${panels[@]% *}")
    COLORS=("${panels[@]#* }")
    # The unreadable page comes last and has no panels
    PAGE_COUNT=$((PAGES[-1] + 1))
    PAGE=''
    CURRENT=0
    while ((PAGES[CURRENT] < page)); do CURRENT=$((CURRENT + 1)); done
    expect_panel "$CURRENT"
    snap opened
}

# started_player <pattern>: whether a player whose description matches is playing now
started_player() {
    device dumpsys audio > "$OUT/last-audio.txt"
    grep -E "$1" "$OUT/last-audio.txt" | grep 'state:started' > /dev/null
}

music_plays() {
    started_player "u/pid:$APP_UID/[0-9]+ "
}

music_is_silent() {
    ! music_plays
}

label_changed() {
    see "$1" && [[ ${FOUND#* * } != "$2" ]]
}

# toggle <description> <pattern>: taps a button that says whether it is on; leaves the new label in LABEL
toggle() {
    tap_label 20 "$1" "$2"
    local before=${FOUND#* * }
    wait_for 15 "$1 to change from '$before'" label_changed "$2" "$before"
    LABEL=${FOUND#* * }
    log "$1: $before -> $LABEL"
}

is_on() {
    [[ $LABEL =~ $SEL_IS_ON ]]
}

music() {
    local round
    open_test_screen 1
    # Twice, so that it is both turned on and off whichever it starts as
    for round in 1 2; do
        toggle 'the music button' "$SEL_MUSIC"
        if is_on; then
            wait_for 30 'music to play' music_plays
        else
            wait_for 15 'music to stop' music_is_silent
        fi
        snap "tapped-$round"
    done
}

hard_word() {
    open_test_screen 1
    # The first text recognition also loads its model
    tap_label 90 "the hard word '$HARD_WORD'" "^$HARD_WORD\$"
    wait_for 20 'the word dialog' see "$SEL_WORD_DIALOG"
    snap dialog

    # These two need the internet, so they aren't the screen's fault
    until_true 30 see "$SEL_WORD_DEFINITION" || warn 'The definition did not load'
    snap definition
    tap_label 10 'the translate button' "$SEL_WORD_TRANSLATE"
    until_true 120 see "$SEL_WORD_TRANSLATED" || warn 'The translation did not load'
    snap translation

    device input keyevent KEYCODE_BACK
    PAGE=''
    expect_panel "$CURRENT"
    snap dialog-closed
}

reading_reached() {
    if [[ -z $SPOKEN ]] && started_player 'CONTENT_TYPE_SPEECH'; then SPOKEN=yes; fi
    panel_is_at_least "$1"
}

reading() {
    local step stopped_at
    open_test_screen 3
    SPOKEN=''
    tap_label 20 'the reading button' "$SEL_READING"
    wait_for 15 'the offer of a better voice' see "$SEL_VOICE_DECLINE"
    snap voice-offer
    tap_found
    wait_for 15 'reading to be on' see "$SEL_READING_ON"
    # To the next panel, then onto the next page
    for step in $((CURRENT + 1)) $((CURRENT + 3)); do
        if ! until_true 120 reading_reached "$step"; then
            if log_has "$LOG_NO_VOICE"; then skip 'This emulator has no English voice'; fi
            fail "Reading did not move on to panel $step"
        fi
        shot "reached-panel-$SHOWN"
    done
    [[ -n $SPOKEN ]] || warn 'No speech was heard while reading'

    toggle 'the reading button' "$SEL_READING"
    wait_for 15 'a panel' panel_is_at_least 0
    stopped_at=$SHOWN
    sleep 8 # longer than reading stays on a panel without words
    panel_is "$stopped_at" || fail "Reading was turned off on panel $stopped_at but went on"
    PAGE=''
    expect_panel "$stopped_at"
    snap stopped
}

voice_download_ended() {
    log_has 'Neural voice (downloaded|could not be downloaded)'
}

detectors_ended() {
    log_has 'Bubble detector (ready|could not be downloaded)' &&
        log_has 'Panel finder (ready|could not be downloaded)'
}

# The download starts by itself, but the pages opened before it ends are read without it
bubbles() {
    open_test_screen 1
    wait_for 300 'the detectors' detectors_ended
    log_has 'Bubble detector ready' || fail 'The bubble detector could not be downloaded'
    log_has 'Panel finder ready' || fail 'The panel finder could not be downloaded'
    open_test_screen 1
    wait_for 120 'two pages to be checked' log_has 'Bubble check' 2
    wait_for 60 'bubbles to be found' log_has 'Bubble detector took .*bubbles=\[PageRect'
    wait_for 60 'panels to be found' log_has 'Panel finder took .*panels=\[PageRect'
    ! log_has 'Panel finder failed' || fail 'The panel finder failed'
    ! log_has 'Bubble detector failed' || fail 'The bubble detector failed'
    tap_label 20 'the menu' "$SEL_MORE"
    wait_for 20 'the time it took' see "$SEL_DETECTION"
    log "${FOUND#* * }"
    see "$SEL_PANELS" || fail 'The time to find panels is not shown'
    log "${FOUND#* * }"
    snap checked
}

better_voice() {
    open_test_screen 1
    SPOKEN=''
    tap_label 20 'the menu' "$SEL_MORE"
    tap_label 20 'the download of the voice' "$SEL_VOICE_DOWNLOAD"
    wait_for 600 'the download to end' voice_download_ended
    log_has 'Neural voice downloaded' || fail 'The voice could not be downloaded'
    snap downloaded
    toggle 'the reading button' "$SEL_READING"
    is_on || fail 'Reading was on before it was turned on'
    wait_for 300 'the first panel to be read' reading_reached 1
    wait_for 300 'the next page to be read' reading_reached 4
    log_has 'Neural voice made' || fail 'The better voice did not read'
    ! log_has 'Neural voice failed' || fail 'The better voice failed'
    [[ -n $SPOKEN ]] || warn 'The better voice was not heard'
    toggle 'the reading button' "$SEL_READING"
    snap read
    tap_label 20 'the menu' "$SEL_MORE"
    wait_for 20 'the speed of the voice' see "$SEL_VOICE_SPEED"
    log "${FOUND#* * }"
    snap speed
}

# Reading aloud with the anime look. The picture keeps moving, so the screen can only be read while it is paused
anime() {
    local second stopped_at
    open_test_screen 1 --ez anime true
    SPOKEN=''
    tap_label 20 'the reading button' "$SEL_READING"
    if until_true 4 see "$SEL_VOICE_DECLINE"; then tap_found; fi
    sleep 1
    shot started
    if ! until_true 300 reading_reached $((CURRENT + 1)); then
        if log_has "$LOG_NO_VOICE"; then skip 'This emulator has no English voice'; fi
        fail 'The anime look did not move on to the next panel'
    fi
    shot "reached-panel-$SHOWN"
    # Wider than the screen shows at once, with a bubble at each end for the camera to go to
    wait_for 300 'the wide panel' reading_reached $((CURRENT + 2))
    for second in 1 2 3 4 5 6; do
        sleep 1
        shot "wide-panel-after-$second-s"
    done
    wait_for 300 'the next page' reading_reached $((CURRENT + 3))
    shot next-page
    [[ -n $SPOKEN ]] || warn 'No speech was heard with the anime look'

    # The middle of the screen pauses and brings the controls back
    tap_forward
    wait_for 40 'the controls after a tap in the middle' see "$SEL_READING_ON"
    wait_for 15 'a panel' panel_is_at_least 0
    stopped_at=$SHOWN
    log "Paused on panel $stopped_at"
    snap paused
    sleep 8 # longer than a panel without words stays
    panel_is "$stopped_at" || fail "It was paused on panel $stopped_at but went on"

    tap_forward
    sleep 1
    shot resumed
    wait_for 300 'it to play on after the pause' panel_is_at_least $((stopped_at + 1))
    log "Played on to panel $SHOWN"
    shot played-on

    tap_forward
    toggle 'the reading button' "$SEL_READING"
    ! is_on || fail 'Reading stayed on'
    snap stopped
    tap_label 20 'the menu' "$SEL_MORE"
    wait_for 20 'the subtitles in the menu' see "$SEL_SUBTITLES"
    snap menu
}

# Stands in for Gemini: notes whether it is asked the way Gemini expects and says who speaks on the first two test pages
DIRECTOR_PORT=8765
DIRECTOR_KEY='test-key'
DIRECTOR_SERVER=$(
    cat <<'PYTHON'
import base64, json, sys
from http.server import BaseHTTPRequestHandler, HTTPServer

ANSWER = {
    "panels": [],
    "lines": [
        {"text": "HE IS NOT A BENEVOLENT KING!", "speaker": "Guard", "how": "shout"},
        {"text": "THEN WE MUST LEAVE BEFORE MORNING.", "speaker": "Anna"},
        {"text": "DO YOU HEAR THAT? SOMEONE IS COMING.", "speaker": "Anna", "how": "whisper"},
        {"text": "QUIET! PUT OUT THE LIGHT.", "speaker": "Guard"},
        {"text": "WE RAN ALL NIGHT AND NOBODY FOLLOWED US.", "speaker": "Narrator"},
        {"text": "ARE YOU HURT?", "speaker": "Guard"},
        {"text": "ONLY A LITTLE.", "speaker": "Anna", "how": "thought"},
        {"text": "COME, SIT DOWN.", "speaker": "Old woman"},
    ],
    "characters": [
        {"name": "Guard", "gender": "male", "age": "adult", "voice": "low", "looks": "helmet"},
        {"name": "Anna", "gender": "female", "age": "young", "voice": "high", "looks": "braid"},
        {"name": "Old woman", "gender": "female", "age": "old", "voice": "low", "looks": "shawl"},
    ],
}


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        image, question = body["contents"][0]["parts"]
        wrong = []
        if self.headers.get("x-goog-api-key") != sys.argv[2]:
            wrong.append("key")
        if not base64.b64decode(image["inline_data"]["data"]).startswith(b"\xff\xd8"):
            wrong.append("image")
        if image["inline_data"]["mime_type"] != "image/jpeg":
            wrong.append("type")
        if '"Test manga"' not in question["text"]:
            wrong.append("title")
        knows = " and told of the guard" if "- Guard: male, adult, helmet" in question["text"] else ""
        with open(sys.argv[3], "a") as asked:
            asked.write("asked " + ("wrongly: " + " ".join(wrong) if wrong else "well") + knows + "\n")

        written = "```json\n" + json.dumps(ANSWER) + "\n```"
        reply = json.dumps({"candidates": [{"content": {"parts": [{"text": written}]}}]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        self.wfile.write(reply)

    def log_message(self, *args):
        pass


HTTPServer(("127.0.0.1", int(sys.argv[1])), Handler).serve_forever()
PYTHON
)

# Each character is read in a voice of their own, with the stand-in above as the director
director() {
    local asked="$OUT/director-asked.txt" server
    : > "$asked"
    python3 -c "$DIRECTOR_SERVER" "$DIRECTOR_PORT" "$DIRECTOR_KEY" "$asked" < /dev/null &
    server=$!
    # shellcheck disable=SC2064 # the server of this run
    trap "kill $server" EXIT
    # The emulator reaches the machine it runs on at this address
    open_test_screen 1 --es director_url "http://10.0.2.2:$DIRECTOR_PORT/"
    tap_label 20 'the menu' "$SEL_MORE"
    tap_label 20 'the director in the menu' "$SEL_DIRECTOR_OFF"
    tap_label 20 'the field for the key' "$SEL_DIRECTOR_KEY"
    device input text "$DIRECTOR_KEY"
    snap key
    tap_label 20 'the button that keeps the key' "$SEL_SAVE"
    wait_for 60 'the director to read a page' log_has 'Director read a page'
    toggle 'the reading button' "$SEL_READING"
    is_on || fail 'Reading was on before it was turned on'
    # A deep voice for the guard, a high and lively one for the girl and a low and calm one for the old woman
    wait_for 300 'the guard to shout' log_has 'Neural voice made .* as am_onyx shout'
    wait_for 300 'the girl to whisper' log_has 'Neural voice made .* as af_heart whisper'
    wait_for 300 'the girl to think' log_has 'Neural voice made .* as af_heart thought'
    wait_for 300 'the voice of the old woman' log_has 'Neural voice made .* as af_alloy normal'
    log_has 'Neural voice made .* as am_fenrir normal' || warn 'Nothing was read in the voice of the narrator'
    toggle 'the reading button' "$SEL_READING"
    snap read

    log "$(sort "$asked" | uniq -c | tr '\n' ';')"
    ! grep -q wrongly "$asked" || fail 'The director was not asked the way Gemini expects'
    grep -q 'told of the guard' "$asked" || fail 'The director was not told who was met on the page before'
    ! log_has 'Director (was refused|couldn.t be reached|failed)' || fail 'The director failed'
    ! log_has 'Neural voice failed' || fail 'The better voice failed'

    # Another voice is heard and chosen for the guard
    tap_label 20 'the menu' "$SEL_MORE"
    tap_label 20 'the voices of characters in the menu' "$SEL_CAST"
    tap_label 20 'the guard in the cast' '^Guard · am_onyx$'
    tap_label 20 'the button that plays another voice' '^Přehrát bm_lewis$'
    wait_for 120 'the other voice to be heard' log_has 'Neural voice made .* as bm_lewis normal'
    snap voices
    tap_label 20 'the other voice' '^bm_lewis · '
    wait_for 20 'the guard with the other voice' see '^Guard · bm_lewis$'
    snap cast
    tap_label 20 'the button that closes the cast' "$SEL_DONE"
    tap_label 20 'the menu' "$SEL_MORE"
    wait_for 20 'the director in the menu' see "$SEL_DIRECTOR_ON"
    snap menu
}

# There and back within a page and across two pages
turn_pages() {
    open_test_screen 1 "$@"
    go_to 1
    go_to 0
    go_to 3
    go_to 2
    go_to 7
}

right_to_left() {
    turn_pages
}

left_to_right() {
    BACK_X=$((SCREEN_WIDTH / 10))
    turn_pages --ez left_to_right true
}

strip_and_unreadable_page() {
    open_test_screen 4
    go_to "$STRIP_HARD_WORD_PANEL"
    wait_for 60 "the hard word '$STRIP_HARD_WORD' on the strip" see "^$STRIP_HARD_WORD\$"
    snap hard-word
    go_to $((${#PAGES[@]} - 1))

    tap_forward
    wait_for 30 'the error on the unreadable page' see "$SEL_PAGE_ERROR"
    expect_page "$PAGE_COUNT"
    snap unreadable-page
    tap_forward # there is nothing after it
    wait_for 15 'the error to stay' see "$SEL_PAGE_ERROR"
    snap end
    PAGE=$PAGE_COUNT
    tap_back
    expect_panel "$CURRENT"
}

tap_until_closed_twice() {
    tap_found
    log_has 'ExperienceTest: closed' 2
}

closing() {
    open_test_screen 1
    tap_label 20 'the close button' "$SEL_CLOSE"
    local close=$FOUND
    wait_for 15 'the screen to close' log_has 'ExperienceTest: closed'
    wait_for 15 'the empty test screen' see "$SEL_OPEN_AGAIN"
    snap closed

    # Close it again at once, while its first page is still being read
    tap_found
    FOUND=$close
    wait_for 30 'the reopened screen to close' tap_until_closed_twice
    wait_for 15 'the empty test screen' see "$SEL_OPEN_AGAIN"
    snap closed-again
}

app_is_shown() {
    see '\w' && grep "package=\"$PACKAGE\"" "$UI" > /dev/null
}

main_screen() {
    device am force-stop "$PACKAGE"
    SECTION_START=$(($(wc -l < "$LOGCAT") + 1))
    device am start -W -n "$PACKAGE/$MAIN_ACTIVITY" >> "$OUT/steps.txt"
    wait_for 90 'the main screen' app_is_shown
    snap opened
    sleep 5 # for a crash in work that starts later
    fail_on_crash
}

# Runs in a subshell, so that fail and skip end only this section and the others still run
run_section() {
    [[ -z ${SECTIONS:-} || " $SECTIONS " == *" $1 "* ]] || return 0
    SECTION=$1
    log "== $SECTION"
    (
        SHOTS=0
        "$2"
        exit 0
    )
    case $? in
        0) echo "- Passed: $SECTION" >> "$OUT/summary.md" ;;
        "$SKIPPED") ;;
        *) FAILED=yes ;;
    esac
}

finish() {
    adb logcat -b crash -d < /dev/null > "$OUT/crashes.txt"
    device dumpsys activity lastanr > "$OUT/last-anr.txt"
    kill "$LOGCAT_PID" 2> /dev/null
    rm -f "$UI"
}

mkdir -p "$OUT"
: > "$OUT/steps.txt"
echo '### Experience mode on the emulator' > "$OUT/summary.md"
SECTION=setup
SHOWN='?'
FAILED=''
SKIPPED=3 # exit status of a section

[[ $(adb get-serialno < /dev/null) == emulator-* ]] || {
    echo 'This needs exactly one device, and it has to be an emulator' >&2
    exit 2
}

# Errors of other apps must not cover the screen. The app's own animations stay on, as on a phone
device 'settings put global hide_error_dialogs 1
    settings put global window_animation_scale 0
    settings put global transition_animation_scale 0
    settings put secure immersive_mode_confirmations confirmed
    svc power stayon true
    input keyevent KEYCODE_WAKEUP
    wm dismiss-keyguard'

adb uninstall "$PACKAGE" < /dev/null > /dev/null 2>&1
log "Installing $APK"
adb install -g "$APK" < /dev/null || {
    echo "Couldn't install $APK" >&2
    exit 2
}
APP_UID=$(device pm list packages -U "$PACKAGE" | sed -nE "s/^package:$PACKAGE_REGEX uid:([0-9]+).*/\1/p")
read -r SCREEN_WIDTH SCREEN_HEIGHT < <(device wm size | sed -nE 's/^Physical size: ([0-9]+)x([0-9]+).*/\1 \2/p')
# Above the retry button of an unreadable page
TAP_Y=$((SCREEN_HEIGHT * 3 / 10))
# Where right to left pages go back; the sections that don't say otherwise use it
BACK_X=$((SCREEN_WIDTH * 9 / 10))
{
    device getprop ro.build.fingerprint
    device settings get secure tts_default_synth
    device pm list packages tts
    echo "Screen ${SCREEN_WIDTH}x$SCREEN_HEIGHT, app uid $APP_UID"
} > "$OUT/device.txt"

adb logcat -G 16M < /dev/null
adb logcat -c < /dev/null
adb logcat -v threadtime < /dev/null > "$LOGCAT" &
LOGCAT_PID=$!
trap finish EXIT

run_section right-to-left right_to_left
run_section left-to-right left_to_right
# Early, so that the others run with it
run_section bubbles bubbles
run_section hard-word hard_word
run_section music music
run_section strip strip_and_unreadable_page
run_section closing closing
# Last, because the screen remembers that reading was on if this fails half way
run_section reading reading
run_section better-voice better_voice
# After the better voice, so that it is read with it
run_section anime anime
run_section director director
run_section main-screen main_screen

cat "$OUT/summary.md"
if [[ -n ${GITHUB_STEP_SUMMARY:-} ]]; then cat "$OUT/summary.md" >> "$GITHUB_STEP_SUMMARY"; fi

# Annotations can be read through the API, unlike the summary and the uploaded files
annotate() {
    local text
    text=$(head -c 12000)
    [[ -n $text ]] || return 0
    text=${text//'%'/%25}
    text=${text//$'\r'/}
    text=${text//$'\n'/%0A}
    echo "::notice title=$1::$text"
}
if [[ -n ${GITHUB_ACTIONS:-} ]]; then
    annotate Summary < "$OUT/summary.md"
    # Without what starting an activity prints
    annotate Steps < <(
        grep -vE '^(Starting|Status|LaunchState|Activity|TotalTime|WaitTime|Complete)' "$OUT/steps.txt" | tail -n 150
    )
    annotate Crashes < <(adb logcat -b crash -d < /dev/null)
    annotate Voice < <(grep 'Neural voice' "$LOGCAT" | tail -n 40)
    annotate Bubbles < <(grep -E 'Bubble (detector|check)' "$LOGCAT" | head -n 60)
    annotate Panels < <(grep -E 'Panel finder' "$LOGCAT" | head -n 60)
    annotate Device < "$OUT/device.txt"
    annotate App < <(grep -E ' [EW] .*(app\.mihon|Experience|TextToSpeech|mlkit|MediaPlayer)' "$LOGCAT" | tail -n 60)

    echo '::group::Screenshots'
    for small in "$OUT"/*.small.png; do
        [[ -s $small ]] || continue
        base64 -w 2000 "$small" | sed "s|^|SHOT $(basename "$small" .small.png) |"
    done
    echo '::endgroup::'
fi
[[ -z $FAILED ]]
