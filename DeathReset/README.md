# DeathReset — Spigot 26.2

A Spigot plugin for Minecraft Java 26.2 that keeps `world` as a lobby and uses `world1` as a repeating hardcore run:

- When **any player dies in `world1`**, the reset starts automatically.
- All players are moved to `world`, their inventories are cleared, and `world1` is reset.
- A **fresh random seed** is generated for `world1`, `nether_world1`, and `end_world1`.
- The active worlds are always created as **Hardcore** and use Hard difficulty.
- Online players' inventories, armor, XP, health, hunger, fire, and game mode are reset.
- Persistent `playerdata/*.dat` files are removed so offline players do not retain their old inventory/state.
- Players can use `/join` after generation completes.
- `/lobby` is available to all players.
- `/resetseed` performs the same reset as a death.

## Commands

`/deathreset status` — show current state and seed

`/deathreset reset` — manually reset the active world

`/resetseed` — reset the active world with a new seed

`/join` — join `world1`, creating it and its dimensions if needed

`/lobby` — return to the lobby

`/deathreset enable` — enable automatic death resets

`/deathreset disable` — disable automatic death resets

`/deathreset reload` — reload config.yml

Permission: `deathreset.admin` (default: OP)

## Installation

1. Build with Java 25 and Maven:
   `mvn package`
2. Put `target/death-reset-1.2.2.jar` into the server's `plugins` folder.
3. Start a **Spigot 26.2** server.
4. Keep `lobby-world: world` and `active-world: world1` in `plugins/DeathReset/config.yml`.

Minecraft 26.1+ requires Java 25, and Spigot publishes a 26.2 API. The plugin targets Spigot API `26.2-R0.1-SNAPSHOT`.

## Important warning

This plugin is intentionally destructive. A reset permanently deletes `world1`, `nether_world1`, and `end_world1`. **Back up your server before testing it.**
