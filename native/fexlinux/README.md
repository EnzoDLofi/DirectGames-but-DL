# x86-64 Linux programs, for Easy Anti-Cheat (attempt, not in the app)

Easy Anti-Cheat lets a game in under Wine when the game's maker has switched that on. Valve's "Proton
EasyAntiCheat Runtime" then hands over to a library for x86-64 Linux, and its starter looks into the game's
process (ptrace). Box64 has no complete ptrace, FEX with the changes below has.

FEX runs in its Linux mode with DroidDeck's changes (`droiddeck/`; the ones for anti-cheat are by StonkGuy and maxjivi05).

Tried on 2026-12-28 with Rocket League (Odin 3 Portal):
- With Android's /proc as it is, Easy Anti-Cheat stops with launch error 261: it is mounted with `hidepid`, so an app
  sees only its own processes, and Easy Anti-Cheat wants to see all there are.
- With root, a new /proc without `hidepid` in mounts of the game's own (`ns.c`): "Easy Anti-Cheat successfully loaded".

- Without root (the same day, Rocket League's module of 2026-12-18): launch error 256. It wants to look at process 1,
  which Android hides from apps.

So this is for phones with root: the game gets a real /proc, and Easy Anti-Cheat sees what there is to see. Nothing is
answered for it. On a phone without root it says no, and that stays so.

`patches/tracer-as-it-is.patch` is ours: a program that asks whether it is being traced gets the kernel's answer.
What stays different from a PC, because it belongs to translating one kind of processor into another: the processor
is described as an x86 one, a program's own list of memory leaves out the translator's, and its own seccomp state is
the one it set up itself.

## Controllers and sound

Wine for Linux finds controllers through SDL: `native/dgpads`, built for x86-64 Linux, lies in the small Linux as
`libSDL2-2.0.so.0` and reads the app's own controller files. Sound goes through The412Banner/directaudio
(LGPL-2.1-or-later): its driver for Wine is built by `fexwine.yml`, and its helper on Android's side,
`app/prebuilt/arm64-v8a/libdirectaudiorelay.so`, is the one of its release `directaudio-linux-v1.2.0`.
