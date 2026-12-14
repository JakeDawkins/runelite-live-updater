# Live Updater

A RuneLite plugin that sends your own progress (XP, levels, kill counts, and optionally loot, collection log slots, pets, quests, deaths, combat achievements, diaries, Slayer tasks and clues) to a server you choose. Drops, pets, collection log slots and kill counts arrive within seconds, and XP within a minute or so. Use it to feed a live scoreboard for clan competitions, a group tracker, or a personal dashboard.

The plugin only sends. It never opens a port, never accepts commands from the server, and does nothing until you turn it on.

## Setup

1. Install **Live Updater** from the Plugin Hub.
2. Open its settings and enter your receiver's **Endpoint base URL** (for example `https://example.com/osrs`) and **API token**.
3. Turn on **Send data**. RuneLite asks you to confirm, because your data goes to a server the RuneLite developers do not control.
4. Open the Live Updater side panel and press **Test connection**.

The endpoint must start with `https://`. Plain `http://` is allowed only for `localhost`, `127.0.0.1` and `[::1]`, for local testing.

<img src="docs/images/settings.png" alt="Live Updater settings at their defaults: Send data off with an empty endpoint URL and API token, and in Data sources only XP gains, Level ups and Kill counts turned on, a minimum loot value of 0 and Send loot instantly from 10,000 gp" width="320">

## What is sent

Everything goes to the one URL you configure, in the format described in the [receiver API guide](docs/RECEIVER_API.md).

| Data | When | Setting |
|---|---|---|
| All skill XP and levels | With your first XP batch after login, then at most every 30 minutes | Stat snapshots |
| XP gains | Held, then sent with the next request. Reaching 1,000 XP across all skills, or 1 minute after your first unsent gain, triggers a request if nothing else does | XP gains |
| Level ups | When a real level rises | Level ups |
| Loot | NPC drops, PvP loot, raids, clues, chests, pickpocketing | Loot, Minimum loot value, Send loot instantly from |
| Kill counts | When the game reports one, with kill time if shown | Kill counts |
| Collection log slots | When the game reports a new item | Collection log |
| Pets | When a pet drop message appears | Pets |
| Quests | When a quest completion message appears | Quests |
| Deaths | When you die, with the NPC that killed you, or just "a player" for PvP | Deaths |
| Combat achievements | When you complete a combat task: tier, task name and points | Combat achievements |
| Achievement diaries | When you complete a diary tier: area and difficulty | Achievement diaries |
| Slayer tasks | When you complete a task: monster, kills, tasks completed and points received | Slayer tasks |
| Clue completions | When you complete a clue: tier and your completed count for that tier | Clue completions |

Only XP gains, level ups and kill counts are on by default. Turn on any other row in the plugin settings.

Events are sent in two ways:

- **Within seconds**: pets, collection log slots, kill counts and loot worth at least the **Send loot instantly from** value (10,000 gp by default). The plugin waits 2 seconds so everything from one kill shares a request, and sends anything else queued, including XP still being batched, along with it. Every request does this, so whatever is ready always goes out together. These requests are at least 5 seconds apart.
- **Regular send**: everything else (XP, level ups, stat snapshots, quests, deaths, combat achievements, diaries, Slayer tasks, clues and cheaper loot) waits in a queue and goes out at most once every 30 seconds.

The side panel lists what is waiting.

Every request also carries an account ID, your display name, your account type and the plugin and RuneLite versions. The account ID is a one-way hash of RuneLite's account hash, so the receiver can recognise your account after a name change without ever seeing the hash itself. The receiver sees your IP address.

Raid, clue, chest and pickpocket loot needs RuneLite's built-in **Loot Tracker** plugin enabled. Collection log events need the in-game "collection log notification" chat setting on. Pet names need the in-game "untradeable loot notifications" setting on.

## What is never sent

- Other players' chat or names, including a player who kills you.
- Your world, location or coordinates.
- When you log in, log out or hop worlds.
- RuneLite's raw account hash.
- Bank, inventory or equipment contents.
- Login details or credentials.
- Anything at all while **Send data** is off or no valid endpoint is set.

## How to turn it off

Turn off **Send data** in the plugin settings, or disable the plugin. Either one stops all requests immediately and discards anything still queued. Nothing is stored on disk apart from your RuneLite settings.

## Status panel

<img src="docs/images/panel.png" alt="Live Updater side panel showing the status, the last success time, the next send, events sent, duplicates, rejected and dropped counts, the Sync now and Test connection buttons, and a Waiting to send list with Crafting +77 XP (batching)" width="320">

The side panel shows:

- **Status**: Off, Not configured, Ready (nothing being sent right now), Sending (a request is in flight), Retrying (next in N s), Paused: token rejected, Paused: update plugin, or Paused: rate limited.
- **Last success** time, **Next send** (a countdown, "at 1,000 XP or 1 min" while only XP is batching, or "nothing queued"), events sent, duplicates, rejected and dropped.
- **Sync now**, which queues any XP still being batched and sends everything within 5 seconds of the last request. Use it when a competition is about to close.
- **Test connection**, which calls the receiver's ping endpoint.
- **Waiting to send**: XP still being batched (marked "batching") and up to 25 queued events, oldest first.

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
./gradlew test   # unit tests: chat patterns, XP batching, send timing, request batching and response handling
./gradlew run    # starts RuneLite in developer mode with the plugin loaded
```

To log in to the development client with a Jagex account, follow [Using Jagex Accounts](https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts).

### In-game checks before a release

1. A fresh install makes no network calls until Send data is on and an endpoint is set.
2. Turning on Send data shows the third-party warning.
3. Logging in sends nothing, and the login stat burst never produces `XP` events.
4. Skilling shows XP under "Waiting to send" as batching until a request goes out: at 1,000 XP or after 1 minute (never sooner than 30 seconds after the previous request), or with any other request. The first batch is preceded by a `STATS_SNAPSHOT`. After 10 minutes the final `xp` per skill matches the skill tab.
5. Regular requests are at least 30 seconds apart. A pet, collection log slot, kill count or loot over the instant value is sent about 2 seconds later, together with everything queued, and pressing Sync now repeatedly never sends more than one request every 5 seconds.
6. A level up produces one `LEVEL` event.
7. An NPC kill with a drop produces exactly one `LOOT` event.
8. A boss kill produces `KILL_COUNT` with the right count; a timed boss includes `timeMs`.
9. A raid or clue reward produces `LOOT` with `source.kind` `EVENT`.
10. Logging out queues any batching XP; hopping worlds sends nothing.
11. With the receiver down for 5 minutes there is no client lag, and events arrive after it recovers with no duplicates stored.
12. A `401` pauses sending and shows "token rejected"; fixing the token resumes.

## License

BSD 2-Clause. See [LICENSE](LICENSE).
