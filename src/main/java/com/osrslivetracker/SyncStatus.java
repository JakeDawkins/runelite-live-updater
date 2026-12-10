package com.osrslivetracker;

import lombok.Value;

/**
 * Immutable snapshot of the sender's state for the side panel.
 */
@Value
class SyncStatus
{
	String statusLine;
	String detail;
	long lastSuccessAt;
	long accepted;
	long duplicates;
	long rejected;
	long dropped;
	int queueDepth;
}
