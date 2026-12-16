# VystormVeins

Configurable connected ore deposits, prospecting, safe vein mining and a personal mining journal. Generation and the journal work standalone; optional Vystorm Core integration adds localization, central commands, ore-map menus and regrowth services.

## Mining claims (1.17.0)

Right-click an ore with the prospecting rod (without sneaking) to claim the connected vein for 20 minutes – nobody else can mine it meanwhile, except your party and admins. `/veinclaim` shows your claim, `/veinclaim release` frees it.

## Personal mining journal (1.14.0)

Run `/veinjournal` to see your discoveries for ten ore families, unlocked tiers and collection goals. Per-family milestones are 1, 16, 64 and 256 discoveries; broader collection goals require 3, 6 and all 10 families. These are cosmetic achievements, with no items, money or XP rewards. Normal/deepslate variants share a family; Nether gold belongs to gold.

Only the first confirmed successful survival harvest at a position is credited to its miner. Protected/cancelled breaks, creative mining, player-placed ore, piston-moved ore and repeated regrowth at the same position do not add discoveries. Extra blocks mined by the existing vein miner use the same normal break path. A later cancellation or an unchanged block is checked on the next tick. The journal never loads chunks, searches undiscovered ore or reveals new locations.

`vystormveins.journal` defaults to true and controls tracking/reading. Progress is private player persistent data; placement/discovery markers are chunk persistent data. Both survive normal saves, reconnects and restarts without Core. They share the server's normal save/checkpoint durability rather than a separate fsynced transaction. New journal marks use one bitmap per chunk section. Chunks already marked full by an older version keep their credit restriction, and miners see an explanation. Existing player-placed ores from before installation and direct world edits that emit no placement event cannot be identified retroactively.

## Existing features

- Configurable deposit shape, materials, biome/world restrictions and deterministic generation in new chunks.
- Three supplied presets: rare-large, frequent-small and mixed; independent replacement of vanilla ore.
- Administrator chunk preview/apply with confirmation and cancellation through `/vveins`.
- Prospecting rod with localized direction/distance, sounds and optional trails.
- `/veinmine` persistent personal toggle; optional sneaking vein mining honors tools, protections, regrowth seeds and configured lava/water/gravity/unloaded-chunk safety limits.
- Block cap per player or group (1.27.0): the permission `vystormveins.veinmine.max.N` (1 to 128, the highest counts) replaces `vein-mining.max-blocks` for that player.
- `/veinmap` ore-map menu through optional Core (since 1.24.0 with a "My mining" tab: vein mining switch, journal, release the claim), plus bounded persistent regrowth tracking.

## Installation and compatibility

Copy `VystormVeins-<version>.jar` into `plugins/` and restart. Configure enabled worlds/deposits in `config.yml`; the default generation world is `world`. Existing chunks are not silently regenerated. Generation has no runtime dependency on OreVeins.

Core is optional. If installed, use **0.84.0+** for the Core features and the placeholders (with an older Core they stay off and one log line says so); rich text explicitly crosses Core's separate Bukkit library class loader through the existing bridge. Standalone messages remain English. With Core, English, German, French, Italian, Brazilian Portuguese, Russian and Simplified Chinese are available.

Tested on Paper and Purpur 26.2, Paper 1.20.6 and Spigot 26.2 (Java 21 bytecode, API version 1.20.6); the build also compiles the plugin against the Paper 1.20.6 API and runs its adapter tests there (`compat1206`, `test1206`). Use the Java version required by your server. Folia works with or without Core (with Core: 0.88.0 or newer); ore regrowth stays off on Folia.

## Area flags

With Vystorm Core 0.74.0 or newer and Vystorm Protect, open **Plugins** in Protect’s area menu. Each flag can turn off a feature that is enabled in the server config.

| Flag | What denying it does |
| --- | --- |
| `vein-mining` | Disables vein mining at the first block and skips denied extra blocks across an area boundary. |
| `deep-veins` | Lets players mine deep cores normally, without a group requirement or shared XP. |
| `vein-regrowth` | Stops mined ore from growing back at denied blocks. |
| `mining-claims` | Excludes protected ore from new claims, including veins crossing the boundary. |
| `prospecting` | Excludes restricted ore from rod results. The map withholds counts for a chunk whose survey band intersects a restricted area. |

## Switches

Every feature has an on/off switch in `config.yml`. Without Core, set them there and run `/vveins reload`; with Core they are also listed in `/vadmin features`. A missing key keeps the value the plugin used before, so an old config behaves as before; the new keys are added to an existing `config.yml` with their comments (only those keys: a missing `vein-mining` or `ore-map` section of a config from before 1.5.0 still means off). Tutorial visibility and instructions refresh on reload. A switched-off feature answers "This feature is switched off on this server." and its placeholders are empty.

- Generation: `generation.enabled` (off: new chunks keep vanilla ore, nothing is removed, `/vveins preview` and `apply` are off; existing veins stay), the eleven `replace_natural.<ore>` keys and `chunk-preview.enabled`, which all need it.
- Mining: `prospecting.enabled`, `vein-mining.enabled`, `mining-safety.enabled`, `claims.enabled`, `deep-veins.enabled`, `mining-journal.enabled`.
- With Core: `ore-map.enabled`, `regrowth.enabled` (deposit default), `regrowth.master` (all deposits), `rankings.enabled` (the ranking below, Core 0.67.0), `tutorial.enabled`.

Use `/veinpreset mixed` (or `rare-large`, `frequent-small`) to preview deposit and replacement changes, then append `apply`. The optional `deep-rebalance` preset previews the historical change from size 48 and chance 0.02 to size 24 and chance 0.01. Existing configurations retain their values until an admin applies it.

## Placeholders (with Core 0.65.0)

Namespace `veins`, listed by `/vadmin placeholders veins`: `%vystorm_veins_journal_total%`, `journal_discovered`, `journal_families`, `journal_collection_tier`, `journal_<family>` and `journal_<family>_tier` (coal, iron, copper, gold, redstone, lapis, diamond, emerald, nether_quartz, ancient_debris), `claim_family`, `claim_blocks_left`, `veins_tracked`, `veins_renewable`. Short form in Vystorm texts: `{veins:journal_diamond}`.

## Rankings (1.23.0, with Core 0.67.0)

With Vystorm Core 0.67.0 or newer the plugin offers one ranking in its namespace `veins` (only names and numbers, never positions):

| Source id | Counts |
| --- | --- |
| `veins:mined` | Ore blocks a player mined, as the mining journal counts them (needs `mining-journal.enabled`) |

The journal lives on the player, so the plugin keeps a copy per player in `rankings.json` (UUID, last known name, total), written at most once a minute and when the server stops. A player's earlier journal comes in at their next join, so offline players appear once they have joined after the update. Without Core, or with an older Core, nothing is offered and `rankings.json` is never written.

Vystorm Boards 1.21.0 or newer shows it on a board; put a text element above as heading:

```yaml
elements:
  - {type: text, text: "<aqua>Top miners", x: 16, y: 12, size: 22}
  - {type: top, source: "veins:mined", x: 16, y: 48, width: 480, rows: 10, highlight: true}
```

Placeholders, with `<n>` = 1 to 100: `%vystorm_veins_top_mined_<n>_name%`, `%vystorm_veins_top_mined_<n>_value%` (formatted in the viewer's language; `_raw` for the plain number, `_uuid` for the UUID), `%vystorm_veins_rank_mined%` and `%vystorm_veins_value_mined%` for the viewer (`-` if none). Short form in Vystorm texts: `{veins:top_mined:1:name}`, `{veins:rank_mined}`. `/vadmin placeholders rankings` lists it. Switch: `rankings.enabled`.

## Build and reference

Use JDK 25 and Gradle 9.4.1: `./gradlew -PvystormCoreJar=/path/to/Core.jar build`. Core is a compile dependency even for standalone builds. `build` includes `compat1206` and `test1206` checks.

## License

Copyright (c) 2026 Esoren / Vystorm

Versions after 1.20.0 are licensed under the GNU General Public License v3.0 (GPL-3.0), see [LICENSE](LICENSE).
Version 1.20.0 and earlier were released under the MIT License ([LICENSE-MIT-until-1.20.0.txt](LICENSE-MIT-until-1.20.0.txt)) and stay available under those terms.

## Support

Questions, bug reports and update news: [Vystorm Discord](https://discord.gg/U9DK6Huv7z)
