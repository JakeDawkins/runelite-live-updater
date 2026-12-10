package com.osrslivetracker;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;

@ConfigGroup(OsrsLiveTrackerConfig.GROUP)
public interface OsrsLiveTrackerConfig extends Config
{
	String GROUP = "osrslivetracker";

	@ConfigSection(
		name = "Connection",
		description = "Where to send your data",
		position = 0
	)
	String connectionSection = "connection";

	@ConfigSection(
		name = "Data sources",
		description = "Which kinds of events to send",
		position = 1
	)
	String dataSection = "dataSources";

	@ConfigItem(
		keyName = "syncEnabled",
		name = "Send data",
		description = "Master switch. Nothing is sent until this is on and an endpoint URL is set.",
		warning = "This feature submits your IP address, account hash, display name, XP, loot and kill counts"
			+ " to a 3rd-party server not controlled or verified by RuneLite developers.",
		position = 0,
		section = connectionSection
	)
	default boolean syncEnabled()
	{
		return false;
	}

	@ConfigItem(
		keyName = "endpointUrl",
		name = "Endpoint base URL",
		description = "Base URL of your receiver. Must be https://, or http:// to localhost only.",
		position = 1,
		section = connectionSection
	)
	default String endpointUrl()
	{
		return "";
	}

	@ConfigItem(
		keyName = "apiToken",
		name = "API token",
		description = "Sent as a Bearer token. Never logged.",
		secret = true,
		position = 2,
		section = connectionSection
	)
	default String apiToken()
	{
		return "";
	}

	@ConfigItem(keyName = "sendXp", name = "XP drops", description = "Send XP gains", position = 0, section = dataSection)
	default boolean sendXp()
	{
		return true;
	}

	@ConfigItem(keyName = "sendLevels", name = "Level ups", description = "Send level ups", position = 1, section = dataSection)
	default boolean sendLevels()
	{
		return true;
	}

	@ConfigItem(keyName = "sendLoot", name = "Loot", description = "Send loot drops", position = 2, section = dataSection)
	default boolean sendLoot()
	{
		return true;
	}

	@ConfigItem(
		keyName = "lootMinValue",
		name = "Minimum loot value (gp)",
		description = "Only send loot worth at least this much in total (GE price). 0 sends everything.",
		position = 3,
		section = dataSection
	)
	default int lootMinValue()
	{
		return 0;
	}

	@ConfigItem(keyName = "sendKillCount", name = "Kill counts", description = "Send boss and activity kill counts", position = 4, section = dataSection)
	default boolean sendKillCount()
	{
		return true;
	}

	@ConfigItem(
		keyName = "sendCollectionLog",
		name = "Collection log",
		description = "Send new collection log slots. Needs the in-game collection log chat notification on.",
		position = 5,
		section = dataSection
	)
	default boolean sendCollectionLog()
	{
		return true;
	}

	@ConfigItem(keyName = "sendPets", name = "Pets", description = "Send pet drops", position = 6, section = dataSection)
	default boolean sendPets()
	{
		return true;
	}

	@ConfigItem(keyName = "sendQuests", name = "Quests", description = "Send quest completions", position = 7, section = dataSection)
	default boolean sendQuests()
	{
		return true;
	}

	@ConfigItem(keyName = "sendDeaths", name = "Deaths", description = "Send your deaths", position = 8, section = dataSection)
	default boolean sendDeaths()
	{
		return true;
	}

	@ConfigItem(
		keyName = "sendSnapshots",
		name = "Stat snapshots",
		description = "Send all skill totals on login and every 30 minutes",
		position = 9,
		section = dataSection
	)
	default boolean sendSnapshots()
	{
		return true;
	}
}
