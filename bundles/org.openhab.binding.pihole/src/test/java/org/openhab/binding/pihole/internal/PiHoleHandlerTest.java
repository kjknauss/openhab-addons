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
package org.openhab.binding.pihole.internal;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;
import static org.openhab.binding.pihole.internal.PiHoleBindingConstants.PI_HOLE_TYPE;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.HttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.openhab.binding.pihole.internal.rest.JettyAdminServiceV6;
import org.openhab.binding.pihole.internal.rest.model.DnsStatistics;
import org.openhab.binding.pihole.internal.rest.model.UpdatesAvailable;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.types.UnDefType;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * Tests for {@link PiHoleHandler}, with the Pi-hole v6 API replaced by a mock.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
public class PiHoleHandlerTest {
    private static final long TIMEOUT_MS = 10_000;
    private static final ThingUID THING_UID = new ThingUID(PI_HOLE_TYPE, "test");
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();

    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
    private @Nullable MockedConstruction<JettyAdminServiceV6> construction;
    private @Nullable PiHoleHandler handler;

    @AfterEach
    public void tearDown() {
        PiHoleHandler localHandler = handler;
        if (localHandler != null) {
            localHandler.dispose();
        }
        MockedConstruction<JettyAdminServiceV6> localConstruction = construction;
        if (localConstruction != null) {
            localConstruction.close();
        }
    }

    @Test
    public void blockingChannelsFollowEnabledStatus() {
        start(service -> given(service.summary()).willReturn(Optional.of(statistics("enabled"))));

        verify(callback, timeout(TIMEOUT_MS)).stateUpdated(channel("blocking"), OnOffType.ON);
        verify(callback, timeout(TIMEOUT_MS)).stateUpdated(channel("disable-enable"), new StringType("ENABLE"));
    }

    @Test
    public void blockingChannelsFollowDisabledStatus() {
        start(service -> given(service.summary()).willReturn(Optional.of(statistics("disabled"))));

        verify(callback, timeout(TIMEOUT_MS)).stateUpdated(channel("blocking"), OnOffType.OFF);
        verify(callback, timeout(TIMEOUT_MS)).stateUpdated(channel("disable-enable"), new StringType("DISABLE"));
    }

    @Test
    public void blockingSwitchEnablesAndDisablesBlocking() throws PiHoleException {
        PiHoleHandler localHandler = start(
                service -> given(service.summary()).willReturn(Optional.of(statistics("enabled"))));
        JettyAdminServiceV6 service = adminService();

        localHandler.handleCommand(channel("blocking"), OnOffType.OFF);
        verify(service).disableBlocking(0);

        localHandler.handleCommand(channel("blocking"), OnOffType.ON);
        verify(service).enableBlocking();
    }

    @Test
    public void unknownDisableEnableCommandIsIgnored() throws PiHoleException {
        PiHoleHandler localHandler = start(
                service -> given(service.summary()).willReturn(Optional.of(statistics("enabled"))));
        JettyAdminServiceV6 service = adminService();

        localHandler.handleCommand(channel("disable-enable"), new StringType("FOR_1_HOUR"));

        verify(service, never()).disableBlocking(anyLong());
        verify(service, never()).enableBlocking();
        verify(callback, never()).statusUpdated(any(), argThat(info -> info.getStatus() == ThingStatus.OFFLINE));
    }

    @Test
    public void updatesAreReportedPerComponent() {
        start(service -> {
            given(service.summary()).willReturn(Optional.of(statistics("enabled")));
            given(service.updatesAvailable()).willReturn(Optional.of(new UpdatesAvailable(false, true, null)));
        });

        verify(callback, timeout(TIMEOUT_MS)).stateUpdated(channel("core-update-available"), OnOffType.OFF);
        verify(callback, timeout(TIMEOUT_MS)).stateUpdated(channel("web-update-available"), OnOffType.ON);
        verify(callback, timeout(TIMEOUT_MS)).stateUpdated(channel("ftl-update-available"), UnDefType.UNDEF);
    }

    @Test
    public void failingUpdateCheckKeepsThingOnline() {
        start(service -> {
            given(service.summary()).willReturn(Optional.of(statistics("enabled")));
            given(service.updatesAvailable()).willThrow(new PiHoleException("version endpoint failed"));
        });

        verify(callback, timeout(TIMEOUT_MS)).stateUpdated(channel("core-update-available"), UnDefType.UNDEF);
        verify(callback, never()).statusUpdated(any(), argThat(info -> info.getStatus() == ThingStatus.OFFLINE));
    }

    /**
     * Starts the handler and waits until its first refresh has brought it ONLINE.
     */
    private PiHoleHandler start(AdminServiceSetup setup) {
        construction = mockConstruction(JettyAdminServiceV6.class, (service, context) -> setup.prepare(service));
        Configuration configuration = new Configuration(Map.of("hostname", "http://192.168.1.2", "token", "token",
                "serverVersion", PiHoleConfiguration.API_V6, "refreshIntervalSeconds", 3600));
        Thing thing = ThingBuilder.create(PI_HOLE_TYPE, THING_UID).withConfiguration(configuration).build();
        PiHoleHandler localHandler = new PiHoleHandler(thing, mock(TimeZoneProvider.class), mock(HttpClient.class),
                GSON);
        handler = localHandler;
        localHandler.setCallback(callback);
        localHandler.initialize();
        verify(callback, timeout(TIMEOUT_MS)).statusUpdated(any(), argThat(PiHoleHandlerTest::isOnline));
        return localHandler;
    }

    private JettyAdminServiceV6 adminService() {
        return Objects.requireNonNull(construction).constructed().getFirst();
    }

    private static ChannelUID channel(String id) {
        return new ChannelUID(THING_UID, id);
    }

    private static DnsStatistics statistics(String status) {
        return Objects.requireNonNull(GSON.fromJson("{\"status\":\"" + status + "\"}", DnsStatistics.class));
    }

    private static boolean isOnline(ThingStatusInfo info) {
        return info.getStatus() == ThingStatus.ONLINE;
    }

    @FunctionalInterface
    private interface AdminServiceSetup {
        void prepare(JettyAdminServiceV6 service) throws PiHoleException;
    }
}
