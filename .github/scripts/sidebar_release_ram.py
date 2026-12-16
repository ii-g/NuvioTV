#!/usr/bin/env python3
"""Compare Release memory on one disposable Android TV emulator."""

import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import time
from xml.etree import ElementTree

PACKAGE = "com.nuvio.tv"
CPU_SAMPLES = 10
RESULTS = Path("perf-results")
RESULTS.mkdir(exist_ok=True)
TRIALS = 3
SETTLE_SECONDS = 20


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
    dump = "/data/local/tmp/sidebar-perf.xml"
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
    for node in root.iter("node"):
        names = (node.get("text", ""), node.get("content-desc", ""))
        if any(label in name.split(", ") for name in names):
            return node
    return None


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


def click_label(label: str, offscreen_key: str = "KEYCODE_DPAD_DOWN") -> None:
    for _ in range(14):
        root = ui()
        target = node_with_label(root, label)
        focused, focused_nodes = descendants_of_focused(root)
        if target is None or focused is None:
            key(offscreen_key)
            continue
        if target in focused_nodes:
            key("KEYCODE_DPAD_CENTER")
            time.sleep(0.6)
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


def screenshot(label: str) -> None:
    try:
        with (RESULTS / f"{label}.png").open("wb") as destination:
            subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=destination,
                           check=True, timeout=15)
    except subprocess.SubprocessError as error:
        print(f"SCREENSHOT UNAVAILABLE {label}: {error}", flush=True)


def launch(package: str) -> None:
    adb("shell", "am", "force-stop", package)
    component = adb("shell", "cmd", "package", "resolve-activity", "--brief",
                    "-a", "android.intent.action.MAIN", "-c",
                    "android.intent.category.LEANBACK_LAUNCHER", package).splitlines()[-1]
    if not component.startswith(package + "/"):
        raise RuntimeError(f"No TV launcher for {package}: {component}")
    output = adb("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW",
                 "-n", component, timeout=60)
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


def set_toggle(label: str, enabled: bool) -> None:
    if toggle_state(label) != enabled:
        click_label(label)
        if toggle_state(label) != enabled:
            raise RuntimeError(f"Could not set {label} to {enabled}")


def open_sidebar_settings() -> None:
    open_sidebar()
    click_label("Settings")
    click_label("Layout")
    click_label("Sidebar & Navigation")


def configure_sidebar(modern: bool, blur: bool = False) -> None:
    open_sidebar_settings()
    if toggle_state("Modern Sidebar") != modern:
        click_label("Modern Sidebar")
        # Switching the scaffold resets the selected Settings category.
        launch(PACKAGE)
        time.sleep(6)
        open_sidebar_settings()
    if toggle_state("Modern Sidebar") != modern:
        raise RuntimeError(f"Could not set Modern Sidebar to {modern}")
    if modern:
        set_toggle("Modern Sidebar Blur", blur)


def foreground(package: str) -> None:
    activities = adb("shell", "dumpsys", "activity", "activities")
    if not any(
        package + "/" in line
        for line in activities.splitlines()
        if "ResumedActivity" in line
    ):
        raise RuntimeError(f"{package} is not the foreground activity")


def sample_ram(label: str) -> dict:
    output = adb("shell", "dumpsys", "meminfo", PACKAGE)
    (RESULTS / f"{label}.meminfo.txt").write_text(output, encoding="utf-8")
    pss = re.search(r"TOTAL PSS:\s+(\d+)", output)
    graphics = re.search(r"^\s*Graphics:\s+(\d+)", output, re.M)
    if pss is None:
        raise RuntimeError(f"No total PSS for {label}")
    return {
        "pss_mib": int(pss.group(1)) / 1024,
        "graphics_mib": int(graphics.group(1)) / 1024 if graphics else None,
    }


def sample_cpu(label: str, navigate: bool) -> float:
    pid = adb("shell", "pidof", "-s", PACKAGE)
    if not pid.isdecimal():
        raise RuntimeError(f"Could not resolve PID for {label}")
    with subprocess.Popen(
        ["adb", "shell", "top", "-b", "-d", "1", "-n", str(CPU_SAMPLES + 1), "-p", pid],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
    ) as monitor:
        try:
            if navigate:
                start = time.monotonic()
                for index in range(16):
                    time.sleep(max(0, start + 0.6 * (index + 1) - time.monotonic()))
                    key("KEYCODE_DPAD_DOWN" if index % 2 == 0 else "KEYCODE_DPAD_UP")
            output, _ = monitor.communicate(timeout=20)
        except (RuntimeError, subprocess.SubprocessError):
            monitor.kill()
            monitor.communicate()
            raise
    (RESULTS / f"{label}.top.txt").write_text(output, encoding="utf-8")
    samples = []
    cpu_column = None
    for line in output.splitlines():
        columns = line.split()
        header = line.replace("[", " ").replace("]", " ").split()
        if header and header[0] == "PID" and "%CPU" in header:
            cpu_column = header.index("%CPU")
        elif cpu_column is not None and len(columns) > cpu_column and columns[0] == pid:
            samples.append(float(columns[cpu_column].rstrip("%")))
    if len(samples) != CPU_SAMPLES + 1 or adb("shell", "pidof", "-s", PACKAGE) != pid:
        raise RuntimeError(f"Incomplete CPU samples for {label}: {len(samples)}")
    return statistics.mean(samples[1:])


def sample_navigation(label: str) -> dict:
    adb("shell", "dumpsys", "gfxinfo", PACKAGE, "reset")
    cpu = sample_cpu(label, navigate=True)
    output = adb("shell", "dumpsys", "gfxinfo", PACKAGE)
    (RESULTS / f"{label}.gfxinfo.txt").write_text(output, encoding="utf-8")
    frames = re.search(r"Total frames rendered: (\d+)", output)
    jank = re.search(r"^Janky frames: \d+ \(([\d.]+)%\)", output, re.M)
    p95 = re.search(r"^95th percentile: ([\d.]+)ms", output, re.M)
    return {
        "navigation_cpu_percent_one_core": cpu,
        "navigation_frames": int(frames[1]) if frames else None,
        "navigation_jank_pct": float(jank[1]) if jank else None,
        "navigation_p95_ms": float(p95[1]) if p95 else None,
    }


def measure(variant: str) -> dict:
    runs = []
    for trial in range(1, TRIALS + 1):
        label = f"{variant}-{trial}"
        launch(PACKAGE)
        wait_for_label("Home")
        time.sleep(SETTLE_SECONDS)
        foreground(PACKAGE)
        home = sample_ram(f"{label}-home")
        idle_cpu = sample_cpu(f"{label}-idle", navigate=False)
        if trial == 1:
            screenshot(f"{variant}-home")
        open_sidebar()
        time.sleep(3)
        foreground(PACKAGE)
        opened = sample_ram(f"{label}-open")
        if trial == 1:
            screenshot(f"{variant}-open")
        row = {
            "home_pss_mib": home["pss_mib"],
            "open_pss_mib": opened["pss_mib"],
            "idle_cpu_percent_one_core": idle_cpu,
            **sample_navigation(f"{label}-navigation"),
        }
        runs.append(row)
        print(f"TRIAL {label} {json.dumps(row)}", flush=True)
    medians = {}
    for metric in runs[0]:
        samples = [run[metric] for run in runs if run[metric] is not None]
        medians[metric] = round(statistics.median(samples), 2) if samples else None
    return {"variant": variant, "runs": runs, "median": medians}


def main() -> None:
    device = {prop: adb("shell", "getprop", prop) for prop in (
        "ro.build.version.sdk", "ro.product.cpu.abi", "ro.build.fingerprint"
    )}
    device["display"] = adb("shell", "wm", "size")
    print(f"DEVICE {json.dumps(device)}", flush=True)
    if device["ro.build.version.sdk"] != "34" or device["ro.product.cpu.abi"] != "x86":
        raise RuntimeError("Expected an API 34 x86 TV emulator")
    device["apk_abi"] = os.environ.get("MEASURE_ABI", "x86")
    # Allow the TV launcher and package manager to settle after boot.
    time.sleep(18)
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    adb("shell", "settings", "put", "system", "screen_off_timeout", "2147483647")

    rows = []
    failures = []
    builds = {
        "base": [("official", None, False)],
        "menu": [
            ("menu-sidebar-off", False, False),
            ("menu-blur-off", True, False),
            ("menu-blur-on", True, True),
        ],
    }
    for build, cases in builds.items():
        installed = False
        try:
            print(f"INSTALL {build}: {adb('install', f'{build}.apk', timeout=120)}", flush=True)
            installed = True
            launch(PACKAGE)
            time.sleep(6)
            dismiss_onboarding()
            for variant, modern, blur in cases:
                try:
                    launch(PACKAGE)
                    time.sleep(6)
                    if modern is not None:
                        configure_sidebar(modern, blur)
                    row = measure(variant)
                    rows.append(row)
                    print(f"RESULT {json.dumps(row)}", flush=True)
                except (RuntimeError, subprocess.SubprocessError, ElementTree.ParseError) as error:
                    failures.append(f"{variant}: {error}")
                    print(f"CASE FAILED {variant}: {error}", flush=True)
                    screenshot(f"{variant}-error")
                    try:
                        logs = adb("logcat", "-d", "-t", "120", "-s", "AndroidRuntime:E", "libc:F", "DEBUG:F")
                        (RESULTS / f"{variant}-errors.log").write_text(logs, encoding="utf-8")
                    except (RuntimeError, subprocess.SubprocessError):
                        pass
        except (RuntimeError, subprocess.SubprocessError, ElementTree.ParseError) as error:
            failures.append(f"{build}: {error}")
            print(f"SETUP FAILED {build}: {error}", flush=True)
            screenshot(f"{build}-setup-error")
        finally:
            if installed:
                try:
                    adb("uninstall", PACKAGE)
                except (RuntimeError, subprocess.SubprocessError) as error:
                    failures.append(f"{build} cleanup: {error}")

    result = {"device": device, "results": rows, "failures": failures}
    (RESULTS / "summary.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    table = [
        "| Release configuration | Home PSS MiB | Open sidebar PSS MiB | Idle CPU % | Navigation CPU % | Frames | Janky frames % | P95 frame ms |",
        "|---|---:|---:|---:|---:|---:|---:|---:|",
    ]
    for row in rows:
        values = " | ".join("—" if value is None else f"{value:.2f}" for value in row["median"].values())
        table.append(f"| {row['variant']} | {values} |")
    print("\n".join(table), flush=True)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        summary.write("## Android TV 14 Release memory comparison\n\n" + "\n".join(table) + "\n\n")
        summary.write(f"Median of {TRIALS} launches per row, settling {SETTLE_SECONDS}s on Home. "
                      "Guest mode. CPU is relative to one core. Both APKs skip the shared launch animation.\n")
        summary.write("\n".join(f"- Incomplete: {failure}" for failure in failures))
    if failures:
        raise SystemExit("\n".join(failures))


if __name__ == "__main__":
    main()
