package com.liveupdater;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.util.List;
import net.runelite.api.Skill;
import org.junit.Test;

public class XpTrackerTest
{
	@Test
	public void loginBurstIsBaselineNotGain()
	{
		XpTracker tracker = new XpTracker();
		assertNull(tracker.onStatChanged(Skill.SLAYER, 9_100_000, 95, 0));
		assertNull(tracker.onStatChanged(Skill.ATTACK, 13_034_431, 99, 0));
		assertTrue(tracker.drain().isEmpty());
	}

	@Test
	public void burstCoalescesIntoOneGain()
	{
		XpTracker tracker = new XpTracker();
		tracker.seed(Skill.SLAYER, 9_100_000, 95);
		int xp = 9_100_000;
		for (int i = 0; i < 20; i++)
		{
			xp += 50;
			tracker.onStatChanged(Skill.SLAYER, xp, 95, 0);
		}
		List<XpTracker.Gain> gains = tracker.drain();
		assertEquals(1, gains.size());
		assertEquals(1_000, gains.get(0).getGained());
		assertEquals(xp, gains.get(0).getXp());
		assertTrue(tracker.drain().isEmpty());
	}

	@Test
	public void boostChangesAreIgnored()
	{
		XpTracker tracker = new XpTracker();
		tracker.seed(Skill.ATTACK, 1_000, 9);
		assertNull(tracker.onStatChanged(Skill.ATTACK, 1_000, 9, 0));
		assertTrue(tracker.drain().isEmpty());
	}

	@Test
	public void levelUpReportedOnce()
	{
		XpTracker tracker = new XpTracker();
		tracker.seed(Skill.SLAYER, 9_600_000, 95);
		XpTracker.LevelUp up = tracker.onStatChanged(Skill.SLAYER, 9_684_577, 96, 0);
		assertNotNull(up);
		assertEquals(95, up.getPreviousLevel());
		assertEquals(96, up.getLevel());
		assertNull(tracker.onStatChanged(Skill.SLAYER, 9_684_600, 96, 0));
	}

	@Test
	public void resetClearsBaselines()
	{
		XpTracker tracker = new XpTracker();
		tracker.seed(Skill.MINING, 100, 2);
		tracker.onStatChanged(Skill.MINING, 200, 2, 0);
		tracker.reset();
		assertTrue(tracker.drain().isEmpty());
		assertNull(tracker.onStatChanged(Skill.MINING, 300, 3, 0));
		assertTrue(tracker.drain().isEmpty());
	}

	@Test
	public void batchIsDueAt1000XpAcrossSkills()
	{
		XpTracker tracker = new XpTracker();
		tracker.seed(Skill.MINING, 100, 2);
		tracker.seed(Skill.SMITHING, 100, 2);
		tracker.onStatChanged(Skill.MINING, 600, 5, 10);
		assertFalse(tracker.isDue(11));
		tracker.onStatChanged(Skill.SMITHING, 599, 5, 12);
		assertFalse(tracker.isDue(12));
		tracker.onStatChanged(Skill.SMITHING, 600, 5, 13);
		assertTrue(tracker.isDue(13));
		assertEquals(2, tracker.drain().size());
		assertFalse(tracker.isDue(14));
	}

	@Test
	public void batchIsDueOneMinuteAfterFirstGain()
	{
		XpTracker tracker = new XpTracker();
		tracker.seed(Skill.MINING, 100, 2);
		assertFalse("nothing held", tracker.isDue(1_000));
		tracker.onStatChanged(Skill.MINING, 135, 2, 50);
		tracker.onStatChanged(Skill.MINING, 170, 2, 140);
		assertFalse(tracker.isDue(149));
		assertTrue(tracker.isDue(150));
		assertEquals(70, tracker.drain().get(0).getGained());
	}
}
