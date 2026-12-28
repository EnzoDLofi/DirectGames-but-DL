# x86-64 Linux programs, for Easy Anti-Cheat (attempt, not in the app)

Easy Anti-Cheat lets a game in under Wine when the game's maker has switched that on. Valve's "Proton
EasyAntiCheat Runtime" then hands over to a library for x86-64 Linux, and its starter looks into the game's
process (ptrace). Box64 has no complete ptrace, FEX with the changes below has.

The way is DroidDeck's: FEX in its Linux mode with the patches of `tools/fex/patches` there (GPL-3.0; the ones for
anti-cheat are by StonkGuy, MIT, and maxjivi05), taken at a fixed commit when it is built.

One of them is left out: `0029`, which takes the words `hidepid` and `gid` out of the list of mounts that programs
read. Android mounts /proc that way, and Easy Anti-Cheat is known to refuse it (launch error 261). Here nothing is
hidden from an anti-cheat, so what it says about Android as it is counts.
