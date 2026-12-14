package com.liveupdater;

import com.google.gson.Gson;
import com.google.inject.Provides;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.ItemComposition;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.StatChanged;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.RuneLiteProperties;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ClientShutdown;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.NpcLootReceived;
import net.runelite.client.events.PlayerLootReceived;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.Text;
import net.runelite.http.api.item.ItemPrice;
import net.runelite.http.api.loottracker.LootRecordType;
import okhttp3.OkHttpClient;

@Slf4j
@PluginDescriptor(
	name = "Live Updater",
	description = "Sends your own XP, loot, kill counts and more to a server you configure",
	tags = {"xp", "loot", "tracker", "sync", "api", "webhook"}
)
public class LiveUpdaterPlugin extends Plugin
{
	static final String PLUGIN_ID = "live-updater";
	static final String PLUGIN_VERSION = "1.1.0";

	private static final int SNAPSHOT_INTERVAL_TICKS = 3_000;
	private static final int KILLER_MEMORY_TICKS = 10;
	private static final int PET_NAME_WINDOW_TICKS = 2;
	/**
	 * Sent within seconds instead of waiting for the regular send. LOOT is added when it is worth at least
	 * the user's instant loot value.
	 */
	private static final Set<String> URGENT_TYPES = Set.of("PET", "COLLECTION_LOG", "KILL_COUNT");
	private static final String[] ACCOUNT_TYPES = {
		"NORMAL", "IRONMAN", "ULTIMATE_IRONMAN", "HARDCORE_IRONMAN",
		"GROUP_IRONMAN", "HARDCORE_GROUP_IRONMAN", "UNRANKED_GROUP_IRONMAN"};

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private LiveUpdaterConfig config;

	@Inject
	private ItemManager itemManager;

	@Inject
	private OkHttpClient okHttpClient;

	@Inject
	private Gson gson;

	@Inject
	private ClientToolbar clientToolbar;

	private EventSender sender;
	private NavigationButton navButton;
	private final XpTracker xpTracker = new XpTracker();

	// client thread state
	private Login login;
	private boolean loginPending;
	private PendingKillCount pendingKc;
	private ChatPatterns.Duration pendingDuration;
	private int pendingDurationTick;
	private PendingPet pendingPet;
	private String lastUntradeable;
	private int lastUntradeableTick;
	private final List<String> pendingQuests = new ArrayList<>();
	private PendingSlayer pendingSlayer;
	private String lastSlayerBoss;
	private int lastSlayerBossTick;
	private String lastTargetName;
	private boolean lastTargetIsPlayer;
	private int lastTargetTick;

	// read by the side panel on the Swing thread
	private volatile List<String> pendingXpView = Collections.emptyList();

	/**
	 * Local state for the current login. Nothing here is sent as an event; the tick counter only times
	 * chat message pairing and XP batching. Fields read when a login ends, which may happen off the
	 * client thread, are volatile.
	 */
	private static final class Login
	{
		private volatile AccountInfo account;
		private volatile int tick;
		// 0: the first XP batch after login carries a snapshot
		private int nextSnapshotTick;

		private Login(AccountInfo account)
		{
			this.account = account;
		}
	}

	private static final class PendingKillCount
	{
		private final ChatPatterns.KillCount kc;
		private final int tick;
		private ChatPatterns.Duration duration;

		private PendingKillCount(ChatPatterns.KillCount kc, int tick)
		{
			this.kc = kc;
			this.tick = tick;
		}
	}

	private static final class PendingSlayer
	{
		private final String monster;
		private final int killed;
		private final int tick;

		private PendingSlayer(String monster, int killed, int tick)
		{
			this.monster = monster;
			this.killed = killed;
			this.tick = tick;
		}
	}

	private static final class PendingPet
	{
		private final ChatPatterns.Pet pet;
		private final int tick;
		private String name;

		private PendingPet(ChatPatterns.Pet pet, int tick)
		{
			this.pet = pet;
			this.tick = tick;
		}
	}

	@Provides
	LiveUpdaterConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(LiveUpdaterConfig.class);
	}

	@Override
	protected void startUp()
	{
		sender = new EventSender(okHttpClient, gson, PLUGIN_VERSION, RuneLiteProperties.getVersion());
		sender.updateConfig(config.syncEnabled(), config.endpointUrl(), config.apiToken());
		sender.start();

		sender.setBeforeSend(done -> clientThread.invoke(() ->
		{
			drainXp();
			done.run();
		}));

		LiveUpdaterPanel panel = new LiveUpdaterPanel(sender::testConnection, this::syncNow, () -> pendingXpView);
		sender.setStatusListener(status -> SwingUtilities.invokeLater(() -> panel.update(status)));
		BufferedImage icon = ImageUtil.loadImageResource(getClass(), "icon.png");
		navButton = NavigationButton.builder()
			.tooltip("Live Updater")
			.icon(icon)
			.priority(10)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);

		clientThread.invoke(() ->
		{
			if (client.getGameState() == GameState.LOGGED_IN && capturing())
			{
				loginPending = true;
			}
		});
	}

	@Override
	protected void shutDown()
	{
		try
		{
			endLogin();
		}
		catch (RuntimeException e)
		{
			// the event bus has already unregistered us; a rare overlap with a handler must not block shutdown
			log.debug("Could not queue held events on shutdown", e);
		}
		login = null;
		loginPending = false;
		pendingXpView = Collections.emptyList();
		clientToolbar.removeNavigation(navButton);
		sender.stop();
	}

	@Subscribe
	public void onClientShutdown(ClientShutdown event)
	{
		endLogin();
		CompletableFuture<Void> flush = sender.flushNow().completeOnTimeout(null, 3, TimeUnit.SECONDS);
		event.waitFor(flush);
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!LiveUpdaterConfig.GROUP.equals(event.getGroup()))
		{
			return;
		}
		sender.updateConfig(config.syncEnabled(), config.endpointUrl(), config.apiToken());
		clientThread.invoke(() ->
		{
			if (!capturing())
			{
				// sync is off: forget the login without queueing anything
				login = null;
				loginPending = false;
				clearPendingChat();
				xpTracker.reset();
				pendingXpView = Collections.emptyList();
			}
			else if (login == null && client.getGameState() == GameState.LOGGED_IN)
			{
				loginPending = true;
			}
			else
			{
				updatePendingXpView();
			}
		});
	}

	/**
	 * Called from the side panel's Sync now button. The sender queues held XP through the before-send hook.
	 */
	private void syncNow()
	{
		sender.syncNow();
	}

	private boolean capturing()
	{
		return config.syncEnabled() && EventSender.parseEndpoint(config.endpointUrl()) != null;
	}

	// ---- login lifecycle (local only; no login, logout or world events are sent) ----

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		switch (event.getGameState())
		{
			case LOGGED_IN:
				if (login == null && capturing())
				{
					loginPending = true;
				}
				break;
			case LOGIN_SCREEN:
				endLogin();
				loginPending = false;
				break;
			default:
				// world hops and brief disconnects keep the same login state
				break;
		}
	}

	private void tryStartLogin()
	{
		long hash = client.getAccountHash();
		Player local = client.getLocalPlayer();
		if (hash == -1 || local == null || local.getName() == null)
		{
			return;
		}
		loginPending = false;
		login = new Login(new AccountInfo(AccountInfo.idFor(hash), local.getName(), accountType()));
		clearPendingChat();
		xpTracker.reset();
		for (Skill skill : trackedSkills())
		{
			int xp = client.getSkillExperience(skill);
			if (xp > 0)
			{
				xpTracker.seed(skill, xp, client.getRealSkillLevel(skill));
			}
		}
		updatePendingXpView();
	}

	/**
	 * Queues anything still held (XP, a kill count waiting for its time, a pet waiting for its name).
	 */
	private void endLogin()
	{
		if (login == null)
		{
			return;
		}
		drainXp();
		flushPendingChat(true);
		login = null;
	}

	private String accountType()
	{
		int value = client.getVarbitValue(VarbitID.IRONMAN);
		return value >= 0 && value < ACCOUNT_TYPES.length ? ACCOUNT_TYPES[value] : "NORMAL";
	}

	private static List<Skill> trackedSkills()
	{
		List<Skill> skills = new ArrayList<>();
		for (Skill skill : Skill.values())
		{
			// OVERALL is a deprecated pseudo-skill; compare by name to avoid referencing it
			if (!"OVERALL".equals(skill.name()))
			{
				skills.add(skill);
			}
		}
		return skills;
	}

	// ---- per tick ----

	@Subscribe
	public void onGameTick(GameTick tick)
	{
		if (loginPending)
		{
			tryStartLogin();
		}
		Login s = login;
		if (s == null)
		{
			return;
		}
		s.tick++;

		Player local = client.getLocalPlayer();
		Actor target = local == null ? null : local.getInteracting();
		if (target != null && target.getName() != null)
		{
			lastTargetIsPlayer = target instanceof Player;
			// other players' names are never kept
			lastTargetName = lastTargetIsPlayer ? null : Text.removeTags(target.getName());
			lastTargetTick = s.tick;
		}

		if (config.sendXp() && xpTracker.isDue(s.tick))
		{
			// XP stays held until the request actually goes out, then is queued by the before-send hook
			sender.requestSend();
		}
		flushPendingChat(false);
		flushPendingQuests();
	}

	private void takeSnapshot(Login s)
	{
		if (client.getSkillExperience(Skill.HITPOINTS) <= 0)
		{
			// skills not loaded yet; try again with the next batch
			return;
		}
		s.nextSnapshotTick = s.tick + SNAPSHOT_INTERVAL_TICKS;

		Player local = client.getLocalPlayer();
		AccountInfo account = s.account;
		if (local != null && local.getName() != null && !local.getName().equals(account.getRsn()))
		{
			s.account = new AccountInfo(account.getAccountId(), local.getName(), account.getAccountType());
		}

		if (!config.sendSnapshots())
		{
			return;
		}
		Map<String, Object> skills = new LinkedHashMap<>();
		for (Skill skill : trackedSkills())
		{
			skills.put(skill.name(), LiveEvent.data(
				"xp", client.getSkillExperience(skill),
				"level", client.getRealSkillLevel(skill)));
		}
		emit("STATS_SNAPSHOT", LiveEvent.data(
			"totalXp", client.getOverallExperience(),
			"totalLevel", client.getTotalLevel(),
			"skills", skills), "Stat snapshot (total level " + client.getTotalLevel() + ")");
	}

	// ---- XP and levels ----

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		Login s = login;
		if (s == null || "OVERALL".equals(event.getSkill().name()))
		{
			return;
		}
		XpTracker.LevelUp levelUp = xpTracker.onStatChanged(event.getSkill(), event.getXp(), event.getLevel(), s.tick);
		if (levelUp != null && config.sendLevels())
		{
			emit("LEVEL", LiveEvent.data(
				"skill", levelUp.getSkill().name(),
				"previousLevel", levelUp.getPreviousLevel(),
				"level", levelUp.getLevel(),
				"xp", levelUp.getXp(),
				"totalLevel", client.getTotalLevel()),
				"Level " + levelUp.getLevel() + " " + levelUp.getSkill().getName());
		}
		updatePendingXpView();
	}

	/**
	 * Queues held XP gains as one XP event per skill. Stat snapshots ride along with XP batches (the first
	 * after login, then one at most every 30 minutes) so they never reveal when the player logged in.
	 */
	private void drainXp()
	{
		List<XpTracker.Gain> gains = xpTracker.drain();
		pendingXpView = Collections.emptyList();
		Login s = login;
		if (!gains.isEmpty() && s != null && s.tick >= s.nextSnapshotTick)
		{
			takeSnapshot(s);
		}
		if (!config.sendXp())
		{
			return;
		}
		for (XpTracker.Gain gain : gains)
		{
			emit("XP", LiveEvent.data(
				"skill", gain.getSkill().name(),
				"gained", gain.getGained(),
				"xp", gain.getXp(),
				"level", gain.getLevel()),
				xpLine(gain));
		}
	}

	private void updatePendingXpView()
	{
		if (login == null || !config.sendXp())
		{
			pendingXpView = Collections.emptyList();
			return;
		}
		List<String> lines = new ArrayList<>();
		for (XpTracker.Gain gain : xpTracker.peek())
		{
			lines.add(xpLine(gain));
		}
		pendingXpView = Collections.unmodifiableList(lines);
	}

	private static String xpLine(XpTracker.Gain gain)
	{
		return String.format("%s +%,d XP", gain.getSkill().getName(), gain.getGained());
	}

	// ---- loot ----

	@Subscribe
	public void onNpcLootReceived(NpcLootReceived event)
	{
		NPC npc = event.getNpc();
		emitLoot(LiveEvent.data(
			"kind", "NPC",
			"name", npc.getName(),
			"id", npc.getId(),
			"combatLevel", npc.getCombatLevel()), event.getItems());
	}

	@Subscribe
	public void onPlayerLootReceived(PlayerLootReceived event)
	{
		// never the opponent's name
		emitLoot(LiveEvent.data("kind", "PLAYER", "name", "PvP"), event.getItems());
	}

	@Subscribe
	public void onLootReceived(LootReceived event)
	{
		LootRecordType type = event.getType();
		// NPC and PLAYER loot arrive through the events above; skip them here to avoid double counting
		if (type != LootRecordType.EVENT && type != LootRecordType.PICKPOCKET && type != LootRecordType.UNKNOWN)
		{
			return;
		}
		emitLoot(LiveEvent.data("kind", type.name(), "name", event.getName()), event.getItems());
	}

	private void emitLoot(Map<String, Object> source, Collection<ItemStack> stacks)
	{
		if (login == null || !config.sendLoot() || stacks == null || stacks.isEmpty())
		{
			return;
		}
		Map<Integer, Long> quantities = new LinkedHashMap<>();
		for (ItemStack stack : stacks)
		{
			quantities.merge(itemManager.canonicalize(stack.getId()), (long) stack.getQuantity(), Long::sum);
		}

		List<Map<String, Object>> items = new ArrayList<>();
		long total = 0;
		for (Map.Entry<Integer, Long> entry : quantities.entrySet())
		{
			int id = entry.getKey();
			long quantity = entry.getValue();
			if (quantity <= 0)
			{
				continue;
			}
			ItemComposition composition = itemManager.getItemComposition(id);
			long gePrice = itemManager.getItemPrice(id);
			total += gePrice * quantity;
			items.add(LiveEvent.data(
				"id", id,
				"name", composition.getName(),
				"quantity", quantity,
				"gePrice", gePrice,
				"haPrice", composition.getHaPrice()));
		}
		if (items.isEmpty() || total < config.lootMinValue())
		{
			return;
		}
		emit("LOOT", LiveEvent.data("source", source, "items", items, "totalGePrice", total),
			String.format("Loot from %s (%,d gp)", source.get("name"), total),
			total >= config.instantLootValue());
	}

	// ---- chat based events ----

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		Login s = login;
		ChatMessageType type = event.getType();
		if (s == null)
		{
			return;
		}
		if (type == ChatMessageType.MESBOX)
		{
			// diary completions arrive as a message box
			ChatPatterns.Diary diary = ChatPatterns.diary(Text.removeTags(event.getMessage()));
			if (diary != null && config.sendDiaries())
			{
				emit("ACHIEVEMENT_DIARY", LiveEvent.data("area", diary.getArea(), "difficulty", diary.getDifficulty()),
					"Diary: " + diary.getArea() + " " + diary.getDifficulty().toLowerCase());
			}
			return;
		}
		if (type != ChatMessageType.GAMEMESSAGE && type != ChatMessageType.SPAM)
		{
			return;
		}
		String message = Text.removeTags(event.getMessage());

		ChatPatterns.KillCount kc = ChatPatterns.killCount(message);
		if (kc != null)
		{
			if (pendingKc != null)
			{
				emitKillCount(pendingKc);
			}
			pendingKc = new PendingKillCount(kc, s.tick);
			if (pendingDuration != null && pendingDurationTick >= s.tick - 1)
			{
				pendingKc.duration = pendingDuration;
			}
			pendingDuration = null;
			return;
		}

		ChatPatterns.Duration duration = ChatPatterns.duration(message);
		if (duration != null)
		{
			if (pendingKc != null && pendingKc.duration == null)
			{
				pendingKc.duration = duration;
			}
			else
			{
				pendingDuration = duration;
				pendingDurationTick = s.tick;
			}
			return;
		}

		if (type != ChatMessageType.GAMEMESSAGE)
		{
			return;
		}

		String collectionItem = ChatPatterns.collectionLogItem(message);
		if (collectionItem != null)
		{
			if (config.sendCollectionLog())
			{
				emit("COLLECTION_LOG", LiveEvent.data("itemName", collectionItem, "itemId", resolveItemId(collectionItem)),
					"Collection log: " + collectionItem);
			}
			return;
		}

		ChatPatterns.Pet pet = ChatPatterns.pet(message);
		if (pet != null)
		{
			if (pendingPet != null)
			{
				emitPet(pendingPet);
			}
			pendingPet = new PendingPet(pet, s.tick);
			if (lastUntradeable != null && s.tick - lastUntradeableTick <= PET_NAME_WINDOW_TICKS)
			{
				pendingPet.name = lastUntradeable;
			}
			return;
		}

		String untradeable = ChatPatterns.untradeableDrop(message);
		if (untradeable != null)
		{
			lastUntradeable = untradeable;
			lastUntradeableTick = s.tick;
			if (pendingPet != null && pendingPet.name == null && s.tick - pendingPet.tick <= PET_NAME_WINDOW_TICKS)
			{
				pendingPet.name = untradeable;
			}
			return;
		}

		ChatPatterns.CombatTask combatTask = ChatPatterns.combatTask(message);
		if (combatTask != null)
		{
			if (config.sendCombatAchievements())
			{
				emit("COMBAT_ACHIEVEMENT", LiveEvent.data(
					"tier", combatTask.getTier(),
					"task", combatTask.getTask(),
					"points", combatTask.getPoints()),
					"Combat task: " + combatTask.getTask());
			}
			return;
		}

		ChatPatterns.Clue clue = ChatPatterns.clue(message);
		if (clue != null)
		{
			if (config.sendClues())
			{
				emit("CLUE", LiveEvent.data("tier", clue.getTier(), "count", clue.getCount()),
					String.format("Clue: %s (%,d done)", clue.getTier().toLowerCase(), clue.getCount()));
			}
			return;
		}

		String slayerBoss = ChatPatterns.slayerBoss(message);
		if (slayerBoss != null)
		{
			lastSlayerBoss = slayerBoss;
			lastSlayerBossTick = s.tick;
			return;
		}

		ChatPatterns.SlayerTask slayerTask = ChatPatterns.slayerTask(message);
		if (slayerTask != null)
		{
			if (pendingSlayer != null)
			{
				emitSlayer(pendingSlayer, null);
			}
			// a boss task's message says "Bosses"; the boss bonus message just before names it
			boolean boss = lastSlayerBoss != null && s.tick - lastSlayerBossTick <= PET_NAME_WINDOW_TICKS;
			pendingSlayer = new PendingSlayer(boss ? lastSlayerBoss : slayerTask.getMonster(), slayerTask.getKilled(), s.tick);
			lastSlayerBoss = null;
			return;
		}

		ChatPatterns.SlayerTotal slayerTotal = pendingSlayer == null ? null : ChatPatterns.slayerTotal(message);
		if (slayerTotal != null)
		{
			emitSlayer(pendingSlayer, slayerTotal);
			pendingSlayer = null;
			return;
		}

		String quest = ChatPatterns.questCompleted(message);
		if (quest != null && config.sendQuests())
		{
			// read quest points next tick, once the varp has updated
			pendingQuests.add(quest);
		}
	}

	private Integer resolveItemId(String name)
	{
		for (ItemPrice price : itemManager.search(name))
		{
			if (price.getName().equalsIgnoreCase(name))
			{
				return price.getId();
			}
		}
		return null;
	}

	private void flushPendingChat(boolean force)
	{
		Login s = login;
		int tick = s == null ? Integer.MAX_VALUE : s.tick;
		if (pendingKc != null && (force || tick > pendingKc.tick + 1))
		{
			emitKillCount(pendingKc);
			pendingKc = null;
		}
		if (pendingPet != null && (force || tick > pendingPet.tick + PET_NAME_WINDOW_TICKS))
		{
			emitPet(pendingPet);
			pendingPet = null;
		}
		if (pendingSlayer != null && (force || tick > pendingSlayer.tick + PET_NAME_WINDOW_TICKS))
		{
			// the task count message never came; send what we have
			emitSlayer(pendingSlayer, null);
			pendingSlayer = null;
		}
	}

	private void flushPendingQuests()
	{
		if (pendingQuests.isEmpty())
		{
			return;
		}
		int questPoints = client.getVarpValue(VarPlayerID.QP);
		for (String quest : pendingQuests)
		{
			emit("QUEST", LiveEvent.data("name", quest, "questPoints", questPoints), "Quest: " + quest);
		}
		pendingQuests.clear();
	}

	private void clearPendingChat()
	{
		pendingKc = null;
		pendingDuration = null;
		pendingPet = null;
		lastUntradeable = null;
		pendingQuests.clear();
		pendingSlayer = null;
		lastSlayerBoss = null;
		lastTargetName = null;
		lastTargetTick = 0;
	}

	private void emitKillCount(PendingKillCount p)
	{
		if (!config.sendKillCount())
		{
			return;
		}
		ChatPatterns.Duration d = p.duration;
		emit("KILL_COUNT", LiveEvent.data(
			"name", p.kc.getName(),
			"count", p.kc.getCount(),
			"timeMs", d == null ? null : d.getTimeMs(),
			"personalBest", d == null ? null : d.isPersonalBest()),
			String.format("Kill count: %s %,d", p.kc.getName(), p.kc.getCount()));
	}

	private void emitSlayer(PendingSlayer p, ChatPatterns.SlayerTotal total)
	{
		if (!config.sendSlayerTasks())
		{
			return;
		}
		emit("SLAYER_TASK", LiveEvent.data(
			"monster", p.monster,
			"killed", p.killed,
			"tasksCompleted", total == null ? null : total.getTasksCompleted(),
			"points", total == null ? null : total.getPoints()),
			String.format("Slayer task: %,d %s", p.killed, p.monster));
	}

	private void emitPet(PendingPet p)
	{
		if (!config.sendPets())
		{
			return;
		}
		emit("PET", LiveEvent.data(
			"name", p.name,
			"duplicate", p.pet.isDuplicate(),
			"backpack", p.pet.isBackpack()),
			p.name == null ? "Pet" : "Pet: " + p.name);
	}

	// ---- deaths ----

	@Subscribe
	public void onActorDeath(ActorDeath event)
	{
		Login s = login;
		if (s == null || event.getActor() != client.getLocalPlayer() || !config.sendDeaths())
		{
			return;
		}
		boolean hasKiller = lastTargetTick > 0 && s.tick - lastTargetTick <= KILLER_MEMORY_TICKS;
		boolean pvp = hasKiller && lastTargetIsPlayer;
		// for PvP only the kind is sent, never the other player's name
		Map<String, Object> killer = !hasKiller ? null
			: pvp ? LiveEvent.data("kind", "PLAYER")
			: LiveEvent.data("kind", "NPC", "name", lastTargetName);
		emit("DEATH", LiveEvent.data("killer", killer, "pvp", pvp),
			pvp ? "Death (PvP)" : hasKiller ? "Death to " + lastTargetName : "Death");
	}

	// ---- queueing ----

	private void emit(String type, Map<String, Object> data, String summary)
	{
		emit(type, data, summary, URGENT_TYPES.contains(type));
	}

	private void emit(String type, Map<String, Object> data, String summary, boolean urgent)
	{
		Login s = login;
		if (s == null || sender == null)
		{
			return;
		}
		sender.enqueue(new LiveEvent(type, System.currentTimeMillis(), data, s.account, summary, urgent));
	}
}
