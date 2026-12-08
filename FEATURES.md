# Quest Board features

Version 0.1.7 supports Minecraft 1.21.1 and NeoForge 21.1.268 or later in the 21.1 series. Install the mod on the server and each player's client.

## Boards and the quest log

- A custom 3×2 board uses the supplied Blockbench model and texture. It faces the player on placement, and players can click any of its six parts.
- The board has its own **Quest Board** creative tab and icon. It is also in **Functional Blocks**. Operators can place and break it. Its item ID is `ffb:quest_board`.
- A dedicated screen has clickable **Available Quests**, **Quest Log**, and **Rewards** tabs, plus **Overview**, **Objectives**, and **Quest Rewards** pages for each quest. Players can read quest details, check deadlines, and choose a personal or party quest when both acceptance modes are enabled.
- The quest log shows active objectives, progress, party contributions, and quests ready to turn in. Players can open it from anywhere and abandon a quest from the log.
- Players submit supplies and turn in completed quests at a board. Rewards go to a persistent inbox that players can claim at the board or through a command. Offline members can claim when they return. Items that don't fit stay pending.

## Reward balance in 0.1.6

- XP rewards are reduced by 25% (3× base by default). Denar rewards are reduced by 25% and then another 20% (40% total before rounding, 2.4× base by default). Item quantities remain 4× base.
- Denar pays the full listed amount to every eligible party member and is never multiplied, split, or weighted by contribution. Contribution eligibility still applies; other reward distribution rules are unchanged.
- Existing earned rewards and stored quest reward amounts are preserved. New postings use the updated balance.

## Boss quest unlocks in 0.1.5

- Major boss hunts only appear after the corresponding player advancement is completed.
- Encounter a Warden, Leviathan, Wither, Ender Dragon or Elder Guardian to unlock its hunt; summoning the Wither also qualifies.
- Each party participant must independently unlock the advancement, including offline members and late joiners.
- Optional custom advancement prerequisites can be configured on any quest.

## New contracts in 0.1.4

- 46 new quest definitions: 41 in the built-in rotation pool and five administrator-configured adventures.
- Randomized objective quantities and targets, including optional Ecosystems Leviathan hunts.
- Boss objectives count once for the whole party. Countable objectives retain the existing 3× base and party-size scaling.
- Specialized objectives for mining, mature crops, fishing, brewing, apiaries, curing, trial spawners, vaults, enchanted equipment, structure-restricted kills, and splash potion healing.
- Physical courier and smuggling parcels. Dedicated servers use configured destination boards; single-player and LAN worlds recognize a different naturally generated village automatically. Smuggling fails on participant death before delivery.
- Administrator-configured named bounties, ruin explorations, dungeon expeditions and caravan escorts use the separate location example config.
- New catalog rewards are quadrupled (items, XP and Denar). Administration wallet rewards are automatically added to emerald-based contracts when available; standalone play remains supported. Escrowed settlement contracts are unchanged.

## Supported objectives

A quest can use one or multiple objectives. Admins can require earlier quests, unlock objectives in sequence, and write landmark clues. Vanilla and modded registry IDs are supported. Areas specify a dimension, coordinates, and a spherical radius.

| Objective | What counts |
| --- | --- |
| Hunting | Kill a specified creature type, optionally within an area. |
| Monster extermination | Kill a specified creature type inside a designated area. |
| Gathering | Submit the requested items at a quest board. |
| Delivery | Submit items at a different board inside the destination area. |
| Exploration | Enter a defined location, optionally described by a written clue. |
| Bounty | Kill a creature matching a custom name or a specific entity UUID. |
| Escort | Guide a specific NPC into the destination area. The NPC must be a loaded pathfinding mob in that dimension. |
| Dungeon | Kill the objective creature inside the designated dungeon area. |
| Settlement defense | Kill specified hostile creatures inside the defense area. Vanilla raiders count during an active raid. |
| Settlement population | Increase the population of a specified creature above the baseline recorded on the first eligible visit with the area loaded. |

## Postings, rotation, and eligibility

- Boards can offer handwritten, pinned quests and draw rotating jobs from configurable templates. Each board has a profile and its own rotation schedule. Profiles set pinned quests, eligible templates, the number selected, and the refresh interval. A board never offers two quests with overlapping requirements. If there are too few distinct templates, it posts fewer jobs.
- Quest chains, sequential objectives, clues, escorts, and UUID-specific tasks are admin-authored.
- Active rotating quests fail on refresh, including jobs completed but awaiting turn-in. Online participants see **“Quest failed and removed from quest log.”** in chat. Offline participants see the message on their next login. Pinned quests and rewards earned through completed turn-ins survive the refresh.
- An individual deadline can start when a player accepts a quest. Destroying a board fails its outstanding quests.
- Postings can require prerequisite completion, quest reputation, settlement rank, or turn-in at the original board. They can also cap concurrent acceptances. Qualifying quest completion grants one reputation point, up to 100.

| Availability | Behavior |
| --- | --- |
| Permanent | Stays available to eligible players. |
| One-time | Each player can complete it once. |
| Recurring | Becomes repeatable for a player after the configured cooldown. |
| Limited | Closes after the posting reaches its total completion limit. |

The sample board pins **A Job for the Smith** and draws up to two jobs every 24 hours. The pool includes skeleton hunting, coal and bread requests, and a Night Watch job for higher-ranked settlements.

## Personal and party quests

- Personal quests work on their own and are independent of party membership.
- Party quests use FTB Teams first and fall back to the player's Fantasy Feudalism Administration 0.13.0+ party. The board uses existing party IDs, members, and leaders. Accepted quests stay with their original party and provider.
- Participants share progress. Any participating member can contribute, view progress, and turn in the completed quest. A member leaving the party loses access to its shared quests and retains personal quests. Changing leaders preserves progress. Disbanding fails the shared quest. An unavailable provider pauses access until the board can verify membership.
- Late joining defaults to off. When enabled, a new member chooses to join before objectives are complete and must contribute one objective unit or the configured minimum, whichever is higher, to earn rewards or completion credit.
- Admins can configure party size limits, minimum contribution, a radius requiring a nearby teammate, and optional reward scaling. Countable objectives require three times their base amount for solo players, multiplied by the initial party size for group quests. Unique one-time objectives remain single completions. Existing accepted quests retain their saved targets.

## Rewards

Quests can award items, XP, Administration Denar, and administrator-defined server commands. Each eligible party member receives the same full listed Denar amount, independent of the distribution mode or party-size scaling. Command rewards can reference the recipient's name or UUID.

| Party payout mode | Items, XP and command payout |
| --- | --- |
| Individual | Every eligible participant receives the full reward. |
| Shared | Eligible participants split one payout. |
| Contribution | Positive contributors split the payout in proportion to recorded objective units. |
| Leader | The current leader receives the payout if eligible. |

Quest progress, completion history, pending rewards, and offline failure messages survive restarts. Item transfers and Denar payouts use saved receipts to avoid duplicate delivery on retry. Arbitrary command rewards are checkpointed before execution to prevent replay.

## Funded settlement contracts

With Mercenaries installed and settlement integration enabled, the board reads existing settlement ownership and rank. Rank can unlock different jobs and rewards. A settlement owner can hold an item and fund a supply request from matching stacks in their inventory.

- The posting shows the escrowed reward. A solo player or one party can accept it. Party participants split the one funded payout.
- Workers can claim their reward after turn-in, and owners can claim submitted supplies.
- Owners can withdraw unassigned contracts. When a contract expires or its board is destroyed, the owner can reclaim the escrow and contributors can reclaim deposited supplies.
- Known issue. Manually abandoning a funded contract as its last participant does not return supplies already deposited.

## Commands and files

| Command | Use |
| --- | --- |
| `/give @s ffb:quest_board` | Get a board as an operator. |
| `/questboard log` | Open your active quest log. |
| `/questboard claim` | Collect pending rewards and refunds. |
| `/questboard bind <profile>` | Assign a profile to the board you're looking at. Operator only. |
| `/questboard reload` | Validate and reload quest configuration. Operator only. |
| `/questboard reputation <player> <value>` | Set quest reputation from 0 to 100. Operator only. |
| `/questboard post <item> <amount> <reward_count> <seconds> <title>` | Post a funded supply contract as the settlement owner. |

The first launch creates `config/ffb/quest-board.json` with sample quests. World data is stored in `<world>/ffb/quests.json`. See the [setup and configuration guide](README.md).
