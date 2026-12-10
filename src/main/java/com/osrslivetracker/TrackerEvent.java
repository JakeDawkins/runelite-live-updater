package com.osrslivetracker;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.Getter;

/**
 * One event in the contract's event envelope. Built on the client thread, read on the sender thread,
 * so every field is final and {@code data} is unmodifiable.
 */
@Getter
public final class TrackerEvent
{
	private final String eventId;
	private final String type;
	private final long occurredAt;
	private final Integer tick;
	private final String sessionId;
	private final Integer world;
	private final Map<String, Object> data;
	// transient: not serialised into the event; used to group events into per-account batches
	private final transient AccountInfo account;

	TrackerEvent(String type, long occurredAt, Integer tick, String sessionId, Integer world,
		Map<String, Object> data, AccountInfo account)
	{
		this.eventId = UUID.randomUUID().toString();
		this.type = type;
		this.occurredAt = occurredAt;
		this.tick = tick;
		this.sessionId = sessionId;
		this.world = world;
		this.data = Collections.unmodifiableMap(data);
		this.account = account;
	}

	/**
	 * Builds a data map from key/value pairs, skipping null values so optional fields are omitted.
	 */
	static Map<String, Object> data(Object... keyValues)
	{
		Map<String, Object> map = new LinkedHashMap<>();
		for (int i = 0; i + 1 < keyValues.length; i += 2)
		{
			if (keyValues[i + 1] != null)
			{
				map.put((String) keyValues[i], keyValues[i + 1]);
			}
		}
		return map;
	}
}
