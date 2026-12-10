# Live Updater

A RuneLite plugin that sends your own XP, levels, loot, kill counts, collection log slots, pets, quests and deaths to a server you choose, within seconds of them happening. Use it to feed a personal dashboard, a group tracker, or anything else you build.

The plugin only sends. It never opens a port, never accepts commands from the server, and does nothing until you turn it on.

## Setup

1. Install **Live Updater** from the Plugin Hub.
2. Open its settings and enter your receiver's **Endpoint base URL** (for example `https://example.com/osrs`) and **API token**.
3. Turn on **Send data**. RuneLite asks you to confirm, because your data goes to a server the RuneLite developers do not control.
4. Open the Live Updater side panel and press **Test connection**.

The endpoint must start with `https://`. Plain `http://` is allowed only for `localhost`, `127.0.0.1` and `[::1]`, for local testing.

<img src="docs/images/settings.png" alt="Live Updater settings, showing the Connection section with Send data, Endpoint base URL and API token, and the Data sources section with a switch for each kind of data" width="320">

## What is sent

Everything goes to the one URL you configure, in the format described in the [receiver API guide](docs/RECEIVER_API.md).

| Data | When | Setting |
|---|---|---|
| Session start and end | Login, logout, world hop, disconnect | always, while sending is on |
| All skill XP and levels | On login and every 30 minutes | Stat snapshots |
| XP gains | Coalesced per skill about every 5 seconds | XP drops |
| Level ups | When a real level rises | Level ups |
| Loot | NPC drops, PvP loot, raids, clues, chests, pickpocketing | Loot, Minimum loot value |
| Kill counts | When the game reports one, with kill time if shown | Kill counts |
| Collection log slots | When the game reports a new item | Collection log |
| Pets | When a pet drop message appears | Pets |
| Quests | When a quest completion message appears | Quests |
| Deaths | When you die, with what killed you | Deaths |

Every request also carries your account hash (a stable ID RuneLite derives from your account), your display name, your account type, your world number and the plugin and RuneLite versions. The receiver sees your IP address.

Raid, clue, chest and pickpocket loot needs RuneLite's built-in **Loot Tracker** plugin enabled. Collection log events need the in-game "collection log notification" chat setting on. Pet names need the in-game "untradeable loot notifications" setting on.

## What is never sent

- Other players' chat or names. The one exception: if another player kills you, their name is sent with your death.
- Your location or coordinates.
- Bank, inventory or equipment contents.
- Login details or credentials.
- Anything at all while **Send data** is off or no valid endpoint is set.

## How to turn it off

Turn off **Send data** in the plugin settings, or disable the plugin. Either one stops all requests immediately and discards anything still queued. Nothing is stored on disk apart from your RuneLite settings.

## Status panel

<img src="docs/images/panel.png" alt="Live Updater side panel showing Status: Sending, the last success time, events sent, duplicates, rejected, dropped and queue depth counts, and a Test connection button" width="320">

The side panel shows:

- **Status**: Off, Not configured, Sending, Retrying (next in N s), Paused: token rejected, Paused: update plugin, or Paused: rate limited.
- **Last success** time, events sent, duplicates, rejected, dropped and queue depth.
- **Test connection**, which calls the receiver's ping endpoint.

If the token is rejected, the plugin stops sending but keeps queueing (up to 5,000 events). Fix the token or URL, or press Test connection, and it resumes where it left off.

## Building a receiver

Read [docs/RECEIVER_API.md](docs/RECEIVER_API.md). It lists the endpoints, headers, every event type with an example, the response codes and how the plugin reacts to each, and what the plugin and your receiver each guarantee.

## Run a local test receiver

[`tools/test_receiver.py`](tools/test_receiver.py) is a throwaway receiver that implements the contract, logs every batch and can return any status code on demand. It has no dependencies beyond Python 3.9+.

```bash
uv run tools/test_receiver.py --port 8080 --token dev-token
```

Point the plugin at `http://127.0.0.1:8080` with token `dev-token`. To exercise retries and pauses, force the next responses:

```bash
curl -X POST 'http://127.0.0.1:8080/_control/next?code=503&times=3'   # retry with backoff
curl -X POST 'http://127.0.0.1:8080/_control/next?code=413'           # split the batch
curl -X POST 'http://127.0.0.1:8080/_control/next?code=429&retry_after=20'
curl -X POST 'http://127.0.0.1:8080/_control/next?code=401'           # pause: token rejected
curl -X POST 'http://127.0.0.1:8080/_control/reset'
```

## Development

Requires Java 11.

```bash
./gradlew test   # unit tests: chat patterns, XP coalescing, batching and response handling
./gradlew run    # starts RuneLite in developer mode with the plugin loaded
```

To log in to the development client with a Jagex account, follow [Using Jagex Accounts](https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts).

### In-game checks before a release

1. A fresh install makes no network calls until Send data is on and an endpoint is set.
2. Turning on Send data shows the third-party warning.
3. Logging in produces `SESSION_START` then `STATS_SNAPSHOT`, and no `XP` events for the login stat burst.
4. 10 minutes of skilling produces `XP` events whose final `xp` per skill matches the skill tab.
5. A level up produces one `LEVEL` event.
6. An NPC kill with a drop produces exactly one `LOOT` event.
7. A boss kill produces `KILL_COUNT` with the right count; a timed boss includes `timeMs`.
8. A raid or clue reward produces `LOOT` with `source.kind` `EVENT`.
9. Logging out produces `SESSION_END` with reason `LOGOUT`; hopping produces `HOP` then a new `SESSION_START`.
10. With the receiver down for 5 minutes there is no client lag, and events arrive after it recovers with no duplicates stored.
11. A `401` pauses sending and shows "token rejected"; fixing the token resumes.

## License

BSD 2-Clause. See [LICENSE](LICENSE).
