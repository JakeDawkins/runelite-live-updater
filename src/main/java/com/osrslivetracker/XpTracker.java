package com.osrslivetracker;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import lombok.Value;
import net.runelite.api.Skill;

/**
 * Turns {@code StatChanged} events into XP gains and level ups. The first value seen for a skill in a
 * session is a baseline, not a gain, which filters out the burst of events the client fires on login.
 * Gains are coalesced per skill until {@link #drain()} is called. Client thread only.
 */
final class XpTracker
{
	private final Map<Skill, Integer> lastXp = new EnumMap<>(Skill.class);
	private final Map<Skill, Integer> lastLevel = new EnumMap<>(Skill.class);
	private final Map<Skill, Gain> pending = new EnumMap<>(Skill.class);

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
	 * Records a stat change. Returns a level up if the real level rose, otherwise null.
	 */
	LevelUp onStatChanged(Skill skill, int xp, int level)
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
			Gain prior = pending.get(skill);
			int gained = (prior == null ? 0 : prior.getGained()) + delta;
			pending.put(skill, new Gain(skill, gained, xp, level));
			lastXp.put(skill, xp);
		}

		if (level > previousLevel)
		{
			lastLevel.put(skill, level);
			return new LevelUp(skill, previousLevel, level, xp);
		}
		return null;
	}

	List<Gain> drain()
	{
		List<Gain> gains = new ArrayList<>(pending.values());
		pending.clear();
		return gains;
	}
}
