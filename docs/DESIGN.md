# Rackmount — Design Document

> **Name:** Rackmount (mod id `rackmount`).
> **Target:** Minecraft 1.21.1 · NeoForge 21.1.x · Java 21
> **Status:** Pre-implementation. This document is the source of truth; code follows it.

---

## 0. How to use this document (for humans and Claude Code)

- Keep this file at `docs/DESIGN.md` in the repo.
- Add a `CLAUDE.md` at the repo root containing at least the block in **§17**, so every Claude Code session reads the hard rules first.
- Work **one phase at a time** (§15). Each phase has acceptance criteria; a phase is done only when they pass.
- When a decision changes, update this file in the same change and add a line to the **Decision Log** (§18). Code and doc must never disagree.
- Anything marked **[VERIFY]** is an assumption about NeoForge or Mekanism APIs that must be checked against the actual version in `build.gradle` before relying on it.
- Numbers in §11 are **starting defaults**, all configurable. Balance is tuned by playtesting, not by editing code.

---

## 1. Vision

A digital storage, processing and autocrafting mod built around **server racks**. Instead of placing real machines and wiring them with import/export buses, players craft a real machine (e.g. a Mekanism Crusher) into a **Machine Server**, install it in a **rack**, and the network runs that machine's recipes *virtually*.

**Goals**

1. **Performance first.** No per-block ticking for racks or cables. Network logic runs on a dedicated network thread; the main thread only does world I/O.
2. **Readable logistics.** One cable carrying data and power. Capacity is network-wide (ports), not per-cable routing.
3. **Full autocrafting** comparable in scope to AE2 / Refined Storage.
4. **Mod-agnostic.** Works with vanilla only. Other mods' machines appear only when that mod is installed, and are never required.
5. **Data-driven.** Machine Server types are defined in datapack JSON so modpack makers can add or rebalance them without code.

**Non-goals (explicitly out of scope)**

- Create support (kinetic / rotational machines).
- Standalone (non-networked) racks. Without a network, players use the real machines.
- Generators, mob farms, or any server that interacts with the world (miners, planters, placers).
- Block-break protection. Use a claims mod; Security (§10) controls *network access* only.
- Running networks in unloaded chunks / offline catch-up (v1).

---

## 2. Glossary

| Term | Meaning |
|---|---|
| **Network** | All blocks connected by cable to exactly one Controller. |
| **Controller** | The block that defines a network and takes power into it (with any Energy Input Adapters). One per network. |
| **Rack** | Any network block that holds servers or provides a network function. |
| **Server** | An item installed in a rack (Machine Server, Storage Server, Pattern, Compute module, Access Card). |
| **Machine Rack** | Holds exactly **one** Machine Server. |
| **Storage Rack** | Holds **multiple** Storage Servers (drive-bay style). |
| **Port** | Unit of network capacity. Most racks consume ports. |
| **Switch Rack** | Adds ports to the network. Hard-capped per network. |
| **UPS Rack** | Stores energy for the network pool. |
| **Group** | A named set of Machine Racks working together (Parallel or Chain). |
| **Network thread** | The worker thread that owns a network's state. |
| **World bridge** | The main-thread code that performs all world/capability access on behalf of networks. |

---

## 3. Block & item catalog

### 3.1 Blocks

| Block | Ports | Holds | Function |
|---|---|---|---|
| Controller | — (provides base ports) | — | Defines network; takes FE into the pool (with any Energy Input Adapters, §6.2); error state if a second controller connects. Right-click opens the Controller screen: a network summary and the Machine Rack groups (§7.5). |
| Network Cable | — (each Interface Adapter on it: `interfaceAdapterPorts`) | up to 6 Interface Adapters | Carries data + power. Never ticks. Colored variants (16) only connect to same color or uncolored. Each side shows nothing, an arm to a connected network block, or an Interface Adapter (block state `false` / `true` / `adapter`; the first two keep the names of the old boolean sides). A cable carrying any adapter is a rack for the network (ports, draw, priority, Critical and status shared by its adapters) and has a block entity; plain cable has none. A dye recolors it with its adapters. |
| Switch Rack | 0 | — | +N ports. Max count per network (hard cap). Always critical: part of the network's infrastructure (§6.4). |
| UPS Rack | 0 | Battery modules (`upsModuleSlots`, default 4) | Adds capacity to the energy pool (§6.2). Draws nothing. |
| Energy Input Adapter (Phase 24) | `energyInputAdapterPorts` (1) | — | A block in the network like a rack (status light, priority, settings). Takes FE on every side into the pool, as the Controller does, at most `energyInputAdapterMaxInput` (1,000,000 FE/t) per tick over all sides. Works while it is part of a running network and has its ports, whether or not the network has power (so it can restart a dead network); an adapter left without a port, outside a running network or unauthorized (§10) takes nothing. Holds no energy. |
| Load Bank Rack (creative) | 1 | — | Creative-only test load (no recipe): draws `loadBankRackDraw` with the normal rack settings, so players and pack makers can try power setups. |
| Machine Rack | 1 | 1 Machine Server, 3 input + 4 output slots | Runs one machine type virtually on its own input slots (§7.4). Screen: server slot, inputs, outputs (take-only), progress and status, output choice for recipes with a choice (stonecutter), Auto Sleep / Always Ready, group. Players fill and empty the slots for now; the Interface Rack and autocrafting use them later. Breaking it drops the server and all slot contents. |
| Storage Rack | 1 | 8 Storage Server slots | Item / fluid / chemical storage. Right-click opens its screen: the 8 slots (state shown per slot: empty, offline, mounted, waiting, ID conflict) and its storage priority (§8.4). The slots are not exposed to hoppers or pipes. Breaking it drops the servers; their contents stay in the registry (§8.2). |
| Pattern Rack | 1 | up to 9 Patterns | Makes its valid patterns available for autocrafting while powered. Screen: 9 pattern slots and a pattern priority −99..99 (§9.1). Breaking it drops the patterns. |
| Compute Rack | 2 | 4 Memory + 4 Co-processor modules | Runs crafting jobs (§9.2) while powered. Screen: module slots, running jobs / parallel jobs, memory per job. Draws more for each running job. Breaking it drops the modules. |
| Interface Adapter (a part of a cable, not a block) | `interfaceAdapterPorts` (1) each | 9-slot import buffer, 1 fluid buffer, 9 export slots | Item/fluid exchange with the world (§14.3). Sits flat on one side of a cable against the block on that side, like AE2's ME Interface part; up to 6 per cable, one per side. Exports go only to that block and imports come only from it. Placing: use the item on a side of a cable, or on any block's face (it goes into the cable in front of that face, or into a new uncolored cable placed there). Right-click it for its screen: import buffer (items can be taken out), buffered fluid, export slots (click with an item to set a filter; a filled container filters its fluid), per slot Keep N / Push all and Item / Fluid. Hitting it breaks only the adapter (it drops with its buffer; the cable stays); breaking the cable elsewhere drops all its adapters. Replaces the Interface Rack (Decision Log). |
| Security Rack | 0 | up to 18 Access Cards | Access control (§10). One rules a network: a second one stays disconnected. Only the owner opens its screen: 18 card slots (bound cards only); right-click a card to select it, then toggle its six permissions. Breaking it drops the cards. Critical by default. |
| Access Point Rack | 1 | — | Wireless range for Wireless Terminals of its network (§10): `accessPointRange` blocks, same dimension, while it is ONLINE. |
| Terminal | 1 | — | Player access to storage + crafting requests. Items, Fluids and Jobs tabs, search (`@mod` filters by mod), sort by count or name (§14.4). Items: click takes a stack, right-click half, shift-click into the inventory; clicking with an item inserts it (right-click: one); shift-clicking an inventory slot inserts it. Fluids: click a fluid with an empty container to fill it; click with a filled container to pour it in. Craftable items are listed too ("Craft" when none is stored): middle-click one, or click one with none stored, to enter an amount, see the plan and start it (§9.3). Jobs: the network's jobs with progress and status; × cancels. Works only while the Terminal itself is powered. |
| Pattern Terminal | 1 | — | Terminal + pattern encoder on the right: Crafting/Processing mode, a 3×3 grid of ghost inputs (click with an item to set a copy; processing: the same item adds one, right-click removes one), the outputs (filled in from the recipe), server type and output choice (processing), Blank Pattern slot, Encode, Clear. Encoding turns one Blank Pattern into an Encoded Pattern, or rewrites the Encoded Pattern in the output slot. Its two pattern slots are given back when the screen closes. |

### 3.2 Items

| Item | Notes |
|---|---|
| Machine Server | **One item** with a `server_type` data component (§7). Not one item per machine. Named after its machine ("Furnace Server"); tooltip shows tier and energy. Crafted from the real machine (§13); the creative tab has one per loaded type. Stacks to 1. |
| Item Storage Server T1–T4 | Contents stored in world save data, referenced by ID (§8.2). The ID is assigned when the server first goes into a Storage Rack. Tooltip: tier, capacity, type limit and a short ID; never the contents. Stacks to 1. |
| Fluid Storage Server T1–T4 | Same, in mB. The ID records its kind: a fluid ID never mounts as items and vice versa. |
| Chemical Storage Server T1–T4 | Same, in mB, for Mekanism chemicals (Phase 10). Always registered; hidden from the creative tab and marked "Needs Mekanism" without it. Storage itself works without Mekanism (keys are chemical ids), but nothing can make or use chemicals then. |
| Infinite Water / Infinite Cobblestone Storage Server | A Storage Server that supplies water or cobblestone without end (§8.2). Goes in a Storage Rack slot like any other; draws `infiniteWaterIdle` / `infiniteCobblestoneIdle`. It shows ∞ in the Terminal, gives through the Terminal, Interface Adapters, Machine Racks and autocrafting like stored contents, and takes nothing in: inserts go to the network's other storage, or are refused. |
| Blank Pattern / Encoded Pattern | Crafting or processing pattern (§9.1), stored on the item as a data component (the recipe, not contents). Tooltip: kind, machine, inputs, outputs. Blank stacks to 64, encoded to 1. Blank Patterns are crafted (§13); Encoded Patterns come only from the Pattern Terminal. |
| Memory Module T1–T3 | Compute Rack: memory per job (items a job holds plus what its remaining crafts make). The rack's memory is the sum of its modules. Stacks to 16. |
| Co-processor T1–T3 | Compute Rack: number of parallel jobs (sum of its modules). Stacks to 16. |
| Battery Module T1–T3 | UPS Rack capacity. Holds no energy itself (§6.2). |
| Network Tool | Two modes, switched by sneak-right-clicking the air. **Settings:** right-click = next priority (0–9, wrapping), sneak-right-click = toggle Critical; on a Controller, reports power. **Link:** right-click a Machine Rack to pick it, then another to link them (§7.5); the linked rack becomes the next pick, so chains are clicked in order. Sneak-right-click a rack takes it out of its group. |
| Blank / Team Access Card | With FTB Teams or Open Parties and Claims only (Phase 21, §10): right-click a blank one while in a party to bind it to that party; in a Security Rack it gives every current party member its flags. Access Card + lapis + gold. Stacks to 16 blank. |
| Blank / Bound Access Card | Right-click a blank card to bind it to yourself (a stack gives one bound card); the holder sneak-right-clicks to blank it again. A bound card holds the holder's UUID and name and its permission flags (default View, Insert, Extract), which the Security Rack's owner sets (§10). Stacks to 16 blank. |
| Wireless Terminal | Sneak-right-click a Controller to link it. Right-click opens the Terminal screen when the player is within `accessPointRange` of an ONLINE Access Point Rack of the linked network and has VIEW. While open it follows the player to the nearest Access Point in range and closes when none is left. Stacks to 1. The **Open Wireless Terminal** key (unbound by default, Controls → Rackmount; Phase 20) opens one without holding it: the worn one (Curios, §12) first, then main hand, off hand, inventory; a linked one beats an unlinked one. The server picks the terminal and checks range and VIEW as for a right-click. |

---

### 3.3 Rack visuals (Phase 23)
Racks that hold servers or modules show them on their four side faces (the face textures have empty bays; `client.RackFaceRenderer` draws into them). The other racks keep their block-state status light only.

| Rack | Bays | LED |
|---|---|---|
| Storage Rack | 8 (2 rows of 4), a grey blade per server | Mounted green; waiting amber, blinking; conflict red, blinking; offline unlit |
| Compute Rack | 8: memory modules (green blades) on top, co-processors below | Dim green installed; flickering green while a job runs on the rack |
| Pattern Rack | 9 (3 by 3), a blue card per pattern | — (cards dim when the rack is not online) |
| Machine Rack | 1, with the simulated machine's item drawn flat in it | Running green, flickering; crafting for a job cyan, flickering; idle dim green; sleeping blue, pulsing; waking amber, blinking; waiting (no recipe, output full, needs chemical, fluid or tools) amber; no power, bad group or unknown type red; offline or no server unlit |

- LEDs are unlit whenever the rack's block status is not online (no power, no port, offline). They draw full-bright; blades take the light in front of the face. A face against a solid block is not drawn. Blinking and flicker are worked out on the client from the game time and the rack's position, so racks side by side do not blink in step.
- **Sync, never ticking (rule 4):** a rack's block entity sends clients only a small visual state (one byte per bay and, for a Machine Rack, its machine's item id) through the block entity update packet, and only when it changes: on a slot change, a Storage Rack's mount states (`setSlotStates`), a Compute Rack's running jobs, a Machine Rack's server change and its status, which the per-network status pass (`machineStatusTicks`) compares with what the rack last showed. The tag holds nothing else (no contents, no settings), and the client reads only it (`handleUpdateTag`/`onDataPacket` overridden), so a client copy never loads contents. A chunk sent to a player carries the current state.

## 4. Network topology

- A network is the connected component of cables + network blocks that contains **exactly one** Controller.
  - **0 controllers:** blocks are inert (no power, no function).
  - **2+ controllers:** whole network enters **Conflict** state; nothing operates until resolved. No merging.
- Colored cables connect to the same color and to uncolored cable/blocks. Different colors never connect, so separate networks can run side by side. Note that an uncolored cable between a red and a blue cable joins them into one network (each touches uncolored).
- **Rebuilds** happen only on: block placed, block removed, chunk load, chunk unload, cable color change.
  - Rebuild requests are **debounced** (default 2 ticks) and coalesced; placing 20 cables triggers one rebuild. Continuous changes cannot postpone a rebuild beyond `rebuildMaxDelayTicks` (default 20) after the first change.
  - A rebuild drops every network touching a changed block or its neighbours and flood-fills again, once per connected component. If a component exceeds `maxNetworkBlocks`, all of it is **Too large** (the unreached rest never forms a small working network).
  - Chunk load/unload events are queued and handled on the next server tick (they may fire off the main thread).
  - The topology index (which block belongs to which network) is main-thread state in `world/NetworkManager`. Each **online** network also gets a network-thread host, keyed by its Controller position: a rebuild that keeps the Controller online hands the new topology to the same host (its storage survives), and a network that stops being online has its host stopped and its storage returned (§8.2). Inert, Conflict and Too-large networks run nothing.
  - Graph traversal (flood fill) runs on the **main thread** (it reads the world) but must be bounded (config `maxNetworkBlocks`, default 32,768; cables count toward it). The resulting immutable topology is handed to the network thread.
- A rack in an **unloaded chunk** is treated as absent. If the Controller's chunk unloads, the whole network pauses (state preserved, not lost).
  - Network code never loads a chunk or keeps one loaded: its per-tick world lookups go through `LoadedBlocks`, which reads only fully loaded chunks without a ticket. (`level.getBlockEntity`/`getBlockState` add a one-tick load ticket on the main thread, so asking every tick would keep a chunk loaded for good; found in the debug pass for Interface Racks.)

---

## 5. Capacity: ports

- Controller provides **base ports**. Each Switch Rack adds **ports per switch**, up to **max switches**.
- Each rack consumes the port cost in §3.1.
- A rack disabled for lack of ports draws no power.
- If used ports exceed capacity (e.g. a Switch Rack is broken), racks are disabled in **reverse priority order** (lowest priority first; ties → most recently added first) until within capacity. Disabled racks show a clear "No port" status. The order is strict: once a rack does not fit, every less important rack is disabled too, even a cheaper one that would fit.
- Switch Racks beyond the maximum add no ports (the Controller reports how many are ignored).
- Cables never limit capacity. There is no per-cable channel routing.

---

## 6. Power

### 6.1 Units
- The network uses **FE** internally (NeoForge `Capabilities.EnergyStorage.BLOCK`).
- Mekanism machines accept FE; Mekanism itself counts in Joules (verified in 10.7.19: `general.feConversionRate`, default 2.5 J = 1 FE). Rackmount never talks to Mekanism energy: Mekanism server types state FE in their JSON, derived as Mekanism's default J/t ÷ 2.5 × 1.25 (§11 guideline).

### 6.2 Network energy pool
- One pool per network. Energy enters through the **Controller** and any **Energy Input Adapters** (§3.1, Phase 24); nothing else on the network accepts external energy. A Controller has at most five free sides, too few for a large network's draw with any mod's cable, so adapters add input points.
- Energy is **not** moved cable-to-cable. Racks draw from the pool directly in network-thread accounting.
- Capacity = Controller internal buffer + sum of UPS battery modules.
- **Input:** the Controller and each Energy Input Adapter expose a receive-only FE capability (an adapter also at most `energyInputAdapterMaxInput` per tick). Together they accept at most the space the pool will have once energy already accepted arrives, so it never accepts what the pool cannot hold. Accepted energy goes to the network thread through a lock-free inbox that each network tick empties first, so energy given before tick N is always there when tick N runs, even when the network thread runs late (§14.2).
- **Capacity loss:** Battery Modules hold no energy. Removing a module or breaking a UPS Rack loses the energy that no longer fits. When capacity drops because part of the network unloaded, nothing is lost: the pool may stay over capacity and simply accepts nothing until it is below.
- **Persistence:** a network's stored energy is saved with its storage in the same snapshot (§14.2), keyed by its Controller (dimension + position). It survives chunk unloads and Conflict. Breaking the Controller loses it.

### 6.3 Draw
- **Idle draw:** every powered network block, every tick, always. Cables and UPS Racks draw nothing.
- **Active draw:** Machine Racks while processing (per server type JSON), Compute Racks while jobs run.
- **Group overhead:** each Machine Rack beyond the first in a group adds a small idle cost (§11).
- **Sleep mode:** a Machine Rack idle for `sleepAfterTicks` drops to `sleepIdleFraction` of idle draw, and takes `wakeTicks` to resume. Toggle per rack: *Always Ready* / *Auto Sleep*.

### 6.4 Shortage behavior
- **Infrastructure first:** the Controller and all Switch Racks are paid first, all or nothing. If the pool cannot pay them, the whole network has no power: nothing runs and nothing is drawn.
- If the pool can't cover this tick's draw, racks shut down by **priority** (each rack has priority 0–9, default 5; lowest first). Ties: the most recently added shuts down first.
- The order is strict, as for ports (§5): once a rack does not fit, every less important rack is off too, even a cheaper one.
- **Restart delay:** a rack shut down for lack of power waits `restartDelayTicks` (default 20) before it may restart, so a fluctuating supply does not switch racks every tick. While it waits, its share of energy is set aside in the order, so less important racks cannot take it.
- **Critical** toggle (per rack, in the rack's settings, separate from priority): critical racks stay up as long as any energy remains; all non-critical racks shut down first, then critical racks by priority. The Controller is always critical. Default **on** for Storage Racks, Security Rack and Terminals; **off** for everything else.
- **Losing power never deletes items.** Storage becomes inaccessible, not lost: the network keeps its storage mounted and saved, but players and machines only reach it through the powered view (`NetworkState.accessibleItems`). In-progress operations pause and resume; inputs are never consumed without outputs.
- **Per Storage Rack:** a server in a Storage Rack that is off (shortage or no port) stays mounted and saved, but is **disabled**: it takes no part in inserts, extracts or the Terminal view, and reservations held in it are released (as on unmount, §8.3). It comes back when its rack is powered again.

### 6.5 Power warning (Phase 24)
- Each network tick the network thread also works out the **demand**: what the infrastructure and every rack with a port want to draw, including racks it cannot pay. It keeps moving averages of the energy received and of the demand per tick, over `powerAverageTicks` (100). All of these are in the power snapshot (`PowerSnapshot.demand`, `inputRate`, `demandRate`).
- `PowerWarning` (core, pure) judges a snapshot, first match wins:
  - **Over capacity:** the demand is more than the pool holds. No input can keep up, since a pool takes at most its free space per tick (§6.2); add UPS capacity.
  - **Shortage:** the network is off, or the last tick paid less than the demand (racks are off).
  - **Draining:** everything runs, the average demand is above the average input, and the pool is below full by more than two ticks' demand. A full pool only takes in what was drawn, so input and draw match there; the margin keeps the averages' lag after a rack starts drawing more from warning. Shows the shortfall and the time until the pool is empty at that rate.
- The Controller screen shows the warning as its third summary line (otherwise the input rate). Jade shows the input and demand rates and the warning on the Controller and on Energy Input Adapters.

---

## 7. Machine Servers (data-driven)

### 7.1 Concept
A Machine Server is crafted from the **real machine item** plus rack hardware. It runs the recipe types of that machine virtually inside a Machine Rack.

### 7.2 Server type definition (datapack)
Location: `data/<namespace>/rackmount/server_type/<name>.json`

```jsonc
{
  "required_mods": ["mekanism"],          // type is ignored entirely if any are missing
  "machine_item": "mekanism:crusher",     // shown in tooltip / JEI; used by the crafting recipe
  "recipe_types": ["mekanism:crushing"],
  "handler": "rackmount:mekanism/item_to_item", // code adapter that understands the recipe class
  "ticks_per_operation": 200,             // or the string "recipe" to use the recipe's own duration (codec must accept int OR "recipe")
  "energy_per_tick": 20,                  // FE/t while active
  "idle_energy_per_tick": 8,              // FE/t always
  "tier": 2                               // progression gate, see §13
}
```

- The crafting recipe for each Machine Server lives in normal recipe JSON with a NeoForge `neoforge:mod_loaded` condition, so it doesn't exist without the mod.
- Server types load on datapack reload into an **immutable index**, built on the main thread, then handed to network threads.
- Missing mod → type skipped silently (debug log only). Existing servers of a now-missing type show "Unknown type" and do nothing, but are **not deleted**.
- A type is also skipped (with a warning) if its handler, machine item or a recipe type is unknown, if `"recipe"` timing is used with a handler whose recipes have no duration, or if the config allow/deny lists exclude it.
- Built-in types (namespace `rackmount`): `furnace`, `blast_furnace`, `smoker` (recipe time), `stonecutter` (20 ticks), `smithing_table` (40 ticks, tier 2). A datapack overrides or removes them like any data file.
- Mekanism types (Phase 10, `required_mods: ["mekanism"]`, 200 ticks like Mekanism's base machines): `mekanism_enrichment_chamber`, `mekanism_crusher`, `mekanism_energized_smelter` (25 FE/t), `mekanism_precision_sawmill`, `mekanism_combiner` (25), `mekanism_osmium_compressor` (50), `mekanism_metallurgic_infuser` (25), `mekanism_purification_chamber` (100, tier 3), `mekanism_chemical_injection_chamber` (200, tier 3). Idle draw is 40% of active.
- The loaded types are sent to clients on login and on reload (names, tooltips, creative tab). A reload makes every rack look up its recipe again; progress survives if the recipe is unchanged.
- A type has no slot fields: the rack's slots come from its handler (§7.6), so a datapack cannot give a machine slots its recipes cannot use.

### 7.3 Handlers (code)
Handlers adapt a recipe class into a uniform `VirtualRecipe` (inputs, outputs, chances, duration). Built-in:

| Handler | Covers |
|---|---|
| `rackmount:cooking` | smelting, blasting, smoking, campfire (uses recipe duration) |
| `rackmount:stonecutting` | stonecutter |
| `rackmount:smithing` | smithing transform |
| `rackmount:crafting` | shaped/shapeless (the **Assembler** server; used by autocrafting, Phase 9, and since Phase 17 on its own 3×3 grid: an operation takes one item from each grid slot, so the pattern stays in place) |
| `rackmount:mekanism/item_to_item` | crushing, enriching, Mekanism smelting (`ItemStackToItemStackRecipe`) |
| `rackmount:mekanism/item_chemical_to_item` | compressing, purifying, injecting, metallurgic infusing (`ItemStackChemicalToItemStackRecipe`, verified in 10.7.19) |
| `rackmount:mekanism/combining` | combiner: main + extra item from two different input slots |
| `rackmount:mekanism/sawing` | precision sawmill: main output + byproduct by chance |
| further Mekanism handlers | added per recipe class as needed |

**Chemicals in recipes (Phase 10).** An operation may take a chemical (`ChemicalNeed`): a recipe used per tick costs its per-tick amount × the type's ticks per operation (as in Mekanism: a 200-tick Purifier operation at 1 mB/t costs 200 mB); otherwise its fixed amount. A Machine Rack whose handler uses chemicals has a **chemical tank** (`chemicalTankMb`, saved with the rack). The main thread keeps it filled with the current recipe's chemical from network storage (a transfer when it is below half full or below one operation; a different chemical goes back to storage first), and an operation takes its chemical from the tank in the same all-or-nothing step as its items (§7.4). Recipes using the tank's chemical come first; a chemical the network had none of is not asked for again for `chemicalRetryTicks`, and recipes using another chemical are tried meanwhile. Without enough chemical the rack shows "Needs chemical". When the server is taken out (or its type no longer uses chemicals) the tank goes back to storage; breaking the rack sends it to the network, else it is lost (logged). Lent racks (§9.3) take their chemical from their tank too. **Chance outputs:** room is kept for every byproduct when checking whether an operation fits; the real operation rolls for it.

**Fluids in recipes.** An operation may also take a fluid (`FluidAmount fluid`) and give one (`fluidOutputs`, at most one fluid per operation); a handler that wants this returns true from `usesFluids()` and gets a `Fluids` context (the fluid in the tank, the fluids the network lacked) as for chemicals. Such a Machine Rack has two **fluid tanks**, saved with the rack: an input tank (`fluidTankMb`) kept filled from network fluid storage exactly as the chemical tank is (same refill rule, `fluidRetryTicks` after a fluid the network had none of, "Needs fluid" while short), and an output tank (`fluidOutputMb`). An operation takes its fluid from the input tank and puts its fluid output in the output tank in the same all-or-nothing step as its items: if the output tank holds another fluid or has no room for one more operation's fluid, the operation does not run ("Output full"). After each operation the output tank is emptied into network fluid storage by a transfer; what storage refuses goes back into the tank and is tried again after `fluidRetryTicks`. Fluid outputs are not routed along Chain edges: each rack's go to storage. Taking the server out (or a type that no longer uses fluids) sends the input tank home; the output tank keeps emptying. Breaking the rack sends both tanks to the network, else they are lost (logged). Lent racks (§9.3) take their fluid from their tank and put their fluid output in their output tank; the job gets the item outputs. No built-in type uses fluids yet; compat handlers do (the GameTests add a test-only type, `ServerTypes.addForTests`, refused outside GameTest runs).

Handlers look up recipes on the main thread only (the recipe manager is world state, rule 1). Smithing slots: 1 = template, 2 = base, 3 = addition. A `Need` may name one input slot (`slot`, else -1 for any): grid recipes use it so each grid slot gives its own item. Stonecutting needs the output chosen in the rack screen. Cooking gives no experience.

Handlers that depend on another mod live in `compat.<modid>` and are only class-loaded when `ModList.get().isLoaded(modid)` is true.

### 7.4 Processing model
- **Own slots:** a Machine Rack works on its own input slots and puts results in its own output slots. It does not use network item storage until autocrafting (§9), which fills and empties the slots through the same path. Its chemical and fluid tanks are the exception (§7.3): they are filled from, and fluid outputs emptied into, network storage, since a player cannot put a fluid in a slot.
- **Split of work:** the main thread looks up the recipe in the input slots and tells the network thread the operation's duration, its draw and how many operations the slots allow (`maxOps`, simulated on copies: inputs present and outputs fit). The network thread keeps `progress` per rack: each tick it is powered, `progress += speedMultiplier`; while `progress >= ticksPerOp` and fewer than `maxOps` operations are pending → one operation finished. Running racks draw `energy_per_tick`, others their idle draw.
- **Applying:** finished operations go back to the main thread (lock-free queue), which applies each one on copies of every slot involved: take all inputs, place all outputs, write back only if the whole operation fits. Items never leave the slots in between, so an operation happens fully or not at all (rule 5). A finished operation whose recipe has changed meanwhile is dropped: only progress is lost, never items.
- Progress is not saved; an unloaded or restarted network starts its current operations again.
- Random byproducts roll with the level's RNG when an operation is applied (tests check bounds, not exact counts).
- **Falling behind:** the main thread queues one tick command per server tick (coalesced while one is waiting; it wakes the thread only when the thread is half of `maxCatchUpTicks` behind, §14.2). If a network thread is behind, it processes missed ticks up to `maxCatchUpTicks` (config, default 20) in one pass and drops the rest (logged at debug, counted in the profiler). This keeps throughput roughly correct without a backlog spiral.

### 7.5 Groups
Configured in the Controller screen (later also any Terminal with Configure permission): name, color, mode, members, edges and edge filters; or with the Network Tool's Link mode. Linking two ungrouped racks makes a Parallel group if they have the same type, otherwise a Chain with that edge; linking from a Parallel member adds the target to the group; from a Chain member adds an edge. Groups are saved per network (keyed by its Controller) and removed with the Controller; a broken rack leaves its group. An invalid group (e.g. a member's server changed to another type in a Parallel group) stops all its members with "Group invalid" until fixed.

- **Parallel:** members must share a server type, or have types that stand in for each other (same handler and recipe types, such as a Mekanism factory of any tier and its plain machine, §7.8; since Phase 18). They share their input and output slots: every member works on the items in any member's inputs, and results go to the first member output with room.
- **Chain:** a directed acyclic graph of members; each member's outputs feed one or more downstream members (e.g. Injector → Purifier → Crusher → Enricher, or one Crusher feeding two Enrichers). Branching is allowed: an edge can be filtered by item key, and unfiltered outputs that several members accept are split round-robin. Cycles are rejected when the group is saved. With own slots (§7.4), a member's outputs go into the input slots of the members its edges lead to; outputs that no downstream member accepts (including those of members with no outgoing edge) go to the member's own output slots. Nothing touches storage.
- **Individual:** not in a group (default).
- Max group size: config (default 16). Overhead per extra member (§11).
- Upgrades (§7.7) are each rack's own: a Parallel member runs an operation from another member's inputs with its own upgrades.

### 7.6 Slots (Phase 17)
A Machine Rack has the slots of the machine its server simulates: as many inputs and outputs, and its upgrade slots. Slots the network supplies are left out: fuel and energy (the Controller), chemical and fluid containers (the rack's tanks, §7.3), and a Mekanism machine's extra chemical-item slot.

- The layout (`MachineHandler.Layout`: inputs, outputs, upgrade slots each with a kind and a stack limit) is **fixed per handler in code**, and may depend on the machine (a Mekanism machine's upgrade slots come from the upgrades its block supports). A layout may also have **lanes** (§7.8): a factory repeats its machine's inputs and outputs once per lane, plus inputs all lanes share. At most 12 input slots, 18 output slots, 3 upgrades (since Phase 18; Phase 17 had 9 and 4).

| Server | Inputs | Outputs | Upgrades |
|---|---|---|---|
| Furnace, Blast Furnace, Smoker, Stonecutter | 1 | 1 | — |
| Smithing Table | 3 (template, base, addition) | 1 | — |
| Assembler | 9 (3×3 grid) | 2 (result, leftovers such as empty buckets) | — |
| Mekanism Enrichment Chamber, Crusher, Energized Smelter | 1 | 1 | Speed, Energy |
| Mekanism Purification Chamber, Chemical Injection Chamber | 1 | 1 | Speed, Energy, Chemical |
| Mekanism Osmium Compressor, Metallurgic Infuser | 1 | 1 | Speed, Energy |
| Mekanism Combiner | 2 (main, extra) | 1 | Speed, Energy |
| Mekanism Precision Sawmill | 1 | 2 (main, byproduct) | Speed, Energy |
| Mekanism factories (Phase 18, §7.8) | the plain machine's, per lane (3/5/7/9 lanes); the Combining Factory's extra slot shared | the plain machine's, per lane | as the plain machine |
| EnderIO SAG Mill | 1 | 4 | Grinding Ball, Capacitor |
| EnderIO Alloy Smelter | 3 | 1 | Capacitor |
| EnderIO Vat | 2 (reagents) | 0 (fluid out) | — |

(The Mekanism upgrade slots shown are what 10.7.19's blocks support, read at runtime.)
- The rack's container always has room for the largest layout (server, 12 inputs, 18 outputs, 3 upgrades); only the current layout's slots take items and show in the screen. The screen's layout travels with the open-screen packet; when another server changes the layout, an open screen is opened again with the new one.
- **Changing servers:** when a server with another layout goes in (or the rack's recipe is next looked at, which covers a type whose handler changed), items in slots the new layout does not have go into network storage (`NetworkManager.storeOrDrop`, a transfer like a Terminal insert); what storage does not take, or everything without a running network, drops at the rack. Upgrade slots are kept only where the new layout has the same kind in the same place and the item still fits. The upgrade state (a grinding ball in use) is cleared. Taking a server out changes nothing: the rack keeps the last layout and its items until another server goes in. A new rack has no slots but the server slot.
- **Old saves:** a rack saves its slot numbering (`slot_format`, 2 since Phase 18). Racks saved with the fixed layout (3 inputs, outputs in slots 4–7) load with their outputs in the output slots and that layout; racks saved in Phase 17 (a layout but no `slot_format`: 9 inputs from slot 1, outputs from 10, upgrades from 14) load each section into today's slots with their layout. The first look at their recipe settles the real one as above.
- Input slots have no filters: a recipe is looked up from what is in them, as before. Upgrade slots take only their kind (checked on the server).

### 7.7 Upgrades (Phase 17)
Each mod's machine upgrades work in their Machine Server's upgrade slots, scaled as in that mod. An upgrade changes the operation the main thread hands the network (`MachineHandler.upgrade`): its time, the energy drawn per tick while running (a factor on `energy_per_tick`), a per-tick chemical's amount, and for some upgrades its outputs. Upgrades are never consumed unless the mod consumes them (grinding balls).

- **Each mod's upgrades only in its own servers (hard rule 12, the user's ruling after Phase 18).** EnderIO capacitors never go in a Mekanism server, Mekanism upgrades never in an EnderIO one, and so for every mod added later. Enforced in one place for all handlers, on top of each handler's own `acceptsUpgrade`: an upgrade slot's kind is named in its mod's namespace (`mekanism:speed`, `enderio:capacitor`), and the slot takes only items whose id has that namespace (`UpgradeSlot.ownMod`); a server swap keeps an upgrade only under the same check. An item in an upgrade slot that the slot would not take (put there by a command or another path that skips the slot check) counts as empty for operations and is never overwritten when used upgrades are written back, so it is not lost; the player can take it out. A new compat must name its upgrade kinds in its own mod's namespace. Consequence: an item another mod or a datapack adds to EnderIO's grinding ball data map does not work as a ball unless its id is in `enderio`.

- **Mekanism (Speed, Energy, Chemical; up to 8 each, Mekanism's maximum).** With *s*, *e*, *c* the installed fraction of 8 and *M* Mekanism's `maxUpgradeMultiplier` config (read from Mekanism, default 10), as `MekanismUtils`: ticks × *M*^−s (at least 1); energy per tick × *M*^(2s−e); a per-tick chemical per operation × *M*^(s−c) if the machine supports Chemical upgrades (Purification and Chemical Injection Chambers; the Osmium Compressor does not, so its per-tick chemical stays as without upgrades, as in Mekanism). A fixed-amount chemical (the Infuser's) does not scale. **The Energy upgrade only lowers energy use:** it does not raise any capacity, since racks have no buffer and all power comes from the Controller (a capacity boost would make energy pools without UPS Racks). Muffling, Anchor and the rest are not offered (nothing to act on). Upgrade items are recognised by Mekanism's `IUpgradeItem`; supported upgrades by the machine block's `AttributeUpgradeSupport`; both are in Mekanism's main jar, so compat compiles against it besides the API.
- **EnderIO capacitors (SAG Mill, Alloy Smelter, Slice'n'Splice).** EnderIO machines draw their base energy per tick × level² (`QuadraticScalable` on the capacitor's `ENERGY_USE` modifier) and finish a recipe's fixed energy that much sooner. A rack does the same: ticks ÷ level², draw × level², energy per operation unchanged. No capacitor works as a Basic one (level 1), so a SAG Mill or Alloy Smelter server works without one (EnderIO's machines need one). The Vat takes no capacitor, as in EnderIO.
- **EnderIO grinding balls (SAG Mill).** For recipes whose bonus type uses a ball, as `SagMillingRecipe.craft` with the ball's data map values: the outputs run in whole passes of the output multiplier plus one by chance for the fraction, each pass rolling every output at its chance × the bonus multiplier (≥ 1 is certain); the time scales with the ball's power use. As the SAG Mill, an operation takes one ball from the slot when none is in use; the ball in use (its item and wear, in the rack's upgrade state) wears by the recipe's energy × power use per operation and is used up at its durability. Wear is applied in the same main-thread step as the operation's items, and each operation in a batch is worked out with the upgrades as they are then.
- **Lent racks (§9.3):** upgrades change a lent operation's time, energy and chemical, never its outputs, since a crafting job's pattern fixes those; a grinding ball is neither used nor worn by a lent operation.
- **Tool slots (Phase 22).** A machine's tools (the Slice'n'Splice's axe and shears) sit in upgrade slots marked `tool` (`UpgradeSlot.tool`). They are tools, not upgrades: hard rule 12 does not apply, so any mod's item the handler accepts fits (an axe better than wood, any shears, as EnderIO's slot checks). Two handler hooks: `toolOps` (how many operations the tools allow now; 0 stops the rack with status `NO_TOOLS`, and no batch is longer) and `wear` (what the tools become after some operations, on the main thread in the same step as the items). Unlike balls, **tools are needed and worn by lent operations too** (the user's ruling): a lent rack without tools waits, and a lent batch's completion counts only the operations the tools still allow. Wear uses `ItemStack.hurtAndBreak(1, level, null, …)` per tool per operation, as `SlicerBlockEntity`, so Unbreaking applies and a broken tool is gone; `toolOps` counts the durability left, so Unbreaking may leave a tool with uses after a batch. A completion stops at the first operation the tools no longer allow (a tool taken out while it ran), so a removed tool is never written back.

### 7.8 Factories and lanes (Phase 18)
A machine that works several items side by side, a Mekanism factory, is a Machine Server whose layout has **lanes**: each lane has the plain machine's inputs and outputs, and runs its own operation. A factory's lanes are its tier's processes (Mekanism's `FactoryTier`: Basic 3, Advanced 5, Elite 7, Ultimate 9), read from the factory block. The Combining Factory's lanes share one extra-input slot, as in Mekanism.

- **Work:** the main thread resolves each lane from its own inputs (and the shared ones) and sends the network thread one `Machines.Lane` per lane (recipe token, duration, operations its slots allow). The network thread keeps progress per lane; a lane whose slots are full or empty waits alone while the others run, and a lane keeps its progress while its recipe stays the same. A completion names its lane, and the main thread applies it on that lane's slots only (all or nothing, as §7.4). A lane with nothing of its own does nothing (shared inputs alone make no recipe).
- **Draw:** idle draw, plus `energy_per_tick` (times the upgrades' factor) for **each running lane**, as each process of a Mekanism factory draws the base machine's energy. Upgrades apply to every lane, as in Mekanism.
- **Tanks:** one chemical tank and one fluid tank for the rack, as a factory; it follows the first running lane's chemical.
- **Auto-sort (a toggle in the rack screen, on by default, saved with the rack):** before resolving, items with a recipe here are spread evenly over the lanes holding them and the empty lanes (taken in turn when several items are present), capped at a stack. Items with no recipe here are left where they are. Off, each lane works only what is put in it. Sorting moves items inside the rack's own slots on the main thread (`rearrangeInputs`), so nothing enters or leaves the rack. Only factories with one input per lane are sorted.
- **Lent factories (§9.3):** a lent factory takes up to `maxOpsPerBatch` × its lanes of the job's batch and spreads them over its lanes, so the job runs on every lane at once.
- **Patterns stand in:** a rack whose type has the same handler and all the recipe types of a pattern's type runs that pattern's work (`ServerType.standsInFor`), so a pattern encoded for the Energized Smelter also runs on any Smelting Factory, and the other way round. A recipe viewer's transfer picks the plain machine first (fewest lanes).
- **Groups:** a factory in a Chain gets its upstream outputs in its inputs (sorted if auto-sort is on). In a Parallel group a factory works with the other members as any member does:
  - auto-sort spreads items over the lanes of every factory in the group that has auto-sort on, so items move between their input slots (in one main-thread step);
  - a lane with nothing of its own runs what another member holds (each different operation the others' slots offer, taken in turn by the idle lanes) and takes the items from there, a factory's lane by lane;
  - a lane's results go to its own outputs first, then to the other members' outputs;
  - a member's slot change makes every member look again.
  As with plain members, several idle lanes may start on the same last items; one finishes, the others lose their progress, never items.
- Each factory is its own server type (`mekanism_<tier>_<kind>_factory`, 36 in all), with the plain machine's recipe types, handler, ticks and energy per lane; idle draw scales with the lanes and the tier rises with the factory tier. Its Machine Server is made from the factory block like any other.

---

## 8. Storage

### 8.1 Item keys
- `ItemKey` = `Item` + `DataComponentPatch`, immutable, cached hash. Counts are `long`.
- Same pattern for `FluidKey`. `ChemicalKey` is the chemical's registry id only (Mekanism 10.7 chemicals carry no extra data); it lives in `storage/` and needs no Mekanism class, so storage, saving and transactions work without Mekanism. Everything that needs Mekanism goes through `ChemicalBridge`, installed by `compat.mekanism` (a no-op bridge otherwise).

### 8.2 Persistence (important)
- Storage Server items hold **only a UUID** in a data component. Contents live in a `SavedData` (on the overworld) keyed by UUID.
  - Reason: large contents on the item bloat chunk/player data and can exceed packet limits, which can lock players out of a world.
- **Ownership:** `world/StorageRegistry` (the SavedData) owns contents while a server is not mounted. Mounting **checks out** the contents to one network, whose thread then owns them; unmounting or stopping the network **checks them in** again (applied on the main thread at end of tick). While checked out, the registry copy is refreshed from network snapshots at save time (§14.2).
- **Duplicate UUIDs** (e.g. creative copy): a UUID can be mounted in only one rack at a time. Check-out is **strict**: the registry refuses it while *any* network holds the UUID, the same network included, so contents can never be checked out twice or checked in stale.
  - Within one network, one slot wins per UUID (the one already mounted, else the first found); the others show **ID conflict** and are inert.
  - A copy in another network shows **ID conflict** and retries every tick; it mounts once the holder lets go.
  - A server moved within its own network shows **Waiting** for the one tick until its contents are checked in, then mounts again.
- **Missing mods:** an entry whose item no longer decodes (mod removed) is kept as raw NBT and written back unchanged, so adding the mod back restores it.
- Orphaned data (item destroyed) is kept; admin command `/rackmount storage purge <uuid>` removes it.
- **Type limit** per server (default 63) and **capacity** per tier (§11).
- **Infinite servers** (Infinite Water, Infinite Cobblestone) get an ID and mount by the same rules, but as an *infinite unit* (`StorageUnit.infinite`, core): one key, shown as `StorageUnit.INFINITE` (2^50, so many of them still sum without overflow), extracts are reserved and committed as usual but never lower it, capacity 0 so no insert is ever placed in it, and it has no contents to save or check in. Extracts take from lower storage priority first as always, so real servers at the same or a lower priority empty first. Admin totals leave infinite units out.

### 8.3 Transactions
All storage changes go through `StorageTransaction` on the network thread:
1. `reserve(key, amount)` → reservation handle
2. `commit(handle)` or `rollback(handle)`

A transaction may reserve **several keys** and is all-or-nothing: if any reservation fails, every reservation in the transaction is released (needed for crafting jobs, §9.3 step 4, and batched operations, §7.4).

Details (implemented in `core/storage`, Phase 1):
- **Keys are generic** in `core` (`NetworkStorage<K>`, one instance per resource kind). `ItemKey`/`FluidKey` live outside `core`.
- **Both directions reserve.** An extract reservation holds items (still stored, no longer available); an insert reservation holds free space *and* a type slot (not visible until committed). So a commit can never overflow a unit or fail.
- **Exact vs "up to":** `reserveExtract`/`reserveInsert` are all-or-nothing for the whole transaction (failure → every reservation released, transaction `FAILED`); `reserveExtractUpTo`/`reserveInsertUpTo` take what is there and never fail.
- **Partial commit:** `reservation.commit(max)` moves at most `max` and releases the rest, returning the amount moved (export remainder, §14.3).
- **Reservations are pinned to units.** If a unit is unmounted (rack broken, chunk unloaded), open reservations lose the part held in it; the items stay in that unit. `amount()` always shows what is still held and `commit` returns what actually moved, so nothing is duplicated or lost.
- **Saved contents over the current limits** (config lowered) are kept; such a unit accepts no inserts until it is back within limits.

Rules: an item is never counted in two places; a failed world insert (main thread) always rolls back. Every path that moves items must have a dupe test (§16).

### 8.4 Priority
Storage Racks have a **storage priority** (−99..99, default 0, set in the rack screen), separate from the power priority (§6.4); every server in the rack uses it. Inserts go to highest-priority server that accepts the item, extracts come from lowest priority first. Ties: for inserts, servers that already hold the key come first (saves type slots), then mount order; for extracts, mount order.

---

## 9. Autocrafting (full scope)

### 9.1 Patterns
- Encoded in a Pattern Terminal onto a Blank Pattern. The outputs always come from the recipe the inputs make (looked up on the server), never typed by the player.
- **Crafting pattern:** a 3×3 crafting-table grid, one item per slot; its outputs are the result plus the recipe's remainders. Executed by an **Assembler** Machine Server (built-in type `rackmount:assembler`, handler `rackmount:crafting`): it targets the handler, so any server type using that handler can run it.
- **Processing pattern:** inputs → outputs + a target **server type**. Its inputs are exactly what one operation of that type takes (the encoder rewrites the grid to the operation's needs), so a plan and a running job count the same items. Stonecutter-like types store the chosen output.
- Group targets and external processing through an Interface Adapter are not in Phase 9 (see Decision log); a later phase may add them.
- Patterns are installed in Pattern Racks. Several patterns for the same output: one whose machine the network has first, then the higher Pattern Rack priority, then rack order.

### 9.2 Compute
- Compute Racks hold Memory Modules and Co-processors. A rack's memory is the sum of its memory modules; its parallel jobs the sum of its co-processors.
- A job runs on one powered Compute Rack with a free job slot and memory ≥ the job's size: the items it holds plus what its remaining crafts make (at the start: everything taken from storage plus everything crafted). A job that no rack can take waits ("Waiting for a Compute Rack"); a job is not started when no rack could take it now.

### 9.3 Job lifecycle
1. **Request** from Terminal (item + amount).
2. **Plan** on a planner pool thread against a **read-only snapshot** of storage + patterns. Produces a tree of steps, totals, missing items. Detects cycles; max depth config (default 32); time budget per plan (default 50 ms) before reporting "too complex".
3. **Preview** shown to the player (uses, crafts, missing). Player confirms.
4. **Take** all leaf inputs out of storage in one transaction on the network thread (all or nothing); they become the job's **buffer**, saved with the job. If storage changed and that fails, re-plan once, then report.
5. **Execute:** a step's crafts are lent to **idle** Machine Racks of the right type, or of a type that stands in for it such as a Mekanism factory for its plain machine (§7.8) (powered, not in a broken group, own slots making nothing). The rack spends its own time and energy and shows "Crafting"; the items never enter its slots: a batch's inputs are held by the job, and its outputs go to the job's buffer when the batch finishes. A rack busy with its own slots is never borrowed. Steps run when their inputs are in the buffer, so dependencies order themselves.
6. **Complete:** the buffer (the final outputs and any surplus) goes back to storage; what does not fit is tried again every `jobReturnRetryTicks`. The requesting player is told. Cancel at any time releases running batches (their inputs go back to the buffer) and returns the buffer to storage the same way.

### 9.4 Rules
- Jobs survive save/load (job state in SavedData `rackmount_jobs`, keyed by network: Controller position and dimension). Running batches are not saved: their inputs are saved in the buffer and the crafts run again.
- No job may consume an item it didn't take. Item conservation of a job (buffer, batches, finishes, cancel) is enforced by `core` `CraftJob` and its randomized tests.
- A lent rack that is broken, loses its server or its type, or a network that stops: the batch's inputs go back to the job; progress is lost, never items.
- Breaking the Controller cancels its jobs and drops their items at the Controller.
- If a required server type is missing from the network, the plan says so explicitly.
- Planning, starting and cancelling need the Craft permission (§10).

---

## 10. Security

- **No Security Rack:** network is open to everyone (full access).
- **With a Security Rack:** the player who placed it is the **owner** (full access, cannot be removed). Everyone else needs a **Bound Access Card** in the rack. Several cards for one player add up.
- **One rack rules:** in a network with several Security Racks, the oldest (first added; ties by position) rules and the others stay disconnected like unauthorized blocks.
- **A Security Rack rules until it is broken.** Each Controller remembers the rack that rules its network, with its rules (per-level save data `rackmount_security`). While the rack's chunk is unloaded (so the rack is absent from the network, §4), the remembered rules still apply and it still counts as the oldest rack; while it stands but is cut off from the network, it still rules with its current cards. Only when its chunk is loaded and the rack is gone (broken or replaced) is it forgotten and the network open. Without this, a network whose Security Rack is far from its Controller was open to everyone while that chunk was unloaded. Breaking the Controller forgets its entry. A cut-off rack's card or owner changes update the remembered rules at once and judge BUILD again, and breaking it forgets it at once, also when no one is asking for the rules (so a revoked card never comes back from an old entry). Only a valid network (one Controller) remembers its ruler: while two networks touch (a conflict), neither remembers the other's rack, and once apart each is ruled by its own. Worlds from before this change remember a rack once it has been seen loaded.
- Cards are bound to a player **UUID**; a stolen card does nothing for another player.
- **Team Access Cards (Phase 21, with FTB Teams or Open Parties and Claims):** a blank one right-clicked by a player in a party binds to that party (component `rackmount:card_team`: team mod id, team UUID, display name; FTB Teams first if both mods are present; a player's own one-person FTB team does not count). In a Security Rack it gives every current member of the party its flags, added to their own cards; it takes the same rack slots and permission toggles as an Access Card. Rules store grants per team key (`<team mod>:<team UUID>`) and never membership: every check asks the team mods (`Teams`, through a `TeamProvider` per mod in `compat/ftbteams` and `compat/openpartiesandclaims`) which parties the player is in, so joining or leaving counts at once, also for offline placers (BUILD) and computers. BUILD of blocks already placed is judged at rebuilds; `TeamWatch` compares the members of every team named in a network's rules every `teamRecheckTicks` (default 100) and rebuilds the networks whose teams changed (Open Parties and Claims has no team-change events, so both mods are watched this way; a server tick task, not a ticking block). Any current member can sneak-right-click a card to blank it. Without a team mod the card cannot be bound, has no recipe and is not in the creative tab. Remembered rules (`rackmount_security`) keep team grants (`team_grants`).
- Permission flags per card: `VIEW`, `INSERT`, `EXTRACT`, `CRAFT`, `CONFIGURE` (groups, priorities, patterns), `BUILD` (new blocks join the network).
- **BUILD** is enforced by storing the placer UUID of each network block (per-level save data `rackmount_placers`, recorded from the block-place event, forgotten when the block goes; a recoloured cable keeps it). On every rebuild the whole connected component is judged against the ruling Security Rack: blocks whose placer lacks BUILD are left out and act as walls, so blocks reached only through them are cut off too; the rest forms the network as usual. Left-out racks show OFFLINE. Granting BUILD (or removing the Security Rack) reconnects them on the next rebuild. The placer gets a warning when placing.
- Blocks with no recorded placer (placed before Phase 8, or by `/setblock`) count as authorized.
- Fake players (other mods' placers): recorded as a fake-player UUID that never has BUILD, unless config `allowFakePlayerBuild` (default false) is on, in which case they are not recorded.
- Operators: config `opsBypassSecurity` (default false) gives operators (level 2+) every permission.
- Enforcement points: VIEW opens the Terminal, the Wireless Terminal and the Controller screen and reads Controller info with the Network Tool; INSERT puts items and fluids in through a Terminal; EXTRACT takes them out; CONFIGURE opens rack screens (Storage, Machine, Interface, Pattern, Compute), changes UPS modules, groups, priorities and Critical; BUILD also covers recolouring cables. CRAFT plans, starts and cancels crafting jobs (§9). A denied action shows "You need the … permission" on the action bar.
- **Computers** (CC: Tweaked, §12) have no player: a computer acts as the player who placed the block it is attached to (Terminal or Machine Rack). Reads need VIEW, crafts and cancels CRAFT, Machine Rack settings CONFIGURE. On a network with a Security Rack, a block whose placer is unknown lets a computer do nothing (unlike BUILD, where an unknown placer counts as authorized), and `opsBypassSecurity` does not apply.
- All permission checks happen on the **server** side; clients only display.

---

## 11. Default numbers (all in config)

**Changing the config while the server runs.** NeoForge reloads `rackmount-server.toml` when it is edited. The next server tick applies it to running networks: power, ports and machine settings are recomputed and the server type allow/deny lists are applied (and sent to players). Values read when something happens (rates, ranges, limits) apply from then on. Three groups do not apply at once: the thread settings (`networkThreads`, `maxCatchUpTicks`, `networkPollMillis`, `networkSleepAfterMillis`, `plannerThreads`) apply on the next server start; a Storage Server's capacity and type limit apply the next time it is mounted (lowering them never deletes contents, §8).

| Setting | Default |
|---|---|
| Controller base ports | 16 |
| Ports per Switch Rack | 128 |
| Max Switch Racks | 96 (→ 12,288 from switches + 16 base = 12,304 ports max) |
| Controller buffer | 100,000 FE |
| Controller idle | 20 FE/t |
| Switch Rack idle | 10 FE/t |
| Machine Rack idle | from JSON (fallback 8 FE/t) |
| Machine Rack active | from JSON; guideline: real machine × 1.25 |
| Group overhead | +2 FE/t per member beyond the first |
| Max group size | 16 |
| Sleep after / idle fraction / wake | 600 ticks / 10% / 40 ticks |
| Machine Rack ports | 1 |
| Max operations per batch (`maxOps`) | 64 |
| Machine status refresh | every 5 ticks (the network publishes progress; a rack's status is worked out when a screen or Jade asks) |
| Item Storage T1–T4 capacity | 16,000 / 64,000 / 256,000 / 1,000,000 items, 63 types |
| Item Storage T1–T4 idle | 2 / 4 / 8 / 16 FE/t |
| Fluid Storage T1–T4 | 64 / 256 / 1,024 / 4,096 buckets, 63 types |
| Fluid Storage T1–T4 idle | 2 / 4 / 8 / 16 FE/t |
| Chemical Storage T1–T4 (Mekanism) | 64 / 256 / 1,024 / 4,096 buckets (×1,000 mB), 63 types; idle 2 / 4 / 8 / 16 FE/t |
| Machine Rack chemical tank / retry after a missing chemical | 16,000 mB / 100 ticks |
| Machine Rack fluid tank / fluid output tank / retry (missing fluid, storage full) | 16,000 mB / 16,000 mB / 100 ticks |
| Storage Rack idle / ports | 4 FE/t (+ its servers) / 1 |
| Terminal idle / ports | 4 FE/t / 1 |
| Battery Module T1–T3 | 1M / 4M / 16M FE |
| Compute Rack idle / ports | 16 FE/t (+ active 32 FE/t per running job) / 2 |
| Pattern Rack idle / ports | 4 FE/t / 1 |
| Memory Module T1–T3 | 1k / 4k / 16k items per job |
| Co-processor T1–T3 | 1 / 2 / 4 parallel jobs |
| Max plan depth / plan time budget | 32 / 50 ms |
| Planner threads | 1 |
| Max craft request | 1,000,000 |
| Job list sync / job return retry | every 20 ticks / 40 ticks |
| Interface export interval | 10 ticks, backoff to 100 when idle |
| Interface Adapter idle / ports (each; a cable with 3 adapters draws 24 FE/t and uses 3 ports) | 8 FE/t / 1 |
| Infinite Water / Infinite Cobblestone Storage Server idle (`infiniteWaterIdle` / `infiniteCobblestoneIdle`) | 8 FE/t / 8 FE/t |
| Interface fluid / chemical buffer | 16,000 mB / 16,000 mB |
| Interface export per slot | 64 items (at most a stack) / 4,000 mB |
| Terminal sync rate | every 5 ticks (4 Hz) |
| Security Rack idle / ports | 8 FE/t / 0 |
| Access Point Rack idle / ports | 16 FE/t / 1 |
| Energy Input Adapter idle / ports / max input | 0 FE/t / 1 / 1,000,000 FE/t |
| Power warning average | 100 ticks (`powerAverageTicks`) |
| Access Point range | 64 blocks (same dimension) |
| Ops bypass security / fake players may build | false / false |
| Max network blocks | 32,768 (includes cables) |
| Rebuild debounce / max delay | 2 / 20 ticks |
| Max catch-up ticks | 20 |
| UPS Rack module slots | 4 |
| Power restart delay | 20 ticks |
| Load Bank Rack (creative) | 100 FE/t, 1 port |
| Network threads | 2 |
| Network thread poll / sleep after idle | 5 ms / 2,000 ms |
| Effect drain budget per tick | 2 ms |
| Save snapshot timeout | 500 ms (total, all networks) |
| Shutdown timeout | 5,000 ms |
| Admin command permission level / list page / profiler refresh | 2 / 10 lines / 20 ticks |

Pack makers also get: server-type allow/deny list, global energy multiplier, global speed multiplier.

---

## 12. Mod compatibility

- **Required:** NeoForge only.
- **Optional (soft):** Mekanism (machine servers + chemical storage), JEI and EMI (pattern encoding transfer, recipe lookup, ghost drags), Jade (status tooltips), CC: Tweaked (computers read and drive networks), EnderIO (Machine Servers). WTHIT is not supported (Phase 11 decision).
- Every integration lives in `compat.<modid>`, guarded by `ModList.isLoaded` or found only by the other mod's own annotation scan (JEI `@JeiPlugin`, EMI `@EmiEntrypoint`, Jade `@WailaPlugin`), with `compileOnly` dependencies.
- **JEI and EMI (Phase 11, built against JEI 19.76.1.484 and EMI 1.1.24 for 1.21.1; `mods.toml` optional, client side):** both plugins share `client.RecipeTransfer`, which needs no viewer class.
  - *Pattern transfer:* the viewer's "+" on any recipe while a Pattern Terminal is open sends a `PatternTransferPayload` (only ghost copies are set; no item moves). A vanilla crafting recipe fills the 3×3 grid in crafting mode. Any other recipe switches to processing and picks a server type: those whose `recipe_types` has the recipe's type (recipe holders, which vanilla and Mekanism viewer recipes are), else those whose `machine_item` is one of the viewer's catalysts / workstations; the selected type is kept if it fits, else the first in id order. Item inputs fill the input ghosts in order with their counts (non-item inputs such as chemicals are skipped: the Machine Rack tank supplies them); per slot, the alternative the network holds most of is taken. The output choice that makes the recipe's main output is selected. The server resolves the pattern as for hand-made ones; a recipe no server type makes shows an error in the viewer and changes nothing.
  - *Ghost drags:* items (fluids as their bucket) drag onto encoder inputs and Interface Adapter export filters (`GhostSlotPayload`, `GhostMenu`).
  - *Lookup:* R / U work on the Terminal's network grid (items and fluids).
  - Each Machine Server type is its own entry (JEI subtype interpreter, EMI comparison on `server_type`); Chemical Storage Servers are hidden without Mekanism.
  - Dev runs load JEI by default (`-Pviewer=emi` or `none`).
- **Jade (Phase 11, built against 15.11.0; optional, both sides):** a server data provider (run on the main thread: Jade hands requests to it) writes `world.BlockInfo`: network id and state on every network block; the Controller's size, ports, cost and energy; a rack's draw and ports; a Machine Rack's status, progress, server and tank; a Storage Rack's mounted servers. Jade matches providers by class and superclass, so every block class is registered. Dev runs and GameTests load Jade unless `-PwithoutCompat` (which also drops Mekanism and the viewer; CI runs the GameTests with everything and with nothing).
- **Mekanism (Phase 10, built against 10.7.19 for 1.21.1; `mods.toml` optional dependency `[10.7.19,10.8)`):** compiles against the API jar, and since Phase 17 the main jar for upgrades (§7.7); dev runs and GameTests load the full mod unless `-PwithoutMekanism` or `-PwithoutCompat` (CI runs the GameTests with and without it). `compat.mekanism.MekanismCompat.init` installs the `ChemicalBridge`, registers the four handlers (§7.3) (which also run the factories as lanes since Phase 18, §7.8), the Interface Rack's chemical handler and the Mekanism GameTests (through `RegisterGameTestsEvent`, since NeoForge loads every `@GameTestHolder` class). Mekanism's chemical capability (`mekanism:chemical_handler`) is not in its API jar; the same capability is created by name (capabilities are cached by name and type). Chemicals: storage servers (§3.2), Interface Rack import/export (§14.3), a Terminal Chemicals tab (fill/pour Mekanism chemical tank items; a tank item moves at most its rate, 1,000 mB for a basic one, per click), Machine Rack tanks (§7.3).
- **EnderIO (Phase 16, built against 8.2.15-beta for 1.21.1; `mods.toml` optional dependency `[8.2.15-beta,8.3)`):** its recipe classes are only in the main jar, so compat compiles against `com.enderio:enderio` and `endercore` from EnderIO's Maven (not transitively); dev runs and GameTests load the Modrinth jar, which bundles endercore and GraphLib. Four Machine Server types (the Slice'n'Splice since Phase 22), each from EnderIO's own recipes:
  - **SAG Mill** (`enderio:sag_milling`, 120 ticks): one input, four outputs; outputs with chance 1 are outputs, the others chance outputs. Grinding ball and capacitor slots (§7.7).
  - **Alloy Smelter** (`enderio:alloy_smelting`, 160 ticks): up to three sized inputs, each from its own input slot in any order; recipes with more inputs are tried first. A capacitor slot (§7.7). The furnace recipes EnderIO adds to that type are left out (a furnace server does those).
  - **Vat** (`enderio:vat_fermenting`, the recipe's ticks): a fluid from the rack's tank and one each of two reagents in, a fluid out; the amount out is EnderIO's own (reagent modifiers from its `vat_reagent` data map).
  - **Slice'n'Splice** (Phase 22, `enderio:slicing`, 200 ticks): six inputs, recipe input *i* from input slot *i* (as `SlicingRecipe.matches`; one item each per operation, via `Need.slot`), one output. A capacitor slot (§7.7) and axe and shears tool slots that are needed and wear (§7.7, also when lent). A Chain never feeds it (no single slot fits an item, as the Assembler); the Terminal encodes its patterns with each input in its place (`TerminalMenu.exactInputs`, gaps kept), and a 9-slot pattern grid works if nothing is past the sixth slot.
  - Not offered: Soul Binder, Enchanter and Painter (souls, XP or paint data). EnderIO conduits need nothing: they use the same capabilities as Interface Adapters and the Controller.
  - GameTest mock players get every clientbound EnderIO payload channel, from the datapack sync on (EnderIO sends soul data then, before the login event).
- **CC: Tweaked (Phase 15, built against 1.122.0 for 1.21.1, which is NeoForge despite the `forge` in its artifact names; `mods.toml` optional dependency `[1.122.0,)`):** compiles against `cc-tweaked-1.21.1-forge-api` only; dev runs and GameTests load the full mod unless `-PwithoutCompat`. Peripherals come from `PeripheralCapability` on block entities:
  - **`rackmount_terminal`** (Terminal and Pattern Terminal), its network: `getStatus()` {online, energy, energyCapacity, draw, portsUsed, portsCapacity}, `isOnline()`, `listItems()` {name, count, displayName, components[, infinite]}, `listFluids()` {name, amount, displayName[, infinite]}, `getItemCount(name)` (all variants), `listCraftables()`, `craft(name[, amount])` → `true, jobId` or `false, reason[, missing]` (plans and starts at once, no preview; a variant without components is preferred; capped by `maxCraftRequest`), `getJobs()`, `cancelJob(id)`.
  - **`rackmount_machine_rack`** (Machine Rack): `getStatus()` {status, progress 0..1, type, autoSleep, selectedOutput, group {id, name, mode, members}}, `getOutputChoices()`, `setAutoSleep(bool)`, `setSelectedOutput(name|nil)` (must be a choice of the current inputs).
  - Item moves are not offered (Phase 15 scope). Storage reads wait for the network thread: the function starts the work as a main-thread task and yields until a `rackmount_reply` event carrying its token (the answer stays on the Java side); every started call answers exactly once, and an answer for a computer that went away is dropped. The rest run with `mainThread = true`.
  - All of it goes through `world.ComputerAccess`, which names no CC class, so its rules are GameTested without CC; the CC GameTests drive the peripherals with a stand-in computer. Like `MekanismGameTests`, `ComputerCraftGameTests` has no `@GameTestHolder` (NeoForge loads every class carrying it) and is registered by the compat init.
- Blocks/items are **always registered** (registries must match between client and server). Mod-dependent items (e.g. Chemical Storage Server) are hidden from creative tabs / JEI and have no recipe when the mod is absent.
- **GuideME (Phase 19, built against 21.1.22; `mods.toml` optional `[21.1.22,)`, both sides):** an in-game guide, all data and no code: the guide definition `assets/rackmount/guideme_guides/guide.json` (guide id `rackmount:guide`) and Markdown pages under `assets/rackmount/guides/rackmount/guide/`, written in English (`en_us`). The guide book is GuideME's own `guideme:guide` item with `guideme:guide_id = rackmount:guide`, crafted from a book and a cable (recipe only with GuideME). One page per topic (network, storage, machines, factories, groups, autocrafting, security, wireless, other mods); every Rackmount item is listed in some page's `item_ids`, so item links and GuideME's item lookup find it. `GuideGameTests` checks the pages on the server (front matter, page links, item and block ids, every item covered, the recipe), since GuideME compiles pages only on a client; GuideME's `-Dguideme.validateAtStartup` checks only development-folder guides, so pages are also looked at in a client. Dev runs and GameTests load GuideME unless `-PwithoutCompat`.
- **Curios (Phase 20, built against 9.6.1+1.21.1 from the Curios Maven; `mods.toml` optional `[9.6.1,)`, both sides):** `compat/curios` (compileOnly API, class-loaded only with Curios). Every player gets one `rackmount_wireless_terminal` slot (data: `data/rackmount/curios/slots/rackmount_wireless_terminal.json`, `curios/entities/rackmount.json`; Curios slot ids are global, hence the prefix), icon `rackmount:slot/wireless_terminal`. Its only validator, `rackmount:wireless_terminal` (registered at common setup), accepts Wireless Terminals and nothing else, and Wireless Terminals fit no other Curios slot. The Open Wireless Terminal key (§3.2) checks this slot first. `CuriosGameTests`: the slot exists, takes only Wireless Terminals, the key opens the worn one, strangers and out-of-range players are refused. Mock GameTest players allow Curios's clientbound payloads (`MockPlayers`). Dev runs and GameTests load Curios unless `-PwithoutCompat`.
- **FTB Teams (Phase 21, built against 2101.1.12 from FTB's Maven, with FTB Library 2101.1.41 and Architectury 13.0.12 at runtime; `mods.toml` optional `[2101.1.12,)`, both sides):** `compat/ftbteams` registers a `TeamProvider`: a player's team is their party (`Team.isPartyTeam`), members from `Team.getMembers`. `FtbTeamsGameTests` creates a real party, joins and leaves it (FTB's `PartyTeam`, as its API has no join) and checks the provider, card binding and permissions (`TeamSecurityGameTests.providerFollowsTeams`). Dev runs and GameTests load it unless `-PwithoutCompat`.
- **Open Parties and Claims (Phase 21, built against 0.34.1; `mods.toml` optional `[0.34.1,)`, both sides):** `compat/openpartiesandclaims` registers a `TeamProvider` from `OpenPACServerAPI`'s party manager (`getPartyByMember`, members including the owner). It cannot start in a GameTest server (it reads the server's profile cache, which a GameTest server lacks), so no Gradle run loads it; `OpenPartiesGameTests` was run on the dev server with its jar in `run/mods`, through `/test run teamcardsfollowopenparties` (passed; a planted bug in the provider failed it).
- **Not supported:** Create.

---

## 13. Progression (initial)

| Tier | Unlocks |
|---|---|
| 1 (early-mid) | Controller, Cable, Machine Rack, Storage Rack T1, Terminal, vanilla machine servers (furnace, blast furnace, smoker, stonecutter) |
| 2 (mid) | Switch Rack, UPS Rack T1, Storage T2, Mekanism basic machine servers, Interface Adapter, Security Rack |
| 3 (mid-late) | Pattern Terminal, Pattern Rack, Compute Rack, Assembler server, Storage T3 |
| 4 (late) | Storage T4, Memory/Co-processor T3, Battery T3, Wireless Terminal, Access Point Rack |

Controller should cost more than a few real machines, so players build real machines first.

**Recipes (Phase 12).** Vanilla materials only, through common `c:` tags, so everything is craftable without other mods (`tools/gen_assets.py` writes them to `data/rackmount/recipe/`). Each tier adds a harder material: T1 iron, copper, redstone; T2 gold, quartz; T3 diamond, amethyst; T4 netherite, ender eyes.

| Item | Recipe |
|---|---|
| Controller | 4 iron, 2 gold, 2 redstone blocks, 1 diamond |
| Cable ×8 | 6 copper, 3 redstone; 8 cables of any color + a dye recolor them, + a water bucket washes the color out |
| Racks | the rack's part in a frame with a cable on top. T1: 6 iron, redstone (Machine: piston, Storage: chest); T2: 4 iron, 2 gold, redstone (Switch: comparator, UPS: redstone block, Security: observer); T3: 4 iron, 2 diamonds, redstone (Pattern: bookshelf, Compute: crafter); T4: 4 diamonds, 2 iron, 1 netherite (Access Point: ender eye) |
| Terminal / Pattern Terminal / Wireless Terminal | 5 iron, glass pane, 2 redstone, cable / Terminal + crafting table + diamond / Terminal + ender eye + diamond + 6 iron |
| Interface Adapter | a hopper between 2 gold, a cable on top, iron, redstone and iron below |
| Energy Input Adapter | a T2 rack frame (cable, 2 iron, 2 gold, iron, redstone, iron) around a lightning rod |
| Machine Server | the real machine (`machine_item`) in a shell of its type's tier: T1 iron, T2 gold, T3 diamonds, plus redstone and a cable. One recipe per built-in type, made from its JSON; Mekanism ones exist only with Mekanism (`neoforge:mod_loaded`) |
| Storage Servers T1–T4 | T1: a chest (item), bucket (fluid) or Basic Chemical Tank (chemical, Mekanism only) in a shell of iron and redstone. T2–T4: the tier below **of the same kind** in the centre of the tier's shell (gold and quartz, diamond and amethyst, diamond, eye of ender and netherite), so players upgrade a server in place. The upgrade recipe (`rackmount:storage_server_upgrade`, a shaped recipe) keeps the old server's data components, its UUID above all, so its contents (under that UUID, rule 6) come along and the new tier's capacity applies at the next mount; the old server is used up, so one UUID stays on one item. A blank server makes a blank one; a crafted T1 has no UUID until first mounted |
| Infinite Water Storage Server | water buckets around an empty bucket, in gold with quartz (the buckets come back) |
| Infinite Cobblestone Storage Server | a chest between cobblestone, a water bucket above and a lava bucket below, in gold (the buckets come back) |
| Battery, Memory, Co-processor T1–T3 | T1 from base materials, each higher tier from the one below (they hold no data) |
| Network Tool, Access Card, Blank Pattern ×2 | iron + redstone; paper + gold + redstone; glass panes, redstone, quartz, iron |
| Load Bank Rack, Encoded Pattern | no recipe (creative only; encoded in the Pattern Terminal) |

**Numbers review (Phase 12): defaults kept.** Mekanism types follow §6.1 exactly (Enrichment 50 J/t → 25 FE/t, Purification 200 → 100, Injection 400 → 200). A Furnace Server costs 20 FE/t × 200 ticks = 4,000 FE an item, about twice a coal-fed furnace: the price of not placing the machine. Item Storage T1 (16k items from iron, redstone and a chest) is in line with AE2's 1k cell (~8k items) given its rack and idle draw; T4 (1M) stays below AE2's 256k cell. Battery T1 (1M FE) sits between Mekanism's energy tablet and basic cube.

---

## 14. Architecture

### 14.1 Packages
Base package: `dev.rackmount`. `core` is a separate Gradle source set (`src/core/java`, tests in `src/coreTest/java`, run by `gradlew coreTest`, part of `gradlew build`). Minecraft and NeoForge are not on its classpath, so rule 3 is enforced by the compiler; its classes are packed into the mod jar. Everything else lives in `src/main/java`.

```
rackmount/
  core/            # PURE JAVA. No net.minecraft / neoforge imports. Fully unit-testable.
    storage/       # keys (abstract), inventory index, transactions
    network/       # topology model, ports, power accounting, priorities
    processing/    # VirtualRecipe, progress math, groups
    crafting/      # planner, job state machine
    power/         # energy pool, shutdown order, power snapshots
    runtime/       # network threads, command/effect queues (pure: no Minecraft types)
  storage/         # ItemKey and other Minecraft-backed keys
  world/           # world bridge: capabilities, block entities, chunk events
  content/         # blocks, items, block entities, menus, registration
  data/            # server_type JSON loading, codecs, SavedData
  client/          # screens, renderers, client sync
  compat/
    mekanism/
    jei/
    emi/
    jade/
  command/         # /rackmount admin commands
  config/
```

### 14.2 Threading model
- A fixed pool of `networkThreads` workers (config, default 2). Each network is **pinned to one worker**; that worker is the **only writer** of the network's state.
- **Main → network:** `NetworkCommand` via MPSC queue (topology updated, rack added/removed, interface inserted items, player request, tick N).
- **Waking (Phase 12):** waking a parked thread is a system call that can also take the caller's core (measured: most of Rackmount's main-thread time before Phase 12). So ticks and commands never wake a network thread: one that ran something in the last `networkSleepAfterMillis` (default 2,000) parks for at most `networkPollMillis` (default 5) and then looks at its queue itself, well inside a 50 ms tick. Only a thread idle for longer parks until woken, and then the next tick or command wakes it. A tick also wakes a thread that has fallen `maxCatchUpTicks / 2` ticks behind, so a fast game (`/tick sprint`, catching up after lag) does not outrun the poll and drop ticks (core `NetworkRuntimeTest`; found in game: a 20,000-tick sprint dropped ~6,600 ticks per network, now 0–3). Queries (answers someone waits for) and stops always wake it at once; they still run after everything queued before them. No wake-up can be lost (core `WorkerTest`).
- **Network → main:** `WorldEffect` via queue (push items to an external inventory, send terminal sync, update block state visuals). Main thread drains effects each server tick within a **time budget** (default 2 ms); leftovers carry over.
- The main thread **never waits** on a network thread during normal ticks.
- **Power link:** Controller energy goes in through an atomic inbox that each network tick empties first, and the network publishes an immutable power snapshot (pool, what runs) that the main thread reads to accept energy and to show rack status. Neither side locks.
- **Save:** when the storage SavedData is written, main requests a snapshot from every network; each network thread produces an immutable snapshot; main waits up to a bounded total timeout (default 500 ms) and writes them. A network that misses the timeout keeps its previous snapshot (warning logged).
  - Snapshots are collected inside `StorageRegistry.save()`, not in `LevelEvent.Save`: in 1.21.1 `ServerLevel.save` writes the data storage (`saveLevelData`) **before** posting `LevelEvent.Save`, so a snapshot taken there would always be one save late (verified in the NeoForge 21.1.268 sources).
  - This bounded wait is the only time the main thread waits on network threads, and only during a save.
- **Save consistency:** storage contents, reservations, job state, group buffers and Interface buffers of a network are written from the **same** snapshot, never mixed from different points in time. Otherwise a crash between two writes could duplicate or lose items (e.g. job outputs already in storage while the job is saved as still running).
- **Server stop:** on `ServerStoppingEvent` (before the final save) all pending effects and check-ins are applied; the final save then takes its snapshots as above; on `ServerStoppedEvent` networks are stopped (returning their storage) and the pool shuts down within `shutdownTimeout`. Phase 7 must make pending export effects safe to drain here (or roll them back into storage) before relying on this.
- **Player requests** (Terminal insert/extract/fill/pour) run as a query on the network thread whose result comes back as an effect. Items leave the player before the request; if the network has stopped before the request runs, the query fails and everything goes back to the player (a plain command would be silently dropped). On server stop, pending requests are awaited (within `shutdownTimeout`) before effects are drained, so none are lost.
- **Planner** threads read immutable snapshots only.

### 14.3 Interface Adapter I/O (the only world-facing logistics)
- **One side each:** an adapter works only with the block it faces (the block on its side of the cable): its capabilities answer only on that side of the cable, and it exports only into that block. `InterfaceWork` knows each adapter by its cable's position and its side. Adapters work while their cable's status (kept in its block entity, not in the block state) is ONLINE.
- **Import:** the adapter exposes `IItemHandler` (9 slots, insert only), `IFluidHandler` (one fluid at a time, `fluidBufferMb`, fill only) and, with Mekanism, a chemical handler (one chemical at a time, `chemicalBufferMb`, insert only) on its side. Inserts go into a small **main-thread buffer** so the capability can answer synchronously without asking the network thread. While the adapter is online its buffer is taken out whole and sent to the network (a transfer, §8.3 "up to"); what storage does not take comes back to the buffer, past its size if need be (an overflow list; the item handler refuses inserts until it is empty). An import that stores nothing backs off like an idle export. Items still in the buffer at save time are saved with the adapter's cable and re-sent on load; if the adapter (or its cable) is broken, they drop as items; buffered fluid goes back to the network if it runs, otherwise it is lost (logged). They are never discarded otherwise.
- **Export:** 9 export slots, each an item, fluid or chemical filter with an amount and a mode (a slot in "contents" mode exports what its filter item holds: its fluid, or else its chemical, e.g. a Mekanism chemical tank): **Keep N** (fill the faced inventory up to N of that item/fluid) or **Push all** (send everything that fits). Every export interval the main thread works out per slot how much the faced inventory should get and can take (simulated; at most `exportItems` / `exportMb` per slot), the network takes that out of storage, and the main thread inserts it. Whatever the target refuses by then goes back to storage (rollback); what storage cannot take back goes into the adapter's buffer (or drops, if the adapter is gone). Interval + idle backoff per §11.
- **In transit:** a transfer's items are out of the buffer (or storage) before it is sent and are put somewhere by whichever of its callbacks runs (done or network stopped), so they are never in two places. A crash between taking them out and the callback loses at most that transfer, never duplicates it.

### 14.4 Client sync
- Terminals receive full list on open, then **deltas** at 4 Hz, generated from network snapshots and sent by the main thread.
- How (Phase 5): while any Terminal of a network is open, its `NetworkStorage` tracks which keys changed. The first Terminal to open starts tracking and gets a full copy; every `terminalSyncTicks` the main thread asks for the changes (new amount per changed key, 0 = gone), applies them to its own copy and sends them to every open Terminal. A Terminal opened later is sent the full list from that copy. When the last one closes, tracking stops. Packets hold at most 512 entries; only the first of a full list resets the client's view.

---

## 15. Implementation phases

Each phase ends with its acceptance criteria passing. Don't start the next phase early.

| # | Phase | Acceptance criteria |
|---|---|---|
| 0 | Project setup (ModDevGradle, Parchment, CI, `core` module with JUnit) | Builds, runs dev client/server, empty tests pass. |
| 1 | `core/storage`: keys, index, transactions | Unit tests: insert/extract/reserve/rollback, type limits, no negative counts, property-based dupe tests. |
| 2 | Topology + Controller + Cable + ports + conflict state | GameTest: network forms, conflict on 2 controllers, colored cables isolate, debounce coalesces rebuilds. |
| 3 | Runtime: network threads, queues, snapshots, save/load | Stress test: 100 networks, no main-thread waits in tick (measured by built-in instrumentation while every network thread is frozen; spark optional), save/load round-trip exact. |
| 4 | Power pool, UPS Rack, priorities, shortage behavior | GameTest: shortage disables by priority, critical stays up, no item loss on power loss. |
| 5 | Storage Rack + Item/Fluid servers + Terminal | Insert/extract via terminal, UUID persistence, ID-conflict handling, terminal deltas. |
| 6 | Machine Rack + server_type JSON + vanilla handlers + groups + sleep | Furnace server smelts at expected rate; Parallel and Chain verified; reload datapack safely. |
| 7 | Interface Rack (replaced by the Interface Adapter in Phase 13) | Hopper → interface → storage; storage → interface → chest; failed insert rolls back. |
| 8 | Security Rack + Access Cards + Wireless Terminal | Permission matrix tests; unauthorized BUILD stays disconnected. |
| 9 | Autocrafting: patterns, Pattern/Compute Racks, planner, jobs, Assembler | Multi-step craft completes; cancel returns everything; jobs survive restart; cycles detected. |
| 10 | Mekanism compat (handlers, chemical storage) | Mekanism ore chain via Chain group; game runs fine without Mekanism installed. |
| 11 | JEI/EMI, Jade, admin commands, profiler screen | Pattern transfer from JEI; `/rackmount networks` lists size, ports, cost. |
| 12 | Balance + performance pass | Benchmark (§16.3) meets target. |
| 13 | Interface Adapter (replaces the Interface Rack): a part on a cable's side | The Phase 7 criteria with adapters; two adapters on one cable; breaking one leaves the cable and the other working; a dye keeps them; dupe test that also breaks single adapters. |
| 14 | Infinite Water and Infinite Cobblestone Storage Servers | Endless extraction through the Terminal and adapters; inserts never go into them; they show in the Terminal; no dupe. |
| 15 | CC: Tweaked compat (`compat/computercraft`) | A computer reads storage and network status, requests and cancels crafts, and reads and sets Machine Rack settings; the game runs without CC: Tweaked. |
| 16 | EnderIO compat (`compat/enderio`): SAG Mill, Alloy Smelter and Vat Machine Servers | Each runs EnderIO's recipes on a network (chance outputs, three-input alloys, a fluid recipe through the rack's tanks with nothing made or lost); the game runs without EnderIO. |
| 17 | Machine slots match the simulated machine; mod upgrades in their servers (§7.6, §7.7) | Each built-in and compat type has its machine's slots, in the rack and its screen; a server swap moves what no longer fits into storage or drops it, with nothing lost or made; old racks load their outputs; the Assembler crafts from its own grid; Mekanism Speed, Energy and Chemical upgrades and EnderIO capacitors and grinding balls scale operations as in their mods, and balls wear and are used up with no dupe. Runs with and without the mods. |
| 19 | GuideME in-game guide (§12) | With GuideME, a book and a cable make the Rackmount guide; its pages cover every Rackmount item and topic, every page link and item or block id resolves, and the pages render in a client without errors. Without GuideME nothing changes. |
| 20 | Curios: Wireless Terminal slot and keybind (§3.2, §12) | With Curios every player has a Wireless Terminal slot that takes only Wireless Terminals; the Open Wireless Terminal key opens the worn one, else a carried one (also without Curios), with the usual range and VIEW checks. |
| 21 | Team-based security (§10, §12) | A Team Access Card bound to an FTB Teams party or an Open Parties and Claims party gives every current member its permission flags; leaving the party takes them away at once, and BUILD of placed blocks follows within `teamRecheckTicks`. Without a team mod nothing changes. |
| 22 | EnderIO Slice'n'Splice (§7.7, §12) | A Slice'n'Splice Machine Server makes EnderIO's slicing recipes from six positional inputs, faster with a capacitor; it runs only with an axe (not wood) and shears of any mod in its tool slots, which lose 1 durability per operation (Unbreaking applies) and break, also when lent to a crafting job; without them its status is "Needs tools" and nothing is used. |
| 23 | Rack visuals (§3.3) | Storage, Compute, Pattern and Machine Racks show each installed server, module or pattern in a bay of their side faces, with an LED in its state's colour (blinking or flickering while working); a Machine Rack shows its machine; the visual state reaches clients only when it changes and carries no contents; seen in a client. |
| 24 | Energy Input Adapter (§3.1, §6.2) and power warning (§6.5) | A network fed only through an adapter (none through its Controller) starts from no power and runs a Load Bank; an adapter takes at most its per-tick limit over all callers and the full limit again the next tick, simulated offers take nothing; an adapter alone, in Conflict, without a port or unauthorized takes nothing. A network fed less than its draw shows a shortage warning on its Controller and adapters, and none once it is fed enough; unit tests cover demand with unpaid racks, the averages, draining with time left, over capacity, and no warning for a full pool (also right after the draw goes up) or a charging one. |
| 18 | Mekanism factories as lanes; auto-sort toggle (§7.8) | Every factory tier and kind has its lanes and the plain machine's slots and upgrades; lanes run side by side (9 ores in an Ultimate Enriching Factory take about one operation's time) and each shows its progress; the Sort button turns spreading on and off and is saved; no item is made or lost while stacks are moved, taken and put back and sorting is toggled during work; a pattern for the plain machine runs on its factory, lent the batch over all lanes; Phase 17 racks load their slots; factories in a Parallel group (with each other or with their plain machine) spread over and borrow from each other, with no dupe while both are shuffled. Runs with and without Mekanism. |

---

## 16. Testing & performance

### 16.1 Unit tests (`core`, JUnit)
- Every storage operation; reservation invariants; planner on synthetic recipe graphs (including cycles and missing items).

### 16.2 Game tests (NeoForge GameTest)
- One structure per acceptance criterion in §15.
- The GameTest server does not wait between ticks, so the main thread would run far ahead of the network threads and they would drop catch-up ticks (§7.4), making rates measured in game ticks flaky. The `gameTestServer` run sets `rackmount.gametest.pace`: after each tick's (measured) work the main thread wakes the network threads and waits up to 20 ms for their queues to empty, as a normal 50 ms tick would. The benchmark (§16.3) does the same in its own gap between ticks. Both also set `rackmount.gametest`, which lets mock players receive other mods' packets. Never set outside tests.

### 16.3 Benchmark
- Scenario A: 32 Mekanism machines + AE2 (or Refined Storage) with buses, processing ore continuously.
- Scenario B: equivalent Rackmount network.
- **Target:** Rackmount main-thread time ≤ 25% of Scenario A for the same throughput.

**Harness (Phase 12).** `gradlew runBenchmarkServer` (source set `benchmark`, never in the jar; AE2 19.2.20, Refined Storage 2.0.9 and Mekanism are dev-only dependencies of that run) runs one GameTest and writes `run-benchmark/benchmark-results.md`.
- The setups: 32 Enrichment Chambers fed iron ore (1 ore → 2 dust, 200 ticks) with an AE2 export bus on each and an import bus on its output (infinite channels, a drive with a 64k cell, creative energy); the same with Refined Storage exporters and importers; and 32 Rackmount Machine Racks with Enrichment Servers run by one crafting job (Controller, Switch, Compute, Storage, Pattern Racks, a Terminal). A creative Mekanism energy cube powers each. Ideal output 0.32 dust/tick.
- Method: vanilla background work off (random ticks, spawning, weather, day cycle, spawn chunks); 3,000 ticks of JIT warm-up; then rounds of all setups in the same place. Per setup: the empty area timed 1,200 ticks, build, ready, warm-up (12,000 ticks the first round so the setup's code is compiled, 600 after), 6,000 ticks timed, clear, settle, the empty area timed again. A tick is timed from `ServerTickEvent.Pre` (first) to `Post` (last). Between ticks every setup gets the same idle gap (1 ms), in which network threads run what they have queued: a real server sleeps until the next tick, the GameTest server does not, so otherwise a setup with work on other threads would wait for it inside its ticks and the others would run with hot caches back to back. Cost = trimmed mean (slowest 1% out) minus the mean of the two empty timings; the verdict compares the median over the rounds per item made, requiring at least 85% of the comparison's throughput.
- Options: `-Ponly=ae2|refinedstorage|rackmount`, `-Prounds=N` (3), `-PmeasureTicks=N`, `-PgapMicros=N`, `-Pprofile` (Java Flight Recording).
- Not run in CI: timing on shared runners is too noisy to pass or fail on.

**Result (2026-12-20, 24-core Windows Server, 5 rounds):** all three made 320 dust per 1,000 ticks (the ideal).

| Setup | Main-thread cost µs/tick, median [range] | µs per dust |
|---|---|---|
| Mekanism + AE2 | 33.9 [26.4 .. 35.2] | 106.0 |
| Mekanism + Refined Storage | 54.4 [44.2 .. 55.0] | 170.0 |
| Rackmount | 5.9 [4.0 .. 8.7] | 18.3 |

Rackmount: **17.3%** of AE2's main-thread time per item, **10.8%** of Refined Storage's: target met. Its network thread spent about 20 µs a tick (off the main thread), with 0 ticks dropped.

### 16.4 Dupe checklist (run every release)
Break rack mid-operation · break storage rack mid-extract · power loss mid-craft · server crash (kill process) mid-job · chunk unload mid-export · creative-copied storage server · two players extracting the last item simultaneously · cancel job during final step.

### 16.5 Admin commands and profiler (Phase 11)
`/rackmount` needs permission level `admin.permissionLevel` (default 2). Networks are named by the runtime id `/rackmount networks` shows (click an id to fill in its info command); ids are given when a network starts and change when it restarts. Everything runs on the main thread from `world.NetworkAdmin`; a network's storage totals are asked of its thread and printed when they come back.

| Command | Does |
|---|---|
| `networks [page]` | Every network of every loaded level, running ones first: id (`-` if not running), dimension, Controller (or a block of it), size in blocks, ports used / capacity, cost (energy taken in its last tick, FE/t), state. `admin.listPageSize` lines a page. |
| `network <id> info` | The line above, block counts, racks without a port, energy, Machine Racks, mounted servers, open Terminals, jobs, Interface transfers, thread and tick times, dropped ticks; then its storage (servers, types, totals per kind, open reservations). |
| `network <id> restart` | Stops the network as a server stop does and lets the next rebuild start it again from saved state. |
| `network <id> tp` | Teleports the player on top of the Controller (any dimension). |
| `network <id> jobs` / `jobs cancel <job>` | Lists its crafting jobs; cancels one as a Terminal's Cancel does (its items go back). |
| `storage list [page]` / `inspect <uuid>` / `purge <uuid>` | Storage Server data in the registry (§8.2): kind, types, amount, where mounted; one unit's contents (most first); purge deletes a unit's data, refused while it is mounted (a server item with that id then starts empty). |
| `profiler` | Opens the profiler screen. |

**Profiler.** Each network's thread times every tick it runs and publishes, after each pass, an immutable `TickStats` (ticks run, ticks dropped by catch-up, last tick, mean and peak over the last 100 ticks); anyone reads it without a query. The main thread times its own work per network the same way. The screen (client) lists every network: id, Controller, size, ports, cost, main ms and network ms (mean / peak), dropped ticks; plus Rackmount's total main-thread time, network threads and queued tasks. The server sends it every `admin.profilerRefreshTicks` (20) while it is open; columns sort on click; clicking a network fills in its info command. Networks dropping ticks or without power show red.

### 16.6 Main-thread performance notes (Phase 12)
What the benchmark found, and the rules that came from it:
- **Do not wake threads from the main thread per tick** (§14.2): `unpark` was 4.7 µs a tick of Rackmount's then 12 µs.
- **Per-tick work skips what did not change.** Crafting assigns Compute Racks and lends machines only when a job (its `CraftJob.version`), power, the idle machines (`MachineWork.idleVersion`) or the racks changed; a target with no idle rack is not searched again until a rack becomes idle or power changes. Compute Rack memory and job slots are read when the racks change (module changes mark crafting dirty), not every tick.
- **Keep world lookups and copies out of per-tick paths:** Machine Racks' block entities are kept (until removed); a job's size is a running count, not a copy of its contents; a pattern's inputs and target are worked out once.
- **Pull, do not push, what only players look at:** a Machine Rack's status is worked out when its screen or Jade asks, from the network's latest published progress.
- **Count, do not scan, in per-tick checks:** `StorageRegistry.anyCheckedOut()` (asked at the end of every tick) is a counter kept by check-out and check-in, not a scan of all units (found in game: a world with 3,769 storage units spent 0.16 ms a tick there).
- What remains is real work: applying finished operations, recipe lookups when a rack's slots change, and draining effects.

---

## 17. Hard rules (copy into `CLAUDE.md`)

```markdown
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
```

---

## 18. Decision log

| Date | Decision |
|---|---|
| 2026-12-19 | One Machine Server per Machine Rack; Storage Racks hold multiple servers. |
| 2026-12-19 | Network-wide ports with Switch Racks (hard cap); no per-cable channels. |
| 2026-12-19 | Single cable for data + power; Controller is sole power input. |
| 2026-12-19 | No standalone racks; UPS Racks for energy storage. |
| 2026-12-19 | Idle + active power; sleep mode; priority shutdown. |
| 2026-12-19 | Groups: Parallel and Chain. |
| 2026-12-19 | Full autocrafting in scope. |
| 2026-12-19 | Mod integrations optional and only shown when the mod is installed. Create not supported. |
| 2026-12-19 | Security Rack with UUID-bound Access Cards. |
| 2026-12-19 | Design moved to `docs/DESIGN.md`. |
| 2026-12-19 | Switch Rack: 128 ports each, max 96 per network (12,288 + 16 base = 12,304 ports). `maxNetworkBlocks` raised 4,096 → 32,768 so the port cap is reachable. |
| 2026-12-19 | Critical is a per-rack toggle (default on for Storage, Security, Terminals; Controller always critical), not a UPS Rack flag. |
| 2026-12-19 | Network threads that fall behind catch up at most `maxCatchUpTicks` (20); the rest are dropped. |
| 2026-12-19 | Chain groups may branch (DAG, filtered edges, round-robin split); cycles rejected. |
| 2026-12-19 | StorageTransaction supports atomic reservation of several keys. |
| 2026-12-19 | All of a network's persisted state is written from one snapshot; Interface import buffers are persisted. |
| 2026-12-19 | License: LGPL-3.0. |
| 2026-12-19 | Mod name: Rackmount, mod id `rackmount` (was working title ServerNet). |
| 2026-12-19 | Phase 0 toolchain: NeoForge 21.1.268, ModDevGradle 2.0.151, Parchment 2024.11.17, Gradle 9.2.1 (checksum-pinned wrapper), JUnit 6.1.3. Base package `dev.rackmount`. License SPDX id `LGPL-3.0-only`. |
| 2026-12-19 | `core` is an isolated Gradle source set rather than a subproject: simpler with ModDevGradle (one mod, one jar) while still keeping Minecraft off its classpath. |
| 2026-12-19 | Storage transactions (§8.3): inserts reserve space and a type slot; partial commit per reservation; reservations pinned to units and shrink on unmount; insert ties prefer servers already holding the key. |
| 2026-12-19 | Property-based dupe tests use a seeded random harness in JUnit (1,000 seeds × 400 steps) instead of a library: jqwik targets JUnit 5 and is unverified with JUnit 6. Failures report their seed for exact replay. |
| 2026-12-19 | Phase 2 includes the Switch Rack (pure port provider) so port capacity is testable; port-consuming racks arrive in later phases. |
| 2026-12-19 | Cables: one block per color (17 blocks), recolored with a dye, which replaces the block and triggers a rebuild. Connection properties are visual only. |
| 2026-12-19 | Port disabling is strictly by importance (§5): a cheaper, less important rack never takes a port while a more important one is disabled. |
| 2026-12-19 | Topology logic (flood fill, batch rebuild, ports, debounce) lives in `core/network` and is unit-tested; `world/NetworkManager` only adapts it to the world. Rebuilds have a max delay (`rebuildMaxDelayTicks`). |
| 2026-12-19 | Rule 8 scope: block hardness, sounds and shapes are registration-time constants in code (they cannot come from config, which loads later); all gameplay balance numbers stay in config/datapacks. |
| 2026-12-19 | Static assets/data (models, blockstates, textures, loot tables, tags, lang, GameTest structure) are generated by `tools/gen_assets.py` and committed. Textures are placeholders. No crafting recipes yet (creative tab only) until progression (§13) is balanced. |
| 2026-12-19 | GameTests run in CI via `gradlew runGameTestServer`. |
| 2026-12-19 | Phase 3: the runtime (workers, hosts, coalesced ticks, effect queue) lives in `core/runtime` and is unit-tested; workers are picked lock-free (least loaded). One host per online Controller survives rebuilds. |
| 2026-12-19 | Save snapshots are collected in `StorageRegistry.save()` because `LevelEvent.Save` fires after data storage is already written (1.21.1). |
| 2026-12-19 | Storage ownership is check-out/check-in between the registry and one network; this enforces the ID conflict rule (§8.2). Undecodable entries are kept as raw NBT. |
| 2026-12-19 | Phase 4: Switch Racks are always critical (part of the infrastructure with the Controller, all or nothing), so a shortage never costs racks their ports. |
| 2026-12-19 | Phase 4: a creative Load Bank Rack (fixed draw, 1 port, normal rack settings) is the power test load until Storage/Machine Racks exist; it stays as a player tool. |
| 2026-12-19 | Phase 4: rack settings are changed with a Network Tool item until rack screens exist. |
| 2026-12-19 | Battery Modules hold no energy; removing one (or breaking a UPS Rack) loses the energy that no longer fits. Capacity lost to chunk unloading loses nothing (the pool may be over capacity). Breaking the Controller loses the network's energy. |
| 2026-12-19 | Power shutdown order is strict (as for ports) and racks shut down for lack of power wait `restartDelayTicks` before restarting, their share set aside meanwhile. |
| 2026-12-19 | Controller energy reaches the network through an inbox emptied at the start of each network tick, not a queued command, so a late network thread never starves a tick it was paid for. Network energy is saved in the storage SavedData, keyed by Controller. |
| 2026-12-19 | Phase 3 "no main-thread waits" is proven by automated instrumentation (Rackmount's main-thread time per tick) in a GameTest that freezes all 100 network threads, plus a core test with frozen workers, instead of a manual spark run. |
| 2026-12-20 | Phase 5: Storage Rack has a screen with 8 server slots (a fixed layout constant, not config) and a storage priority −99..99 separate from power priority. Storage Racks and Terminals are critical by default (§6.4). |
| 2026-12-20 | Phase 5: fluids are a tab in the Terminal (fill/pour with containers, all or nothing per container); Storage Server tooltips show tier, capacity, type limit and a short ID, never contents. |
| 2026-12-20 | Storage check-out is strict, also against the same network (fixes a Phase 3 case where a failed re-mount could check in stale contents). Conflicting and waiting mounts retry every tick. Registry entries record their kind (item/fluid); save format 2, older entries load as items. |
| 2026-12-20 | Servers in an unpowered Storage Rack stay mounted but disabled (no access, reservations released); a network that is not online disables all its storage. |
| 2026-12-20 | Terminal requests run as network-thread queries (not commands) so a stopped network gives items back; server stop awaits pending requests. Terminal deltas come from change tracking in `NetworkStorage` while Terminals are open. |
| 2026-12-20 | Phase 6: Machine Racks work on their own 3 input / 4 output slots (filled by players now, by the Interface Rack and autocrafting later), not on network storage. Operations are timed on the network thread and applied atomically on the main thread on slot copies; recipes are looked up only on the main thread. |
| 2026-12-20 | Phase 6: Parallel members share input and output slots; Chain edges deliver into downstream input slots, leftovers go to the member's own outputs. Groups are saved per Controller and edited in a Controller screen or with the Network Tool's Link mode (the tool now has Settings and Link modes). |
| 2026-12-20 | Phase 6: Machine Servers come from the creative tab only (one per loaded type) until progression adds recipes. Crafting/Assembler handler moved to Phase 9. Cooking gives no XP. Machine progress is not saved. Built-in vanilla types live in the `rackmount` namespace. |
| 2026-12-20 | Phase 7: Interface Rack faces one side for exports (like a hopper) and imports from all sides; items and fluids. Export slots are Keep N or Push all per slot. It does not feed Machine Racks yet (autocrafting, Phase 9). |
| 2026-12-20 | Phase 7: imports and exports use transfers (items out of their source before sending); export remainders roll back to storage, and what storage refuses goes to the rack's buffer (overflow allowed). Buffered fluid of a broken rack goes to the network if it runs, otherwise it is lost (logged). |
| 2026-12-20 | GameTest runs pace the main thread to the network threads (test-only system property), because the GameTest server does not wait between ticks. |
| 2026-12-20 | Phase 8: wireless range comes from a new Access Point Rack (1 port, `accessPointRange`, same dimension), not an upgrade on the terminal. The Wireless Terminal links to a Controller. |
| 2026-12-20 | Phase 8: a player binds a blank Access Card to themselves; the Security Rack owner sets its flags. Blocks with no recorded placer count as authorized. Operators bypass security only with `opsBypassSecurity` (default off). |
| 2026-12-20 | Phase 9: jobs run on **virtual, idle racks**: a step's batch is lent to an idle Machine Rack of the right type, which spends its time and energy while the items stay with the job (never in the rack's slots). Racks busy with their own slots are not borrowed. |
| 2026-12-20 | Phase 9: starting a job takes all its inputs out of storage at once into a job buffer saved with the job (instead of reservations held across restarts). Memory per job counts what a job holds plus what its remaining crafts make. |
| 2026-12-20 | Phase 9: patterns target server types only (crafting patterns target the crafting handler); Group targets and Interface Rack external processing are left for later. Pattern outputs come from the recipe, looked up by the Pattern Terminal. |
| 2026-12-20 | Phase 9: crafting packets carry protocol version 4; Pattern Terminal is its own block (Terminal block entity) and menu type. |
| 2026-12-20 | Phase 10: chemicals are network storage: Chemical Storage Servers T1–T4, Interface Rack import/export and a Terminal Chemicals tab. A Machine Rack using chemicals has its own tank the network keeps filled; an operation takes items and chemical in one step. Per-tick chemical use costs per-tick amount × ticks per operation, like Mekanism. |
| 2026-12-20 | Phase 10: Mekanism handlers cover the ore chain up to 4x (enricher, crusher, energized smelter, purifier, injector, compressor, infuser) plus combiner and precision sawmill (byproduct by chance, rolled when applied; seeded per-rack RNG dropped). `ChemicalKey` is a chemical id outside `compat`, with a `ChemicalBridge` interface, so storage needs no Mekanism classes. |
| 2026-12-20 | Phase 10: build against Mekanism 10.7.19's API (`compileOnly`); dev runs and GameTests load Mekanism unless `-PwithoutMekanism`, and CI runs the GameTests with and without it. Packet protocol version 5 (chemical lists in Terminal contents). The Terminal shows icon tabs when Mekanism is present (four tabs do not fit as words). |
| 2026-12-20 | Phase 11: JEI and EMI both supported (pattern transfer, ghost drags, grid lookup), sharing viewer-free client code; Jade only (WTHIT dropped). A viewer recipe picks its server type by recipe type, else by catalyst / workstation item = `machine_item`. |
| 2026-12-20 | Phase 11: admin commands name networks by runtime id; `/rackmount profiler` opens a live client screen fed by the server while open. Network threads publish immutable tick statistics after each pass (no query needed). Packet protocol version 6. |
| 2026-12-20 | Phase 12: the benchmark is an automated harness in its own source set (never shipped), comparing against both AE2 and Refined Storage; Rackmount runs the work as an autocrafting job. Measured with equal idle gaps between ticks and a long first warm-up per setup, median of rounds. Not run in CI. |
| 2026-12-20 | Phase 12: ticks and commands no longer wake network threads; busy threads poll every `networkPollMillis` and sleep after `networkSleepAfterMillis` idle (queries still wake at once). Replaces "one wake per tick". |
| 2026-12-20 | Phase 12: per-tick crafting and machine work skip unchanged state (job versions, idle and power versions, cached Compute Rack values and block entities); Machine Rack status is computed on request instead of pushed. |
| 2026-12-20 | Phase 12: crafting recipes for every block and item except the Load Bank Rack and Encoded Pattern, from vanilla materials by tier (§13), generated by `tools/gen_assets.py`; Mekanism-only recipes use `neoforge:mod_loaded`. Supersedes "no crafting recipes yet". Default numbers reviewed and kept. |
| 2026-12-20 | Phase 8: BUILD is judged per connected component on every rebuild (core `NetworkIndex.Access`): unauthorized blocks are walls, and a second Security Rack is excluded the same way, so a network never has two rulers and no block is in two networks. |
| 2026-12-21 | Phase 12 (in-game check): a tick wakes a network thread that is `maxCatchUpTicks / 2` behind (polling alone dropped ticks under `/tick sprint`), and `anyCheckedOut()` keeps a count instead of scanning every storage unit each tick. |
| 2026-12-21 | Debug pass: a config reload applies to running networks on the next tick (it used to wait for a rebuild); thread settings are marked to apply on the next server start. |
| 2026-12-21 | Debug pass: per-tick network code reads the world only through ticket-free lookups (`LoadedBlocks`), so it never loads or pins a chunk. A crafting job keeps saved items it cannot read (mod removed) exactly as storage does, instead of dropping them. |
| 2026-12-21 | Debug pass: a Security Rack rules its network until it is broken. Controllers remember their ruling rack and its rules, which apply while the rack's chunk is unloaded; a rack cut off from the network still rules. Supersedes "no Security Rack in the network → open" for those two cases (cutting the cable no longer removes security; breaking the rack does). |
| 2026-12-21 | Debug pass: remembered Security Rack rules are kept only by a network with one Controller (a short merge made the older rack rule both networks after the cut, leaving the other's own rack disconnected); a cut-off rack's changes update the memory and BUILD at once, and breaking it forgets it at once (a revoked card could come back from a stale entry). Crafting jobs kept only for unreadable items no longer turn off the per-tick skip (§16.6). |
| 2026-12-21 | Phase 24: Energy Input Adapter, a block (not a cable part like the Interface Adapter: a fourth cable side value would grow cable block states from 12k to 70k), takes FE into the pool besides the Controller. Supersedes "the Controller is the only input" (§6.2): one Controller's few sides cannot carry a large network's draw (Mekanism Ultimate cable about 3.3M FE/t per side, EnderIO Ender conduit 192k). Idle 0, 1 port, 1,000,000 FE/t per adapter by default; it ignores the network's power state so it can restart a dead network. |
| 2026-12-21 | Phase 24: power warning (§6.5) from the demand (paid or not) and moving averages of input and demand kept by the network thread; shown on the Controller screen (the group list moves down a line, 8 rows) and in Jade on the Controller and adapters. |
| 2026-12-21 | Phase 13: the Interface Rack is replaced by the Interface Adapter, a part on a cable's side (up to 6 per cable, like AE2's cable bus). An adapter imports only from and exports only to the block it faces (the rack imported from every side). A cable carrying adapters is one rack node: ports and draw per adapter, shared priority and status; the status lives in its block entity so cables keep 729 states each. Existing Interface Racks in old worlds are removed (asked; no worlds depend on them). |
| 2026-12-21 | Machine Racks take and give fluids: an input tank filled from network fluid storage (as the chemical tank) and an output tank emptied into it. A fluid output that has no room stops the operation, so nothing is lost or voided. Extends "a Machine Rack does not use network storage" to fluid outputs; handlers opt in with `usesFluids()`. |
| 2026-12-21 | Phase 14: Infinite Water and Infinite Cobblestone Storage Servers are tier-0 Storage Servers that mount an infinite unit: an endless supply of one key that takes no inserts and saves nothing. Chosen over a producing machine so they need no tick and no rate: they are just storage that never runs out. They still get an ID so the mounting, conflict and check-in rules stay one path. Their recipes use buckets, not a lower server, so no stored contents can be crafted away. |
| 2026-12-21 | Phase 15: CC: Tweaked peripherals on Terminals (storage, status, autocrafting) and Machine Racks (status and settings), no item moves. A computer acts as the placer of the block it uses, so security needs no new card type; an unknown placer gets nothing on a secured network. A computer's craft starts without a preview (it cannot confirm one) and says why when it cannot. Async reads answer through a token event so a computer never blocks a thread waiting. The logic lives in `world.ComputerAccess` (no CC classes) so it is tested with and without the mod. |
| 2026-12-21 | Phase 16: EnderIO compat is Machine Servers for the SAG Mill, Alloy Smelter and Vat only; machines needing more than three inputs, souls, XP or paint are left out. Racks run base recipes (no grinding balls or capacitors) so a Machine Server is the same everywhere. Compat compiles against EnderIO's main jar because no API jar has its recipe classes. (Upgrades superseded in Phase 17.) |
| 2026-12-21 | Phase 17: a Machine Rack has the slots of the machine it simulates instead of a fixed 3 inputs and 4 outputs. Layouts are fixed per handler in code (not server type JSON) so data cannot give a machine slots its recipes cannot use. Swapping in a server with fewer slots sends what no longer fits to network storage, else drops it (chosen over refusing the swap or hiding the items). Taking a server out keeps the layout and items. Old racks are migrated on load. |
| 2026-12-21 | Phase 17: Mekanism and EnderIO upgrades work in their servers, scaled as in each mod (Mekanism's multiplier config, EnderIO's capacitor and grinding ball data). Supersedes "racks run base recipes" (Phase 16) and answers open question 2 (the mods' own upgrade items, no Rackmount modules). The Mekanism Energy upgrade gives only its energy efficiency, never capacity: rack power comes from the Controller, and a capacity boost would make energy pools without UPS Racks. No capacitor counts as a Basic one so existing EnderIO racks keep working. Lent operations get time, energy and chemical effects only, never output changes. |
| 2026-12-21 | Next mods, in order as phases 19–22 (user's choice): GuideME, Curios, team-based security, EnderIO Slice'n'Splice. Teams: support both FTB Teams and Open Parties and Claims behind one interface. Team access is a Team Access Card bound to a team, with the usual permission flags (over a team that gets full access or set defaults). Curios: a dedicated Wireless Terminal slot (over the shared charm slot). Slice'n'Splice: axe and shears in tool slots that wear 1 per operation as in EnderIO, any mod's tools; they are tools, not upgrades, so rule 12 does not apply to them. |
| 2026-12-21 | Storage Servers T2–T4 are crafted from the tier below of the same kind (user's request), replacing the T1-style core in the centre. Supersedes "never made from a lower tier": the recipe copies the old server's components (its UUID) to the result, so the contents stay; every tier of a kind has the same type limit, and capacity is read from the item at mount, so a bigger tier just mounts bigger. A custom serializer that extends the shaped recipe (1.21.1 has no transmute recipe), so recipe viewers show it as shaped. |
| 2026-12-21 | Phase 23: rack visuals are drawn by a block entity renderer from a visual state the server pushes on change (not baked models with model data), so face art stays one texture per status and a Machine Rack can show its machine's item. The Machine Rack's status, otherwise pulled (§16.6), is compared in the existing status pass, so no new per-tick work. Only racks with bays get visuals. |
| 2026-12-21 | Open questions 3 and 4 (user's ruling): machines in unloaded chunks stay paused, with no catch-up when they load again. Racks get server visuals (an LED per installed server, status colours) as Phase 23. Thermal Expansion is dropped from the mods to consider. |
| 2026-12-21 | Phase 22: tools are upgrade slots with a `tool` flag rather than a new slot class, so the screen, saves, server swaps and the write-back of worn items work unchanged; only the namespace check (rule 12) skips them. Tools are worn by lent operations (unlike grinding balls), as the user asked. A lent completion is cut to what the tools still allow, and the Terminal's encoder keeps slot-pinned inputs in place so positional recipes can be encoded. |
| 2026-12-21 | Phase 21: rules keep team grants by team key and never membership; membership is asked at each check (works for offline placers, follows team changes at once). BUILD of placed blocks is re-judged by a periodic membership comparison (`teamRecheckTicks`) because Open Parties and Claims has no team events; FTB Teams' events are not used, so both mods behave the same. A card binds to the first team mod's party (FTB Teams before Open Parties and Claims). Open Parties and Claims is not loaded by any Gradle run since it crashes a GameTest server; its test runs on the dev server with `/test`. GameTest mock players also accept `mekanism:player_data` (sent when two players see each other, seen on the dev server). |
| 2026-12-21 | Phase 20: the Open Wireless Terminal key is core, not Curios-only: without Curios it opens a carried terminal. It is unbound by default (Curios already uses G; other mods' terminal keys ship unbound). The Curios slot uses its own validator rather than the `curios:tag` one, so items tagged as generic curios (`curios:curio`) cannot go in it. |
| 2026-12-21 | Phase 19: the guide is data-driven GuideME content (no code, no compile dependency) and uses GuideME's own guide item; the guide's pages are checked on the server by a GameTest because GuideME only compiles pages on a client. |
| 2026-12-21 | Hard rule 12: a mod's machine upgrades work only in that mod's own Machine Servers, now and for every mod added later (user's ruling). Enforced centrally by the upgrade slot kind's namespace, not only by each handler; a mismatched item is ignored, never deleted. |
| 2026-12-21 | Phase 18: Mekanism factories are Machine Servers with lanes (one operation per lane, progress and draw per lane) rather than a faster plain machine, so a factory behaves as in Mekanism: different items side by side, a full lane stops alone. Slot maxima rise to 12 inputs and 18 outputs (the Ultimate Sawing Factory), with a saved slot numbering to migrate Phase 17 racks. |
| 2026-12-21 | Phase 18: auto-sort is a toggle in the rack screen, on by default (Mekanism's factories have the same switch); it only moves items inside the rack's slots. Patterns of a type run on any type that stands in for it (same handler, all its recipe types), so autocrafting uses factories without new patterns; the recipe viewer still encodes the plain machine. Lent factories take a batch per lane. |
| 2026-12-21 | Phase 18: factories work together in Parallel groups like other members (asked for after first keeping lanes to their own rack): auto-sort spreads across the group's factories, idle lanes run the other members' items, outputs spill over. A Parallel group may mix types that stand in for each other (a machine and its factories of any tier), since they run the same recipes. |
| 2026-12-21 | Phase 17: the Assembler crafts from its own 3×3 grid (one item per grid slot per operation, via `Need.slot`), and has a second output for leftovers. |

---

## 19. Open questions

1. ~~Wireless terminal range model~~ Decided in Phase 8: Access Point Rack (see Decision log).
2. ~~Upgrades on Machine Servers~~ Decided in Phase 17: each mod's own upgrade items, in the machine's upgrade slots (§7.7).
3. ~~Offline/unloaded processing~~ Decided 2026-12-21: machines stay paused while unloaded; no catch-up (see Decision log).
4. ~~Visual style of racks~~ Decided 2026-12-21: add server visuals, blinking LEDs per installed server and status colours (Phase 23, §15).
5. ~~Mekanism on 1.21.1~~ Answered in Phase 10: Mekanism 10.7 has one unified `Chemical` type (`mekanism.api.chemical`, one registry and one `mekanism:chemical_handler` capability) and still counts energy in Joules (2.5 J = 1 FE by default); see §6.1, §7.3, §12.
6. **Which mods to support next** (checked on Modrinth for 1.21.1 NeoForge builds on 2026-12-21; to be decided one at a time). Already covered without compat code, through item, fluid and energy capabilities: AE2, Refined Storage, Pipez, Mekanism pipes, Sophisticated Storage.
   - *Modern Industrialization* (2.5.14): many single-block machines with item and fluid slots; upgrades raise its machines' EU/t (a natural fit for §7.7). Good fit.
   - *Oritech* (1.2.14): processing machines with addon blocks for speed and efficiency; the addons are blocks next to the machine, not items, so §7.7 would need its own mapping. Good fit.
   - *Immersive Engineering* (12.4.2, last release July 2025): mostly multiblocks (Crusher, Arc Furnace, Metal Press with molds); a Metal Press needs a mold slot, the Arc Furnace 4 inputs and additives. Medium fit; check its upkeep first.
   - *Industrial Foregoing* (3.6.40): machines mostly act on the world (farms, mob work); the Dissolution Chamber has 8 inputs plus a fluid. Weak fit.
   - *Farmer's Delight* (1.3.4): Cooking Pot (6 inputs and a container), Cutting Board (a tool that wears). Weak fit.
   - *Mystical Agriculture* (8.0.30): infusion altar with pedestals; Seed Reprocessor and furnaces are simple. Weak fit.
   - *Actually Additions* (1.3.26): Crusher and Empowerer (pedestal multiblock). Not discussed yet.
   - *Productive Bees*: not on Modrinth; check CurseForge.
   - Not machines but useful: *GuideME* (21.1.22) for an in-game guide (done, Phase 19); *Curios* (9.6.1) for a Wireless Terminal in a Curios slot with a keybind (done, Phase 20); *Open Parties and Claims* (0.34.1) and *FTB Teams* (2101.1.x, FTB's Maven) for team-based security (done, Phase 21).
   - Suggested order: GuideME, then Modern Industrialization or Oritech, then Curios. EnderIO's Slice'n'Splice (6 inputs, two wearing tools) is done (Phase 22). Any of these with upgrades follows hard rule 12 (§7.7).
7. **Farming (a possibility, not decided; proposed 2026-12-21).** Virtual farms as Machine Server types in the Machine Rack (not a new rack), reusing groups, autocrafting, power, upgrades and rack visuals:
   - **Plots as lanes** (§7.8): tiers of 3, 5 and 9 plots; each plot grows its own crop. A planted seed stays in its slot; each harvest gives the crop's own loot table at full growth (spare seeds included) into the outputs, so any mod's standard crop works without compat (Mystical Agriculture, Farmer's Delight). Water from the rack's fluid tank; a hoe in a tool slot (§7.7) wears 1 per harvest and its Fortune applies through the loot table. Loot is random: roll it when a harvest finishes (main thread), and start a harvest only if the outputs have room for its most (rule 5).
   - **Kinds, easiest first:** crops; special plants without the standard crop block (nether wart, berries, cocoa, sugar cane, cactus, bamboo, pumpkins, melons) through a datapack entry per plant; trees (sapling in; logs, saplings, sticks, apples out; an axe slot) with datapack yields, since trees grow from world features; mob or animal farms (mob loot with a sword or shears) last or never, as the largest balance risk.
   - **Growth accelerants:** world tick accelerators (Time in a Bottle, Torcherino) have no effect, as racks never tick (rule 4). **Soils** (farmland, sand, soul sand, Snad, Mystical Agriculture's farmland) go in a soil slot as datapack entries: which plants they take and a speed (or yield) multiplier; never used up. **Accelerator blocks** (AE2 Growth Accelerator, Mystical Agriculture growth accelerators) could go in accelerator slots as datapack-defined speed multipliers, possibly drawing power, but that needs an exception to hard rule 12 (other mods' items in a Rackmount server); detecting real blocks next to the rack is not proposed. **Bone meal** and modded fertilizers (datapack) are used up for a speed-up, possibly from network storage; a Rackmount growth upgrade would be the farm's own upgrade. Bonuses multiply up to a configured cap and change speed only, never yields (except Fortune and soils that add yield); every number in config or datapacks (rule 8).
   - **To decide:** a Machine Rack type or its own rack; growth time (fixed per crop from data, or near vanilla's average); a soil slot; the first phase's scope (suggested: crops and special plants, then trees); whether other mods' accelerator blocks work in farm slots as a declared exception to rule 12; that tick accelerators have no effect on racks.
