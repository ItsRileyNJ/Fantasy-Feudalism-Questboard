# Fantasy Feudalism: Quest Board

A standalone NeoForge mod for Minecraft **1.21.1** and NeoForge **21.1.262** or a later **21.1.x** build. Install the Quest Board JAR on both the server and clients for the custom block and screen. Administration, FTB Teams, and Mercenaries are optional.

[View the full feature list](FEATURES.md).

## Set up a board

1. As a server operator, take **Quest Board** from the **Quest Board** creative tab or run `/give @s ffb:quest_board`.
2. Place it on solid ground with three blocks of width and two blocks of height clear. Players can click any of its six parts. In a protected region, allow interactions with `ffb:quest_board` under the region’s normal rules.
3. The first launch writes `config/ffb/quest-board.json` with a sample board profile and postings. Edit this file, then use `/questboard reload` to validate and load it.
4. Look at a board and use `/questboard bind <profile>` to assign it a custom profile. Each placed board has its own rotation schedule. Use `templateCount: 0` for a board with only pinned quests.

The Quest Board screen has **Available Quests**, **Quest Log**, and **Rewards** tabs. Open a quest for separate **Overview**, **Objectives**, and **Quest Rewards** pages. Use the page arrows for longer lists, and scroll long descriptions with the mouse wheel or Page Up and Page Down. Players can accept a personal or party quest and follow its progress in the log. At a board, click **Submit Supplies**, **Turn In Quest**, then **Claim Rewards** as applicable. `/questboard log` opens the journal from anywhere. `/questboard claim` collects pending rewards. Items that do not fit stay in the reward inbox. Rewards for offline participants are waiting when they return.

## Parties

The board checks a player's FTB Teams party first, then their Administration 0.13.0+ party. It uses existing party IDs, membership and leadership. When both sources are absent, personal quests remain available. A quest accepted with a party stays with that party and its original provider. A provider outage pauses access until membership can be verified again.

Party acceptance enrolls the current eligible roster. A participating player can contribute, view progress, or turn the quest in. Server-side checks use current membership every time. A departing member loses access and keeps their personal quests. Disbanding fails the shared quest. Leadership can change without resetting the quest.

When `lateJoin` is enabled, a new member must explicitly accept the party quest while objectives still remain. Late arrivals need to contribute at least one objective unit, or the configured minimum if higher, to receive rewards or completion credit. A nearby teammate is required for objectives when the participation radius is set. Numeric objectives require three times their configured base amount per member of the party at acceptance. Personal quests require three times the base amount. The roster size is fixed when accepted, so departures and leadership changes cannot reduce the work. Reward scaling remains optional through `scaleRewards` and defaults to off.

| Distribution | Items, XP and command payout |
| --- | --- |
| `INDIVIDUAL` | Each eligible participant receives the listed reward. |
| `SHARED` | Eligible participants split a single payout. |
| `CONTRIBUTION` | Positive contributors split the payout by recorded objective units. |
| `LEADER` | The current leader receives the payout if eligible. |

A participant can turn in a completed quest even if nobody meets its payout criteria. For shared or proportional rewards, rounding distributes indivisible items, XP points and command executions by largest remainder, with ties settled by UUID order. Denar is different: every participant meeting the minimum and late-join contribution requirements receives the full listed amount, regardless of party size, distribution mode or `scaleRewards`.

## Authoring

### Boss advancement unlocks (0.1.5)

Major boss hunts are hidden individually until the viewer earns the corresponding encounter advancement. This applies to all boss-kill objectives, including multi-stage quests, custom quests, and the actual target selected by a randomized posting.

| Boss | Advancement that unlocks the hunt |
| --- | --- |
| Warden | Face the Darkness (`ffb:bosses/encounter_warden`) |
| Wither | An Ominous Presence (`ffb:bosses/encounter_wither`) or vanilla Withering Heights (`minecraft:nether/summon_wither`) |
| Leviathan | Terror of the Deep (`ffb:bosses/encounter_leviathan`) |
| Ender Dragon | The Dragon Awakens (`ffb:bosses/encounter_dragon`), Is It a Plane? or Free the End |
| Elder Guardian | Guardian of the Depths (`ffb:bosses/encounter_elder_guardian`) |

Encounter advancements are earned by seeing the living boss within 48 blocks in survival/adventure mode or engaging it in combat. Previous recorded kills unlock the relevant advancement as well. The Leviathan advancement is hidden and cannot normally be earned without a Leviathan entity. Players do not have to kill the boss first.

Every enrolled party member (including offline members and late joiners) must have the advancement, otherwise the party cannot accept the quest. Already-accepted runs are not cancelled retroactively. The board's shared rotation is unchanged; locked postings are simply not shown to the individual player. An administrator can add extra prerequisites using the quest-level `requiredAdvancements` array, e.g. `["minecraft:story/mine_diamond"]`. Unavailable or incomplete advancements do not unlock a quest.

### Built-in contracts (0.1.4)

The 46 approved contracts are bundled: 41 definitions join the default rotation pool (including the two courier jobs), and five location/NPC-specific adventures are supplied as administrator configuration examples. Existing configurations are not overwritten. The default board continues using its configured refresh interval and number of postings; change `templateCount` to expose more at once. Set `includeBuiltInQuests: false` to opt out, or reference built-in IDs in custom board pools. A custom definition with the same ID overrides the bundled definition. The complete lists are in `quest-board.builtin.json` and `quest-board.locations.example.json`.

On first launch or upgrade, a separate `config/ffb/quest-board.locations.example.json` is created. Copy selected definitions into your actual quest catalog, replace the illustrative coordinates, names and NPC UUID with real values, add their IDs to a board profile, and use `/questboard reload`. You can use the built-in escort objective with a designated Mercenaries caravan trader. The quest will guide that specified NPC; it does not create a caravan or change Mercenaries' existing caravan system.

**Courier rules:** The Royal Courier and The Smuggler's Route provide a physical, run-bound Sealed Quest Parcel. If the inventory is full, the parcel is placed in the rewards inbox. On dedicated servers, these quests require an explicit destination area containing another existing quest board. In integrated single-player and LAN worlds, the default area-free contracts automatically deliver when a participating carrier enters a naturally generated Overworld village other than the source village. The parcel is consumed upon delivery. Return to the originating board to claim the reward. If any participating member dies before the smuggling delivery, that run fails. A parcel is not usable by players outside the run and an expired parcel cannot complete another run.

**Rewards:** By default, `rewardMultiplier: 4` quadruples configured item counts; XP is reduced by 25% after applying the multiplier (3× base by default); Denar is reduced by 25% and then by another 20% (40% total reduction before rounding, 2.4× base by default) for newly posted administrator/built-in quests. If Fantasy Feudalism Administration's wallet adapter is available, quests with emerald rewards also automatically award 10 Denar per base emerald, then apply the multiplier and both Denar reductions, rounding down at each reduction. Change `denarPerEmerald` to rebalance the exchange or set it to 0 to disable the automatic currency award; an explicit `reward.denar` overrides the calculation. Without Administration, the automatic Denar award is omitted. Explicit currency rewards still require Administration. Player-funded settlement contracts keep their actual escrow, and the multiplier never repeats reward commands. Already accepted quests, currently saved rotating postings and earned rewards keep their original values.


Define handwritten postings under `quests`, repeatable job templates under `templates`, and board profiles under `boards`. Each profile lists `pinned` quest IDs and `templates` IDs. Templates can use `rotationSeconds` and `templateCount` to draw a new mix. A higher `settlementRank` gates an offer to boards inside ranked Mercenaries settlements.

Each board draws distinct requirements, even when templates have different quest IDs, quantities or objective types. Gathering and delivery reserve the same item, kill quests reserve the creature type, and other objectives reserve their respective targets. Funded contracts and pinned quests have priority over rotating offers. Only nonconflicting candidates fill the rotation, so a board may post fewer jobs than its configured limit. Conflicting legacy postings are filtered from the available list after an upgrade.

A rotating posting's unturned quests fail when the board rotates, including finished objectives awaiting turn-in. Players who are offline receive **“Quest failed and removed from quest log.”** when they next log in. Pinned quests continue on their own availability and time-limit rules. Pending rewards from a completed turn-in survive rotations.

| Objective `kind` | Configuration and behavior |
| --- | --- |
| `HUNTING` | Kill the configured creature type. An `area` can restrict the kill location. |
| `EXTERMINATION` | Kill the configured creature type in an `area`. |
| `GATHERING` | Submit the configured item at a quest board. |
| `DELIVERY` | Submit the configured item at a different board inside the destination `area`. |
| `EXPLORATION` | Enter the configured `area`. Use `clue` for player-facing landmark directions. |
| `BOUNTY` | Kill the configured creature with a matching custom `name` or entity `entity` UUID. An `area` is optional. |
| `ESCORT` | Guide the listed NPC UUID into the destination `area` by walking near it. The NPC must be a loaded pathfinding mob in that dimension. |
| `DUNGEON` | Kill the configured creature type while it is inside the dungeon `area`. |
| `DEFEND` | Defeat hostile mobs in the defense `area`. Vanilla raiders must be participating in an active raid. |
| `POPULATION` | Grow the configured living creature population above its baseline in an `area`. The baseline records on the first eligible visit with the area loaded. |
| `MINE` | Break a target block with a suitable tool (Silk Touch does not grant mining credit). |
| `HARVEST` | Break fully mature crop blocks. |
| `FISH` | Catch a target item using a fishing rod. |
| `BREW` | Take the specified potion from a brewing stand; use `potion` to select the potion registry ID. |
| `HONEY` | Harvest a full beehive or bee nest using shears or a bottle; use `minecraft:honeycomb` as the target. |
| `CURE` | Complete a zombie villager cure as the initiating player. |
| `TRIAL` | Complete a trial spawner encounter as a nearby detected participant; one credit per encounter per quest run. |
| `VAULT` | Successfully unlock a trial chamber vault; distinct vaults count once per run. |
| `HEAL` | Restore health to a different player using a splash healing potion. Only offered in multiplayer or LAN. |
| `LOOT_DROP` | Collect wither skeleton skulls from actual mob drops, without consuming them at the board. |
| `PARCEL`, `SMUGGLE` | Carry a run-bound parcel to another board within `area`, or a naturally generated village in integrated worlds. Smuggling fails on participant death before delivery. |

Hunting supports `dimension`, `structure` and `condition` (`enhanced` or `armored`). Item submissions support `enchantment`, `enchantmentLevel` and `potion`. Set `unique: true` on a boss objective for one credit per quest run regardless of party size. Rotating objectives can specify `maxAmount` and `variants` (a list of alternate registry IDs); the board rolls them at refresh and persists the result before accepting quests.

Use registry IDs such as `minecraft:iron_ingot` or the appropriate modded ID for `target`. An area looks like `{"dimension":"minecraft:overworld","x":128,"y":64,"z":-32,"radius":8}`. The radius is spherical. For manual quests, `sequential: true` makes the objectives unlock in order and `prerequisites` lists quests to complete first. Quest chains, clues and UUID-specific tasks are available through administrator-authored quests. Rotating templates can also be sequential.

Each definition has an `id`, `title`, `description`, `objectives`, and optional `reward` and `rules`. Each objective uses `kind`, `amount`, and the fields listed above. The configured `amount` is the base requirement. For countable objectives, every new run uses at least three times that amount, with a further multiplier equal to the party size for party quests. Single-target locations, escorts and unique bounties still complete once. The Objectives page displays the effective counts. Active runs from earlier versions retain their saved targets. The reward supports `items` with `item` and `count`, `experience` in points, `denar` through Administration, and `commands` run with server authority. Reward commands can use `{player}` and `{uuid}`. Only put trusted, administrator-authored commands in the catalog.

| Rule | Meaning |
| --- | --- |
| `personal`, `party` | Enable each acceptance mode. Both default to true. |
| `minParty`, `maxParty` | Party size bounds at acceptance. |
| `scaleRewards` | Optionally scale item, XP and command payouts by the initial roster size; Denar is never scaled by party size. Objective scaling is automatic, including existing configs containing the old `scaleObjectives` setting. |
| `lateJoin`, `minContribution`, `radius` | Late enrollment, payout contribution threshold, and nearby teammate radius. |
| `availability` | `PERMANENT`, `ONE_TIME`, `RECURRING`, or `LIMITED`. |
| `cooldownSeconds`, `timeLimitSeconds` | Time before a player can repeat the quest and deadline after acceptance. Recurring quests require a positive cooldown. |
| `maxAccepted`, `completionLimit` | Maximum concurrent acceptances and total completions for a limited posting. |
| `originalBoard` | Require the original board for turn-in. |
| `reputation`, `settlementRank` | Minimum quest reputation (0–100) and board settlement rank (0–8). Rank-gated offers require the optional settlement integration. |
| `distribution` | Party payout method for items, XP and commands; Denar is always per eligible member. |

Quest completion grants one point of quest reputation, up to 100. Operators can set a player's starting value with `/questboard reputation <player> <value>`.

## Funded settlement contracts

Enable `settlements` in the quest catalog and install Fantasy Feudalism Mercenaries. The board reads the existing settlement owner and rank. The claimed settlement's owner can look at a board, hold the reward item, and post a request:

```text
/questboard post minecraft:bread 32 12 86400 Bread for the Night Watch
```

This sets a base request of 32 bread, or 96 bread per participating player at acceptance, funds the job with 12 matching items from the owner's inventory, and expires in one day. New funded contracts cannot duplicate an existing board requirement. Supplies go to the owner at completion. The escrow is one shared payout for a party. Owners can withdraw unassigned contracts from the posting screen. When a contract expires or its board is destroyed, the owner can claim the unused funds and contributors can reclaim deposited supplies.

## Persistence and development

World data lives at `<world>/ffb/quests.json`. Back it up alongside player data and Administration's world data. Inventory debits and inbox credits use a saved transaction receipt. Denar credits use Administration's wallet receipts. Arbitrary command rewards are checkpointed before execution to prevent replay. If a server stops during a command, check the result before manually reissuing that reward.

Build with Java 21 using `./gradlew build` or `gradlew.bat build`. Run `./gradlew verifyQuestCatalog` to check catalog coverage, reward scaling, party targets and rotation persistence. Run `./gradlew runGameTestServer` for the board and ledger regression suite. For companion testing, pass the local mod JARs using `-PcompanionMods` with your operating system's classpath separator. The distributed JAR contains no companion mods or test classes. The editable Blockbench project is in `art/Quest_Board.bbmodel`.
