---
navigation:
  title: Power and UPS
  parent: network/index.md
  icon: rackmount:ups_rack
item_ids:
  - rackmount:ups_rack
  - rackmount:battery_module_t1
  - rackmount:battery_module_t2
  - rackmount:battery_module_t3
  - rackmount:load_bank_rack
---

# Power and UPS Racks

<BlockImage id="rackmount:ups_rack" scale="4" />

All racks draw from one energy pool per network, fed only through the Controller. Every powered block
has an **idle draw**; Machine Racks draw more while they work and Compute Racks while jobs run.

* A <ItemLink id="rackmount:ups_rack" /> holds up to four battery modules that add capacity to the pool:
  <ItemLink id="rackmount:battery_module_t1" /> (1M FE), <ItemLink id="rackmount:battery_module_t2" /> (4M FE),
  <ItemLink id="rackmount:battery_module_t3" /> (16M FE). The modules hold no energy themselves: take one
  out and the energy that no longer fits is lost.
* **Shortage:** the Controller and Switch Racks are paid first. Then racks shut down by priority
  (lowest first). Racks marked **Critical** stay on as long as any energy is left. A rack that lost
  power waits a second before it restarts.
* **Sleep:** a Machine Rack idle for 30 seconds drops to a tenth of its idle draw (toggle *Auto Sleep*
  / *Always Ready* in its screen).
* The creative-only <ItemLink id="rackmount:load_bank_rack" /> just draws 100 FE/t, to test a setup.

<RecipesFor id="rackmount:ups_rack" />
