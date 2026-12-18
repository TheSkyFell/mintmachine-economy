# Create: Mint & Machine - Economy

A NeoForge 1.21.1 mod, made for the Create: Mint & Machine modpack. Mod ID: `mintmachine_economy`.

- Villagers and wandering traders trade in Create: Numismatics coins.
- Every item gets a Shipping Bin sell price, saved to `config/mintmachine_economy/shipping_prices.json`. The same mods and settings give the same prices in single player and on a server.
  - Metals and gems have set prices (`materials`). Everything else is priced from its cheapest recipe, machines included (Create's mixing, pressing, sequenced assembly and the like, Botania, Thaumaturge, Metallurgy casting), so nothing can be made for less than it sells for.
  - Fluids are priced per mB from the recipes that make them; mana and Thaumaturge aspects count as a small cost.
  - Something that turns in one step into a metal or gem with a set price (crushed ore, molten metal) is worth at least that.
  - Items nothing can make get a guess from their rarity, raised to what they turn into; an item that shares a material tag with a priced one (Almost Unified's hidden duplicates) takes its price instead.
  - Recipes using Mystical Agriculture essence only price what nothing else can (`last_resort_tags`).
- Things that don't stack and are worth less than 1 spur aren't bought, since the bin's smallest payout is a whole spur. Water, powder snow, lava and milk are priced at about the bucket or bottle they're in. Free-to-make items (Create packages, shopping lists, written schematics, half-made sequenced-assembly parts) and experience aren't sold. Items on `not_sold` aren't bought either, but they still count when pricing what's made from them (`exclude_ids` leaves an item, and everything that needs it, unpriced).
- A server sends its prices to each player who joins, so the bin's tooltips and accepted items match what the server pays.
- Change is made for coins at villagers and shops, and a Bank Card in the offhand pays at villagers.
- Golden and big Starcatcher fish sell for more.
- **A market for single player.** A Market Stall sells the materials of each track (Create, Applied Energistics, farming and each magic school) for coins, with change, and a bound Bank Card in the offhand pays what the coins don't cover. Four new villagers (Engineer, Technician, Grocer, Arcanist), whose job sites are the Engineer's Bench, Technician's Desk, Grocer's Crate and Arcanist's Table, sell the same goods.
  - Prices are the Shipping Bin value (or a recipe's cost, if that's more) times the `markup` (2 by default), so buying something and selling it back never makes money.
  - Only materials are sold: items used to make something else that stack and aren't machines or containers, worth up to `max_price`. AE2 processors and their circuits and presses never are. An item shows up once the player has had one.
  - (1.3.3) The villagers keep to the same rule: while a player trades with one, offers of items that player hasn't had show as out of stock, and come back when the trading stops (one player trades with a villager at a time).
  - It's on in single player and LAN worlds and off on a dedicated server (`market.enabled`). Where it's off, the stall, the job sites and their recipes do nothing.
  - The stock and prices are written to `config/mintmachine_economy/market_stock.txt` each time a world with the market on starts.
- The Shipping Bin's "can this be sold?" check is answered from a set of items. The bin itself tests every trade in turn, which is slow once every item has one.
- Needs Numismatics and Shipping Bin. Create and Starcatcher are optional.

**Settings:** `config/mintmachine_economy/settings.json`

## Reporting a problem

Open an issue at [TheSkyFell/mintmachine-economy/issues](https://github.com/TheSkyFell/mintmachine-economy/issues/new/choose). The form asks for the mod and NeoForge versions and a link to the game log (`logs/latest.log`) or crash report.

## Building

```
./gradlew build
```

The jar lands in `build/libs/`. GitHub Actions builds every push; the latest jar and build log are pushed to the `ci-output` branch and attached to each run as an artifact.

Other mods' classes come from `stubs/`: compile-only stand-ins whose signatures are copied from the exact versions in the modpack. They are never packaged, and CI fails if a stub class ends up in the jar. If a mod this depends on changes its API, update the matching stub.

MIT-licensed (`LICENSE`). Moved here from [TheSkyFell/mint-machine-mods](https://github.com/TheSkyFell/mint-machine-mods), with its history.
