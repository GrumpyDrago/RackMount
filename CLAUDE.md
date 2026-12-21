# Rackmount — rules for Claude Code
Read docs/DESIGN.md before making changes. It is the source of truth.

1. Never access Level, BlockEntity, capabilities, or any world state from a network or planner thread. All world access goes through the world bridge on the main thread.
2. Each network's state has exactly one writer: its pinned network thread. Other threads use commands, effects or immutable snapshots.
3. `core/` must not import net.minecraft or net.neoforged. Keep it pure and unit-tested.
4. Racks and cables must not tick. Use events and network-thread processing.
5. Items move only through StorageTransaction (reserve → commit/rollback). Any new item path needs a dupe test.
6. Never store storage contents on an item; store a UUID and keep contents in SavedData.
7. Code depending on another mod lives in compat/<modid>, uses compileOnly deps, and is only class-loaded when that mod is present.
8. All gameplay numbers come from config or datapack JSON, never hard-coded.
9. Work one phase at a time (DESIGN.md §15). A phase is done only when its acceptance criteria pass.
10. If a change contradicts DESIGN.md, update the doc and the Decision Log in the same change, or ask first.
11. Treat [VERIFY] items as unconfirmed: check the actual API in the dependency version before using.
12. A mod's machine upgrades work only in that mod's own Machine Servers (never e.g. EnderIO capacitors in Mekanism servers or the reverse). Every compat's upgrade slots get kinds in the mod's namespace and accept only that mod's items (DESIGN.md §7.7).