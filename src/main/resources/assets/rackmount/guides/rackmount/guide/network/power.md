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
  - rackmount:energy_input_adapter
---

# Power and UPS Racks

<BlockImage id="rackmount:ups_rack" scale="4" />

All racks draw from one energy pool per network, fed through the Controller and any Energy Input
Adapters. Every powered block has an **idle draw**; Machine Racks draw more while they work and
Compute Racks while jobs run.

* An <ItemLink id="rackmount:energy_input_adapter" /> is a block you add to the network like a rack. It
  takes Forge Energy (FE) on every side straight into the pool, up to 1,000,000 FE/t, and uses one port.
  Add as many as a large network needs: one Controller has only a few free sides for cables. It works
  as long as the network runs and it has a port, even when the pool is empty, so it can bring a
  network back from no power. It stores nothing itself.

* A <ItemLink id="rackmount:ups_rack" /> holds up to four battery modules that add capacity to the pool:
  <ItemLink id="rackmount:battery_module_t1" /> (1M FE), <ItemLink id="rackmount:battery_module_t2" /> (4M FE),
  <ItemLink id="rackmount:battery_module_t3" /> (16M FE). The modules hold no energy themselves: take one
  out and the energy that no longer fits is lost.
* **Warnings:** the Controller screen and the Jade tooltip of the Controller and of Energy Input
  Adapters show what the network takes in and wants per tick (averaged over 5 seconds), and warn
  when it is **short of power** (racks are off), **draining** (more goes out than comes in, with the
  time until the pool is empty), or **wants more per tick than the pool holds** (add UPS Racks:
  the pool can only take in its free space each tick).
* **Shortage:** the Controller and Switch Racks are paid first. Then racks shut down by priority
  (lowest first). Racks marked **Critical** stay on as long as any energy is left. A rack that lost
  power waits a second before it restarts.
* **Sleep:** a Machine Rack idle for 30 seconds drops to a tenth of its idle draw (toggle *Auto Sleep*
  / *Always Ready* in its screen).
* The creative-only <ItemLink id="rackmount:load_bank_rack" /> just draws 100 FE/t, to test a setup.

<RecipesFor id="rackmount:ups_rack" />

<RecipesFor id="rackmount:energy_input_adapter" />
