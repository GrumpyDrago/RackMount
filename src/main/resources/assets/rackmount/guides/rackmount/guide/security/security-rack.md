---
navigation:
  title: Security Rack
  parent: security/index.md
  icon: rackmount:security_rack
item_ids:
  - rackmount:security_rack
  - rackmount:access_card
  - rackmount:team_access_card
---

# Security Rack and Access Cards

<BlockImage id="rackmount:security_rack" scale="4" />

Without a Security Rack a network is open to everyone. With one, the player who placed it is the
**owner** (full access); everyone else needs a bound <ItemLink id="rackmount:access_card" /> in it.

* Right-click a blank card to bind it to yourself and give it to the owner. The owner sets its
  permissions: **View, Insert, Extract, Craft, Configure, Build**.
* Blocks placed by players without **Build** stay disconnected from the network.
* A card only works for the player it is bound to.
* Only one Security Rack rules a network (the oldest); others stay disconnected.

## Team Access Cards

With **FTB Teams** or **Open Parties and Claims**, a <ItemLink id="rackmount:team_access_card" />
works for a whole party. Right-click a blank one while in a party to bind it to that party (FTB
Teams first if you use both), then give it to the owner, who sets its permissions as for an
Access Card.

* Every current member of the party gets the card's permissions, added to their own cards.
* Leaving the party takes them away at once; joining gives them. Blocks a former member placed
  without **Build** disconnect within a few seconds.
* Any member can sneak-right-click the card to make it blank again.

<RecipesFor id="rackmount:security_rack" />
