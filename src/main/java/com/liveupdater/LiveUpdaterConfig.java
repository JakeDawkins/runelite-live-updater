package com.liveupdater;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;

@ConfigGroup(LiveUpdaterConfig.GROUP)
public interface LiveUpdaterConfig extends Config
{
	String GROUP = "liveupdater";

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
		warning = "This feature submits your IP address, display name, XP, loot and kill counts"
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

	@ConfigItem(
		keyName = "sendXp",
		name = "XP gains",
		description = "Send XP gained. Held XP goes with every request, and 1,000 XP or 1 minute after your first unsent gain triggers one",
		position = 0,
		section = dataSection
	)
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
		return false;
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

	@ConfigItem(
		keyName = "instantLootValue",
		name = "Send loot instantly from (gp)",
		description = "Loot worth at least this much is sent within seconds. Cheaper loot waits for the regular send,"
			+ " at most twice a minute. Pets, collection log slots and kill counts are always sent within seconds.",
		position = 4,
		section = dataSection
	)
	default int instantLootValue()
	{
		return 10_000;
	}

	@ConfigItem(keyName = "sendKillCount", name = "Kill counts", description = "Send boss and activity kill counts", position = 5, section = dataSection)
	default boolean sendKillCount()
	{
		return true;
	}

	@ConfigItem(
		keyName = "sendCollectionLog",
		name = "Collection log",
		description = "Send new collection log slots. Needs the in-game collection log chat notification on.",
		position = 6,
		section = dataSection
	)
	default boolean sendCollectionLog()
	{
		return false;
	}

	@ConfigItem(keyName = "sendPets", name = "Pets", description = "Send pet drops", position = 7, section = dataSection)
	default boolean sendPets()
	{
		return false;
	}

	@ConfigItem(keyName = "sendQuests", name = "Quests", description = "Send quest completions", position = 8, section = dataSection)
	default boolean sendQuests()
	{
		return false;
	}

	@ConfigItem(keyName = "sendDeaths", name = "Deaths", description = "Send your deaths", position = 9, section = dataSection)
	default boolean sendDeaths()
	{
		return false;
	}

	@ConfigItem(
		keyName = "sendSnapshots",
		name = "Stat snapshots",
		description = "Send all skill totals with your first XP batch after login, then at most every 30 minutes",
		position = 10,
		section = dataSection
	)
	default boolean sendSnapshots()
	{
		return false;
	}

	@ConfigItem(
		keyName = "sendCombatAchievements",
		name = "Combat achievements",
		description = "Send combat achievement tasks you complete, with their tier and points",
		position = 11,
		section = dataSection
	)
	default boolean sendCombatAchievements()
	{
		return false;
	}

	@ConfigItem(
		keyName = "sendDiaries",
		name = "Achievement diaries",
		description = "Send achievement diary tiers you complete",
		position = 12,
		section = dataSection
	)
	default boolean sendDiaries()
	{
		return false;
	}

	@ConfigItem(
		keyName = "sendSlayerTasks",
		name = "Slayer tasks",
		description = "Send Slayer tasks you complete, with the monster, kills, tasks completed and points received",
		position = 13,
		section = dataSection
	)
	default boolean sendSlayerTasks()
	{
		return false;
	}

	@ConfigItem(
		keyName = "sendClues",
		name = "Clue completions",
		description = "Send clue scrolls you complete, with the tier and your completed count",
		position = 14,
		section = dataSection
	)
	default boolean sendClues()
	{
		return false;
	}
}
