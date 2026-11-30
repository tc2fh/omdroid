#!/usr/bin/env python3
"""Exercise the actual keyboard QML block with QtTest and an isolated Android bridge.

Run with python3 docs/omarchy/tools/test-keyboard-tile.py. Requires Qt 6's
qmltestrunner (on PATH or at /usr/lib/qt6/bin/qmltestrunner) and QtTest.
"""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[3]
PLUGINS = ROOT / "rootfs/overlay/etc/phoshdroid/omamobile/plugins"
SOURCE = PLUGINS / "omamobile.quicksettings/QuickSettings.qml"
MODEL = PLUGINS / "omdroid.android/AndroidModel.js"


def main():
    # Use the shipping tile, acknowledgement handler and timeout without loading
    # the full shell or contacting Linux/Android services on the test machine.
    source = SOURCE.read_text(encoding="utf-8")
    start = source.index("  QtObject {\n    id: keyboard")
    end = source.index("  Process {\n    id: keyboardRead", start)
    tile = source[start:end]
    harness = """
import QtQuick
import QtTest
import MODEL_PATH as Model

Item {
  id: root
  width: 100
  height: 100
  property int dismissals: 0
  function dismiss() { dismissals++ }
  function openAndroid(page) { dismissals++; android.open(page) }
  QtObject {
    id: android
    property bool hosted: true
    property var snapshot: ({})
    property double now: 2000
    property var requests: []
    function value(key) { return Model.fresh(snapshot, key, now) ? snapshot[key] : undefined }
    function known(key) { return value(key) !== undefined }
    function open(action) { requests = requests.concat([action]) }
  }
  QtObject { id: keyboardRead; property bool running: false }
  QtObject {
    id: Quickshell
    property var detached: []
    function execDetached(cmd) { detached = detached.concat([cmd]) }
  }
TILE_SOURCE
  TestCase {
    name: "OmdroidKeyboardTile"
    when: windowShown
    function reading(value) {
      android.snapshot = Model.parse(JSON.stringify({schema: 2, timestamp: android.now,
        observed: {autoKeyboard: android.now}, autoKeyboard: value}))
    }
    function init() {
      keyboardPendingTimeout.stop()
      keyboard.pendingValue = null
      android.hosted = true
      android.snapshot = ({})
      android.requests = []
      android.now = 2000
      root.dismissals = 0
      keyboard.linuxAvailable = false
      keyboard.linuxEnabled = false
      keyboardRead.running = false
      Quickshell.detached = []
    }
    function test_unknown_does_not_send_a_request() {
      verify(!keyboard.available)
      compare(keyboard.enabled, undefined)
      compare(keyboard.icon, "")
      compare(keyboard.status, "Unavailable")
      keyboard.toggle()
      compare(android.requests.length, 0)
      verify(!keyboard.busy)
    }
    function test_expired_state_does_not_send_a_request() {
      reading(true)
      verify(keyboard.available)
      compare(keyboard.status, "Auto on focus")
      android.now += 10000
      verify(!keyboard.available)
      compare(keyboard.enabled, undefined)
      keyboard.toggle()
      compare(android.requests.length, 0)
    }
    function test_explicit_directions_wait_for_acknowledgement_without_dismissal() {
      reading(true)
      compare(keyboard.status, "Auto on focus")
      keyboard.toggle()
      compare(android.requests[0], "auto-keyboard-off")
      verify(keyboard.busy)
      compare(keyboard.status, "Changing…")
      compare(root.dismissals, 0)
      // Additional taps while pending are ignored.
      keyboard.toggle()
      compare(android.requests.length, 1)
      // Unchanged snapshot keeps waiting.
      reading(true)
      verify(keyboard.busy)
      // Confirmed false clears pending and updates status.
      reading(false)
      verify(!keyboard.busy)
      verify(!keyboardPendingTimeout.running)
      compare(keyboard.status, "Manual")
      // Second tap requests explicit auto-keyboard-on.
      keyboard.toggle()
      compare(android.requests[1], "auto-keyboard-on")
      verify(keyboard.busy)
      reading(true)
      verify(!keyboard.busy)
      compare(keyboard.status, "Auto on focus")
      compare(root.dismissals, 0)
    }
    function test_missing_acknowledgement_allows_retry_after_timeout() {
      reading(true)
      keyboard.toggle()
      verify(keyboard.busy)
      compare(keyboardPendingTimeout.interval, 2000)
      tryCompare(keyboard, "busy", false, 3000)
      keyboard.toggle()
      compare(android.requests.length, 2)
      compare(android.requests[1], "auto-keyboard-off")
    }
    function test_linux_squeekboard_backend_stays_intact() {
      android.hosted = false
      keyboard.linuxAvailable = true
      keyboard.linuxEnabled = false
      compare(keyboard.status, "Hidden")
      keyboard.refresh()
      verify(keyboardRead.running)
      keyboard.toggle()
      compare(Quickshell.detached.length, 1)
      compare(Quickshell.detached[0][Quickshell.detached[0].length - 1], "true")
      compare(keyboard.status, "Shown")
      compare(root.dismissals, 1)
      compare(android.requests.length, 0)
    }
  }
}
""".replace("MODEL_PATH", json.dumps(MODEL.as_uri())).replace("TILE_SOURCE", tile)
    runner = shutil.which("qmltestrunner") or "/usr/lib/qt6/bin/qmltestrunner"
    with tempfile.TemporaryDirectory(prefix="omdroid-keyboard-test-") as temporary:
        directory = Path(temporary)
        (directory / "tst_keyboard.qml").write_text(harness, encoding="utf-8")
        env = {**os.environ, "QT_QPA_PLATFORM": "offscreen", "QT_QUICK_BACKEND": "software",
               "XDG_RUNTIME_DIR": str(directory)}
        return subprocess.run([runner, "-input", str(directory)], env=env, check=False).returncode


if __name__ == "__main__":
    raise SystemExit(main())
