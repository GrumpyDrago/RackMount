---
navigation:
  title: Getting started
  parent: index.md
  icon: rackmount:cable
  position: 1
---

# Getting started

1. Place a <ItemLink id="rackmount:controller" />. It defines a network: every block connected to it
   by <ItemLink id="rackmount:cable" /> belongs to that network. Only one Controller per network: two
   connected Controllers put the whole network in **Conflict** and nothing works.
2. Power the Controller with any Forge Energy (FE) source. Later, Energy Input Adapters can add more
   power inputs; racks draw from the network's pool, never from cables.
3. Add a <ItemLink id="rackmount:storage_rack" /> with an <ItemLink id="rackmount:item_storage_server_t1" />
   and a <ItemLink id="rackmount:terminal" />. You now have a working storage network.
4. Add a <ItemLink id="rackmount:machine_rack" /> with a <ItemLink id="rackmount:machine_server" /> to
   process items, and later Pattern and Compute Racks for [autocrafting](crafting/autocrafting.md).

Look at a block with Jade installed, or use the <ItemLink id="rackmount:network_tool" /> on the
Controller, to see the network's power and ports.

## Things to know

* Racks and cables never tick: a large network costs little server time.
* Losing power never deletes items. Storage just becomes unreachable until power comes back.
* Each rack uses **ports** of the network's capacity. Add [Switch Racks](network/ports.md) for more.
