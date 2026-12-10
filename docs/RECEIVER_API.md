# Receiver API guide (ingest contract v1)

This is everything a server needs to accept data from the OSRS Live Tracker RuneLite plugin. It covers what the plugin sends, what it guarantees, what your receiver must do, and an example request and response for every event type.

The plugin is a one-way reporter. It POSTs batches of events to one base URL the user configures. It reads only the HTTP status, the `Retry-After` header and the counts in a `202` body. Nothing in a response changes what the plugin does beyond the retry and pause rules below.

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
| `X-Schema-Version` | both | `1` |
| `User-Agent` | both | `RuneLite/<runelite version>-<commit> osrs-live-tracker/<plugin version>`, for example `RuneLite/1.13.10-1a2b3c4 osrs-live-tracker/1.0.0`. RuneLite prepends its own product token to every request, so match on the substring `osrs-live-tracker/`, not the whole header. |

The token is opaque to the plugin. It is stored as a RuneLite secret and is never logged.

## Batch envelope

Every `POST /v1/events` body is one batch from one game account. All timestamps are Unix epoch milliseconds (UTC). Optional fields are omitted when they have no value; the plugin never sends `null`.

```json
{
  "schemaVersion": 1,
  "batchId": "9b2f6c1e-4a7d-4f3b-8e21-0c5d7a9e1f42",
  "sentAt": 1765370012345,
  "client": {
    "plugin": "osrs-live-tracker",
    "pluginVersion": "1.0.0",
    "runeliteVersion": "1.13.10"
  },
  "account": {
    "accountHash": "-4711237890123456789",
    "rsn": "Zezima",
    "accountType": "NORMAL"
  },
  "events": []
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `schemaVersion` | integer | yes | `1` |
| `batchId` | string, UUID v4 | yes | Same value as `Idempotency-Key`. Stable across retries of the same batch. A batch split after a `413` gets new `batchId`s. |
| `sentAt` | integer (ms) | yes | Client clock when this attempt was serialised. Changes on each retry. Compare with `occurredAt` to estimate clock skew. |
| `client.plugin` | string | yes | Always `osrs-live-tracker` |
| `client.pluginVersion` | string | yes | Semver |
| `client.runeliteVersion` | string | yes | Informational |
| `account.accountHash` | string | yes | RuneLite's account hash: a signed 64-bit integer as a decimal string. It is the stable account identity and survives name changes. Parse it as a 64-bit integer or keep it as a string; never as a JavaScript number. |
| `account.rsn` | string | yes | Display name. It is the newest name among the batch's events, so it can change between batches. |
| `account.accountType` | enum | yes | `NORMAL`, `IRONMAN`, `ULTIMATE_IRONMAN`, `HARDCORE_IRONMAN`, `GROUP_IRONMAN`, `HARDCORE_GROUP_IRONMAN`, `UNRANKED_GROUP_IRONMAN` |
| `events` | array | yes | 1 to 500 events of any mix of types, all for `account` |

## Event envelope

```json
{
  "eventId": "3c1d8e2a-7f5b-4c9e-a1d0-6b2e8f4a9c37",
  "type": "XP",
  "occurredAt": 1765370001200,
  "tick": 48,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
  "data": {}
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `eventId` | string, UUID v4 | yes | Globally unique. The deduplication key. Never changes on retry or split. |
| `type` | enum | yes | See below. |
| `occurredAt` | integer (ms) | yes | Client clock when the plugin recorded the event. For `XP` this is when the coalesced gain was flushed, up to about 5 s after the last XP drop in it. |
| `tick` | integer | yes | Game ticks since the session started (`SESSION_START` is tick 0). One tick is 0.6 s. Orders events within a session more reliably than `occurredAt`. |
| `sessionId` | string, UUID v4 | yes | New on every login and every world hop. |
| `world` | integer | yes | World number at the time of the event. |
| `data` | object | yes | Type-specific fields. `{}` for `SESSION_START`. |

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
| `SESSION_START` | The player is logged in and the account hash and name are available | always on |
| `STATS_SNAPSHOT` | 2 ticks after `SESSION_START`, then every 3,000 ticks (30 min) | Stat snapshots |
| `XP` | XP rose in a skill; gains are coalesced per skill and flushed about every 5 s | XP drops |
| `LEVEL` | A skill's real (unboosted) level rose | Level ups |
| `LOOT` | Loot from an NPC, a PvP kill, an activity, a clue, a chest or pickpocketing | Loot, plus a minimum value |
| `KILL_COUNT` | The game reports a boss or activity count | Kill counts |
| `COLLECTION_LOG` | The game reports a new collection log item | Collection log |
| `PET` | A pet drop message appears | Pets |
| `QUEST` | A quest completion message appears | Quests |
| `DEATH` | The local player dies | Deaths |
| `SESSION_END` | Logout, world hop, disconnect, plugin disabled or client shutdown | always on |

Because of the toggles and the loot minimum, never assume you see every event of a type.

### SESSION_START

```json
{
  "eventId": "0f4c1b7e-2d0a-4b8e-9a41-5c3e7d2f1a90",
  "type": "SESSION_START",
  "occurredAt": 1765370000000,
  "tick": 0,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
  "data": {}
}
```

### STATS_SNAPSHOT

Full current state. Use it to backfill or correct totals. `skills` holds every skill (24 today; the example is shortened).

```json
{
  "eventId": "6a2e9f13-8b4c-4d0e-a7f2-1e5b3c9d8a64",
  "type": "STATS_SNAPSHOT",
  "occurredAt": 1765370001200,
  "tick": 2,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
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
  "tick": 100,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
  "data": { "skill": "SLAYER", "gained": 1254, "xp": 9101254, "level": 95 }
}
```

| Field | Type | Notes |
|---|---|---|
| `skill` | string | Skill name |
| `gained` | integer | XP gained since the previous `XP` event for this skill in this session. Always > 0. |
| `xp` | integer | Total XP in the skill after the gain. Authoritative. |
| `level` | integer | Real level after the gain |

Treat `xp` as the source of truth and `gained` as a hint. Keep the highest `xp` per skill rather than summing `gained`, so lost or duplicated events cannot skew totals. The XP the client reports on login is a baseline and never produces an `XP` event.

### LEVEL

```json
{
  "eventId": "b81f0c2d-5e6a-4f7b-9c3d-2a1e8f6b4d05",
  "type": "LEVEL",
  "occurredAt": 1765370061200,
  "tick": 102,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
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
  "tick": 200,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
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
  "tick": 202,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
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
  "tick": 204,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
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
  "tick": 206,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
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
  "tick": 208,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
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
  "tick": 210,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
  "data": { "killer": { "kind": "NPC", "name": "Vorkath" }, "pvp": false }
}
```

| Field | Type | Always sent | Notes |
|---|---|---|---|
| `killer.kind` | enum | with `killer` | `NPC` or `PLAYER` |
| `killer.name` | string | with `killer` | The actor the player was interacting with in the last 10 ticks. A player name appears here only for PvP deaths. |
| `pvp` | boolean | yes | `true` when the killer is a player |

`killer` is missing when the player was not interacting with anything in the last 10 ticks. No location or item data is sent.

### SESSION_END

```json
{
  "eventId": "9f8e7d6c-5b4a-4392-8170-6f5e4d3c2b1a",
  "type": "SESSION_END",
  "occurredAt": 1765375400000,
  "tick": 9000,
  "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
  "world": 420,
  "data": { "reason": "LOGOUT", "durationMs": 5400000 }
}
```

`reason` is `LOGOUT`, `HOP`, `DISCONNECT`, `PLUGIN_DISABLED` or `CLIENT_SHUTDOWN`. After `HOP` the next `SESSION_START` follows with a new `sessionId`.

A session can end without this event: the client crashed, the final flush on shutdown did not finish within 3 s, or the user turned "Send data" off mid-session (the plugin then sends nothing more at all). Close sessions that have had no events for 15 minutes.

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
| `403` | Token valid but not allowed to write this `accountHash` | Same as `401` |
| `413` | Body over 256 KB | Splits the batch in half, gives each half a new `batchId`, keeps every `eventId`, and sends both |
| `415` | Unsupported `Content-Type` or `Content-Encoding` | Resends the same batch once without gzip, then drops it |
| `422` | `schemaVersion` not supported | Stops sending and shows "Paused: update plugin" until the user changes the URL or token, or a test succeeds |
| `429` | Rate limited | Waits `Retry-After` seconds (integer seconds), then resends the same batch. Without the header it uses normal backoff. |
| `5xx`, `3xx`, other `4xx`, timeout, network error | Transient | Resends the same batch with the same `batchId` after 2 s, doubling to a 5 min cap, with ±20% jitter |

Connect, write and read timeouts are 10 s each. Respond well inside that.

### GET /v1/ping

```http
GET /osrs/v1/ping HTTP/1.1
Authorization: Bearer 7f3a9c2e
X-Schema-Version: 1
User-Agent: RuneLite/1.13.10-1a2b3c4 osrs-live-tracker/1.0.0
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
- One request in flight per client at a time. In steady state that is at most one `POST` every 5 s, sooner only when 100 or more events are waiting.
- Every batch holds 1 to 500 events, is at most 256 KB of uncompressed JSON, and belongs to one account. When the account changes, the old account's events are sent first.
- `eventId` never changes once created, including across retries and `413` splits. `batchId` stays the same across retries of the same batch.
- Delivery is at least once and best effort. Batches can arrive more than once and out of order after retries.
- The plugin buffers up to 5,000 events. When the buffer is full it drops the oldest events. The next `STATS_SNAPSHOT` lets you reconcile totals.
- The plugin keeps no state on disk. A client restart loses anything still queued.
- Only the logged-in player's own data is sent. Never sent: other players' chat or names (except a PvP killer in `DEATH`), location coordinates, bank or inventory contents, or credentials.
- Under normal conditions most events arrive within about 5 s of happening. `XP` can take up to about 10 s because gains are coalesced before they are queued.

## What your receiver must guarantee

- Accept gzipped and plain bodies, and `Content-Type: application/json` with no charset parameter.
- Deduplicate on `eventId`. A repeated `eventId` counts as a duplicate and changes nothing. Keep seen IDs for at least 7 days. `batchId` may be used as a fast path, but `eventId` is the authority because split batches get new `batchId`s.
- Store `accountHash` exactly as sent. Values are outside JavaScript's safe integer range.
- Ignore unknown fields at every level, and accept unknown enum values (skills, loot source kinds, account types, end reasons) as-is.
- Reject an unknown event `type` per event with `unknown_type` and accept the rest of the batch.
- Order events by `occurredAt`, then `tick` within a `sessionId`. For running XP totals keep the highest `xp` per skill.
- Always send a numeric `Retry-After` with `429`.
- Do not redirect `/v1/events` or `/v1/ping`.
- Treat all data as self-reported. Anyone with a valid token can send fabricated events, so add plausibility checks (XP never decreases, XP between 0 and 200,000,000, kill counts never decrease per name, `occurredAt` not more than 5 minutes ahead of receipt) before using it for rankings or prizes.
- Treat `accountHash` as an opaque private key, and give users a way to delete all data for their `accountHash`.

## Full example exchange

A world hop after a short session: the plugin sends one batch with the end of the old session and the start of the new one.

```http
POST /osrs/v1/events HTTP/1.1
Host: example.com
Authorization: Bearer 7f3a9c2e
Content-Type: application/json
Content-Encoding: gzip
Idempotency-Key: 5d0c2b1a-9e8f-4a7b-b6c5-d4e3f2a1b0c9
X-Schema-Version: 1
User-Agent: RuneLite/1.13.10-1a2b3c4 osrs-live-tracker/1.0.0

<gzip of the JSON below>
```

```json
{
  "schemaVersion": 1,
  "batchId": "5d0c2b1a-9e8f-4a7b-b6c5-d4e3f2a1b0c9",
  "sentAt": 1765370130000,
  "client": { "plugin": "osrs-live-tracker", "pluginVersion": "1.0.0", "runeliteVersion": "1.13.10" },
  "account": { "accountHash": "-4711237890123456789", "rsn": "Zezima", "accountType": "NORMAL" },
  "events": [
    {
      "eventId": "3c1d8e2a-7f5b-4c9e-a1d0-6b2e8f4a9c37",
      "type": "XP",
      "occurredAt": 1765370124000,
      "tick": 208,
      "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
      "world": 420,
      "data": { "skill": "SLAYER", "gained": 1254, "xp": 9101254, "level": 95 }
    },
    {
      "eventId": "e1f2a3b4-c5d6-4e7f-8a9b-0c1d2e3f4a5b",
      "type": "KILL_COUNT",
      "occurredAt": 1765370125200,
      "tick": 210,
      "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
      "world": 420,
      "data": { "name": "Vorkath", "count": 412, "timeMs": 61200, "personalBest": false }
    },
    {
      "eventId": "9f8e7d6c-5b4a-4392-8170-6f5e4d3c2b1a",
      "type": "SESSION_END",
      "occurredAt": 1765370127000,
      "tick": 213,
      "sessionId": "e7a1c9d2-0b3f-4e6a-9d58-2f1c7b4a6e90",
      "world": 420,
      "data": { "reason": "HOP", "durationMs": 127000 }
    },
    {
      "eventId": "0f4c1b7e-2d0a-4b8e-9a41-5c3e7d2f1a90",
      "type": "SESSION_START",
      "occurredAt": 1765370129400,
      "tick": 0,
      "sessionId": "2b6d8f0a-1c3e-4a5b-9d7f-8e0a2c4b6d8f",
      "world": 330,
      "data": {}
    }
  ]
}
```

```http
HTTP/1.1 202 Accepted
Content-Type: application/json

{ "batchId": "5d0c2b1a-9e8f-4a7b-b6c5-d4e3f2a1b0c9", "accepted": 4, "duplicates": 0, "rejected": [] }
```

If the receiver had answered `503` instead, the plugin would resend the identical batch (same `batchId`, same `eventId`s, new `sentAt`) about 2 s later, then 4 s, 8 s and so on up to 5 minutes. A late duplicate of an already stored batch must come back as `"accepted": 0, "duplicates": 4`.

## Testing your receiver

A receiver conforms to v1 when each of these passes as an automated test:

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
- `accountHash` values outside JavaScript's safe integer range round-trip exactly.
- Out-of-order batches produce the same final per-skill `xp` as in-order delivery.
- A user can delete all stored data for their `accountHash`.

[`tools/test_receiver.py`](../tools/test_receiver.py) is a minimal reference receiver that implements the validation, deduplication and status rules above. Read it alongside this guide.
