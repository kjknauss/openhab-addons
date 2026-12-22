/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.adguardhome.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.adguardhome.internal.AdGuardHomeBindingConstants.*;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.io.Content;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.types.Command;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests connection failures, recovery and restarts of {@link AdGuardHomeHandler} with simulated servers.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
class AdGuardHomeHandlerLifecycleTest {

    private static final long TIMEOUT_MILLIS = 20_000;
    private static final String SERVER = "adguard.local";
    private static final String OTHER_SERVER = "other.local";
    private static final int NEVER_AGAIN = 3600;

    private static final String STATUS_PROTECTED = """
            {"version":"v1.0.0","running":true,"protection_enabled":true,"protection_disabled_duration":0}
            """;
    private static final String STATUS_UNPROTECTED = """
            {"version":"v0.9.0","running":true,"protection_enabled":false,"protection_disabled_duration":0}
            """;

    @FunctionalInterface
    private interface Reply {
        ContentResponse send() throws ExecutionException, InterruptedException;
    }

    private record SentRequest(String host, String endpoint, String body) {
    }

    /** Replies by host and endpoint, for example {@code adguard.local GET /control/status}. */
    private final Map<String, Reply> replies = new ConcurrentHashMap<>();
    private final List<SentRequest> requests = new CopyOnWriteArrayList<>();
    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
    private @Nullable AdGuardHomeHandler handler;

    @BeforeEach
    void setUp() {
        when(callback.isChannelLinked(any())).thenReturn(true);
        reply(SERVER, "GET /control/status", 200, STATUS_PROTECTED);
        reply(OTHER_SERVER, "GET /control/status", 200, STATUS_PROTECTED);
    }

    @AfterEach
    void tearDown() {
        AdGuardHomeHandler handler = this.handler;
        if (handler != null) {
            handler.dispose();
        }
    }

    @Test
    void unreachableServerRecoversWithNextPoll() {
        replies.put(SERVER + " GET /control/status", AdGuardHomeHandlerLifecycleTest::unreachable);
        start(1);
        verifyStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);

        reply(SERVER, "GET /control/status", 200, STATUS_PROTECTED);
        verifyStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE);
    }

    @Test
    void rejectedCredentialsAreConfigurationError() {
        reply(SERVER, "GET /control/status", 401, "");
        start(NEVER_AGAIN);
        verifyStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR);
    }

    @Test
    void lateResponseOfPreviousSessionIsNotPublished() throws InterruptedException {
        AdGuardHomeHandler handler = startOnline();
        PendingReply pending = new PendingReply(() -> response(200, STATUS_UNPROTECTED));
        reply(SERVER, "POST /control/cache_clear", 200, "");
        replies.put(SERVER + " GET /control/status", pending);
        command(handler, CHANNEL_ACTION, new StringType(ACTION_CLEAR_DNS_CACHE));
        pending.awaitRequest();

        restartWithOtherServer(handler);
        pending.releaseAndAwaitHandler();

        verify(callback, never()).stateUpdated(channel(handler, CHANNEL_PROTECTION), OnOffType.OFF);
        verify(callback, never()).statusUpdated(any(), any());
    }

    @Test
    void lateFailureOfPreviousSessionDoesNotChangeStatus() throws InterruptedException {
        AdGuardHomeHandler handler = startOnline();
        PendingReply pending = new PendingReply(AdGuardHomeHandlerLifecycleTest::unreachable);
        replies.put(SERVER + " POST /control/protection", pending);
        command(handler, CHANNEL_PROTECTION, OnOffType.OFF);
        pending.awaitRequest();

        restartWithOtherServer(handler);
        pending.releaseAndAwaitHandler();

        verify(callback, never()).statusUpdated(any(), any());
    }

    @Test
    void lateFailureAfterDisposeDoesNotChangeStatus() throws InterruptedException {
        AdGuardHomeHandler handler = startOnline();
        PendingReply pending = new PendingReply(AdGuardHomeHandlerLifecycleTest::unreachable);
        replies.put(SERVER + " POST /control/protection", pending);
        command(handler, CHANNEL_PROTECTION, OnOffType.OFF);
        pending.awaitRequest();

        handler.dispose();
        clearInvocations(callback);
        pending.releaseAndAwaitHandler();

        verify(callback, never()).statusUpdated(any(), any());
    }

    @Test
    void globalSettingsAreCopiedToClient() {
        replyClientOnGlobalSettings("{\"enabled\":true}");
        AdGuardHomeHandler handler = startOnline();
        await(() -> handler.getThing().getChannel("client-tablet-safe-browsing") != null);
        reply(SERVER, "POST /control/clients/update", 200, "");

        command(handler, "client-tablet-safe-browsing", OnOffType.ON);

        await(() -> !clientUpdates().isEmpty());
        JsonObject data = JsonParser.parseString(clientUpdates().getFirst().body()).getAsJsonObject()
                .getAsJsonObject("data");
        assertFalse(data.get("use_global_settings").getAsBoolean());
        assertTrue(data.get("filtering_enabled").getAsBoolean());
        assertTrue(data.get("safebrowsing_enabled").getAsBoolean());
        assertTrue(data.get("parental_enabled").getAsBoolean());
        assertFalse(data.getAsJsonObject("safe_search").get("enabled").getAsBoolean());
    }

    @Test
    void clientIsNotChangedIfGlobalSettingIsMissing() {
        replyClientOnGlobalSettings("{}");
        AdGuardHomeHandler handler = startOnline();
        await(() -> handler.getThing().getChannel("client-tablet-safe-browsing") != null);
        reply(SERVER, "POST /control/clients/update", 200, "");

        command(handler, "client-tablet-safe-browsing", OnOffType.ON);

        verifyStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        assertEquals(List.of(), clientUpdates());
    }

    @Test
    void actionReportsUnreachableServerAsThingStatus() {
        AdGuardHomeActions actions = new AdGuardHomeActions();
        actions.setThingHandler(startOnline());
        replies.put(SERVER + " POST /control/protection", AdGuardHomeHandlerLifecycleTest::unreachable);

        assertFalse(actions.pauseProtection(60));

        verifyStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
    }

    @Test
    void rejectedActionKeepsThingOnline() {
        AdGuardHomeActions actions = new AdGuardHomeActions();
        actions.setThingHandler(startOnline());
        reply(SERVER, "POST /control/protection", 400, "");

        assertFalse(actions.pauseProtection(60));

        verify(callback, never()).statusUpdated(any(), argThat(info -> info.getStatus() == ThingStatus.OFFLINE));
    }

    private static Thing thing(String hostname, int refreshInterval) {
        return ThingBuilder.create(THING_TYPE_SERVER, "test")
                .withConfiguration(new Configuration(Map.of("hostname", hostname, "refreshInterval", refreshInterval)))
                .build();
    }

    private AdGuardHomeHandler start(int refreshInterval) {
        HttpClient httpClient = mock(HttpClient.class);
        when(httpClient.newRequest(anyString(), anyInt())).thenAnswer(call -> request(call.getArgument(0)));
        AdGuardHomeHandler handler = new AdGuardHomeHandler(thing(SERVER, refreshInterval), httpClient);
        this.handler = handler;
        handler.setCallback(callback);
        handler.initialize();
        return handler;
    }

    private AdGuardHomeHandler startOnline() {
        AdGuardHomeHandler handler = start(NEVER_AGAIN);
        verifyStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE);
        return handler;
    }

    private void restartWithOtherServer(AdGuardHomeHandler handler) {
        clearInvocations(callback);
        handler.thingUpdated(thing(OTHER_SERVER, NEVER_AGAIN));
        verifyStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE);
        assertTrue(requests.stream().anyMatch(request -> OTHER_SERVER.equals(request.host())));
        clearInvocations(callback);
    }

    private void command(AdGuardHomeHandler handler, String channelId, Command command) {
        handler.handleCommand(channel(handler, channelId), command);
    }

    private static ChannelUID channel(AdGuardHomeHandler handler, String channelId) {
        return new ChannelUID(handler.getThing().getUID(), channelId);
    }

    private void verifyStatus(ThingStatus status, ThingStatusDetail detail) {
        verify(callback, timeout(TIMEOUT_MILLIS).atLeastOnce()).statusUpdated(any(),
                argThat((ThingStatusInfo info) -> info.getStatus() == status && info.getStatusDetail() == detail));
    }

    private void replyClientOnGlobalSettings(String parentalStatus) {
        reply(SERVER, "GET /control/clients", 200, """
                {"clients":[{"name":"Tablet","use_global_settings":true,"filtering_enabled":false}]}
                """);
        reply(SERVER, "GET /control/filtering/status", 200, "{\"enabled\":true,\"filters\":[]}");
        reply(SERVER, "GET /control/safebrowsing/status", 200, "{\"enabled\":false}");
        reply(SERVER, "GET /control/parental/status", 200, parentalStatus);
        reply(SERVER, "GET /control/safesearch/status", 200, "{\"enabled\":false,\"google\":true}");
    }

    private List<SentRequest> clientUpdates() {
        return requests.stream().filter(request -> "POST /control/clients/update".equals(request.endpoint())).toList();
    }

    private void reply(String host, String endpoint, int status, String content) {
        replies.put(host + " " + endpoint, () -> response(status, content));
    }

    private static ContentResponse response(int status, String content) {
        ContentResponse response = mock(ContentResponse.class);
        when(response.getStatus()).thenReturn(status);
        when(response.getContentAsString()).thenReturn(content);
        return response;
    }

    private static ContentResponse unreachable() throws ExecutionException {
        throw new ExecutionException(new IOException("Connection refused"));
    }

    private Request request(String host) throws Exception {
        Request request = mock(Request.class, RETURNS_SELF);
        AtomicReference<String> method = new AtomicReference<>("");
        AtomicReference<String> path = new AtomicReference<>("");
        AtomicReference<String> body = new AtomicReference<>("");
        doAnswer(call -> {
            method.set(call.<HttpMethod> getArgument(0).asString());
            return request;
        }).when(request).method(any(HttpMethod.class));
        doAnswer(call -> {
            path.set(call.getArgument(0));
            return request;
        }).when(request).path(anyString());
        doAnswer(call -> {
            body.set(Content.Source.asString(call.<Request.Content> getArgument(0)));
            return request;
        }).when(request).body(any());
        doAnswer(call -> {
            String endpoint = method.get() + " " + path.get();
            requests.add(new SentRequest(host, endpoint, body.get()));
            Reply reply = replies.get(host + " " + endpoint);
            return reply == null ? response(404, "") : reply.send();
        }).when(request).send();
        return request;
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MILLIS);
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Condition not met in time");
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting");
            }
        }
    }

    /**
     * A reply that is held back until the test releases it.
     */
    private static class PendingReply implements Reply {
        private final Reply reply;
        private final CountDownLatch requested = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);
        private final AtomicReference<@Nullable Thread> handlerThread = new AtomicReference<>();

        PendingReply(Reply reply) {
            this.reply = reply;
        }

        @Override
        public ContentResponse send() throws ExecutionException, InterruptedException {
            handlerThread.set(Thread.currentThread());
            requested.countDown();
            assertTrue(released.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
            return reply.send();
        }

        void awaitRequest() throws InterruptedException {
            assertTrue(requested.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
        }

        /** Releases the reply and waits until the handler has finished processing it. */
        void releaseAndAwaitHandler() {
            Thread thread = handlerThread.get();
            assertNotNull(thread);
            released.countDown();
            await(() -> Arrays.stream(thread.getStackTrace())
                    .noneMatch(frame -> frame.getClassName().startsWith(AdGuardHomeHandler.class.getName())));
        }
    }
}
