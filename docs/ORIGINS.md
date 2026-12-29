# Where DirectGames comes from

DirectGames is a project of its own. It is not a fork of another app: it began as an empty repository with a design document, and its screen path was written new for it. Like every app of this kind it also stands on the work of many others, and this page says plainly which part is which.

It describes version 0.8.1. All times are US Eastern (EST).

## How it began

[Bannerlator](https://github.com/The412Banner/Bannerlator), an app by the same developer, had grown to 583 MB, and much of its work goes into X11 and Wayland, the display servers Wine expects on Linux. The question was whether a small app could do without both.

The [design document](superpowers/specs/2026-12-23-directgames-design.md) was written before any code. It compares three ways, and picks the one with the fewest parts: a display driver of our own for Wine, which is now called [WineDirect](WINEDIRECT.md).

| When | What | Change |
|---|---|---|
| Dec 23, 12:31 PM | The design document, the first thing in this repository | [ff81627](https://github.com/The412Banner/DirectGames/commit/ff81627e20a012a13ff1285ae9b2953ec215f133) |
| 12:44 PM | Wine runs in a plain Android process with a 14 MB set of helpers | [798f498](https://github.com/The412Banner/DirectGames/commit/798f498a383bddca154489b3a173cee814f90978) |
| 12:46 PM | WineDirect, first version | [801a959](https://github.com/The412Banner/DirectGames/commit/801a959fd1073bc1d895bbfeb0c534a860044d18) |
| 12:49 PM | The messages between Wine and the app, and the Vulkan part | [b72d054](https://github.com/The412Banner/DirectGames/commit/b72d054567cf387760b72631c6b03b491bd36f92) |
| 12:53 PM | The screen engine | [bea6622](https://github.com/The412Banner/DirectGames/commit/bea66224363f344e12cb727ab5c9664489a84296) |
| 1:37 PM | The first game, DiRT Showdown, runs on an AYN Odin 3 Portal | [07c52ca](https://github.com/The412Banner/DirectGames/commit/07c52ca7e31b1244c1ddec5fa010846c4d5b1493) |
| 4:48 PM | OpenGL games | [298ff03](https://github.com/The412Banner/DirectGames/commit/298ff03b25c0a88f770ba0199c25178423c754b1) |
| 9:57 PM | The stores, with Bannerlator's store engine | [6534b53](https://github.com/The412Banner/DirectGames/commit/6534b53143b44546560d7773d458efaaf436188e) |
| Dec 25 | The repository becomes public, with version 0.6 | [Releases](https://github.com/The412Banner/DirectGames/releases) |
| Dec 27 | Mac games, with Machlator | [fc7a7fc](https://github.com/The412Banner/DirectGames/commit/fc7a7fcd3375ca13869a517b3768e13c211ebf56) |
| Dec 28 | Easy Anti-Cheat, with DroidDeck's Wine and FEX | [2d84b87](https://github.com/The412Banner/DirectGames/commit/2d84b8747f4394be6f1e785590d5fa635036d355) |
| Dec 28 | Retro, with the engines of libretro | [55d6727](https://github.com/The412Banner/DirectGames/commit/55d6727e7d38f99226fcee035de1327b508867d5) |

It went this fast because much was known already from Bannerlator, and because AI tools are used in the development.

## What is new here

| Part | What it does | Size |
|---|---|---|
| [winedirect.drv](../wine/winedirect.drv) | Wine's display driver: windows, pointer, touch, keys, clipboard, without a display server | about 1,800 lines of C |
| [dgvk](../native/dgvk) | gives a game screen buffers the display can show directly | about 3,400 lines of Rust |
| [dglink](../native/dglink) | the messages between the two sides | about 300 lines of Rust |
| [dgscreen](../native/dgscreen) | the app's screen engine | about 3,900 lines of Rust |
| [native/retro](../native/retro) | runs libretro's engines and brings their picture into the same screen engine | C++ |
| [The app](../app/src/main/java/com/directgames) | library, menus, settings, starting a game | about 24,000 lines of Kotlin, some of it from Bannerlator and DroidDeck |

Three places in the screen path are not new, and are marked in the code: the description of the screen for HDR ([edid.c](../wine/winedirect.drv/edid.c)) comes from our Wayland work for Bannerlator, the way to tell DirectX versions apart ([api.rs](../native/dgvk/src/api.rs)) is Bannerlator's, and the shaders that convert PC textures for Mali chips are [MaliBridge's](../native/dgvk/shaders/README.md).

## What comes from Bannerlator

Frame generation, screen effects, controllers, the HUD, the on-screen buttons' pictures, the desktop's look and the base of the store engine. Bannerlator has roots of its own: it continues Star Bionic, which goes back to [Winlator](https://github.com/brunodev85/winlator). What was copied is listed in [native/bannerlator](../native/bannerlator/README.md).

## What comes from others

- **Running Windows games:** Wine, Proton, DXVK, VKD3D-Proton, FEX, Box64 and Mesa. Game compatibility is largely their work.
- **Stores:** Steam from WinNative by way of Bannerlator, Epic from Legendary and GameNative, GOG from heroic-gogdl and comet, Amazon from nile and GameNative, Xbox from Xodus and Nexus, EA, Ubisoft and Rockstar from DroidDeck.
- **Recomps and Easy Anti-Cheat:** DroidDeck. **Mac games:** Machlator by K1rAQu. **Retro:** libretro and the makers of its engines.
- **Ideas:** giving a game's pictures straight to Android's display was first shown for Winlator by Pipetto's [DisplayX](https://github.com/Pipetto-crypto/DisplayX). DirectGames did not invent that. It takes it further, to windows, touch and keys, and uses none of DisplayX's code.

The full list with licences is in [CREDITS.md](CREDITS.md).

## Other apps with the same goal

Several apps now show games on Android without copying the picture, and most use the same open projects for the rest. Similar features and similar names follow from that. They do not make one app a copy of another; the code does.

## See for yourself

- The [history](https://github.com/The412Banner/DirectGames/commits/main) shows every change since the design document, with its date.
- The [progress log](../PROGRESS_LOG.md) says what was tried, what worked and what did not.
- The [code](https://github.com/The412Banner/DirectGames) is open under the GPL-3.0. Anyone may compare it with any other project.

If you find something of yours here that is not credited, please [open an issue](https://github.com/The412Banner/DirectGames/issues) and name the file. It will be looked at and put right.
