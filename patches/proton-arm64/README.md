# Patches for the ARM64 build of GE-Proton11-20

From [proton-cachyos-armv8](https://github.com/retroforge-linux/proton-cachyos-armv8), except `fex/0020`, which is ours.
The app doesn't install or offer any of this: the files are built with `scripts/proton-arm64/` and set up by hand.
Tested on one phone, a POCO X7 Pro (Mali-G720), on 2026-12-31.

## FEX (`fex/`, `build-fex.sh`)

| Test | GE's FEX | With the patches |
|---|---|---|
| Program that loads DLLs while Wine's heap is busy | hung 3 of 3 | hung 0 of 10 |
| Deep Rock Galactic, starts | hung 7 of 20, then 2 of 10 | hung 0 of 20 |
| Deep Rock Galactic, speed | 21.9 to 22.9 FPS | 22.5 to 23.1 FPS |
| Disney Infinity 1.0, starts | 16 of 16 good | 16 of 16 good |

Not tested:

- GTA V and Rocket League. How their anti-cheat reacts to a changed Proton is unknown.
- Whether Disney Infinity 1.0's rare freeze is gone: it didn't appear with either build.
- Memory after 10 minutes in Deep Rock Galactic compared with GE's FEX. It didn't grow with the patches.
- Each patch alone: only all of them together were tried, and a build without any.

## DXVK (`dxvk/`, `build-dxvk.sh`)

Works in Disney Infinity 1.0, but isn't worth using: it saves about 0.03 seconds per start, and 0.2 to 0.4 seconds with
1,400 small shaders.

Not tested:

- The time in Disney Infinity 1.0 with the screen on. The game may have read fewer shaders with it off.
- Any other game. Deep Rock Galactic runs on DirectX 12 and doesn't use DXVK.

## The fork's finished Proton

`cachyos-11.0-20261204-slr-armv8-r11` runs Notepad, and hung 10 of 10 times in the first test above: it lacks `fex/0020`.

Not tested: any game, so the value of the fork's Wine patches is unknown.
