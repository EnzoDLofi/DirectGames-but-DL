# x86-64 Linux programs, for Easy Anti-Cheat (attempt, not in the app)

Easy Anti-Cheat lets a game in under Wine when the game's maker has switched that on. Valve's "Proton
EasyAntiCheat Runtime" then hands over to a library for x86-64 Linux, and its starter looks into the game's
process (ptrace). Box64 has no complete ptrace, FEX with the changes below has.

The way is DroidDeck's: FEX in its Linux mode with the patches of `tools/fex/patches` there (GPL-3.0; the ones for
anti-cheat are by StonkGuy, MIT, and maxjivi05), taken at a fixed commit when it is built.

Tried on 2026-12-28 with Rocket League (Odin 3 Portal):
- With Android's /proc as it is, Easy Anti-Cheat stops with launch error 261: it is mounted with `hidepid`, so an app
  sees only its own processes, and Easy Anti-Cheat wants to see all there are.
- With root, a new /proc without `hidepid` in mounts of the game's own (`ns.c`): "Easy Anti-Cheat successfully loaded".

Most phones have no root. DroidDeck's `0029` lists the /proc of the game's surroundings as one of its own, as it is in
a container with its own process numbers: everything in the list can be seen, and what is outside is not there. The
programs still do not learn that there is a phone around them, and nobody at Epic has said yes to that; players have
to know that playing online is at their own risk.

`patches/tracer-as-it-is.patch` is ours: a program that asks whether it is being traced gets the kernel's answer.
What stays different from a PC, because it belongs to translating one kind of processor into another: the processor
is described as an x86 one, a program's own list of memory leaves out the translator's, and its own seccomp state is
the one it set up itself.
