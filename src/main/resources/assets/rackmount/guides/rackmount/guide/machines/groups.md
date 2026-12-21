---
navigation:
  title: Groups
  parent: machines/index.md
  icon: rackmount:network_tool
---

# Machine Rack groups

Link racks with the [Network Tool](../network/network-tool.md) (Link mode) or edit groups in the
Controller screen.

* **Parallel:** racks of the same machine (or a machine and its factories) share their slots. Every
  member works on any member's inputs, and results go to the first output with room.
* **Chain:** each rack's outputs go into the next rack's inputs, e.g.
  Injector → Purifier → Crusher → Enricher. Branches and per-edge item filters are allowed; loops are
  not.

Linking two racks of the same machine makes a Parallel group, otherwise a Chain. A group of up to 16
racks; each member after the first adds a small idle draw.
