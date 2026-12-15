#!/usr/bin/env python3
"""Compare the same sidebar exit on two Release APKs and two fixture rows."""

import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import re
from statistics import median
import struct
import subprocess
from threading import Event, Thread
import time
from urllib.parse import unquote
from xml.etree import ElementTree
import zlib

PACKAGE = os.environ.get("FOCUS_PACKAGE", "com.nuvio.tv.focustest")
ALIAS = "com.nuvio.tv.launcher.AppIconDefault"
RESULTS = Path("focus-results")
RESULTS.mkdir(exist_ok=True)
FIXTURE_PORT = 8765
FIXTURE_NAME = "Sidebar Focus Fixture"
MANIFEST_REQUESTED = Event()
CLOSE = "KEYCODE_DPAD_RIGHT"
CASES = (("A", 1), ("A", 4), ("B", 1), ("B", 4))


def adb(*args: str, timeout: int = 35) -> str:
    completed = subprocess.run(
        ["adb", *args], capture_output=True, text=True, timeout=timeout
    )
    if completed.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)}: {completed.stdout}{completed.stderr}")
    return completed.stdout.strip()


def key(button: str) -> None:
    adb("shell", "input", "keyevent", button)


def ui() -> ElementTree.Element:
    dump = "/data/local/tmp/sidebar-focus.xml"
    error = None
    for _ in range(4):
        try:
            adb("shell", "rm", "-f", dump)
            adb("shell", "timeout", "15", "uiautomator", "dump", dump, timeout=22)
            source = adb("shell", "cat", dump)
            root = ElementTree.fromstring(source)
        except (RuntimeError, subprocess.TimeoutExpired, ElementTree.ParseError) as exc:
            error = str(exc)
            time.sleep(1)
            continue
        if node_with_label(root, "Continue without account") is None:
            (RESULTS / "last-screen.xml").write_text(source, encoding="utf-8")
        return root
    raise RuntimeError(f"Could not read the TV accessibility tree: {error}")


def node_with_label(root: ElementTree.Element, label: str):
    matches = []
    for node in root.iter("node"):
        names = (node.get("text", ""), node.get("content-desc", ""))
        if any(label in name.split(", ") for name in names):
            matches.append(node)
    if re.fullmatch(r"Focus [AB] \d{2}", label):
        parents = {child: node for node in root.iter() for child in node}
        for match in matches:
            action = match
            while action.get("focusable") != "true" and action in parents:
                action = parents[action]
            if action.get("focusable") == "true":
                return action
        return None
    return next(iter(matches), None)


def wait_for_label(label: str, attempts: int = 5):
    for _ in range(attempts):
        root = ui()
        node = node_with_label(root, label)
        if node is not None:
            return root, node
    raise RuntimeError(f"Missing UI element: {label}")


def bounds(node: ElementTree.Element) -> tuple[int, int, int, int]:
    return tuple(map(int, re.findall(r"-?\d+", node.attrib["bounds"])))


def descendants_of_focused(root: ElementTree.Element):
    focused = next((node for node in root.iter("node") if node.get("focused") == "true"), None)
    return focused, set(focused.iter()) if focused is not None else set()


def focus_label(label: str, offscreen_key: str = "KEYCODE_DPAD_DOWN") -> None:
    for _ in range(14):
        root = ui()
        target = node_with_label(root, label)
        focused, focused_nodes = descendants_of_focused(root)
        if target is None or focused is None:
            key(offscreen_key)
            continue
        if target in focused_nodes:
            return
        left, top, right, bottom = bounds(target)
        focus_left, focus_top, focus_right, focus_bottom = bounds(focused)
        if right < focus_left:
            key("KEYCODE_DPAD_LEFT")
        elif left > focus_right:
            key("KEYCODE_DPAD_RIGHT")
        elif top + bottom < focus_top + focus_bottom:
            key("KEYCODE_DPAD_UP")
        else:
            key("KEYCODE_DPAD_DOWN")
    raise RuntimeError(f"Could not focus {label}")


def click_label(label: str, offscreen_key: str = "KEYCODE_DPAD_DOWN") -> None:
    focus_label(label, offscreen_key)
    key("KEYCODE_DPAD_CENTER")
    time.sleep(0.6)


def screenshot(label: str) -> None:
    try:
        with (RESULTS / f"{label}.png").open("wb") as destination:
            subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=destination,
                           check=True, timeout=15)
    except subprocess.SubprocessError as error:
        print(f"SCREENSHOT UNAVAILABLE {label}: {error}", flush=True)


def launch(package: str) -> None:
    adb("shell", "am", "force-stop", package)
    # Keep the launch animation out of both measurements.
    output = adb("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW",
                 "-n", f"{package}/{ALIAS}", timeout=60)
    if "Status: ok" not in output:
        raise RuntimeError(f"Launch failed for {package}: {output}")


def dismiss_onboarding() -> None:
    for _ in range(10):
        root = ui()
        for label in ("Continue without account", "Advanced", "Continue", "Continue for now"):
            if label == "Advanced" and node_with_label(root, "Choose your Nuvio experience") is None:
                continue
            action = node_with_label(root, label)
            if action is not None:
                click_label(label, offscreen_key="KEYCODE_DPAD_RIGHT")
                break
        else:
            if node_with_label(root, "Home") is not None:
                return
        time.sleep(2)
    raise RuntimeError("Could not reach Home from first-run onboarding")


def open_sidebar() -> None:
    root = ui()
    library = node_with_label(root, "Library")
    if library is None or library.get("text") != "Library":
        key("KEYCODE_BACK")
    wait_for_label("Settings")


def toggle_state(label: str) -> bool:
    root, title = wait_for_label(label)
    parents = {child: node for node in root.iter() for child in node}
    while title.get("checkable") != "true" and title in parents:
        title = parents[title]
    if title.get("checkable") != "true":
        raise RuntimeError(f"Could not determine state of {label}")
    return title.get("checked") == "true"


def open_sidebar_settings() -> None:
    open_sidebar()
    click_label("Settings")
    click_label("Layout")
    click_label("Sidebar & Navigation")


def configure_legacy_sidebar() -> None:
    open_sidebar_settings()
    if toggle_state("Modern Sidebar"):
        click_label("Modern Sidebar")
        # Switching the scaffold resets the selected Settings category.
        launch(PACKAGE)
        time.sleep(6)
        open_sidebar_settings()
    if toggle_state("Modern Sidebar"):
        raise RuntimeError("Could not turn off Modern Sidebar")


def foreground(package: str) -> None:
    activities = adb("shell", "dumpsys", "activity", "activities")
    if not any(
        package + "/" in line
        for line in activities.splitlines()
        if "ResumedActivity" in line
    ):
        raise RuntimeError(f"{package} is not the foreground activity")


def png(width: int, height: int, color: tuple[int, int, int]) -> bytes:
    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    pixels = (b"\x00" + bytes(color) * width) * height
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(pixels))
            + chunk(b"IEND", b""))


POSTER = png(90, 135, (74, 103, 157))
BACKDROPS = {"A": png(960, 540, (255, 15, 15)), "B": png(960, 540, (15, 15, 255))}
BACKDROP_REQUESTS = {row: Event() for row in BACKDROPS}
MANIFEST_URL = f"http://127.0.0.1:{FIXTURE_PORT}/manifest.json"
CATALOGS = {
    f"focus-{row.lower()}": [
        {"id": f"focus:{row}:{item}", "type": "movie", "name": f"Focus {row} {item:02d}",
         "poster": f"http://127.0.0.1:{FIXTURE_PORT}/poster.png", "posterShape": "poster",
         "background": f"http://127.0.0.1:{FIXTURE_PORT}/backdrop-{row}.png",
         "description": "Local focus comparison fixture"}
        for item in range(1, 13)
    ]
    for row in ("A", "B")
}


class FixtureHandler(BaseHTTPRequestHandler):
    def do_GET(self) -> None:
        path = self.path.split("?", 1)[0]
        if path == "/manifest.json":
            self.send_json({
                "id": "local.sidebar.focus.fixture", "version": "1.0.0",
                "name": FIXTURE_NAME, "description": "Two deterministic movie rows",
                "resources": ["catalog", "meta"], "types": ["movie"], "idPrefixes": ["focus:"],
                "catalogs": [{"id": key, "type": "movie", "name": f"Focus Row {key[-1].upper()}",
                              "showInHome": True} for key in CATALOGS],
            })
            MANIFEST_REQUESTED.set()
        elif path.startswith("/catalog/movie/"):
            catalog = path.split("/")[3].removesuffix(".json")
            self.send_json({"metas": CATALOGS.get(catalog, [])})
        elif path.startswith("/meta/movie/"):
            item_id = unquote(path.split("/")[-1].removesuffix(".json"))
            self.send_json({"meta": next((item for row in CATALOGS.values() for item in row
                                          if item["id"] == item_id), None)})
        elif path == "/poster.png":
            self.send_content(POSTER, "image/png")
        elif path.startswith("/backdrop-") and (row := path.removeprefix("/backdrop-").removesuffix(".png")) in BACKDROPS:
            self.send_content(BACKDROPS[row], "image/png")
            BACKDROP_REQUESTS[row].set()
        else:
            self.send_error(404)

    def send_json(self, payload: dict) -> None:
        self.send_content(json.dumps(payload).encode(), "application/json")

    def send_content(self, data: bytes, content_type: str) -> None:
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "public, max-age=3600")
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, format: str, *args: object) -> None:
        if not self.path.endswith("/poster.png"):
            super().log_message(format, *args)


def install_fixture() -> None:
    open_sidebar()
    click_label("Settings")
    click_label("Content & Discovery")
    click_label("Addons")
    click_label("https://example.com")
    time.sleep(1)
    adb("shell", "input", "text", MANIFEST_URL)
    key("KEYCODE_ENTER")
    if not MANIFEST_REQUESTED.wait(5):
        ime_state = adb("shell", "dumpsys", "input_method")
        if "mInputShown=true" in ime_state or "mIsInputViewShown=true" in ime_state:
            key("KEYCODE_BACK")
        click_label("Install")
        if not MANIFEST_REQUESTED.wait(12):
            raise RuntimeError("Addons never requested the local fixture manifest")
    # The Installed list may be offscreen. Check the actual catalog cards on Home.
    time.sleep(5)
    launch(PACKAGE)
    wait_for_label("Home")
    for _ in range(22):
        root = ui()
        if node_with_label(root, "Focus A 01") is not None:
            focus_label("Focus A 01")
            return
        if any((node.get("text") or "").startswith("Focus Row A") for node in root.iter("node")):
            time.sleep(1)
        else:
            key("KEYCODE_DPAD_DOWN")
    raise RuntimeError("Could not scroll to fixture row A on Home")


def label_for_card(node: ElementTree.Element) -> str | None:
    attributes = (node.get("text", ""), node.get("content-desc", ""))
    for value in attributes:
        match = re.search(r"\bFocus [AB] \d{2}\b", value)
        if match:
            return match.group()
    return None


def describe(root: ElementTree.Element) -> dict:
    focused, descendants = descendants_of_focused(root)
    card = next((label for node in descendants if (label := label_for_card(node))), None)
    visible = {}
    for node in root.iter("node"):
        label = label_for_card(node)
        if label and label not in visible:
            visible[label] = list(bounds(node))
    return {
        "card": card,
        "drawer_expanded": any(node.get("text") == "Library" for node in root.iter("node")),
        "focused_label": None if focused is None else focused.get("text") or focused.get("content-desc"),
        "visible": visible,
    }


def focus_card(row: str, item: int) -> dict:
    target = f"Focus {row} {item:02d}"
    if describe(ui())["drawer_expanded"]:
        key(CLOSE)
    for _ in range(14):
        snapshot = describe(ui())
        current = snapshot["card"]
        if current == target:
            return snapshot
        if current and current.startswith(f"Focus {row} "):
            key("KEYCODE_DPAD_RIGHT" if int(current[-2:]) < item else "KEYCODE_DPAD_LEFT")
        else:
            focus_label(f"Focus {row} 01", offscreen_key="KEYCODE_DPAD_DOWN")
    raise RuntimeError(f"Could not focus fixture card {target}")


def measure(row: str, item: int, role: str) -> dict:
    before = focus_card(row, item)
    screenshot(f"{role}-{row}{item}-before")
    # Open the same legacy drawer from either the first or a scrolled card.
    adb("shell", "input", "keyevent", "--longpress", "KEYCODE_BACK")
    wait_for_label("Settings")
    opened = describe(ui())
    if not opened["drawer_expanded"]:
        raise RuntimeError(f"Drawer didn't expand from {before['card']}: {opened}")
    screenshot(f"{role}-{row}{item}-opened")
    key(CLOSE)
    time.sleep(1.2)
    foreground(PACKAGE)
    after = describe(ui())
    screenshot(f"{role}-{row}{item}-after")
    return {"row": row, "item": item, "before": before, "opened": opened, "after": after}


def verify_legacy_order() -> dict:
    before = focus_card("B", 1)
    if "Focus B 02" not in before["visible"]:
        raise RuntimeError("The lower fixture row is not visible before opening the menu")
    adb("shell", "input", "keyevent", "--longpress", "KEYCODE_BACK")
    opened, _ = wait_for_label("Settings")
    screenshot("legacy-sidebar-order")
    destinations = ("Search", "Home", "Discover", "Library", "Calendar", "Settings")
    order = sorted(
        ((bounds(node)[1], node.get("text")) for node in opened.iter("node")
         if node.get("text") in destinations),
    )
    actual = list(dict.fromkeys(label for _, label in order))
    expected = [label for label in destinations if label in actual]
    if actual != expected or not {"Search", "Home", "Library", "Settings"}.issubset(actual):
        raise RuntimeError(f"Unexpected sidebar order: {actual}")
    focus_path = []
    for label, button in (("Home", "KEYCODE_DPAD_UP"), ("Search", "KEYCODE_DPAD_DOWN"),
                          ("Home", "KEYCODE_DPAD_CENTER")):
        _, focused_nodes = descendants_of_focused(ui())
        if not any(label == node.get("text") or label in node.get("content-desc", "").split(", ")
                   for node in focused_nodes):
            names = [(node.get("text"), node.get("content-desc")) for node in focused_nodes]
            raise RuntimeError(f"Expected {label} to be focused, got {names}")
        focus_path.append(label)
        key(button)
    for _ in range(6):
        after = describe(ui())
        if not after["drawer_expanded"] and "Focus B 02" not in after["visible"]:
            foreground(PACKAGE)
            screenshot("home-after-reselection")
            return {"order": actual, "focus_path": focus_path, "before": before["card"],
                    "home_scrolled_to_top": True}
    raise RuntimeError(f"Reselecting Home did not scroll away from the lower row: {after}")


def configure_thumbnail_sidebar() -> None:
    open_sidebar_settings()
    if not toggle_state("Modern Sidebar"):
        click_label("Modern Sidebar")
        launch(PACKAGE)
        time.sleep(6)
        open_sidebar_settings()
    if not toggle_state("Modern Sidebar Blur"):
        click_label("Modern Sidebar Blur")
    if not toggle_state("Modern Sidebar Blur"):
        raise RuntimeError("Could not enable the backdrop setting")


def menu_background_pixel() -> tuple[int, int, int]:
    frame = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True, check=True, timeout=15).stdout
    width, height, fmt = struct.unpack_from("<III", frame)
    header = len(frame) - width * height * 4
    if fmt not in (1, 2) or header not in (12, 16):
        raise RuntimeError(f"Unexpected screenshot format {fmt} at {width}x{height} ({header})")
    # Sample the gap between the profile header and the first menu option.
    samples = [header + 4 * (y * width + x)
               for y in range(int(height * .114), int(height * .144), 2)
               for x in range(int(width * .06), int(width * .15), 2)]
    return tuple(int(median(frame[pixel + channel] for pixel in samples)) for channel in range(3))


def verify_sidebar_thumbnail() -> dict:
    result = {}
    for row, dominant in (("A", 0), ("B", 2)):
        focus_card(row, 1)
        if not BACKDROP_REQUESTS[row].wait(12):
            raise RuntimeError(f"The fixture backdrop {row} was never loaded")
        time.sleep(2)
        adb("shell", "input", "keyevent", "--longpress", "KEYCODE_BACK")
        wait_for_label("Settings")
        time.sleep(1.2)
        pixel = menu_background_pixel()
        screenshot(f"sidebar-thumbnail-{row.lower()}")
        print(f"THUMBNAIL_SAMPLE {row} {pixel}", flush=True)
        if pixel[dominant] - max(color for channel, color in enumerate(pixel) if channel != dominant) < 26:
            raise RuntimeError(f"The sidebar did not display the tint of fixture {row}: {pixel}")
        result[row] = pixel
    return result


def main() -> None:
    apk = os.environ["FOCUS_APK"]
    role = os.environ["FOCUS_ROLE"]
    samples = []
    order_result = None
    error = None
    with ThreadingHTTPServer(("127.0.0.1", FIXTURE_PORT), FixtureHandler) as server:
        Thread(target=server.serve_forever, daemon=True).start()
        try:
            time.sleep(15)
            adb("reverse", f"tcp:{FIXTURE_PORT}", f"tcp:{FIXTURE_PORT}")
            adb("install", apk, timeout=120)
            launch(PACKAGE)
            time.sleep(6)
            dismiss_onboarding()
            if role == "sidebar-thumbnail":
                configure_thumbnail_sidebar()
            else:
                configure_legacy_sidebar()
            launch(PACKAGE)
            install_fixture()
            if role == "sidebar-thumbnail":
                order_result = verify_sidebar_thumbnail()
                print("THUMBNAIL_RESULT " + json.dumps(order_result), flush=True)
            elif role == "legacy-order":
                order_result = verify_legacy_order()
                print("ORDER_RESULT " + json.dumps(order_result), flush=True)
            else:
                for row, item in CASES:
                    sample = measure(row, item, role)
                    samples.append(sample)
                    print("FOCUS_RESULT " + json.dumps(sample), flush=True)
        except (RuntimeError, subprocess.SubprocessError, ElementTree.ParseError) as failure:
            error = str(failure)
            print(f"FOCUS_ERROR {error}", flush=True)
            screenshot(f"{role}-error")
            tree = RESULTS / "last-screen.xml"
            if tree.exists():
                root = ElementTree.parse(tree).getroot()
                labels = [
                    node.get("text") or node.get("content-desc")
                    for node in root.iter("node")
                    if node.get("text") or node.get("content-desc")
                ]
                print("FOCUS_LAST_LABELS " + json.dumps(labels[:80]), flush=True)
            try:
                logs = adb("logcat", "-d", "-t", "300", "-s", "AddonRepositoryImpl", "AndroidRuntime:E", "libc:F")
                (RESULTS / f"{role}-errors.log").write_text(logs, encoding="utf-8")
            except (RuntimeError, subprocess.SubprocessError):
                pass
        finally:
            server.shutdown()
    result = {"role": role, "samples": samples, "order_check": order_result, "error": error}
    (RESULTS / "summary.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        summary.write(f"## Sidebar exit focus on {role}\n\n")
        if order_result and role == "sidebar-thumbnail":
            summary.write("- The expanded sidebar reflected both cached test backdrops.\n")
        elif order_result:
            summary.write("- First-to-last destinations: " + ", ".join(order_result["order"]) + "\n")
            summary.write("- Remote focus: Home → Search → Home\n")
            summary.write("- Selecting Home returned the screen to the top.\n")
        for sample in samples:
            before = sample["before"]["card"]
            after = sample["after"]["card"]
            summary.write(f"- {before} to {after or 'no catalog card focused'}\n")
        if error:
            summary.write(f"\nIncomplete: {error}\n")
    if error:
        raise SystemExit(error)


if __name__ == "__main__":
    main()
