package com.liveupdater;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import lombok.Value;
import net.runelite.api.Skill;

/**
 * Turns {@code StatChanged} events into XP gains and level ups. The first value seen for a skill after
 * login is a baseline, not a gain, which filters out the burst of events the client fires on login.
 * Gains are held per skill until the batch is due (see {@link #isDue(int)}) and then drained together.
 * Client thread only.
 */
final class XpTracker
{
	/**
	 * A batch is due once this much XP has been gained across all skills.
	 */
	static final int BATCH_XP = 1_000;
	/**
	 * Or once the oldest held gain is this many ticks old (100 ticks is 60 seconds).
	 */
	static final int BATCH_MAX_AGE_TICKS = 100;

	private final Map<Skill, Integer> lastXp = new EnumMap<>(Skill.class);
	private final Map<Skill, Integer> lastLevel = new EnumMap<>(Skill.class);
	private final Map<Skill, Gain> pending = new EnumMap<>(Skill.class);
	private long pendingTotal;
	private int firstPendingTick;

	@Value
	static class Gain
	{
		Skill skill;
		int gained;
		int xp;
		int level;
	}

	@Value
	static class LevelUp
	{
		Skill skill;
		int previousLevel;
		int level;
		int xp;
	}

	void reset()
	{
		lastXp.clear();
		lastLevel.clear();
		pending.clear();
		pendingTotal = 0;
	}

	/**
	 * Sets a baseline from values already loaded in the client, so the first real gain is not lost.
	 */
	void seed(Skill skill, int xp, int level)
	{
		lastXp.put(skill, xp);
		lastLevel.put(skill, level);
	}

	/**
	 * Records a stat change at the given game tick. Returns a level up if the real level rose, otherwise null.
	 */
	LevelUp onStatChanged(Skill skill, int xp, int level, int tick)
	{
		Integer previousXp = lastXp.get(skill);
		Integer previousLevel = lastLevel.get(skill);
		if (previousXp == null || previousLevel == null)
		{
			seed(skill, xp, level);
			return null;
		}

		int delta = xp - previousXp;
		if (delta > 0)
		{
			if (pending.isEmpty())
			{
				firstPendingTick = tick;
			}
			Gain prior = pending.get(skill);
			int gained = (prior == null ? 0 : prior.getGained()) + delta;
			pending.put(skill, new Gain(skill, gained, xp, level));
			pendingTotal += delta;
			lastXp.put(skill, xp);
		}

		if (level > previousLevel)
		{
			lastLevel.put(skill, level);
			return new LevelUp(skill, previousLevel, level, xp);
		}
		return null;
	}

	/**
	 * True when held gains should be sent: {@link #BATCH_XP} reached, or the oldest gain is
	 * {@link #BATCH_MAX_AGE_TICKS} old.
	 */
	boolean isDue(int tick)
	{
		return !pending.isEmpty() && (pendingTotal >= BATCH_XP || tick - firstPendingTick >= BATCH_MAX_AGE_TICKS);
	}

	/**
	 * Gains held but not yet drained, one per skill.
	 */
	List<Gain> peek()
	{
		return new ArrayList<>(pending.values());
	}

	List<Gain> drain()
	{
		List<Gain> gains = new ArrayList<>(pending.values());
		pending.clear();
		pendingTotal = 0;
		return gains;
	}
}
