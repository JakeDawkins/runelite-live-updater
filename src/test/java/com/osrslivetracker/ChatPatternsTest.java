package com.osrslivetracker;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import net.runelite.client.util.Text;
import org.junit.Test;

/**
 * Samples are real game messages, including the colour tags the game sends.
 */
public class ChatPatternsTest
{
	private static String strip(String message)
	{
		return Text.removeTags(message);
	}

	@Test
	public void killCount()
	{
		ChatPatterns.KillCount kc = ChatPatterns.killCount(strip("Your Vorkath kill count is: <col=ff0000>412</col>."));
		assertEquals("Vorkath", kc.getName());
		assertEquals(412, kc.getCount());

		kc = ChatPatterns.killCount(strip("Your completed Chambers of Xeric count is: <col=ff0000>1,234</col>."));
		assertEquals("Chambers of Xeric", kc.getName());
		assertEquals(1234, kc.getCount());

		kc = ChatPatterns.killCount(strip("Your subdued Wintertodt count is: <col=ff0000>56</col>."));
		assertEquals("Wintertodt", kc.getName());

		kc = ChatPatterns.killCount(strip("Your Gauntlet completion count is: <col=ff0000>7</col>."));
		assertEquals("Gauntlet", kc.getName());

		kc = ChatPatterns.killCount(strip("Your Barrows chest count is: <col=ff0000>12</col>."));
		assertEquals("Barrows chest", kc.getName());

		kc = ChatPatterns.killCount(strip("Your completion count for Tombs of Amascut: Expert Mode is: <col=ff0000>3</col>."));
		assertEquals("Tombs of Amascut: Expert Mode", kc.getName());
		assertEquals(3, kc.getCount());

		assertNull(ChatPatterns.killCount("Your reward is: 5 coins."));
		assertNull(ChatPatterns.killCount("You have a funny feeling like you're being followed."));
	}

	@Test
	public void duration()
	{
		ChatPatterns.Duration d = ChatPatterns.duration(strip(
			"Fight duration: <col=ff0000>1:23</col>. Personal best: 1:01."));
		assertEquals(83_000, d.getTimeMs());
		assertFalse(d.isPersonalBest());

		d = ChatPatterns.duration(strip("Fight duration: <col=ff0000>0:58.20</col> (new personal best)."));
		assertEquals(58_200, d.getTimeMs());
		assertTrue(d.isPersonalBest());

		d = ChatPatterns.duration(strip("<col=ef20ff>Congratulations - your raid is complete!</col><br>Team size: "
			+ "<col=ff0000>Solo</col> Duration:</col> <col=ff0000>1:02:03</col> (new personal best)</col>"));
		assertEquals(3_723_000, d.getTimeMs());
		assertTrue(d.isPersonalBest());

		assertNull(ChatPatterns.duration("Total completion time: 25:00.00. Personal best: 20:00.00"));
	}

	@Test
	public void collectionLogQuestAndUntradeable()
	{
		assertEquals("Jar of decay", ChatPatterns.collectionLogItem(
			strip("New item added to your collection log: <col=ef1020>Jar of decay</col>")));
		assertNull(ChatPatterns.collectionLogItem("Your collection log has been updated."));

		assertEquals("Dragon Slayer II", ChatPatterns.questCompleted(
			strip("Congratulations, you've completed a quest: <col=0a0a0a>Dragon Slayer II</col>")));
		assertNull(ChatPatterns.questCompleted("Congratulations! Quest complete!"));

		assertEquals("Vorki", ChatPatterns.untradeableDrop(strip("Untradeable drop: <col=ef1020>Vorki</col>")));
	}

	@Test
	public void pets()
	{
		ChatPatterns.Pet pet = ChatPatterns.pet("You have a funny feeling like you're being followed.");
		assertNotNull(pet);
		assertFalse(pet.isBackpack());
		assertFalse(pet.isDuplicate());

		pet = ChatPatterns.pet("You feel something weird sneaking into your backpack.");
		assertTrue(pet.isBackpack());

		pet = ChatPatterns.pet("You have a funny feeling like you would have been followed...");
		assertTrue(pet.isDuplicate());

		assertNull(ChatPatterns.pet("Bob has a funny feeling like he's being followed: Vorki at 50 killcount."));
	}

	@Test
	public void parseTime()
	{
		assertEquals(83_000, ChatPatterns.parseTimeMs("1:23"));
		assertEquals(83_400, ChatPatterns.parseTimeMs("1:23.40"));
		assertEquals(3_723_000, ChatPatterns.parseTimeMs("1:02:03"));
		assertEquals(-1, ChatPatterns.parseTimeMs("83"));
	}
}
