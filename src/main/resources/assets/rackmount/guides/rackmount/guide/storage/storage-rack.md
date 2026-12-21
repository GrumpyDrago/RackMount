---
navigation:
  title: Storage Rack and Servers
  parent: storage/index.md
  icon: rackmount:storage_rack
item_ids:
  - rackmount:storage_rack
  - rackmount:item_storage_server_t1
  - rackmount:item_storage_server_t2
  - rackmount:item_storage_server_t3
  - rackmount:item_storage_server_t4
  - rackmount:fluid_storage_server_t1
  - rackmount:fluid_storage_server_t2
  - rackmount:fluid_storage_server_t3
  - rackmount:fluid_storage_server_t4
  - rackmount:chemical_storage_server_t1
  - rackmount:chemical_storage_server_t2
  - rackmount:chemical_storage_server_t3
  - rackmount:chemical_storage_server_t4
  - rackmount:infinite_water_storage_server
  - rackmount:infinite_cobblestone_storage_server
---

# Storage Rack and Storage Servers

<BlockImage id="rackmount:storage_rack" scale="4" />

A <ItemLink id="rackmount:storage_rack" /> holds eight Storage Servers. Its screen shows each slot's
state and sets the rack's **priority**: higher-priority racks fill first.

Each server shows in a bay on the rack's sides, with a light: green when mounted, blinking amber
while it waits to mount, blinking red when its ID is already in use elsewhere, and off while the
rack has no power.

| Server | T1 | T2 | T3 | T4 |
|---|---|---|---|---|
| Item | 16,000 items | 64,000 | 256,000 | 1,000,000 |
| Fluid | 64 buckets | 256 | 1,024 | 4,096 |
| Chemical (Mekanism) | 64 buckets | 256 | 1,024 | 4,096 |

Each server holds up to 63 different things. A server's contents are saved in the world under the
server's ID, never on the item: moving a server between racks keeps its contents.

<ItemImage id="rackmount:item_storage_server_t1" scale="2" />

* <ItemLink id="rackmount:infinite_water_storage_server" /> and
  <ItemLink id="rackmount:infinite_cobblestone_storage_server" /> supply water or cobblestone without
  end; they take nothing in.
* Storage Servers are never crafted from a lower tier (that would lose the contents).

<RecipesFor id="rackmount:storage_rack" />

<RecipesFor id="rackmount:item_storage_server_t1" />

**Upgrading:** each tier above T1 is crafted from the tier below of the same kind in the centre. The
new server keeps the old one's ID, so everything stored in it stays, and it holds the new tier's
amount once it is back in a rack.

<RecipesFor id="rackmount:item_storage_server_t2" />
