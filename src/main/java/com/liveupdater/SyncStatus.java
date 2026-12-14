package com.liveupdater;

import java.util.List;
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
	/**
	 * Seconds until the next request, 0 if one is in flight, or -1 when nothing is waiting or sending is
	 * off or paused.
	 */
	long nextSendSeconds;
	/**
	 * One line per queued event, oldest first, capped at {@link EventSender#MAX_QUEUED_SUMMARIES}.
	 */
	List<String> queued;
}
