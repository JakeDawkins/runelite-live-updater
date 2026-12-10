package com.osrslivetracker;

import com.google.gson.Gson;
import com.google.inject.Provides;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
	name = "OSRS Live Tracker",
	description = "Sends your own XP, loot, kill counts and more to a server you configure",
	tags = {"xp", "loot", "tracker", "sync", "api", "webhook"}
)
public class OsrsLiveTrackerPlugin extends Plugin
{
	static final String PLUGIN_ID = "osrs-live-tracker";
	static final String PLUGIN_VERSION = "1.0.0";

	private static final int FIRST_SNAPSHOT_DELAY_TICKS = 2;
	private static final int SNAPSHOT_INTERVAL_TICKS = 3_000;
	private static final int XP_DRAIN_INTERVAL_TICKS = 8;
	private static final int KILLER_MEMORY_TICKS = 10;
	private static final int PET_NAME_WINDOW_TICKS = 2;
	private static final String[] ACCOUNT_TYPES = {
		"NORMAL", "IRONMAN", "ULTIMATE_IRONMAN", "HARDCORE_IRONMAN",
		"GROUP_IRONMAN", "HARDCORE_GROUP_IRONMAN", "UNRANKED_GROUP_IRONMAN"};

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private OsrsLiveTrackerConfig config;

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
	private Session session;
	private boolean sessionPending;
	private PendingKillCount pendingKc;
	private ChatPatterns.Duration pendingDuration;
	private int pendingDurationTick;
	private PendingPet pendingPet;
	private String lastUntradeable;
	private int lastUntradeableTick;
	private final List<String> pendingQuests = new ArrayList<>();
	private String lastTargetName;
	private boolean lastTargetIsPlayer;
	private int lastTargetTick;

	/**
	 * Fields read when a session ends, which may happen off the client thread, are volatile.
	 */
	private static final class Session
	{
		private final String id = UUID.randomUUID().toString();
		private final long startedAt = System.currentTimeMillis();
		private volatile AccountInfo account;
		private volatile int tick;
		private volatile int world;
		private int nextSnapshotTick = FIRST_SNAPSHOT_DELAY_TICKS;

		private Session(AccountInfo account, int world)
		{
			this.account = account;
			this.world = world;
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
	OsrsLiveTrackerConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(OsrsLiveTrackerConfig.class);
	}

	@Override
	protected void startUp()
	{
		sender = new EventSender(okHttpClient, gson, PLUGIN_VERSION, RuneLiteProperties.getVersion());
		sender.updateConfig(config.syncEnabled(), config.endpointUrl(), config.apiToken());
		sender.start();

		LiveTrackerPanel panel = new LiveTrackerPanel(sender::testConnection);
		sender.setStatusListener(status -> SwingUtilities.invokeLater(() -> panel.update(status)));
		BufferedImage icon = ImageUtil.loadImageResource(getClass(), "icon.png");
		navButton = NavigationButton.builder()
			.tooltip("OSRS Live Tracker")
			.icon(icon)
			.priority(10)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);

		clientThread.invoke(() ->
		{
			if (client.getGameState() == GameState.LOGGED_IN && capturing())
			{
				sessionPending = true;
			}
		});
	}

	@Override
	protected void shutDown()
	{
		try
		{
			endSession("PLUGIN_DISABLED");
		}
		catch (RuntimeException e)
		{
			// the event bus has already unregistered us; a rare overlap with a handler must not block shutdown
			log.debug("Could not queue SESSION_END on shutdown", e);
		}
		session = null;
		sessionPending = false;
		clientToolbar.removeNavigation(navButton);
		sender.stop();
	}

	@Subscribe
	public void onClientShutdown(ClientShutdown event)
	{
		endSession("CLIENT_SHUTDOWN");
		CompletableFuture<Void> flush = sender.flushNow().completeOnTimeout(null, 3, TimeUnit.SECONDS);
		event.waitFor(flush);
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!OsrsLiveTrackerConfig.GROUP.equals(event.getGroup()))
		{
			return;
		}
		sender.updateConfig(config.syncEnabled(), config.endpointUrl(), config.apiToken());
		clientThread.invoke(() ->
		{
			if (!capturing())
			{
				// sync is off: drop the session without queueing anything
				session = null;
				sessionPending = false;
				clearPendingChat();
			}
			else if (session == null && client.getGameState() == GameState.LOGGED_IN)
			{
				sessionPending = true;
			}
		});
	}

	private boolean capturing()
	{
		return config.syncEnabled() && EventSender.parseEndpoint(config.endpointUrl()) != null;
	}

	// ---- session lifecycle ----

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		switch (event.getGameState())
		{
			case LOGGED_IN:
				if (session == null && capturing())
				{
					sessionPending = true;
				}
				break;
			case LOGIN_SCREEN:
				endSession("LOGOUT");
				sessionPending = false;
				break;
			case HOPPING:
				endSession("HOP");
				break;
			case CONNECTION_LOST:
				endSession("DISCONNECT");
				break;
			default:
				break;
		}
	}

	private void tryStartSession()
	{
		long hash = client.getAccountHash();
		Player local = client.getLocalPlayer();
		if (hash == -1 || local == null || local.getName() == null)
		{
			return;
		}
		sessionPending = false;
		session = new Session(new AccountInfo(Long.toString(hash), local.getName(), accountType()), client.getWorld());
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
		emit("SESSION_START", TrackerEvent.data());
	}

	private void endSession(String reason)
	{
		Session ending = session;
		if (ending == null)
		{
			return;
		}
		drainXp();
		flushPendingChat(true);
		emit("SESSION_END", TrackerEvent.data(
			"reason", reason,
			"durationMs", System.currentTimeMillis() - ending.startedAt));
		session = null;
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
		if (sessionPending)
		{
			tryStartSession();
		}
		Session s = session;
		if (s == null)
		{
			return;
		}
		s.tick++;
		s.world = client.getWorld();

		Player local = client.getLocalPlayer();
		Actor target = local == null ? null : local.getInteracting();
		if (target != null && target.getName() != null)
		{
			lastTargetName = Text.removeTags(target.getName());
			lastTargetIsPlayer = target instanceof Player;
			lastTargetTick = s.tick;
		}

		if (s.tick >= s.nextSnapshotTick)
		{
			takeSnapshot(s);
		}
		if (s.tick % XP_DRAIN_INTERVAL_TICKS == 0)
		{
			drainXp();
		}
		flushPendingChat(false);
		flushPendingQuests();
	}

	private void takeSnapshot(Session s)
	{
		if (client.getSkillExperience(Skill.HITPOINTS) <= 0)
		{
			// skills not loaded yet; try again next tick
			return;
		}
		s.nextSnapshotTick = s.tick + SNAPSHOT_INTERVAL_TICKS;

		Player local = client.getLocalPlayer();
		AccountInfo account = s.account;
		if (local != null && local.getName() != null && !local.getName().equals(account.getRsn()))
		{
			s.account = new AccountInfo(account.getAccountHash(), local.getName(), account.getAccountType());
		}

		if (!config.sendSnapshots())
		{
			return;
		}
		Map<String, Object> skills = new LinkedHashMap<>();
		for (Skill skill : trackedSkills())
		{
			skills.put(skill.name(), TrackerEvent.data(
				"xp", client.getSkillExperience(skill),
				"level", client.getRealSkillLevel(skill)));
		}
		emit("STATS_SNAPSHOT", TrackerEvent.data(
			"totalXp", client.getOverallExperience(),
			"totalLevel", client.getTotalLevel(),
			"skills", skills));
	}

	// ---- XP and levels ----

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		if (session == null || "OVERALL".equals(event.getSkill().name()))
		{
			return;
		}
		XpTracker.LevelUp levelUp = xpTracker.onStatChanged(event.getSkill(), event.getXp(), event.getLevel());
		if (levelUp != null && config.sendLevels())
		{
			emit("LEVEL", TrackerEvent.data(
				"skill", levelUp.getSkill().name(),
				"previousLevel", levelUp.getPreviousLevel(),
				"level", levelUp.getLevel(),
				"xp", levelUp.getXp(),
				"totalLevel", client.getTotalLevel()));
		}
	}

	private void drainXp()
	{
		List<XpTracker.Gain> gains = xpTracker.drain();
		if (!config.sendXp())
		{
			return;
		}
		for (XpTracker.Gain gain : gains)
		{
			emit("XP", TrackerEvent.data(
				"skill", gain.getSkill().name(),
				"gained", gain.getGained(),
				"xp", gain.getXp(),
				"level", gain.getLevel()));
		}
	}

	// ---- loot ----

	@Subscribe
	public void onNpcLootReceived(NpcLootReceived event)
	{
		NPC npc = event.getNpc();
		emitLoot(TrackerEvent.data(
			"kind", "NPC",
			"name", npc.getName(),
			"id", npc.getId(),
			"combatLevel", npc.getCombatLevel()), event.getItems());
	}

	@Subscribe
	public void onPlayerLootReceived(PlayerLootReceived event)
	{
		// never the opponent's name
		emitLoot(TrackerEvent.data("kind", "PLAYER", "name", "PvP"), event.getItems());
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
		emitLoot(TrackerEvent.data("kind", type.name(), "name", event.getName()), event.getItems());
	}

	private void emitLoot(Map<String, Object> source, Collection<ItemStack> stacks)
	{
		if (session == null || !config.sendLoot() || stacks == null || stacks.isEmpty())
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
			items.add(TrackerEvent.data(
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
		emit("LOOT", TrackerEvent.data("source", source, "items", items, "totalGePrice", total));
	}

	// ---- chat based events ----

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		Session s = session;
		ChatMessageType type = event.getType();
		if (s == null || (type != ChatMessageType.GAMEMESSAGE && type != ChatMessageType.SPAM))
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
				emit("COLLECTION_LOG", TrackerEvent.data("itemName", collectionItem, "itemId", resolveItemId(collectionItem)));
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
		Session s = session;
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
			emit("QUEST", TrackerEvent.data("name", quest, "questPoints", questPoints));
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
		lastTargetName = null;
	}

	private void emitKillCount(PendingKillCount p)
	{
		if (!config.sendKillCount())
		{
			return;
		}
		ChatPatterns.Duration d = p.duration;
		emit("KILL_COUNT", TrackerEvent.data(
			"name", p.kc.getName(),
			"count", p.kc.getCount(),
			"timeMs", d == null ? null : d.getTimeMs(),
			"personalBest", d == null ? null : d.isPersonalBest()));
	}

	private void emitPet(PendingPet p)
	{
		if (!config.sendPets())
		{
			return;
		}
		emit("PET", TrackerEvent.data(
			"name", p.name,
			"duplicate", p.pet.isDuplicate(),
			"backpack", p.pet.isBackpack()));
	}

	// ---- deaths ----

	@Subscribe
	public void onActorDeath(ActorDeath event)
	{
		Session s = session;
		if (s == null || event.getActor() != client.getLocalPlayer() || !config.sendDeaths())
		{
			return;
		}
		boolean hasKiller = lastTargetName != null && s.tick - lastTargetTick <= KILLER_MEMORY_TICKS;
		Map<String, Object> killer = hasKiller
			? TrackerEvent.data("kind", lastTargetIsPlayer ? "PLAYER" : "NPC", "name", lastTargetName)
			: null;
		emit("DEATH", TrackerEvent.data("killer", killer, "pvp", hasKiller && lastTargetIsPlayer));
	}

	// ---- queueing ----

	private void emit(String type, Map<String, Object> data)
	{
		Session s = session;
		if (s == null || sender == null)
		{
			return;
		}
		sender.enqueue(new TrackerEvent(type, System.currentTimeMillis(), s.tick, s.id, s.world, data, s.account));
	}
}
