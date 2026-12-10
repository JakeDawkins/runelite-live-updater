package com.osrslivetracker;

import lombok.Value;

/**
 * The batch envelope's {@code account} object. Immutable so it can be shared across threads.
 */
@Value
public class AccountInfo
{
	String accountHash;
	String rsn;
	String accountType;
}
