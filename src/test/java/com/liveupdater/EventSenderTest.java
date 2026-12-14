package com.liveupdater;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class EventSenderTest
{
	private static final AccountInfo ACCOUNT = new AccountInfo("-4711237890123456789", "Zezima", "NORMAL");
	private static final AccountInfo OTHER = new AccountInfo("123", "Alt", "IRONMAN");
	private static final String URL = "https://receiver.test/osrs/";

	private final Gson gson = new Gson();
	private final AtomicLong clock = new AtomicLong(1_700_000_000_000L);
	private FakeReceiver receiver;
	private EventSender sender;

	/**
	 * Answers each request with the next queued status code (202 once the queue is empty) and records it.
	 */
	private static final class FakeReceiver implements Interceptor
	{
		private final Deque<Integer> codes = new ArrayDeque<>();
		private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
		private final List<byte[]> bodies = Collections.synchronizedList(new ArrayList<>());

		@Override
		public Response intercept(Chain chain) throws IOException
		{
			Request request = chain.request();
			requests.add(request);
			Buffer buffer = new Buffer();
			if (request.body() != null)
			{
				request.body().writeTo(buffer);
			}
			bodies.add(buffer.readByteArray());
			Integer next = codes.poll();
			int code = next == null ? 202 : next;
			String body = code == 202 ? "{\"accepted\":1,\"duplicates\":0,\"rejected\":[]}" : "{\"error\":{\"code\":\"x\",\"message\":\"y\"}}";
			Response.Builder response = new Response.Builder()
				.request(request)
				.protocol(Protocol.HTTP_1_1)
				.code(code)
				.message("test")
				.body(ResponseBody.create(MediaType.parse("application/json"), body));
			if (code == 429)
			{
				response.header("Retry-After", "30");
			}
			return response.build();
		}

		JsonObject json(int index) throws IOException
		{
			byte[] bytes = bodies.get(index);
			if ("gzip".equals(requests.get(index).header("Content-Encoding")))
			{
				try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes)))
				{
					bytes = in.readAllBytes();
				}
			}
			return new Gson().fromJson(new String(bytes, "UTF-8"), JsonObject.class);
		}
	}

	@Before
	public void setUp()
	{
		receiver = new FakeReceiver();
		OkHttpClient http = new OkHttpClient.Builder().addInterceptor(receiver).build();
		sender = new EventSender(http, gson, "1.0.0", "1.13.10", clock::get);
		sender.updateConfig(true, URL, "secret-token");
	}

	@After
	public void tearDown()
	{
		sender.stop();
	}

	private LiveEvent event(AccountInfo account, String padding)
	{
		return new LiveEvent("XP", clock.get(),
			LiveEvent.data("skill", "SLAYER", "gained", 10, "xp", 100, "level", 2, "pad", padding), account,
			"Slayer +10 XP", false);
	}

	private LiveEvent urgentEvent()
	{
		return new LiveEvent("PET", clock.get(), LiveEvent.data("name", "Vorki", "duplicate", false, "backpack", false),
			ACCOUNT, "Pet: Vorki", true);
	}

	/**
	 * Runs one send check at the current fake time and waits for the sender thread to finish it.
	 */
	private void tick() throws Exception
	{
		sender.tickNow();
		status();
	}

	private void assertRequestsStay(int expected) throws Exception
	{
		Thread.sleep(200);
		assertEquals(expected, receiver.requests.size());
	}

	private void enqueue(int count, AccountInfo account, String padding)
	{
		for (int i = 0; i < count; i++)
		{
			sender.enqueue(event(account, padding));
		}
	}

	private void flush() throws Exception
	{
		sender.flushNow().get(5, TimeUnit.SECONDS);
	}

	private SyncStatus status() throws Exception
	{
		return sender.statusAsync().get(5, TimeUnit.SECONDS);
	}

	private void awaitAccepted(long accepted) throws Exception
	{
		long deadline = System.currentTimeMillis() + 5_000;
		while (status().getAccepted() < accepted)
		{
			assertTrue("timed out waiting for a request", System.currentTimeMillis() < deadline);
			Thread.sleep(20);
		}
	}

	@Test
	public void sendsContractHeadersAndEnvelope() throws Exception
	{
		enqueue(3, ACCOUNT, null);
		flush();

		assertEquals(1, receiver.requests.size());
		Request request = receiver.requests.get(0);
		assertEquals("https://receiver.test/osrs/v1/events", request.url().toString());
		assertEquals("POST", request.method());
		assertEquals("Bearer secret-token", request.header("Authorization"));
		assertEquals("2", request.header("X-Schema-Version"));
		assertEquals("live-updater/1.0.0", request.header("User-Agent"));
		assertEquals("application/json", request.body().contentType().toString());
		assertNull(request.header("Content-Encoding"));

		JsonObject body = receiver.json(0);
		assertEquals(2, body.get("schemaVersion").getAsInt());
		assertEquals(request.header("Idempotency-Key"), body.get("batchId").getAsString());
		assertTrue(body.get("sentAt").getAsLong() > 0);
		assertEquals("live-updater", body.getAsJsonObject("client").get("plugin").getAsString());
		assertEquals("1.13.10", body.getAsJsonObject("client").get("runeliteVersion").getAsString());
		JsonObject account = body.getAsJsonObject("account");
		assertEquals(ACCOUNT.getAccountId(), account.get("accountId").getAsString());
		assertFalse("the raw account hash is never sent", account.has("accountHash"));

		JsonArray events = body.getAsJsonArray("events");
		assertEquals(3, events.size());
		JsonObject first = events.get(0).getAsJsonObject();
		assertNotNull(first.get("eventId"));
		assertEquals("XP", first.get("type").getAsString());
		assertFalse("no world", first.has("world"));
		assertFalse("no session", first.has("sessionId"));
		assertFalse("no tick", first.has("tick"));
		assertFalse("summary is local only", first.has("summary"));
		assertFalse("account must not leak into events", first.has("account"));
		assertFalse("null optional fields are omitted", first.getAsJsonObject("data").has("pad"));

		SyncStatus status = status();
		assertEquals("Ready", status.getStatusLine());
		assertEquals(1, status.getAccepted());
		assertEquals(0, status.getQueueDepth());
	}

	@Test
	public void gzipsBodiesOverOneKilobyte() throws Exception
	{
		enqueue(20, ACCOUNT, "x");
		flush();
		assertEquals("gzip", receiver.requests.get(0).header("Content-Encoding"));
		assertEquals(20, receiver.json(0).getAsJsonArray("events").size());
	}

	@Test
	public void batchesAreCappedAt500Events() throws Exception
	{
		enqueue(1_200, ACCOUNT, null);
		flush();
		assertEquals(3, receiver.requests.size());
		assertEquals(500, receiver.json(0).getAsJsonArray("events").size());
		assertEquals(500, receiver.json(1).getAsJsonArray("events").size());
		assertEquals(200, receiver.json(2).getAsJsonArray("events").size());
	}

	@Test
	public void bodiesAreSplitToStayUnder256Kb() throws Exception
	{
		StringBuilder pad = new StringBuilder();
		for (int i = 0; i < 1_000; i++)
		{
			pad.append('x');
		}
		enqueue(400, ACCOUNT, pad.toString());
		flush();
		assertTrue(receiver.requests.size() > 1);
		int total = 0;
		for (int i = 0; i < receiver.requests.size(); i++)
		{
			JsonObject body = receiver.json(i);
			assertTrue(gson.toJson(body).length() <= EventSender.MAX_BODY_BYTES);
			total += body.getAsJsonArray("events").size();
		}
		assertEquals(400, total);
	}

	@Test
	public void batchesNeverMixAccounts() throws Exception
	{
		enqueue(2, ACCOUNT, null);
		enqueue(2, OTHER, null);
		flush();
		assertEquals(2, receiver.requests.size());
		assertEquals(ACCOUNT.getAccountId(), receiver.json(0).getAsJsonObject("account").get("accountId").getAsString());
		assertEquals(OTHER.getAccountId(), receiver.json(1).getAsJsonObject("account").get("accountId").getAsString());
	}

	@Test
	public void status413SplitsWithNewBatchIdsAndSameEventIds() throws Exception
	{
		receiver.codes.add(413);
		enqueue(10, ACCOUNT, null);
		flush();

		assertEquals(3, receiver.requests.size());
		Set<String> batchIds = new HashSet<>();
		Set<String> original = new HashSet<>();
		Set<String> resent = new HashSet<>();
		for (int i = 0; i < 3; i++)
		{
			JsonObject body = receiver.json(i);
			batchIds.add(body.get("batchId").getAsString());
			for (JsonElement e : body.getAsJsonArray("events"))
			{
				(i == 0 ? original : resent).add(e.getAsJsonObject().get("eventId").getAsString());
			}
		}
		assertEquals(3, batchIds.size());
		assertEquals(5, receiver.json(1).getAsJsonArray("events").size());
		assertEquals(original, resent);
	}

	@Test
	public void serverErrorRetriesSameBatchId() throws Exception
	{
		receiver.codes.add(503);
		enqueue(2, ACCOUNT, null);
		flush();
		assertEquals(1, receiver.requests.size());
		assertTrue(status().getStatusLine().startsWith("Retrying"));

		flush();
		assertEquals(2, receiver.requests.size());
		assertEquals(receiver.requests.get(0).header("Idempotency-Key"), receiver.requests.get(1).header("Idempotency-Key"));
		assertEquals("Ready", status().getStatusLine());
	}

	@Test
	public void status401PausesUntilTokenChanges() throws Exception
	{
		receiver.codes.add(401);
		enqueue(1, ACCOUNT, null);
		flush();
		assertEquals("Paused: token rejected", status().getStatusLine());

		enqueue(1, ACCOUNT, null);
		flush();
		assertEquals("no sends while paused", 1, receiver.requests.size());
		assertEquals(2, status().getQueueDepth());

		sender.updateConfig(true, URL, "new-token");
		flush();
		// the rejected batch is resent unchanged, then the event queued while paused
		assertEquals(3, receiver.requests.size());
		assertEquals("Bearer new-token", receiver.requests.get(1).header("Authorization"));
		assertEquals(receiver.requests.get(0).header("Idempotency-Key"), receiver.requests.get(1).header("Idempotency-Key"));
		assertEquals(0, status().getQueueDepth());
	}

	@Test
	public void status422PausesForPluginUpdate() throws Exception
	{
		receiver.codes.add(422);
		enqueue(1, ACCOUNT, null);
		flush();
		assertEquals("Paused: update plugin", status().getStatusLine());
	}

	@Test
	public void status429WaitsForRetryAfter() throws Exception
	{
		receiver.codes.add(429);
		enqueue(1, ACCOUNT, null);
		flush();
		SyncStatus status = status();
		assertEquals("Paused: rate limited", status.getStatusLine());
		assertEquals("Next attempt in 30 s", status.getDetail());
	}

	@Test
	public void status415RetriesOnceWithoutGzipThenDrops() throws Exception
	{
		receiver.codes.add(415);
		receiver.codes.add(415);
		enqueue(20, ACCOUNT, "x");
		flush();
		assertEquals(2, receiver.requests.size());
		assertEquals("gzip", receiver.requests.get(0).header("Content-Encoding"));
		assertNull(receiver.requests.get(1).header("Content-Encoding"));
		assertEquals(0, status().getQueueDepth());
	}

	@Test
	public void status400DropsBatch() throws Exception
	{
		receiver.codes.add(400);
		enqueue(1, ACCOUNT, null);
		flush();
		flush();
		assertEquals(1, receiver.requests.size());
		assertEquals(0, status().getQueueDepth());
	}

	@Test
	public void disabledSendsNothingAndClearsQueue() throws Exception
	{
		enqueue(3, ACCOUNT, null);
		sender.updateConfig(false, URL, "secret-token");
		flush();
		assertEquals(0, receiver.requests.size());
		assertEquals("Off", status().getStatusLine());
		assertEquals(0, status().getQueueDepth());
	}

	@Test
	public void bufferDropsOldestBeyondCap() throws Exception
	{
		sender.updateConfig(true, "", "");
		enqueue(EventSender.BUFFER_CAP + 7, ACCOUNT, null);
		SyncStatus status = status();
		assertEquals(EventSender.BUFFER_CAP, status.getQueueDepth());
		assertEquals(7, status.getDropped());
		assertEquals("Not configured", status.getStatusLine());
	}

	@Test
	public void regularEventsWait30SecondsAfterARequest() throws Exception
	{
		enqueue(1, ACCOUNT, null);
		tick();
		awaitAccepted(1);

		enqueue(1, ACCOUNT, null);
		clock.addAndGet(29_000);
		tick();
		assertRequestsStay(1);
		assertEquals(1, status().getNextSendSeconds());

		clock.addAndGet(1_000);
		tick();
		awaitAccepted(2);
		assertEquals(-1, status().getNextSendSeconds());
	}

	@Test
	public void urgentEventsGoOutAfterTwoSecondsWithEverythingQueued() throws Exception
	{
		enqueue(1, ACCOUNT, null);
		tick();
		awaitAccepted(1);

		clock.addAndGet(10_000);
		enqueue(2, ACCOUNT, null);
		sender.enqueue(urgentEvent());
		tick();
		assertRequestsStay(1);

		clock.addAndGet(1_000);
		sender.enqueue(urgentEvent());
		clock.addAndGet(1_000);
		tick();
		awaitAccepted(2);
		assertEquals("the second pet and the queued XP share the request", 4,
			receiver.json(1).getAsJsonArray("events").size());
	}

	@Test
	public void urgentRequestsAreAtLeast5SecondsApart() throws Exception
	{
		sender.enqueue(urgentEvent());
		clock.addAndGet(2_000);
		tick();
		awaitAccepted(1);

		sender.enqueue(urgentEvent());
		clock.addAndGet(2_000);
		tick();
		assertRequestsStay(1);
		assertEquals("5 s after the first request", 3, status().getNextSendSeconds());

		clock.addAndGet(3_000);
		tick();
		awaitAccepted(2);
	}

	@Test
	public void syncNowSendsWithin5SecondsOfTheLastRequest() throws Exception
	{
		enqueue(1, ACCOUNT, null);
		tick();
		awaitAccepted(1);

		enqueue(1, ACCOUNT, null);
		clock.addAndGet(3_000);
		sender.syncNow();
		assertRequestsStay(1);

		clock.addAndGet(2_000);
		tick();
		awaitAccepted(2);

		sender.syncNow();
		assertRequestsStay(2);
	}

	@Test
	public void beforeSendHookEventsGoInTheSameRequest() throws Exception
	{
		sender.setBeforeSend(done ->
		{
			sender.enqueue(event(ACCOUNT, null));
			done.run();
		});
		sender.enqueue(urgentEvent());
		clock.addAndGet(2_000);
		tick();
		awaitAccepted(1);
		assertEquals(1, receiver.requests.size());
		assertEquals("held XP rides with the pet", 2, receiver.json(0).getAsJsonArray("events").size());
	}

	@Test
	public void requestSendWaitsForTheRegularGapThenSendsHeldXp() throws Exception
	{
		List<Integer> hookCalls = Collections.synchronizedList(new ArrayList<>());
		sender.setBeforeSend(done ->
		{
			hookCalls.add(1);
			if (hookCalls.size() == 2)
			{
				sender.enqueue(event(ACCOUNT, null));
			}
			done.run();
		});
		enqueue(1, ACCOUNT, null);
		tick();
		awaitAccepted(1);

		sender.requestSend();
		clock.addAndGet(10_000);
		tick();
		assertRequestsStay(1);
		assertEquals(20, status().getNextSendSeconds());

		clock.addAndGet(20_000);
		tick();
		awaitAccepted(2);
		assertEquals(2, hookCalls.size());
	}

	@Test
	public void requestSendWithNothingHeldSendsNothing() throws Exception
	{
		sender.requestSend();
		tick();
		assertRequestsStay(0);
		assertEquals(-1, status().getNextSendSeconds());
	}

	@Test
	public void statusListsQueuedEventsUpToCap() throws Exception
	{
		sender.updateConfig(true, "", "");
		enqueue(EventSender.MAX_QUEUED_SUMMARIES + 5, ACCOUNT, null);
		SyncStatus status = status();
		assertEquals(EventSender.MAX_QUEUED_SUMMARIES + 5, status.getQueueDepth());
		assertEquals(EventSender.MAX_QUEUED_SUMMARIES, status.getQueued().size());
		assertEquals("Slayer +10 XP", status.getQueued().get(0));
		assertEquals("nothing can be sent while not configured", -1, status.getNextSendSeconds());
	}

	@Test
	public void accountIdIsStableOneWayHash()
	{
		String id = AccountInfo.idFor(-4711237890123456789L);
		assertEquals(64, id.length());
		assertEquals(id, AccountInfo.idFor(-4711237890123456789L));
		assertNotEquals(id, AccountInfo.idFor(-4711237890123456788L));
		assertFalse(id.contains("4711237890123456789"));
	}

	@Test
	public void endpointValidation()
	{
		assertNotNull(EventSender.parseEndpoint("https://example.com/osrs"));
		assertNotNull(EventSender.parseEndpoint("http://localhost:8080"));
		assertNotNull(EventSender.parseEndpoint("http://127.0.0.1:8080/"));
		assertNotNull(EventSender.parseEndpoint("http://[::1]:8080"));
		assertNull(EventSender.parseEndpoint("http://example.com"));
		assertNull(EventSender.parseEndpoint("ftp://example.com"));
		assertNull(EventSender.parseEndpoint(""));
		assertNull(EventSender.parseEndpoint(null));
	}

	@Test
	public void backoffDoublesWithJitterAndCaps()
	{
		for (int i = 0; i < 50; i++)
		{
			long first = EventSender.backoffMs(1);
			assertTrue(first >= 1_600 && first <= 2_400);
			long third = EventSender.backoffMs(3);
			assertTrue(third >= 6_400 && third <= 9_600);
			long capped = EventSender.backoffMs(30);
			assertTrue(capped >= 240_000 && capped <= 360_000);
		}
		assertNotEquals(Long.valueOf(30), EventSender.parseRetryAfter("abc"));
		assertEquals(Long.valueOf(30), EventSender.parseRetryAfter("30"));
	}
}
