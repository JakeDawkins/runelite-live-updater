package com.liveupdater;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.Value;

/**
 * Every game-message regex the plugin relies on, in one place so they can be unit tested and
 * updated together when Jagex rewords a message. All methods expect text that has already had
 * tags removed with {@code Text.removeTags}.
 */
final class ChatPatterns
{
	private static final Pattern KILL_COUNT = Pattern.compile(
		"^Your (?:completion count for (?<n1>.+?)|(?:subdued |completed )?(?<n2>.+?)"
			+ " (?:(?:kill|harvest|lap|completion|success) )?count) is: ?(?<count>[0-9,]+)\\.?$");

	private static final String TIME = "[0-9]+(?::[0-9]{2}){1,2}(?:\\.[0-9]+)?";
	private static final Pattern DURATION = Pattern.compile(
		"(?i)(?:duration:|subdued in|(?<!total )completion time:) (?<time>" + TIME + ")\\.?"
			+ "(?<newpb> \\(new personal best\\))?");

	private static final Pattern COLLECTION_LOG = Pattern.compile("^New item added to your collection log: (?<item>.+)$");
	private static final Pattern UNTRADEABLE_DROP = Pattern.compile("^Untradeable drop: (?<item>.+)$");
	private static final Pattern QUEST = Pattern.compile("(?i)^Congratulations, you(?:'|’)ve completed a quest: (?<quest>.+?)\\.?$");

	private static final Pattern COMBAT_TASK = Pattern.compile(
		"^Congratulations, you(?:'|’)ve completed an? (?<tier>\\w+) combat task: (?<task>.+?)(?: \\(\\d+ points?\\))?\\.$");
	private static final Pattern DIARY = Pattern.compile(
		"^Congratulations! You have completed all of the (?<difficulty>\\w+) tasks in the (?<area>.+?) area\\b.*");
	private static final Pattern CLUE = Pattern.compile(
		"^You have completed (?<count>[0-9,]+) (?<tier>\\w+) Treasure Trails?\\.$");
	private static final Pattern SLAYER_TASK = Pattern.compile(
		"^You have completed your task! You killed (?<killed>[0-9,]+) (?<monster>[^.]+)\\..*");
	private static final Pattern SLAYER_BOSS = Pattern.compile(
		"^You are granted .+ Slayer XP for completing your boss task against(?: the)? (?<boss>.+?)(?: boss)?\\.$");
	private static final Pattern SLAYER_TOTAL = Pattern.compile(
		"^You've completed (?:at least )?(?<tasks>[0-9,]+) (?:Wilderness |Mortimer )?tasks?"
			+ "(?: and received (?<points>[0-9,]+) points| and reached the maximum amount of Slayer points \\((?<max>[0-9,]+)\\))?.*");

	private static final String PET_FOLLOWED = "You have a funny feeling like you're being followed";
	private static final String PET_BACKPACK = "You feel something weird sneaking into your backpack";
	private static final String PET_DUPLICATE = "You have a funny feeling like you would have been followed";

	private ChatPatterns()
	{
	}

	@Value
	static class KillCount
	{
		String name;
		int count;
	}

	@Value
	static class Duration
	{
		long timeMs;
		boolean personalBest;
	}

	@Value
	static class CombatTask
	{
		String tier;
		String task;
		int points;
	}

	@Value
	static class Diary
	{
		String area;
		String difficulty;
	}

	@Value
	static class Clue
	{
		String tier;
		int count;
	}

	@Value
	static class SlayerTask
	{
		String monster;
		int killed;
	}

	@Value
	static class SlayerTotal
	{
		int tasksCompleted;
		/**
		 * Points received for this task, or null when the message does not say.
		 */
		Integer points;
	}

	@Value
	static class Pet
	{
		boolean backpack;
		boolean duplicate;
	}

	static KillCount killCount(String message)
	{
		Matcher m = KILL_COUNT.matcher(message);
		if (!m.matches())
		{
			return null;
		}
		String name = m.group("n1") != null ? m.group("n1") : m.group("n2");
		Integer count = parseNumber(m.group("count"));
		return count == null ? null : new KillCount(name.trim(), count);
	}

	static Duration duration(String message)
	{
		Matcher m = DURATION.matcher(message);
		if (!m.find())
		{
			return null;
		}
		long ms = parseTimeMs(m.group("time"));
		return ms < 0 ? null : new Duration(ms, m.group("newpb") != null);
	}

	static String collectionLogItem(String message)
	{
		Matcher m = COLLECTION_LOG.matcher(message);
		return m.matches() ? m.group("item").trim() : null;
	}

	static String untradeableDrop(String message)
	{
		Matcher m = UNTRADEABLE_DROP.matcher(message);
		return m.matches() ? m.group("item").trim() : null;
	}

	static String questCompleted(String message)
	{
		Matcher m = QUEST.matcher(message);
		return m.matches() ? m.group("quest").trim() : null;
	}

	/**
	 * Combat achievement task completion. Points come from the tier (easy 1 through grandmaster 6).
	 */
	static CombatTask combatTask(String message)
	{
		Matcher m = COMBAT_TASK.matcher(message);
		if (!m.matches())
		{
			return null;
		}
		String tier = m.group("tier").toUpperCase();
		int points;
		switch (tier)
		{
			case "EASY":
				points = 1;
				break;
			case "MEDIUM":
				points = 2;
				break;
			case "HARD":
				points = 3;
				break;
			case "ELITE":
				points = 4;
				break;
			case "MASTER":
				points = 5;
				break;
			case "GRANDMASTER":
				points = 6;
				break;
			default:
				return null;
		}
		return new CombatTask(tier, m.group("task").trim(), points);
	}

	/**
	 * Achievement diary tier completion. This text arrives as a message box, not a game message.
	 */
	static Diary diary(String message)
	{
		Matcher m = DIARY.matcher(message);
		return m.matches() ? new Diary(m.group("area").trim(), m.group("difficulty").toUpperCase()) : null;
	}

	static Clue clue(String message)
	{
		Matcher m = CLUE.matcher(message);
		if (!m.matches())
		{
			return null;
		}
		Integer count = parseNumber(m.group("count"));
		return count == null ? null : new Clue(m.group("tier").toUpperCase(), count);
	}

	static SlayerTask slayerTask(String message)
	{
		Matcher m = SLAYER_TASK.matcher(message);
		if (!m.matches())
		{
			return null;
		}
		Integer killed = parseNumber(m.group("killed"));
		return killed == null ? null : new SlayerTask(m.group("monster").trim(), killed);
	}

	/**
	 * The boss name from a boss task bonus message, which comes just before the task message
	 * (whose monster is then just "Bosses").
	 */
	static String slayerBoss(String message)
	{
		Matcher m = SLAYER_BOSS.matcher(message);
		return m.matches() ? m.group("boss").trim() : null;
	}

	static SlayerTotal slayerTotal(String message)
	{
		Matcher m = SLAYER_TOTAL.matcher(message);
		if (!m.matches())
		{
			return null;
		}
		Integer tasks = parseNumber(m.group("tasks"));
		String points = m.group("points") != null ? m.group("points") : m.group("max");
		return tasks == null ? null : new SlayerTotal(tasks, points == null ? null : parseNumber(points));
	}

	static Pet pet(String message)
	{
		if (message.startsWith(PET_DUPLICATE))
		{
			return new Pet(false, true);
		}
		if (message.startsWith(PET_BACKPACK))
		{
			return new Pet(true, false);
		}
		if (message.startsWith(PET_FOLLOWED))
		{
			return new Pet(false, false);
		}
		return null;
	}

	static Integer parseNumber(String digits)
	{
		try
		{
			return Integer.parseInt(digits.replace(",", ""));
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	/**
	 * Parses "m:ss", "h:mm:ss" and either with fractional seconds ("1:23.40") into milliseconds.
	 * Returns -1 if the text is not a time.
	 */
	static long parseTimeMs(String text)
	{
		String[] parts = text.split(":");
		if (parts.length < 2 || parts.length > 3)
		{
			return -1;
		}
		try
		{
			double seconds = Double.parseDouble(parts[parts.length - 1]);
			long minutes = Long.parseLong(parts[parts.length - 2]);
			long hours = parts.length == 3 ? Long.parseLong(parts[0]) : 0;
			return Math.round(((hours * 60 + minutes) * 60 + seconds) * 1000);
		}
		catch (NumberFormatException e)
		{
			return -1;
		}
	}
}
