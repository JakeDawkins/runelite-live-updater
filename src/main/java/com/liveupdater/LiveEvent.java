package com.liveupdater;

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
public final class LiveEvent
{
	private final String eventId;
	private final String type;
	private final long occurredAt;
	private final Map<String, Object> data;
	// transient: not serialised into the event; used to group events into per-account batches
	private final transient AccountInfo account;
	// transient: one line for the side panel's queued list
	private final transient String summary;
	// transient: sent within seconds instead of waiting for the regular send
	private final transient boolean urgent;

	LiveEvent(String type, long occurredAt, Map<String, Object> data, AccountInfo account, String summary,
		boolean urgent)
	{
		this.eventId = UUID.randomUUID().toString();
		this.type = type;
		this.occurredAt = occurredAt;
		this.data = Collections.unmodifiableMap(data);
		this.account = account;
		this.summary = summary;
		this.urgent = urgent;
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
