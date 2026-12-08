#!/usr/bin/env python3
"""Compare the official release and build 121 on a disposable Android TV AVD."""

import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import time
from xml.etree import ElementTree

ORIGINAL = "com.nuvio.tv"
FORK = "com.nuviodebug.com"
ALIAS = "com.nuvio.tv.launcher.AppIconDefault"
RESULTS = Path("perf-results")
RESULTS.mkdir(exist_ok=True)
TRIALS = 3
SAMPLES = 10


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
        adb("shell", "rm", "-f", dump)
        description = adb("shell", "uiautomator", "dump", dump)
        try:
            source = adb("shell", "cat", dump)
            root = ElementTree.fromstring(source)
        except (RuntimeError, ElementTree.ParseError) as exc:
            error = f"{description}: {exc}"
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
    with (RESULTS / f"{label}.png").open("wb") as destination:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=destination,
                       check=True, timeout=15)


def launch(package: str) -> int:
    adb("shell", "am", "force-stop", package)
    output = adb("shell", "am", "start", "-W", "-n", f"{package}/{ALIAS}", timeout=60)
    startup = re.search(r"^TotalTime: (\d+)$", output, re.M)
    if "Status: ok" not in output or not startup:
        raise RuntimeError(f"Launch failed for {package}: {output}")
    return int(startup.group(1))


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
        launch(FORK)
        time.sleep(6)
        open_sidebar_settings()
    if toggle_state("Modern Sidebar") != modern:
        raise RuntimeError(f"Could not set Modern Sidebar to {modern}")
    if modern:
        set_toggle("Modern Sidebar Blur", blur)


def sample_cpu(package: str, label: str, navigate: bool) -> list[float]:
    pid = adb("shell", "pidof", "-s", package)
    if not pid.isdecimal():
        raise RuntimeError(f"Could not get main process for {package}: {pid}")
    with subprocess.Popen(
        ["adb", "shell", "top", "-b", "-d", "1", "-n", str(SAMPLES + 1), "-p", pid],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True
    ) as monitor:
        if navigate:
            start = time.monotonic()
            for index in range(16):
                time.sleep(max(0, start + 0.6 * (index + 1) - time.monotonic()))
                key("KEYCODE_DPAD_DOWN" if index % 2 == 0 else "KEYCODE_DPAD_UP")
        try:
            output, _ = monitor.communicate(timeout=20)
        except subprocess.TimeoutExpired:
            monitor.kill()
            monitor.communicate()
            raise
    (RESULTS / f"{label}.top.txt").write_text(output, encoding="utf-8")
    samples = []
    cpu_column = None
    for line in output.splitlines():
        columns = line.split()
        if not columns:
            continue
        header = line.replace("[", " ").replace("]", " ").split()
        if header and header[0] == "PID" and "%CPU" in header:
            cpu_column = header.index("%CPU")
        elif cpu_column is not None and columns[0] == pid and len(columns) > cpu_column:
            samples.append(float(columns[cpu_column].rstrip("%")))
    if len(samples) != SAMPLES + 1 or adb("shell", "pidof", "-s", package) != pid:
        raise RuntimeError(f"Incomplete CPU samples for {label}: {len(samples)}")
    return samples[1:]


def sample_ram(package: str, label: str) -> float:
    output = adb("shell", "dumpsys", "meminfo", package)
    (RESULTS / f"{label}.meminfo.txt").write_text(output, encoding="utf-8")
    pss = re.search(r"TOTAL PSS:\s+(\d+)", output)
    if pss is None:
        raise RuntimeError(f"No total PSS for {package}")
    return int(pss.group(1)) / 1024


def foreground(package: str) -> None:
    activities = adb("shell", "dumpsys", "activity", "activities")
    if not any(
        package + "/" in line
        for line in activities.splitlines()
        if "ResumedActivity" in line
    ):
        raise RuntimeError(f"{package} is not the foreground activity")


def measure(package: str, variant: str) -> dict:
    runs = []
    for trial in range(1, TRIALS + 1):
        label = f"{variant}-{trial}"
        startup = launch(package)
        time.sleep(14)
        foreground(package)
        if trial == 1:
            screenshot(f"{variant}-home")
        idle = sample_cpu(package, f"{label}-idle", navigate=False)
        ram_home = sample_ram(package, f"{label}-home")
        open_sidebar()
        if trial == 1:
            screenshot(f"{variant}-open")
        navigation = sample_cpu(package, f"{label}-navigation", navigate=True)
        foreground(package)
        ram_open = sample_ram(package, f"{label}-open")
        runs.append({
            "launch_ms": startup,
            "home_pss_mib": ram_home,
            "open_pss_mib": ram_open,
            "idle_cpu_percent_one_core": statistics.mean(idle),
            "navigation_cpu_percent_one_core": statistics.mean(navigation),
        })
        print(f"TRIAL {label} {json.dumps(runs[-1])}", flush=True)
    return {"variant": variant, "runs": runs, "median": {
        metric: round(statistics.median(run[metric] for run in runs), 2)
        for metric in runs[0]
    }}


def main() -> None:
    device = {prop: adb("shell", "getprop", prop) for prop in (
        "ro.build.version.sdk", "ro.product.model", "ro.product.cpu.abilist",
        "ro.dalvik.vm.native.bridge", "ro.build.fingerprint"
    )}
    device["display"] = adb("shell", "wm", "size")
    device["vcpu"] = adb("shell", "cat", "/sys/devices/system/cpu/online")
    print(f"DEVICE {json.dumps(device)}", flush=True)
    rows = []
    failures = []
    modern_cases = [("fork-modern-no-blur", True, False), ("fork-modern-blur", True, True)]
    builds = [(FORK, "menu-121.apk", modern_cases)]
    if os.environ.get("SIDEBAR_PERF_SCOPE") != "modern":
        builds = [
            (ORIGINAL, "original.apk", [("original", None, False)]),
            (FORK, "menu-121.apk", [("fork-legacy", None, False), *modern_cases]),
        ]
    for package, apk, cases in builds:
        try:
            print(f"INSTALL {package} {adb('install', apk, timeout=120)}", flush=True)
            launch(package)
            time.sleep(4)
            dismiss_onboarding()
        except (RuntimeError, subprocess.SubprocessError, ElementTree.ParseError) as error:
            failures.append(f"{package}: {error}")
            print(f"SETUP FAILED {package}: {error}", flush=True)
            continue
        for variant, modern, blur in cases:
            try:
                if modern is not None:
                    launch(package)
                    time.sleep(6)
                    configure_sidebar(modern, blur)
                row = measure(package, variant)
                rows.append(row)
                print(f"RESULT {json.dumps(row)}", flush=True)
            except (RuntimeError, subprocess.SubprocessError, ElementTree.ParseError) as error:
                print(f"CASE FAILED {variant}: {error}", flush=True)
                failures.append(f"{variant}: {error}")
                screenshot(f"{variant}-error")
        adb("shell", "am", "force-stop", package)
    result = {"device": device, "results": rows, "failures": failures}
    (RESULTS / "summary.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    table = [
        "| Build | Home PSS MiB | Sidebar PSS MiB | Idle CPU % | Navigation CPU % | Process launch ms |",
        "|---|---:|---:|---:|---:|---:|",
    ]
    for row in rows:
        m = row["median"]
        table.append(
            f"| {row['variant']} | {m['home_pss_mib']} | {m['open_pss_mib']} | "
            f"{m['idle_cpu_percent_one_core']} | {m['navigation_cpu_percent_one_core']} | "
            f"{m['launch_ms']} |"
        )
    print("\n".join(table), flush=True)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        summary.write("## Android TV 14 sidebar performance\n\n" + "\n".join(table) + "\n\n")
        summary.write("Medians from three runs per row. CPU percent is relative to one core.\n\n")
        summary.write("\n".join(f"- Incomplete: {failure}" for failure in failures))
    if failures:
        raise SystemExit("\n".join(failures))


if __name__ == "__main__":
    main()
