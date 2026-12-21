---
navigation:
  title: Ports and Switch Racks
  parent: network/index.md
  icon: rackmount:switch_rack
item_ids:
  - rackmount:switch_rack
---

# Ports and Switch Racks

<BlockImage id="rackmount:switch_rack" scale="4" />

Every rack uses **ports** of the network's capacity (most use 1, a Compute Rack 2). The Controller
gives 16; each <ItemLink id="rackmount:switch_rack" /> adds 128, up to 96 Switch Racks.

When a network has more racks than ports, the least important racks (lowest priority, then the most
recently added) show **No port** and stop until there is room again. Set a rack's priority with the
[Network Tool](network-tool.md).

Switch Racks are part of the network's infrastructure: they are always paid first.

<RecipesFor id="rackmount:switch_rack" />
