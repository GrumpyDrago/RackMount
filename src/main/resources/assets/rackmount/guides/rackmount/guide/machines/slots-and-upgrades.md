---
navigation:
  title: Slots and upgrades
  parent: machines/index.md
  icon: rackmount:machine_server
---

# Slots and upgrades

A Machine Rack shows only the slots of its server's machine: one input for a furnace, three for a
smithing table, nine for the Assembler, and so on. Swapping in a server with fewer slots sends what
no longer fits into network storage (or drops it if there is no room).

## Upgrades

The real mods' upgrades work in their servers, with the same effect as in the mod:

* **Mekanism:** Speed, Energy and (where the machine supports it) Chemical upgrades, up to 8 each.
  The Energy upgrade lowers energy use but never adds capacity: power always comes from the
  Controller.
* **EnderIO:** capacitors in the SAG Mill, Alloy Smelter and Slice'n'Splice, grinding balls in the
  SAG Mill (they wear and are used up as in EnderIO).

**A mod's upgrades only work in that mod's servers:** an EnderIO capacitor never fits a Mekanism
server, a Mekanism upgrade never fits an EnderIO one.

## Tools

The Slice'n'Splice server has an axe slot and a shears slot, as the machine does. Any mod's axe
(better than wood) and shears work: tools are not upgrades. The rack runs only with both, and each
operation takes one durability from each (Unbreaking helps) until they break; this also happens
when the rack is crafting for an autocrafting job. Without them the status is "Needs tools".

Each Slice'n'Splice input has its own slot, as in EnderIO: put the ingredients in the order the
recipe shows. Patterns keep that order too.
