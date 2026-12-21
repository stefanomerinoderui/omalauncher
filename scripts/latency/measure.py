#!/usr/bin/env python3
"""Measures click-to-screen latency and FIFO frame drops of a Vulkan window in the debug build.

usage: scripts/latency/measure.py [--out DIR]

Needs a device (ANDROID_SERIAL if there are several), OMALAUNCHER_PKG as for scripts/dev.sh,
and gcc, wayland, wayland-protocols, vulkan-headers and vulkan-icd-loader in the guest.
"""
import argparse
import collections
import json
import os
import random
import re
import statistics
import subprocess
import sys
import tempfile
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
DEV = HERE.parent / "dev.sh"
PKG = os.environ.get("OMALAUNCHER_PKG", "dev.omalauncher")
TRACE = "/data/misc/perfetto-traces/latency.pb"
CLICKS = 40
FRAMES = 600
VARIANTS = {"layer": "OMALAUNCHER_VK_WSI=1", "native": "OMALAUNCHER_VK_WSI_DISABLE=1"}


def adb(*args, check=True, **kwargs):
    return subprocess.run(["adb", *args], check=check, capture_output=True, text=True, errors="replace", **kwargs).stdout


def guest(command, wait=120):
    return subprocess.Popen([str(DEV), "exec", command, str(wait)], stdout=subprocess.PIPE, text=True, errors="replace")


def build_client():
    adb("push", str(HERE / "client.c"), "/data/local/tmp/latency-client.c")
    adb("shell", f"run-as {PKG} cp /data/local/tmp/latency-client.c files/tmp/latency-client.c")
    build = guest(
        "cd /tmp && x=/usr/share/wayland-protocols/stable/xdg-shell/xdg-shell.xml && "
        "wayland-scanner client-header $x xdg-shell.h && wayland-scanner private-code $x xdg-shell.c && "
        "gcc -O2 -I. -o latency-client latency-client.c xdg-shell.c -lvulkan -lwayland-client 2>&1 && echo built"
    )
    output = build.communicate()[0]
    if "built" not in output.split():
        sys.exit(f"the client didn't build in the guest:\n{output}")


def mouse_script():
    def command(verb, **values):
        return json.dumps({"id": 1, "command": verb, **values})

    def inject(*events):
        return command("inject", events=list(events))

    random.seed(1)
    lines = [
        command("register", name="latency-mouse", vid=0x1234, pid=0x5678, bus="usb", configuration=[
            {"type": "UI_SET_EVBIT", "data": ["EV_KEY", "EV_REL"]},
            {"type": "UI_SET_KEYBIT", "data": ["BTN_LEFT"]},
            {"type": "UI_SET_RELBIT", "data": ["REL_X", "REL_Y"]},
        ]),
        command("delay", duration=1500),
        inject("EV_REL", "REL_X", -5000, "EV_REL", "REL_Y", -5000, "EV_SYN", "SYN_REPORT", 0),
    ]
    for _ in range(17):
        lines += [command("delay", duration=20), inject("EV_REL", "REL_X", 8, "EV_REL", "REL_Y", 18, "EV_SYN", "SYN_REPORT", 0)]
    lines.append(command("delay", duration=500))
    for _ in range(CLICKS):
        lines += [
            inject("EV_KEY", "BTN_LEFT", 1, "EV_SYN", "SYN_REPORT", 0),
            command("delay", duration=80),
            inject("EV_KEY", "BTN_LEFT", 0, "EV_SYN", "SYN_REPORT", 0),
            command("delay", duration=random.randint(250, 400)),
        ]
    return "\n".join(lines) + "\n"


def start_trace(milliseconds):
    config = (
        "buffers { size_kb: 65536 }\n"
        'data_sources { config { name: "android.surfaceflinger.frametimeline" } }\n'
        f"duration_ms: {milliseconds}\n"
    )
    tracer = subprocess.Popen(["adb", "shell", f"perfetto --txt -c - -o {TRACE}"], stdin=subprocess.PIPE,
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, text=True)
    tracer.stdin.write(config)
    tracer.stdin.close()
    return tracer


def fields(data):
    def varint(at):
        value = shift = 0
        while True:
            byte = data[at]
            at += 1
            value |= (byte & 127) << shift
            shift += 7
            if byte < 128:
                return value, at

    at = 0
    while at < len(data):
        key, at = varint(at)
        number, wire = key >> 3, key & 7
        if wire == 0:
            value, at = varint(at)
        elif wire == 2:
            length, at = varint(at)
            value, at = data[at:at + length], at + length
        elif wire in (1, 5):
            length = 8 if wire == 1 else 4
            value, at = int.from_bytes(data[at:at + length], "little"), at + length
        else:
            raise ValueError(f"unknown protobuf wire type {wire}")
        yield number, value


def display_frames(path):
    """(start, shown) of every display frame in a Perfetto trace, in CLOCK_MONOTONIC nanoseconds."""
    boot_offset, opened, frames = 0, {}, []
    for _, packet in fields(path.read_bytes()):
        values = collections.defaultdict(list)
        for number, value in fields(packet):
            values[number].append(value)
        for snapshot in values[6]:
            clocks = {}
            for number, value in fields(snapshot):
                if number == 1:
                    clock = dict(fields(value))
                    clocks[clock[1]] = clock.get(2, 0)
            if 3 in clocks and 6 in clocks:
                boot_offset = clocks[6] - clocks[3]
        for event in values[76]:
            for kind, body in fields(event):
                cookie = dict(fields(body)).get(1)
                if kind == 2:
                    opened[cookie] = values[8][0]
                elif kind == 5 and cookie in opened:
                    frames.append((opened.pop(cookie), values[8][0]))
    return sorted((start - boot_offset, shown - boot_offset) for start, shown in frames)


def spread(values):
    if not values:
        return "no samples"
    ordered = sorted(values)
    return f"median {statistics.median(ordered):5.1f} ms, p90 {ordered[int(len(ordered) * .9)]:5.1f} ms, n={len(ordered)}"


def run_client(mode, variant, count):
    return guest(f"sleep 1; env {VARIANTS[variant]} /tmp/latency-client {mode} {count}")


def read_until(client, marker):
    lines = []
    for line in client.stdout:
        lines.append(line.split())
        if line.strip() == marker:
            return lines
    sys.exit(f"the client stopped before '{marker}': {lines[-5:]}")


def measure_clicks(variant, out):
    client = run_client("input", variant, CLICKS)
    read_until(client, "ready")
    tracer = start_trace(24000)
    time.sleep(2)
    events = adb("shell", "getevent -lt > /data/local/tmp/latency-events & p=$!; "
                          "uinput /data/local/tmp/latency-mouse.json; sleep 1; kill $p; cat /data/local/tmp/latency-events")
    rows = read_until(client, "end")
    tracer.wait()
    trace = out / f"{variant}-clicks.pb"
    adb("pull", TRACE, str(trace))
    client.wait()

    pattern = re.compile(r"\[\s*([\d.]+)\].*BTN_(?:LEFT|MOUSE)\s+DOWN")
    downs = [int(float(m.group(1)) * 1e9) for m in map(pattern.search, events.splitlines()) if m]
    frames = display_frames(trace)
    delivered, total = [], []
    for row in rows:
        if len(row) != 3 or row[0] != "E":
            continue
        received, started = int(row[1]), int(row[2])
        down = max((d for d in downs if d <= received), default=None)
        shown = min((end for start, end in frames if start > started), default=None)
        if down is None or shown is None or received - down > 2e8 or shown - started > 2e8:
            continue
        delivered.append((received - down) / 1e6)
        total.append((shown - down) / 1e6)
    print(f"  click to client: {spread(delivered)}")
    print(f"  click to shown:  {spread(total)}")


def measure_stream(variant, out):
    tracer = start_trace(20000)
    time.sleep(1)
    client = run_client("stream", variant, FRAMES)
    rows = read_until(client, "end")
    tracer.wait()
    trace = out / f"{variant}-stream.pb"
    adb("pull", TRACE, str(trace))
    client.wait()

    starts = [int(row[1]) for row in rows if len(row) == 2 and row[0] == "F"]
    shown = sorted(end for _, end in display_frames(trace))
    first, last = starts[60], starts[-20]
    delay = 30_000_000
    presented = sum(first <= s < last for s in starts)
    displayed = sum(first + delay <= end < last + delay for end in shown)
    print(f"  FIFO: {displayed} frames shown of {presented} presented")
    newest = max((end for end in shown if end < starts[-1] + 100_000_000), default=None)
    if newest:
        print(f"  FIFO: newest frame shown {(newest - starts[-1]) / 1e6:.1f} ms after its start")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out", type=Path, help="keep the traces here")
    out = parser.parse_args().out or Path(tempfile.mkdtemp(prefix="omalauncher-latency-"))
    out.mkdir(parents=True, exist_ok=True)
    build_client()
    script = out / "mouse.json"
    script.write_text(mouse_script())
    adb("push", str(script), "/data/local/tmp/latency-mouse.json")
    for variant in VARIANTS:
        print(f"== {variant}", flush=True)
        for measure in (measure_clicks, measure_stream):
            adb("shell", "input keyevent HOME")
            time.sleep(2)
            measure(variant, out)
    adb("shell", "rm -f /data/local/tmp/latency-*")
    print(f"traces in {out}")


if __name__ == "__main__":
    main()
