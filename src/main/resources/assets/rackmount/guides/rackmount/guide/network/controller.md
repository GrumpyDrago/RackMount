---
navigation:
  title: Controller
  parent: network/index.md
  icon: rackmount:controller
item_ids:
  - rackmount:controller
---

# Controller

<BlockImage id="rackmount:controller" scale="4" />

The heart of a network and its main power input (an <ItemLink id="rackmount:energy_input_adapter" /> adds more). It holds an energy buffer (100,000 FE by
default) and provides the first 16 ports. Right-click it for the network summary and the Machine
Rack [groups](../machines/groups.md).

* Exactly one per network. Two connected Controllers put the network in **Conflict**.
* Breaking it loses the stored energy and cancels the network's crafting jobs (their items drop).
* It is always critical: it is paid before anything else.

<RecipesFor id="rackmount:controller" />
