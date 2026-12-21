---
navigation:
  title: Machine Rack and Servers
  parent: machines/index.md
  icon: rackmount:machine_rack
item_ids:
  - rackmount:machine_rack
  - rackmount:machine_server
---

# Machine Rack and Machine Servers

<BlockImage id="rackmount:machine_rack" scale="4" />

A <ItemLink id="rackmount:machine_server" /> is crafted from a real machine in a shell of its tier
(iron, gold, diamond or netherite with redstone and a cable). Put it in a
<ItemLink id="rackmount:machine_rack" /> and the rack runs that machine's recipes on its own slots,
using the network's power.

* **Vanilla:** Furnace, Blast Furnace, Smoker, Stonecutter, Smithing Table, and the **Assembler**
  (from a crafting table) that crafts from a 3×3 grid.
* **With Mekanism or EnderIO** installed, their machines and Mekanism factories become servers too
  (see [Other mods](../compat/mods.md)).

The rack has the slots of the machine it simulates (see [Slots and upgrades](slots-and-upgrades.md)).
Fill the inputs, take the outputs; the screen shows progress and status (Running, Idle, Output full,
Needs chemical, Needs tools...). For a stonecutter, pick the output you want.

The rack's sides show its machine and a status light: flickering green while running (cyan while
crafting for a job), dim green when idle, pulsing blue asleep, amber while waiting for something,
red when it cannot run.

Chemicals and fluids a recipe needs come from the network's storage into the rack's own tanks;
fluid results go back to storage.

<RecipesFor id="rackmount:machine_rack" />
