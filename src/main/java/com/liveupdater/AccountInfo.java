package com.liveupdater;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import lombok.Value;

/**
 * The batch envelope's {@code account} object. Immutable so it can be shared across threads.
 */
@Value
public class AccountInfo
{
	/**
	 * A one-way hash of RuneLite's account hash (see {@link #idFor(long)}), never the raw value.
	 */
	String accountId;
	String rsn;
	String accountType;

	/**
	 * Hex SHA-256 of a fixed prefix and the account hash. Stable per account, so a receiver can key on it,
	 * but it does not reveal RuneLite's account hash and does not match IDs other plugins derive from it.
	 */
	static String idFor(long accountHash)
	{
		try
		{
			byte[] digest = MessageDigest.getInstance("SHA-256")
				.digest(("live-updater:" + accountHash).getBytes(StandardCharsets.UTF_8));
			StringBuilder hex = new StringBuilder(digest.length * 2);
			for (byte b : digest)
			{
				hex.append(String.format("%02x", b));
			}
			return hex.toString();
		}
		catch (NoSuchAlgorithmException e)
		{
			// every Java runtime must provide SHA-256
			throw new IllegalStateException(e);
		}
	}
}
