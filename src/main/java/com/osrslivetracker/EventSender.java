package com.osrslivetracker;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import java.util.zip.GZIPOutputStream;
import lombok.extern.slf4j.Slf4j;
import okhttp3.CacheControl;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Batches queued events and delivers them to the receiver. All mutable state except the event queue
 * is owned by one single-threaded executor; nothing here touches the game client.
 */
@Slf4j
final class EventSender
{
	static final int SCHEMA_VERSION = 1;
	static final int FLUSH_THRESHOLD = 100;
	static final long FLUSH_INTERVAL_MS = 5_000;
	static final int MAX_BATCH_EVENTS = 500;
	static final int MAX_BODY_BYTES = 256 * 1024;
	static final int GZIP_THRESHOLD_BYTES = 1024;
	static final int BUFFER_CAP = 5_000;
	static final long BASE_BACKOFF_MS = 2_000;
	static final long MAX_BACKOFF_MS = 5 * 60_000;
	private static final MediaType JSON = MediaType.parse("application/json");

	private enum Pause
	{
		TOKEN_REJECTED("Paused: token rejected"),
		UPDATE_PLUGIN("Paused: update plugin");

		private final String label;

		Pause(String label)
		{
			this.label = label;
		}
	}

	private static final class PendingBatch
	{
		private final String batchId = UUID.randomUUID().toString();
		private final List<TrackerEvent> events;
		private final AccountInfo account;
		private boolean noGzip;
		private boolean lastWasGzip;

		private PendingBatch(List<TrackerEvent> events)
		{
			this.events = events;
			// the newest event carries the freshest display name; the hash is the same for all
			this.account = events.get(events.size() - 1).getAccount();
		}
	}

	private final OkHttpClient http;
	private final Gson gson;
	private final Map<String, Object> clientInfo;
	private final String userAgent;
	private final ScheduledExecutorService executor;
	private ScheduledFuture<?> tickFuture;

	// shared with the client thread
	private final ConcurrentLinkedQueue<TrackerEvent> queue = new ConcurrentLinkedQueue<>();
	private final AtomicInteger queued = new AtomicInteger();
	private final AtomicLong dropped = new AtomicLong();
	private volatile Consumer<SyncStatus> statusListener = s -> { };

	// executor thread only
	private boolean enabled;
	private HttpUrl base;
	private String rawUrl = "";
	private String token = "";
	private String configProblem;
	private TrackerEvent carry;
	private final Deque<PendingBatch> ready = new ArrayDeque<>();
	private PendingBatch inFlight;
	private Pause pause;
	private boolean rateLimited;
	private int failures;
	private long nextAttemptAt;
	private long lastFlushAt;
	private long lastSuccessAt;
	private long accepted;
	private long duplicates;
	private long rejected;
	private CompletableFuture<Void> finalFlush;

	EventSender(OkHttpClient okHttpClient, Gson gson, String pluginVersion, String runeliteVersion)
	{
		this.http = okHttpClient.newBuilder()
			.connectTimeout(10, TimeUnit.SECONDS)
			.readTimeout(10, TimeUnit.SECONDS)
			.writeTimeout(10, TimeUnit.SECONDS)
			// a redirected POST can silently become a GET; treat 3xx as a failure instead
			.followRedirects(false)
			.followSslRedirects(false)
			.build();
		this.gson = gson;
		this.clientInfo = TrackerEvent.data(
			"plugin", OsrsLiveTrackerPlugin.PLUGIN_ID,
			"pluginVersion", pluginVersion,
			"runeliteVersion", runeliteVersion);
		this.userAgent = OsrsLiveTrackerPlugin.PLUGIN_ID + "/" + pluginVersion;
		this.executor = Executors.newSingleThreadScheduledExecutor(r ->
		{
			Thread t = new Thread(r, "osrs-live-tracker-sender");
			t.setDaemon(true);
			return t;
		});
	}

	void start()
	{
		tickFuture = executor.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
	}

	/**
	 * Attempts a last flush, then stops the executor after 3 seconds. Never blocks.
	 */
	CompletableFuture<Void> stop()
	{
		CompletableFuture<Void> flush = flushNow();
		if (tickFuture != null)
		{
			tickFuture.cancel(false);
		}
		try
		{
			executor.schedule(executor::shutdownNow, 3, TimeUnit.SECONDS);
		}
		catch (RejectedExecutionException e)
		{
			executor.shutdownNow();
		}
		return flush;
	}

	void setStatusListener(Consumer<SyncStatus> listener)
	{
		statusListener = listener;
	}

	/**
	 * Thread safe. Called from the client thread.
	 */
	void enqueue(TrackerEvent event)
	{
		queue.add(event);
		if (queued.incrementAndGet() > BUFFER_CAP && queue.poll() != null)
		{
			queued.decrementAndGet();
			dropped.incrementAndGet();
		}
	}

	int queueDepth()
	{
		return queued.get();
	}

	void updateConfig(boolean enabled, String url, String token)
	{
		submit(() ->
		{
			String newUrl = url == null ? "" : url.trim();
			String newToken = token == null ? "" : token.trim();
			if (!newUrl.equals(rawUrl) || !newToken.equals(this.token))
			{
				// a new URL or token may fix whatever paused us
				pause = null;
				failures = 0;
				rateLimited = false;
				nextAttemptAt = 0;
			}
			rawUrl = newUrl;
			this.token = newToken;
			this.enabled = enabled;
			base = parseEndpoint(newUrl);
			configProblem = newUrl.isEmpty() ? "Enter an endpoint URL"
				: base == null ? "Endpoint must be https://, or http:// to localhost" : null;
			if (!enabled)
			{
				queue.clear();
				queued.set(0);
				ready.clear();
				carry = null;
				completeFinalFlush();
			}
		});
	}

	/**
	 * Sends everything queued now, ignoring the flush interval and backoff. Completes when the queue is
	 * empty, sending is not possible, or a request fails.
	 */
	CompletableFuture<Void> flushNow()
	{
		CompletableFuture<Void> future = new CompletableFuture<>();
		if (!submit(() ->
		{
			completeFinalFlush();
			finalFlush = future;
			if (inFlight == null)
			{
				if (canSend())
				{
					sendNext();
				}
				else
				{
					completeFinalFlush();
				}
			}
		}))
		{
			future.complete(null);
		}
		return future;
	}

	/**
	 * Status as seen from the sender thread, after any work already submitted.
	 */
	CompletableFuture<SyncStatus> statusAsync()
	{
		CompletableFuture<SyncStatus> future = new CompletableFuture<>();
		if (!submit(() -> future.complete(status())))
		{
			future.completeExceptionally(new IllegalStateException("sender stopped"));
		}
		return future;
	}

	void testConnection(Consumer<String> callback)
	{
		submit(() ->
		{
			if (!enabled || base == null)
			{
				callback.accept("Turn on Send data and set a valid endpoint URL first.");
				return;
			}
			// the client's shared HTTP cache must never answer a connection test
			Request.Builder request = baseRequest(url("v1/ping")).get().cacheControl(CacheControl.FORCE_NETWORK);
			http.newCall(request.build()).enqueue(new Callback()
			{
				@Override
				public void onFailure(Call call, IOException e)
				{
					callback.accept("Could not connect: " + e.getMessage());
				}

				@Override
				public void onResponse(Call call, Response response)
				{
					int code = response.code();
					String body = readBody(response);
					if (code == 200)
					{
						submit(() ->
						{
							pause = null;
							failures = 0;
							nextAttemptAt = 0;
						});
						String label = parseLabel(body);
						callback.accept(label == null || label.isEmpty() ? "OK" : "OK: " + label);
					}
					else if (code == 401 || code == 403)
					{
						callback.accept("Token rejected (HTTP " + code + ")");
					}
					else
					{
						callback.accept("Receiver returned HTTP " + code);
					}
				}
			});
		});
	}

	// ---- executor thread ----

	private void tick()
	{
		try
		{
			long now = System.currentTimeMillis();
			if (inFlight == null && canSend() && now >= nextAttemptAt)
			{
				boolean due = !ready.isEmpty() || carry != null || queued.get() >= FLUSH_THRESHOLD
					|| (queued.get() > 0 && now - lastFlushAt >= FLUSH_INTERVAL_MS);
				if (due)
				{
					sendNext();
				}
			}
			statusListener.accept(status());
		}
		catch (Exception e)
		{
			log.warn("Live tracker sender tick failed", e);
		}
	}

	private boolean canSend()
	{
		return enabled && base != null && pause == null;
	}

	private void sendNext()
	{
		lastFlushAt = System.currentTimeMillis();
		if (ready.isEmpty())
		{
			buildBatches();
		}
		PendingBatch batch = ready.peekFirst();
		if (batch == null)
		{
			completeFinalFlush();
			return;
		}
		send(batch);
	}

	private void buildBatches()
	{
		List<TrackerEvent> events = new ArrayList<>();
		String hash = null;
		while (events.size() < MAX_BATCH_EVENTS)
		{
			TrackerEvent event = carry != null ? carry : queue.poll();
			if (event == null)
			{
				break;
			}
			if (carry == null)
			{
				queued.decrementAndGet();
			}
			carry = null;
			String eventHash = event.getAccount().getAccountHash();
			if (hash != null && !hash.equals(eventHash))
			{
				// a batch never mixes accounts; this event starts the next batch
				carry = event;
				break;
			}
			hash = eventHash;
			events.add(event);
		}
		if (events.isEmpty())
		{
			return;
		}
		for (List<TrackerEvent> part : splitToFit(events, list ->
			serialize(new PendingBatch(list)).length))
		{
			ready.addLast(new PendingBatch(part));
		}
	}

	/**
	 * Halves a list until each part serialises to at most {@link #MAX_BODY_BYTES}.
	 */
	static List<List<TrackerEvent>> splitToFit(List<TrackerEvent> events, ToIntFunction<List<TrackerEvent>> sizer)
	{
		if (events.size() <= 1 || sizer.applyAsInt(events) <= MAX_BODY_BYTES)
		{
			return Collections.singletonList(events);
		}
		int mid = events.size() / 2;
		List<List<TrackerEvent>> parts = new ArrayList<>(splitToFit(new ArrayList<>(events.subList(0, mid)), sizer));
		parts.addAll(splitToFit(new ArrayList<>(events.subList(mid, events.size())), sizer));
		return parts;
	}

	private byte[] serialize(PendingBatch batch)
	{
		Map<String, Object> payload = TrackerEvent.data(
			"schemaVersion", SCHEMA_VERSION,
			"batchId", batch.batchId,
			"sentAt", System.currentTimeMillis(),
			"client", clientInfo,
			"account", batch.account,
			"events", batch.events);
		return gson.toJson(payload).getBytes(StandardCharsets.UTF_8);
	}

	private void send(PendingBatch batch)
	{
		byte[] json = serialize(batch);
		boolean gzip = !batch.noGzip && json.length > GZIP_THRESHOLD_BYTES;
		byte[] body = json;
		if (gzip)
		{
			try
			{
				body = gzip(json);
			}
			catch (IOException e)
			{
				gzip = false;
			}
		}
		batch.lastWasGzip = gzip;

		Request.Builder request = baseRequest(url("v1/events"))
			.post(RequestBody.create(JSON, body))
			.header("Idempotency-Key", batch.batchId);
		if (gzip)
		{
			request.header("Content-Encoding", "gzip");
		}

		inFlight = batch;
		log.debug("Sending batch {} with {} events ({} bytes)", batch.batchId, batch.events.size(), body.length);
		http.newCall(request.build()).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("Batch {} failed: {}", batch.batchId, e.getMessage());
				submit(() -> onResult(batch, -1, "", null));
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				int code = response.code();
				String retryAfter = response.header("Retry-After");
				String body = readBody(response);
				submit(() -> onResult(batch, code, body, retryAfter));
			}
		});
	}

	private void onResult(PendingBatch batch, int code, String body, String retryAfter)
	{
		inFlight = null;
		long now = System.currentTimeMillis();
		if (code >= 200 && code < 300)
		{
			ready.remove(batch);
			failures = 0;
			rateLimited = false;
			nextAttemptAt = 0;
			lastSuccessAt = now;
			recordCounts(body);
			continueFinalFlush();
			return;
		}

		switch (code)
		{
			case 400:
				ready.remove(batch);
				log.warn("Receiver rejected batch {} as malformed (400); dropped {} events", batch.batchId, batch.events.size());
				continueFinalFlush();
				break;
			case 401:
			case 403:
				pause = Pause.TOKEN_REJECTED;
				completeFinalFlush();
				break;
			case 413:
				ready.remove(batch);
				if (batch.events.size() > 1)
				{
					int mid = batch.events.size() / 2;
					// new batchIds, same eventIds
					ready.addFirst(new PendingBatch(new ArrayList<>(batch.events.subList(mid, batch.events.size()))));
					ready.addFirst(new PendingBatch(new ArrayList<>(batch.events.subList(0, mid))));
				}
				else
				{
					log.warn("Receiver rejected a single-event batch as too large; dropped it");
				}
				continueFinalFlush();
				break;
			case 415:
				if (batch.lastWasGzip && !batch.noGzip)
				{
					batch.noGzip = true;
				}
				else
				{
					ready.remove(batch);
					log.warn("Receiver rejected batch {} content type (415); dropped it", batch.batchId);
				}
				continueFinalFlush();
				break;
			case 422:
				pause = Pause.UPDATE_PLUGIN;
				completeFinalFlush();
				break;
			case 429:
				rateLimited = true;
				Long seconds = parseRetryAfter(retryAfter);
				nextAttemptAt = now + (seconds != null ? seconds * 1000 : backoffMs(++failures));
				completeFinalFlush();
				break;
			default:
				nextAttemptAt = now + backoffMs(++failures);
				completeFinalFlush();
		}
	}

	private void continueFinalFlush()
	{
		if (finalFlush != null)
		{
			if (canSend())
			{
				sendNext();
			}
			else
			{
				completeFinalFlush();
			}
		}
	}

	private void completeFinalFlush()
	{
		if (finalFlush != null)
		{
			finalFlush.complete(null);
			finalFlush = null;
		}
	}

	private void recordCounts(String body)
	{
		try
		{
			JsonObject json = gson.fromJson(body, JsonObject.class);
			if (json == null)
			{
				return;
			}
			if (json.has("accepted"))
			{
				accepted += json.get("accepted").getAsLong();
			}
			if (json.has("duplicates"))
			{
				duplicates += json.get("duplicates").getAsLong();
			}
			if (json.has("rejected") && json.get("rejected").isJsonArray())
			{
				int count = json.getAsJsonArray("rejected").size();
				rejected += count;
				if (count > 0)
				{
					log.debug("Receiver rejected {} events: {}", count, json.get("rejected"));
				}
			}
		}
		catch (JsonParseException | IllegalStateException | UnsupportedOperationException e)
		{
			log.debug("Could not parse receiver response", e);
		}
	}

	private SyncStatus status()
	{
		long now = System.currentTimeMillis();
		String line;
		String detail = null;
		if (!enabled)
		{
			line = "Off";
		}
		else if (base == null)
		{
			line = "Not configured";
			detail = configProblem;
		}
		else if (pause != null)
		{
			line = pause.label;
		}
		else if (rateLimited && now < nextAttemptAt)
		{
			line = "Paused: rate limited";
			detail = "Next attempt in " + secondsUntil(now) + " s";
		}
		else if (failures > 0)
		{
			line = "Retrying (next in " + secondsUntil(now) + " s)";
		}
		else
		{
			line = "Sending";
		}
		int depth = queued.get() + (carry != null ? 1 : 0)
			+ ready.stream().mapToInt(b -> b.events.size()).sum();
		return new SyncStatus(line, detail, lastSuccessAt, accepted, duplicates, rejected, dropped.get(), depth);
	}

	private long secondsUntil(long now)
	{
		return Math.max(0, (nextAttemptAt - now + 999) / 1000);
	}

	// ---- helpers ----

	private boolean submit(Runnable task)
	{
		try
		{
			executor.execute(() ->
			{
				try
				{
					task.run();
				}
				catch (Exception e)
				{
					log.warn("Live tracker sender task failed", e);
				}
			});
			return true;
		}
		catch (RejectedExecutionException e)
		{
			return false;
		}
	}

	private Request.Builder baseRequest(HttpUrl url)
	{
		Request.Builder request = new Request.Builder()
			.url(url)
			.header("User-Agent", userAgent)
			.header("X-Schema-Version", String.valueOf(SCHEMA_VERSION));
		if (!token.isEmpty())
		{
			request.header("Authorization", "Bearer " + token);
		}
		return request;
	}

	private HttpUrl url(String path)
	{
		HttpUrl.Builder builder = base.newBuilder();
		List<String> segments = base.pathSegments();
		if (!segments.isEmpty() && segments.get(segments.size() - 1).isEmpty())
		{
			builder.removePathSegment(segments.size() - 1);
		}
		return builder.addPathSegments(path).build();
	}

	/**
	 * Returns the parsed URL if it is https://, or http:// to a loopback host; otherwise null.
	 */
	static HttpUrl parseEndpoint(String raw)
	{
		if (raw == null || raw.trim().isEmpty())
		{
			return null;
		}
		HttpUrl url = HttpUrl.parse(raw.trim());
		if (url == null)
		{
			return null;
		}
		if (url.isHttps())
		{
			return url;
		}
		String host = url.host();
		boolean loopback = host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1");
		return loopback ? url : null;
	}

	static long backoffMs(int failures)
	{
		long delay = BASE_BACKOFF_MS << Math.min(Math.max(failures - 1, 0), 20);
		delay = Math.min(delay, MAX_BACKOFF_MS);
		double jitter = 0.8 + ThreadLocalRandom.current().nextDouble() * 0.4;
		return (long) (delay * jitter);
	}

	static Long parseRetryAfter(String header)
	{
		if (header == null)
		{
			return null;
		}
		try
		{
			return Math.max(0, Long.parseLong(header.trim()));
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	private String parseLabel(String body)
	{
		try
		{
			JsonObject json = gson.fromJson(body, JsonObject.class);
			return json != null && json.has("label") && !json.get("label").isJsonNull()
				? json.get("label").getAsString() : null;
		}
		catch (JsonParseException | IllegalStateException | UnsupportedOperationException e)
		{
			return null;
		}
	}

	private static String readBody(Response response)
	{
		try (ResponseBody body = response.body())
		{
			return body == null ? "" : body.string();
		}
		catch (IOException e)
		{
			return "";
		}
	}

	private static byte[] gzip(byte[] data) throws IOException
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream(data.length / 4);
		try (GZIPOutputStream gz = new GZIPOutputStream(out))
		{
			gz.write(data);
		}
		return out.toByteArray();
	}
}
