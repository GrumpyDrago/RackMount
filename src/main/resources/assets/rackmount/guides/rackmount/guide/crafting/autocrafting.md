---
navigation:
  title: Autocrafting
  parent: index.md
  icon: rackmount:pattern_rack
  position: 5
item_ids:
  - rackmount:pattern_rack
  - rackmount:compute_rack
  - rackmount:pattern_terminal
  - rackmount:blank_pattern
  - rackmount:encoded_pattern
  - rackmount:memory_module_t1
  - rackmount:memory_module_t2
  - rackmount:memory_module_t3
  - rackmount:coprocessor_t1
  - rackmount:coprocessor_t2
  - rackmount:coprocessor_t3
---

# Autocrafting

<BlockImage id="rackmount:pattern_rack" scale="3" /> <BlockImage id="rackmount:compute_rack" scale="3" />

1. **Encode** a pattern in a <ItemLink id="rackmount:pattern_terminal" /> onto a
   <ItemLink id="rackmount:blank_pattern" />: a **crafting** pattern (a 3×3 grid, run by an Assembler
   server) or a **processing** pattern (inputs and the Machine Server type that processes them). With
   JEI or EMI you can transfer a recipe straight into the encoder.
2. Put the <ItemLink id="rackmount:encoded_pattern" /> in a <ItemLink id="rackmount:pattern_rack" />
   (9 patterns each).
3. Add a <ItemLink id="rackmount:compute_rack" /> with **Memory Modules** (how many items a job may
   hold: 1k, 4k, 16k) and **Co-processors** (how many jobs at once: 1, 2, 4).
4. Request an item in a Terminal: you see the plan (what it uses, crafts and misses) before it starts.

Jobs borrow **idle** Machine Racks of the right machine; a rack busy with its own slots is never
borrowed, and a borrowed rack never puts the job's items in its slots. Jobs survive restarts;
cancelling returns everything to storage.

<RecipesFor id="rackmount:pattern_terminal" />
