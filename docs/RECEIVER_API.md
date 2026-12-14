# Receiver API guide (ingest contract v2)

This is everything a server needs to accept data from the Live Updater RuneLite plugin. It covers what the plugin sends, what it guarantees, what your receiver must do, and an example request and response for every event type.

Plugin 1.1.0 sends schema version 2. See [Changes from v1](#changes-from-v1) if you built a receiver for 1.0.0.

The plugin is a one-way reporter. It POSTs batches of events to one base URL the user configures. It reads only the HTTP status, the `Retry-After` header, the counts in a `202` body and the `label` in a ping reply. Nothing in a response changes what the plugin does beyond the retry and pause rules below.

## Contents

1. [Endpoints](#endpoints)
2. [Request headers](#request-headers)
3. [Batch envelope](#batch-envelope)
4. [Event envelope](#event-envelope)
5. [Event types with examples](#event-types-with-examples)
6. [Responses](#responses)
7. [What the plugin guarantees](#what-the-plugin-guarantees)
8. [What your receiver must guarantee](#what-your-receiver-must-guarantee)
9. [Full example exchange](#full-example-exchange)
10. [Testing your receiver](#testing-your-receiver)
11. [Changes from v1](#changes-from-v1)

## Endpoints

All paths are relative to the base URL the user enters, so a receiver can live under any prefix. A trailing slash on the base URL is ignored. With base `https://example.com/osrs`:

| Method | URL | Purpose |
|---|---|---|
| `POST` | `https://example.com/osrs/v1/events` | Ingest one batch of events |
| `GET` | `https://example.com/osrs/v1/ping` | Check the token for the plugin's "Test connection" button |

The plugin only accepts `https://` base URLs, or `http://` when the host is `localhost`, `127.0.0.1` or `[::1]`.

Do not redirect. The plugin does not follow redirects, because following a redirect can turn a `POST` into a `GET`. Any `3xx` is treated as a transient failure and retried with backoff.

## Request headers

| Header | Sent on | Value |
|---|---|---|
| `Authorization` | both | `Bearer <token>`. Omitted when the user left the token empty; reply `401` if you require one. |
| `Content-Type` | `POST` | `application/json` (exactly; no charset parameter). The body is UTF-8. |
| `Content-Encoding` | `POST`, when the JSON is over 1 KB | `gzip`. Smaller bodies are sent uncompressed. Accept both. |
| `Idempotency-Key` | `POST` | The batch's `batchId`. |
| `X-Schema-Version` | both | `2` |
| `User-Agent` | both | `RuneLite/<runelite version>-<commit> live-updater/<plugin version>`, for example `RuneLite/1.13.10-1a2b3c4 live-updater/1.1.0`. RuneLite prepends its own product token to every request, so match on the substring `live-updater/`, not the whole header. |

The token is opaque to the plugin. It is stored as a RuneLite secret and is never logged.

## Batch envelope

Every `POST /v1/events` body is one batch from one game account. All timestamps are Unix epoch milliseconds (UTC). Optional fields are omitted when they have no value; the plugin never sends `null`.

```json
{
  "schemaVersion": 2,
  "batchId": "9b2f6c1e-4a7d-4f3b-8e21-0c5d7a9e1f42",
  "sentAt": 1765370012345,
  "client": {
    "plugin": "live-updater",
    "pluginVersion": "1.1.0",
    "runeliteVersion": "1.13.10"
  },
  "account": {
    "accountId": "728b7fb0e862b8ee93a3a5bee519b0a31abc4f852465f1d334908006960f8995",
    "rsn": "Zezima",
    "accountType": "NORMAL"
  },
  "events": []
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `schemaVersion` | integer | yes | `2` |
| `batchId` | string, UUID v4 | yes | Same value as `Idempotency-Key`. Stable across retries of the same batch. A batch split after a `413` gets new `batchId`s. |
| `sentAt` | integer (ms) | yes | Client clock when this attempt was serialised. Changes on each retry. Compare with `occurredAt` to estimate clock skew. |
| `client.plugin` | string | yes | Always `live-updater` |
| `client.pluginVersion` | string | yes | Semver |
| `client.runeliteVersion` | string | yes | Informational |
| `account.accountId` | string | yes | 64 lowercase hex characters: SHA-256 of `live-updater:` followed by RuneLite's account hash as a decimal string. It is the stable account identity and survives name changes. It is one-way, so the raw account hash is never sent, and it does not match IDs other plugins derive from the same hash. |
| `account.rsn` | string | yes | Display name. It is the newest name among the batch's events, so it can change between batches. |
| `account.accountType` | enum | yes | `NORMAL`, `IRONMAN`, `ULTIMATE_IRONMAN`, `HARDCORE_IRONMAN`, `GROUP_IRONMAN`, `HARDCORE_GROUP_IRONMAN`, `UNRANKED_GROUP_IRONMAN` |
| `events` | array | yes | 1 to 500 events of any mix of types, all for `account` |

## Event envelope

```json
{
  "eventId": "3c1d8e2a-7f5b-4c9e-a1d0-6b2e8f4a9c37",
  "type": "XP",
  "occurredAt": 1765370001200,
  "data": {}
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `eventId` | string, UUID v4 | yes | Globally unique. The deduplication key. Never changes on retry or split. |
| `type` | enum | yes | See below. |
| `occurredAt` | integer (ms) | yes | Client clock when the plugin recorded the event. For `XP` this is when the held gains were queued, just before the request that carries them. |
| `data` | object | yes | Type-specific fields |

There is no session, login, logout, world or location information in any event.

### Item object

Used by `LOOT`.

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `id` | integer | yes | Canonical (unnoted) OSRS item ID. Stacks of the same item in one drop are merged. |
| `name` | string | yes | Item name at send time |
| `quantity` | integer | yes | 1 or more |
| `gePrice` | integer | yes | GE price each in coins, from RuneLite's price source at capture time. `0` for untradeables. Coins are 1 each. |
| `haPrice` | integer | yes | High alchemy value each in coins |

Prices are a convenience snapshot. Reprice from your own source if value matters.

### Skill names

Upper-case names: `ATTACK`, `DEFENCE`, `STRENGTH`, `HITPOINTS`, `RANGED`, `PRAYER`, `MAGIC`, `COOKING`, `WOODCUTTING`, `FLETCHING`, `FISHING`, `FIREMAKING`, `CRAFTING`, `SMITHING`, `MINING`, `HERBLORE`, `AGILITY`, `THIEVING`, `SLAYER`, `FARMING`, `RUNECRAFT`, `HUNTER`, `CONSTRUCTION`, `SAILING`. The plugin sends whatever skills the RuneLite client knows about, so accept and store names you do not recognise.

## Event types with examples

Each example shows a complete event. Every one of them would sit inside a batch's `events` array.

| Type | Sent when | User toggle |
|---|---|---|
| `STATS_SNAPSHOT` | Queued just before the first `XP` batch after login, then before the first `XP` batch at least 3,000 ticks (30 min) after the previous snapshot. It is never sent on its own, so it does not reveal login times. | Stat snapshots |
| `XP` | XP gains are held per skill and queued just before the next request goes out, so every request carries all held XP, one event per skill. Reaching 1,000 XP across all skills, or 1 minute after the first held gain, triggers a regular request (still at least 30 s after the previous one). Logging out also queues them. | XP gains |
| `LEVEL` | A skill's real (unboosted) level rose | Level ups |
| `LOOT` | Loot from an NPC, a PvP kill, an activity, a clue, a chest or pickpocketing | Loot, plus a minimum value and an instant-send value |
| `KILL_COUNT` | The game reports a boss or activity count | Kill counts |
| `COLLECTION_LOG` | The game reports a new collection log item | Collection log |
| `PET` | A pet drop message appears | Pets |
| `QUEST` | A quest completion message appears | Quests |
| `DEATH` | The local player dies | Deaths |
| `COMBAT_ACHIEVEMENT` | The game reports a completed combat achievement task | Combat achievements |
| `ACHIEVEMENT_DIARY` | The game reports a completed diary tier | Achievement diaries |
| `SLAYER_TASK` | The game reports a completed Slayer task | Slayer tasks |
| `CLUE` | The game reports a completed clue scroll | Clue completions |

Only `XP`, `LEVEL` and `KILL_COUNT` are on by default; the user turns on the others.

Because of the toggles and the loot minimum, never assume you see every event of a type.

### STATS_SNAPSHOT

Full current state. Use it to backfill or correct totals. `skills` holds every skill (24 today; the example is shortened).

```json
{
  "eventId": "6a2e9f13-8b4c-4d0e-a7f2-1e5b3c9d8a64",
  "type": "STATS_SNAPSHOT",
  "occurredAt": 1765370001200,
  "data": {
    "totalXp": 245000000,
    "totalLevel": 2180,
    "skills": {
      "ATTACK": { "xp": 13034431, "level": 99 },
      "SLAYER": { "xp": 9100000, "level": 95 },
      "SAILING": { "xp": 0, "level": 1 }
    }
  }
}
```

| Field | Type | Notes |
|---|---|---|
| `totalXp` | integer | Can exceed 2^31; store as 64-bit |
| `totalLevel` | integer | |
| `skills.<SKILL>.xp` | integer | |
| `skills.<SKILL>.level` | integer | Real (unboosted) level |

### XP

```json
{
  "eventId": "3c1d8e2a-7f5b-4c9e-a1d0-6b2e8f4a9c37",
  "type": "XP",
  "occurredAt": 1765370060000,
  "data": { "skill": "SLAYER", "gained": 1254, "xp": 9101254, "level": 95 }
}
```

| Field | Type | Notes |
|---|---|---|
| `skill` | string | Skill name |
| `gained` | integer | XP gained in this skill since the previous `XP` event for it. Always > 0. |
| `xp` | integer | Total XP in the skill after the gain. Authoritative. |
| `level` | integer | Real level after the gain |

Treat `xp` as the source of truth and `gained` as a hint. Keep the highest `xp` per skill rather than summing `gained`, so lost or duplicated events cannot skew totals. The XP the client reports on login is a baseline and never produces an `XP` event.

### LEVEL

```json
{
  "eventId": "b81f0c2d-5e6a-4f7b-9c3d-2a1e8f6b4d05",
  "type": "LEVEL",
  "occurredAt": 1765370061200,
  "data": { "skill": "SLAYER", "previousLevel": 95, "level": 96, "xp": 9684577, "totalLevel": 2181 }
}
```

A `LEVEL` event is sent as soon as the level changes, so it can arrive before the `XP` event that carries the same gain.

### LOOT

NPC drop:

```json
{
  "eventId": "d4e5f6a7-b8c9-4d0e-8f1a-2b3c4d5e6f70",
  "type": "LOOT",
  "occurredAt": 1765370120000,
  "data": {
    "source": { "kind": "NPC", "name": "Vorkath", "id": 8061, "combatLevel": 732 },
    "items": [
      { "id": 1751, "name": "Blue dragonhide", "quantity": 2, "gePrice": 1700, "haPrice": 60 },
      { "id": 995, "name": "Coins", "quantity": 5000, "gePrice": 1, "haPrice": 0 }
    ],
    "totalGePrice": 8400
  }
}
```

Activity or clue reward (`EVENT`), pickpocketing (`PICKPOCKET`) and other containers (`UNKNOWN`) have only `kind` and `name` in `source`:

```json
{ "data": {
  "source": { "kind": "EVENT", "name": "Clue Scroll (Hard)" },
  "items": [ { "id": 10368, "name": "Zamorak bracers", "quantity": 1, "gePrice": 152000, "haPrice": 1680 } ],
  "totalGePrice": 152000
} }
```

PvP loot never names the opponent:

```json
{ "data": {
  "source": { "kind": "PLAYER", "name": "PvP" },
  "items": [ { "id": 11802, "name": "Armadyl godsword", "quantity": 1, "gePrice": 9800000, "haPrice": 750000 } ],
  "totalGePrice": 9800000
} }
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `source.kind` | enum | yes | `NPC`, `PLAYER`, `EVENT`, `PICKPOCKET`, `UNKNOWN` |
| `source.name` | string | yes | NPC name, `PvP`, or an event name such as `Chambers of Xeric` or `Clue Scroll (Hard)` |
| `source.id` | integer | `NPC` only | NPC ID |
| `source.combatLevel` | integer | `NPC` only | |
| `items` | Item[] | yes | 1 or more |
| `totalGePrice` | integer | yes | Sum of `gePrice × quantity` |

`EVENT`, `PICKPOCKET` and `UNKNOWN` loot only arrives when RuneLite's built-in Loot Tracker plugin is enabled. Loot below the user's minimum value is never sent.

### KILL_COUNT

```json
{
  "eventId": "e1f2a3b4-c5d6-4e7f-8a9b-0c1d2e3f4a5b",
  "type": "KILL_COUNT",
  "occurredAt": 1765370121200,
  "data": { "name": "Vorkath", "count": 412, "timeMs": 61200, "personalBest": false }
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `name` | string | yes | As the game words it, for example `Vorkath`, `Chambers of Xeric`, `Wintertodt`, `Barrows chest`, `Tombs of Amascut: Expert Mode` |
| `count` | integer | yes | |
| `timeMs` | integer | only when the game reports a time | Kill or completion time |
| `personalBest` | boolean | only with `timeMs` | `true` only when the game says "(new personal best)" |

The event is held for one tick so the duration message can be attached, which may put it after events that happened slightly later.

### COLLECTION_LOG

```json
{
  "eventId": "f0e1d2c3-b4a5-4968-8776-5a4b3c2d1e0f",
  "type": "COLLECTION_LOG",
  "occurredAt": 1765370122400,
  "data": { "itemName": "Jar of decay", "itemId": 22106 }
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `itemName` | string | yes | |
| `itemId` | integer | no | Sent only when a tradeable item with exactly that name is found. Untradeables (most pets, jars and similar) come without it. |

The plugin does not send `completed` or `total`. It only sees the chat message, which needs the in-game "collection log notification" setting turned on.

### PET

```json
{
  "eventId": "a9b8c7d6-e5f4-4a3b-9c2d-1e0f9a8b7c6d",
  "type": "PET",
  "occurredAt": 1765370123600,
  "data": { "name": "Vorki", "duplicate": false, "backpack": false }
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `name` | string | no | Taken from an "Untradeable drop" message within 2 ticks. Missing when that message is off or absent. |
| `duplicate` | boolean | yes | `true` for "would have been followed" (already owned) |
| `backpack` | boolean | yes | `true` when the pet went to the inventory because a follower was out |

### QUEST

```json
{
  "eventId": "c3d4e5f6-a7b8-4c9d-8e0f-1a2b3c4d5e6f",
  "type": "QUEST",
  "occurredAt": 1765370124800,
  "data": { "name": "Dragon Slayer II", "questPoints": 312 }
}
```

`questPoints` is the player's total after completing the quest, read one tick after the message. Some older completion screens do not post a chat message; those quests are not reported.

### DEATH

```json
{
  "eventId": "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d",
  "type": "DEATH",
  "occurredAt": 1765370126000,
  "data": { "killer": { "kind": "NPC", "name": "Vorkath" }, "pvp": false }
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `killer.kind` | enum | with `killer` | `NPC` or `PLAYER` |
| `killer.name` | string | `NPC` only | The NPC the player was interacting with in the last 10 ticks. Never sent for `PLAYER`: other players' names are never sent. |
| `pvp` | boolean | yes | `true` when the killer is a player |

`killer` is missing when the player was not interacting with anything in the last 10 ticks. No location or item data is sent.

PvP death:

```json
{ "data": { "killer": { "kind": "PLAYER" }, "pvp": true } }
```

### COMBAT_ACHIEVEMENT

```json
{
  "eventId": "7b6a5c4d-3e2f-4a1b-9c8d-7e6f5a4b3c2d",
  "type": "COMBAT_ACHIEVEMENT",
  "occurredAt": 1765370127200,
  "data": { "tier": "HARD", "task": "I Can't Reach That", "points": 3 }
}
```

| Field | Type | Notes |
|---|---|---|
| `tier` | enum | `EASY`, `MEDIUM`, `HARD`, `ELITE`, `MASTER`, `GRANDMASTER` |
| `task` | string | Task name as the game words it |
| `points` | integer | Points for the task, from its tier: 1 for easy up to 6 for grandmaster |

The plugin does not read your total points. It only sees the chat message.

### ACHIEVEMENT_DIARY

```json
{
  "eventId": "2c3d4e5f-6a7b-4c8d-9e0f-1a2b3c4d5e6f",
  "type": "ACHIEVEMENT_DIARY",
  "occurredAt": 1765370128400,
  "data": { "area": "Karamja", "difficulty": "HARD" }
}
```

`difficulty` is `EASY`, `MEDIUM`, `HARD` or `ELITE`. Taken from the message box the game shows when a tier is complete.

### SLAYER_TASK

```json
{
  "eventId": "8d9e0f1a-2b3c-4d5e-8f6a-7b8c9d0e1f2a",
  "type": "SLAYER_TASK",
  "occurredAt": 1765370129600,
  "data": { "monster": "Cave Kraken", "killed": 245, "tasksCompleted": 1000, "points": 1000 }
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `monster` | string | yes | As the game words it. For a boss task, the boss name. |
| `killed` | integer | yes | Kills on this task |
| `tasksCompleted` | integer | no | Your total completed tasks, from the message that follows. Missing if that message does not arrive within 2 ticks. |
| `points` | integer | no | Points received for this task. Missing when the game gives none. |

### CLUE

```json
{
  "eventId": "4f5a6b7c-8d9e-4f0a-8b1c-2d3e4f5a6b7c",
  "type": "CLUE",
  "occurredAt": 1765370130800,
  "data": { "tier": "MEDIUM", "count": 1312 }
}
```

`tier` is the game's word in upper case (`BEGINNER`, `EASY`, `MEDIUM`, `HARD`, `ELITE`, `MASTER`); `count` is your completed count for that tier. The reward itself arrives as `LOOT` with `source.kind` `EVENT` when Loot is on.

## Responses

### 202 Accepted

Return `202` when the envelope is valid, even if some events were rejected or were duplicates. Validate each event on its own; one bad event must never fail the batch.

```http
HTTP/1.1 202 Accepted
Content-Type: application/json

{
  "batchId": "9b2f6c1e-4a7d-4f3b-8e21-0c5d7a9e1f42",
  "accepted": 41,
  "duplicates": 2,
  "rejected": [
    { "eventId": "3c1d8e2a-7f5b-4c9e-a1d0-6b2e8f4a9c37", "code": "invalid_field", "field": "data.gained", "message": "must be > 0" }
  ]
}
```

`accepted + duplicates + rejected.length` should equal the number of events sent. The plugin adds these counts to its status panel and logs rejections at debug level. It never resends rejected events. Any `2xx` is treated as success; a missing or unparseable body is tolerated.

Per-event rejection codes:

| Code | When |
|---|---|
| `unknown_type` | `type` not recognised by this receiver |
| `missing_field` | A required field is absent |
| `invalid_field` | A field has the wrong type or an out-of-range value |
| `implausible` | Passes the schema but fails a plausibility check |
| `too_old` | `occurredAt` more than 7 days before receipt |

### Errors

Every non-2xx response should use this body. The plugin does not read it, but people debugging with the test receiver or logs will.

```http
HTTP/1.1 401 Unauthorized
Content-Type: application/json

{ "error": { "code": "invalid_token", "message": "Token expired" } }
```

How the plugin reacts to each status:

| Status | Meaning | What the plugin does |
|---|---|---|
| `2xx` | Batch processed | Removes the batch from its queue |
| `400` | Envelope malformed: bad JSON, missing envelope field, 0 or more than 500 events | Drops the batch and logs a warning |
| `401` | Token missing, invalid or expired | Stops sending, keeps queueing (up to 5,000 events), shows "Paused: token rejected". Resumes when the user changes the URL or token, or a "Test connection" succeeds. The same batch is then resent with the same `batchId`. |
| `403` | Token valid but not allowed to write this `accountId` | Same as `401` |
| `413` | Body over 256 KB | Splits the batch in half, gives each half a new `batchId`, keeps every `eventId`, and sends both |
| `415` | Unsupported `Content-Type` or `Content-Encoding` | Resends the same batch once without gzip, then drops it |
| `422` | `schemaVersion` not supported | Stops sending and shows "Paused: update plugin" until the user changes the URL or token, or a test succeeds |
| `429` | Rate limited | Waits `Retry-After` seconds (integer seconds), then resends the same batch. Without the header it uses normal backoff. |
| `5xx`, `3xx`, other `4xx`, timeout, network error | Transient | Resends the same batch with the same `batchId` after a backoff of 2 s, doubling to a 5 min cap, with ±20% jitter. The minimum gap between requests still applies: 5 s for a batch with an urgent event, 30 s otherwise. |

Connect, write and read timeouts are 10 s each. Respond well inside that.

### GET /v1/ping

```http
GET /osrs/v1/ping HTTP/1.1
Authorization: Bearer 7f3a9c2e
X-Schema-Version: 2
User-Agent: RuneLite/1.13.10-1a2b3c4 live-updater/1.1.0
Cache-Control: no-cache
```

```http
HTTP/1.1 200 OK
Content-Type: application/json

{ "ok": true, "label": "Zezima's tracker" }
```

Return `200` with an optional `label` (shown to the user as "OK: <label>") when the token is valid, otherwise `401` or `403`. It must have no side effects. Ping is only sent when the user presses "Test connection" with "Send data" on.

## What the plugin guarantees

- Nothing is sent until the user turns "Send data" on and enters a valid endpoint URL. Turning it off clears the queue and stops all requests.
- One request in flight per client at a time. Regular events (`XP`, `LEVEL`, `STATS_SNAPSHOT`, `QUEST`, `DEATH`, `COMBAT_ACHIEVEMENT`, `ACHIEVEMENT_DIARY`, `SLAYER_TASK`, `CLUE` and loot under the user's instant value) go out at most once every 30 s. `PET`, `COLLECTION_LOG`, `KILL_COUNT`, and loot worth at least the user's instant value (10,000 gp by default) trigger a send 2 s later, and the "Sync now" button sends right away; neither sooner than 5 s after the previous request. Every request carries everything queued plus all held `XP`. Retries follow the same limits. The one exception is when the client shuts down or the plugin is turned off: the plugin then makes a final attempt to send what is queued, for up to 3 s.
- Every batch holds 1 to 500 events, is at most 256 KB of uncompressed JSON, and belongs to one account. When the account changes, the old account's events are sent first.
- `eventId` never changes once created, including across retries and `413` splits. `batchId` stays the same across retries of the same batch.
- Delivery is at least once and best effort. Batches can arrive more than once and out of order after retries.
- The plugin buffers up to 5,000 events. When the buffer is full it drops the oldest events. If the user has stat snapshots on, the next `STATS_SNAPSHOT` lets you reconcile totals; otherwise the next `XP` event per skill carries the current total.
- The plugin keeps no state on disk. A client restart loses anything still queued.
- Only the logged-in player's own data is sent. Never sent: other players' chat or names, the world number, location, login or logout times, session data, bank or inventory contents, RuneLite's raw account hash, or credentials.
- Under normal conditions `PET`, `COLLECTION_LOG`, `KILL_COUNT` and valuable `LOOT` arrive within about 5 s, and other events within 30 s. `XP` can take up to about 90 s, because gains are held until a request goes out; any request, including an urgent one, carries all held `XP`.

## What your receiver must guarantee

- Accept gzipped and plain bodies, and `Content-Type: application/json` with no charset parameter.
- Deduplicate on `eventId`. A repeated `eventId` counts as a duplicate and changes nothing. Keep seen IDs for at least 7 days. `batchId` may be used as a fast path, but `eventId` is the authority because split batches get new `batchId`s.
- Store `accountId` exactly as sent.
- Ignore unknown fields at every level, and accept unknown enum values (skills, loot source kinds, account types) as-is.
- Reject an unknown event `type` per event with `unknown_type` and accept the rest of the batch.
- Order events by `occurredAt`. For running XP totals keep the highest `xp` per skill.
- Always send a numeric `Retry-After` with `429`.
- Do not redirect `/v1/events` or `/v1/ping`.
- Treat all data as self-reported. Anyone with a valid token can send fabricated events, so add plausibility checks (XP never decreases, XP between 0 and 200,000,000, kill counts never decrease per name, `occurredAt` not more than 5 minutes ahead of receipt) before using it for rankings or prizes.
- Treat `accountId` as an opaque private key, and give users a way to delete all data for their `accountId`.

## Full example exchange

A boss kill during a Slayer task: one batch with the batched XP and the kill count.

```http
POST /osrs/v1/events HTTP/1.1
Host: example.com
Authorization: Bearer 7f3a9c2e
Content-Type: application/json
Content-Encoding: gzip
Idempotency-Key: 5d0c2b1a-9e8f-4a7b-b6c5-d4e3f2a1b0c9
X-Schema-Version: 2
User-Agent: RuneLite/1.13.10-1a2b3c4 live-updater/1.1.0

<gzip of the JSON below>
```

```json
{
  "schemaVersion": 2,
  "batchId": "5d0c2b1a-9e8f-4a7b-b6c5-d4e3f2a1b0c9",
  "sentAt": 1765370130000,
  "client": { "plugin": "live-updater", "pluginVersion": "1.1.0", "runeliteVersion": "1.13.10" },
  "account": { "accountId": "728b7fb0e862b8ee93a3a5bee519b0a31abc4f852465f1d334908006960f8995", "rsn": "Zezima", "accountType": "NORMAL" },
  "events": [
    {
      "eventId": "3c1d8e2a-7f5b-4c9e-a1d0-6b2e8f4a9c37",
      "type": "XP",
      "occurredAt": 1765370124000,
      "data": { "skill": "SLAYER", "gained": 1254, "xp": 9101254, "level": 95 }
    },
    {
      "eventId": "e1f2a3b4-c5d6-4e7f-8a9b-0c1d2e3f4a5b",
      "type": "KILL_COUNT",
      "occurredAt": 1765370125200,
      "data": { "name": "Vorkath", "count": 412, "timeMs": 61200, "personalBest": false }
    }
  ]
}
```

```http
HTTP/1.1 202 Accepted
Content-Type: application/json

{ "batchId": "5d0c2b1a-9e8f-4a7b-b6c5-d4e3f2a1b0c9", "accepted": 2, "duplicates": 0, "rejected": [] }
```

If the receiver had answered `503` instead, the plugin would resend the identical batch (same `batchId`, same `eventId`s, new `sentAt`) 5 s later, because the batch holds a `KILL_COUNT`, and then with a doubling backoff up to 5 minutes. A late duplicate of an already stored batch must come back as `"accepted": 0, "duplicates": 2`.

## Testing your receiver

A receiver conforms to v2 when each of these passes as an automated test:

- `POST /v1/events` with a valid batch of mixed types returns `202` with `accepted` equal to the event count.
- Resending the same batch returns `202` with every event counted in `duplicates` and no data change.
- A batch with one malformed event and four valid ones returns `202`, `accepted: 4`, and one `rejected` entry naming the field.
- An event with an unknown `type` is rejected with `unknown_type`; the rest of the batch is accepted.
- Unknown fields at any level are ignored.
- Gzipped and plain bodies are both accepted.
- A missing or bad token returns `401` with the error body.
- 0 events or 501 events returns `400`; a body over 256 KB returns `413`.
- An unsupported `schemaVersion` returns `422`.
- Rate limiting returns `429` with a `Retry-After` header.
- `GET /v1/ping` returns `200` with a valid token and `401` without, and writes nothing.
- Out-of-order batches produce the same final per-skill `xp` as in-order delivery.
- A user can delete all stored data for their `accountId`.

[`tools/test_receiver.py`](../tools/test_receiver.py) is a minimal reference receiver that implements the validation, deduplication and status rules above. Read it alongside this guide.

## Changes from v1

Plugin 1.1.0 sends `schemaVersion` 2. These are breaking changes for a v1 receiver:

- `account.accountHash` is replaced by `account.accountId`, a one-way hash of the account hash. The same account gets a different identifier than in v1, so existing v1 data will not link to it automatically.
- Events no longer have `tick`, `sessionId` or `world`.
- `SESSION_START` and `SESSION_END` are no longer sent.
- `DEATH` no longer names a player killer; `killer` is `{ "kind": "PLAYER" }` for PvP deaths.
- `XP` gains are held and sent with the next request, triggered at 1,000 XP or 1 minute, instead of about every 5 s.
- New event types: `COMBAT_ACHIEVEMENT`, `ACHIEVEMENT_DIARY`, `SLAYER_TASK` and `CLUE`.
- Only `XP`, `LEVEL` and `KILL_COUNT` are on by default.
- Requests are at least 30 s apart for regular events and at least 5 s apart for urgent ones (pets, collection log slots, kill counts, valuable loot, Sync now), where v1 sent about every 5 s.

A receiver that answers `422` to schema 2 pauses the plugin with "Paused: update plugin".
