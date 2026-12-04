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

import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.adguardhome.internal.dto.FilteringStatus;
import org.openhab.binding.adguardhome.internal.dto.ServerStatus;
import org.openhab.binding.adguardhome.internal.dto.Statistics;
import org.openhab.binding.adguardhome.internal.dto.ToggleStatus;
import org.openhab.binding.adguardhome.internal.dto.VersionInfo;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.ThingStatusDetail;

import com.google.gson.JsonObject;

/**
 * Tests for the static helpers of {@link AdGuardHomeHandler}.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
class AdGuardHomeHandlerTest {

    @Test
    void parseServerStatus() throws AdGuardHomeException {
        ServerStatus status = AdGuardHomeHandler.parse("""
                {"version":"v0.107.62","language":"en","dns_addresses":["192.168.0.203"],"dns_port":53,
                 "http_port":80,"protection_disabled_duration":59000,"protection_enabled":false,
                 "dhcp_available":true,"running":true}
                """, ServerStatus.class);
        assertEquals("v0.107.62", status.version);
        assertEquals(Boolean.TRUE, status.running);
        assertEquals(Boolean.FALSE, status.protectionEnabled);
        assertEquals(59000.0, status.protectionDisabledDuration);
    }

    @Test
    void parseStatisticsAndCalculateRatio() throws AdGuardHomeException {
        Statistics stats = AdGuardHomeHandler.parse("""
                {"time_units":"hours","num_dns_queries":2000,"num_blocked_filtering":250,
                 "num_replaced_safebrowsing":3,"num_replaced_safesearch":4,"num_replaced_parental":5,
                 "avg_processing_time":0.012345,"top_queried_domains":[{"example.com":12}],
                 "dns_queries":[1,2,3]}
                """, Statistics.class);
        assertEquals(2000.0, stats.numDnsQueries);
        assertEquals(3.0, stats.numReplacedSafebrowsing);
        assertEquals(4.0, stats.numReplacedSafesearch);
        assertEquals(5.0, stats.numReplacedParental);
        assertEquals(0.012345, stats.avgProcessingTime);
        assertEquals(12.5, AdGuardHomeHandler.blockedRatio(stats));
    }

    @Test
    void blockedRatioWithoutQueriesIsZero() {
        Statistics stats = new Statistics();
        stats.numDnsQueries = 0.0;
        stats.numBlockedFiltering = 0.0;
        assertEquals(0.0, AdGuardHomeHandler.blockedRatio(stats));
    }

    @Test
    void blockedRatioWithMissingCountersIsUnknown() {
        Statistics stats = new Statistics();
        stats.numDnsQueries = 10.0;
        assertNull(AdGuardHomeHandler.blockedRatio(stats));
    }

    @Test
    void activeRulesCountIgnoresDisabledLists() throws AdGuardHomeException {
        FilteringStatus status = AdGuardHomeHandler.parse(
                """
                        {"enabled":true,"interval":24,"user_rules":["||ads.example^"],
                         "filters":[
                           {"id":1,"name":"AdGuard DNS filter","url":"https://example.com/a.txt","enabled":true,"rules_count":1000},
                           {"id":2,"name":"Disabled","url":"https://example.com/b.txt","enabled":false,"rules_count":500},
                           {"id":3,"name":"Second","url":"https://example.com/c.txt","enabled":true,"rules_count":234}],
                         "whitelist_filters":[{"id":4,"name":"Allow","url":"https://example.com/d.txt","enabled":true,"rules_count":99}]}
                        """,
                FilteringStatus.class);
        assertEquals(Boolean.TRUE, status.enabled);
        assertEquals(1234.0, AdGuardHomeHandler.activeRulesCount(status));
    }

    @Test
    void activeRulesCountWithoutFiltersIsZero() throws AdGuardHomeException {
        FilteringStatus status = AdGuardHomeHandler.parse("{\"enabled\":false}", FilteringStatus.class);
        assertEquals(0.0, AdGuardHomeHandler.activeRulesCount(status));
    }

    @Test
    void findBlocklistByUrl() throws AdGuardHomeException {
        FilteringStatus status = AdGuardHomeHandler.parse("""
                {"filters":[{"name":"A","url":"https://example.com/a.txt","enabled":true},
                            {"name":"B","url":"https://example.com/b.txt","enabled":false}]}
                """, FilteringStatus.class);
        FilteringStatus.Filter filter = AdGuardHomeHandler.findBlocklist(status, "https://example.com/b.txt");
        assertNotNull(filter);
        assertEquals("B", filter.name);
        assertNull(AdGuardHomeHandler.findBlocklist(status, "https://example.com/missing.txt"));
    }

    @Test
    void parseToggleStatus() throws AdGuardHomeException {
        ToggleStatus parental = AdGuardHomeHandler.parse("{\"enabled\":true,\"sensitivity\":13}", ToggleStatus.class);
        assertEquals(Boolean.TRUE, parental.enabled);

        ToggleStatus legacyParental = AdGuardHomeHandler.parse("{\"enable\":false,\"sensitivity\":13}",
                ToggleStatus.class);
        assertEquals(Boolean.FALSE, legacyParental.enabled);
    }

    @Test
    void updateAvailability() throws AdGuardHomeException {
        VersionInfo newer = AdGuardHomeHandler.parse("""
                {"disabled":false,"new_version":"v0.107.63","announcement":"AdGuard Home v0.107.63 is now available!",
                 "announcement_url":"https://example.com","can_autoupdate":true}
                """, VersionInfo.class);
        assertEquals(Boolean.TRUE, AdGuardHomeHandler.isUpdateAvailable("v0.107.62", newer));
        assertEquals(Boolean.FALSE, AdGuardHomeHandler.isUpdateAvailable("v0.107.63", newer));

        VersionInfo noUpdate = AdGuardHomeHandler.parse("{\"disabled\":false,\"new_version\":\"\"}", VersionInfo.class);
        assertEquals(Boolean.FALSE, AdGuardHomeHandler.isUpdateAvailable("v0.107.62", noUpdate));

        VersionInfo disabled = AdGuardHomeHandler.parse("{\"disabled\":true}", VersionInfo.class);
        assertNull(AdGuardHomeHandler.isUpdateAvailable("v0.107.62", disabled));
        assertNull(AdGuardHomeHandler.isUpdateAvailable("v0.107.62", null));
    }

    @Test
    void invalidJsonIsReportedAsCommunicationError() {
        AdGuardHomeException e = assertThrows(AdGuardHomeException.class,
                () -> AdGuardHomeHandler.parse("<html>Login</html>", ServerStatus.class));
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, e.getStatusDetail());
        assertThrows(AdGuardHomeException.class, () -> AdGuardHomeHandler.parse("", ServerStatus.class));
        assertThrows(AdGuardHomeException.class, () -> AdGuardHomeHandler.parseObject("[1,2]"));
    }

    @Test
    void withEnabledKeepsOtherSettings() throws AdGuardHomeException {
        JsonObject settings = AdGuardHomeHandler.parseObject("""
                {"enabled":false,"bing":true,"duckduckgo":true,"google":false,"youtube":true}
                """);
        JsonObject updated = AdGuardHomeHandler.withEnabled(settings, true);
        assertTrue(updated.get("enabled").getAsBoolean());
        assertTrue(updated.get("bing").getAsBoolean());
        assertFalse(updated.get("google").getAsBoolean());
        assertEquals(5, updated.size());
        // The original object must not be modified.
        assertFalse(settings.get("enabled").getAsBoolean());
    }

    private static final String CLIENTS_JSON = """
            {"clients":[
               {"name":"Dad's Phone","ids":["192.168.0.10"],"use_global_settings":true,"filtering_enabled":false,
                "parental_enabled":false,"safebrowsing_enabled":false,"safe_search":{"enabled":false},
                "use_global_blocked_services":true,"blocked_services":[],"tags":["user_admin"],"upstreams":[],
                "ignore_querylog":false,"ignore_statistics":false,"upstreams_cache_enabled":false,
                "upstreams_cache_size":0},
               {"name":"Kid Tablet","ids":["aa:bb:cc:dd:ee:ff"],"use_global_settings":false,"filtering_enabled":true,
                "parental_enabled":true,"safebrowsing_enabled":true,"safe_search":{"enabled":true,"google":true}}],
             "auto_clients":[{"ip":"192.168.0.50","name":"printer","source":"ARP"}],
             "supported_tags":["user_admin","user_child"]}
            """;

    @Test
    void parseClientsIgnoresRuntimeClients() throws AdGuardHomeException {
        List<JsonObject> clients = AdGuardHomeHandler.parseClients(CLIENTS_JSON);
        assertEquals(2, clients.size());
        assertNotNull(AdGuardHomeHandler.findClient(clients, "Kid Tablet"));
        assertNull(AdGuardHomeHandler.findClient(clients, "printer"));
        assertEquals(List.of(), AdGuardHomeHandler.parseClients("{\"clients\":null}"));
    }

    @Test
    void clientFilteringFollowsGlobalSettingWhenUsed() throws AdGuardHomeException {
        List<JsonObject> clients = AdGuardHomeHandler.parseClients(CLIENTS_JSON);
        JsonObject dad = Objects.requireNonNull(AdGuardHomeHandler.findClient(clients, "Dad's Phone"));
        JsonObject kid = Objects.requireNonNull(AdGuardHomeHandler.findClient(clients, "Kid Tablet"));

        assertEquals(Boolean.TRUE, AdGuardHomeHandler.getClientState(dad, ClientSetting.FILTERING, true));
        assertEquals(Boolean.FALSE, AdGuardHomeHandler.getClientState(dad, ClientSetting.FILTERING, false));
        assertNull(AdGuardHomeHandler.getClientState(dad, ClientSetting.FILTERING, null));
        assertEquals(Boolean.TRUE, AdGuardHomeHandler.getClientState(kid, ClientSetting.FILTERING, false));
    }

    @Test
    void clientSafetySettingsFollowGlobalSettingWhenUsed() throws AdGuardHomeException {
        List<JsonObject> clients = AdGuardHomeHandler.parseClients(CLIENTS_JSON);
        JsonObject dad = Objects.requireNonNull(AdGuardHomeHandler.findClient(clients, "Dad's Phone"));
        JsonObject kid = Objects.requireNonNull(AdGuardHomeHandler.findClient(clients, "Kid Tablet"));

        for (ClientSetting setting : List.of(ClientSetting.SAFE_BROWSING, ClientSetting.PARENTAL_CONTROL,
                ClientSetting.SAFE_SEARCH)) {
            assertEquals(Boolean.TRUE, AdGuardHomeHandler.getClientState(dad, setting, true), setting.name());
            assertNull(AdGuardHomeHandler.getClientState(dad, setting, null), setting.name());
            assertEquals(Boolean.TRUE, AdGuardHomeHandler.getClientState(kid, setting, false), setting.name());
        }
        assertEquals(Boolean.TRUE, AdGuardHomeHandler.getClientState(dad, ClientSetting.USE_GLOBAL_SETTINGS, false));
        assertEquals(Boolean.FALSE, AdGuardHomeHandler.getClientState(kid, ClientSetting.USE_GLOBAL_SETTINGS, true));
    }

    private static final AdGuardHomeHandler.GlobalSettings GLOBAL = new AdGuardHomeHandler.GlobalSettings(true, true,
            false, new JsonObject());

    private static JsonObject client(String name) throws AdGuardHomeException {
        return Objects
                .requireNonNull(AdGuardHomeHandler.findClient(AdGuardHomeHandler.parseClients(CLIENTS_JSON), name));
    }

    @Test
    void ownSettingChangesOnlyThatSetting() throws AdGuardHomeException {
        JsonObject kid = client("Kid Tablet");

        JsonObject data = Objects
                .requireNonNull(AdGuardHomeHandler.withClientSetting(kid, ClientSetting.SAFE_BROWSING, false, null));
        assertFalse(data.get("safebrowsing_enabled").getAsBoolean());
        assertTrue(data.get("parental_enabled").getAsBoolean());
        assertTrue(data.get("filtering_enabled").getAsBoolean());
        assertFalse(data.get("use_global_settings").getAsBoolean());

        data = Objects
                .requireNonNull(AdGuardHomeHandler.withClientSetting(kid, ClientSetting.PARENTAL_CONTROL, false, null));
        assertFalse(data.get("parental_enabled").getAsBoolean());
        assertTrue(data.get("safebrowsing_enabled").getAsBoolean());

        data = Objects
                .requireNonNull(AdGuardHomeHandler.withClientSetting(kid, ClientSetting.SAFE_SEARCH, false, null));
        JsonObject safeSearch = data.getAsJsonObject("safe_search");
        assertFalse(safeSearch.get("enabled").getAsBoolean());
        // The search engine options of safe search are kept.
        assertTrue(safeSearch.get("google").getAsBoolean());

        assertEquals(kid.size(), data.size());
        // The client read from the server must not be modified.
        assertTrue(kid.getAsJsonObject("safe_search").get("enabled").getAsBoolean());
    }

    @Test
    void unchangedSettingSendsNothing() throws AdGuardHomeException {
        assertNull(AdGuardHomeHandler.withClientSetting(client("Kid Tablet"), ClientSetting.SAFE_SEARCH, true, null));
        // Dad's Phone uses the global settings, where safe browsing is on.
        assertNull(
                AdGuardHomeHandler.withClientSetting(client("Dad's Phone"), ClientSetting.SAFE_BROWSING, true, GLOBAL));
        assertNull(AdGuardHomeHandler.withClientSetting(client("Dad's Phone"), ClientSetting.USE_GLOBAL_SETTINGS, true,
                null));
        assertNull(AdGuardHomeHandler.withClientSetting(client("Kid Tablet"), ClientSetting.USE_GLOBAL_SETTINGS, false,
                null));
    }

    @Test
    void settingOfGlobalClientSwitchesToOwnSettings() throws AdGuardHomeException {
        JsonObject data = Objects.requireNonNull(AdGuardHomeHandler.withClientSetting(client("Dad's Phone"),
                ClientSetting.PARENTAL_CONTROL, true, GLOBAL));
        assertFalse(data.get("use_global_settings").getAsBoolean());
        assertTrue(data.get("parental_enabled").getAsBoolean());
        // The other settings take over the global values.
        assertTrue(data.get("filtering_enabled").getAsBoolean());
        assertTrue(data.get("safebrowsing_enabled").getAsBoolean());
    }

    @Test
    void useGlobalSettingsSwitch() throws AdGuardHomeException {
        JsonObject own = Objects.requireNonNull(AdGuardHomeHandler.withClientSetting(client("Dad's Phone"),
                ClientSetting.USE_GLOBAL_SETTINGS, false, GLOBAL));
        assertFalse(own.get("use_global_settings").getAsBoolean());
        // Turning the global settings off keeps the effective protection by copying the global values.
        assertTrue(own.get("filtering_enabled").getAsBoolean());
        assertTrue(own.get("safebrowsing_enabled").getAsBoolean());
        assertFalse(own.get("parental_enabled").getAsBoolean());

        JsonObject kid = client("Kid Tablet");
        JsonObject global = Objects.requireNonNull(
                AdGuardHomeHandler.withClientSetting(kid, ClientSetting.USE_GLOBAL_SETTINGS, true, null));
        assertTrue(global.get("use_global_settings").getAsBoolean());
        // The client's own settings are kept for when it stops using the global settings again.
        assertEquals(kid.get("safe_search"), global.get("safe_search"));
        assertEquals(kid.size(), global.size());
    }

    @Test
    void ownSettingsTakeOverGlobalProtectionAndKeepEverythingElse() throws AdGuardHomeException {
        JsonObject dad = Objects.requireNonNull(
                AdGuardHomeHandler.findClient(AdGuardHomeHandler.parseClients(CLIENTS_JSON), "Dad's Phone"));
        JsonObject globalSafeSearch = AdGuardHomeHandler.parseObject("{\"enabled\":true,\"bing\":true}");

        JsonObject data = AdGuardHomeHandler.withOwnSettings(dad,
                new AdGuardHomeHandler.GlobalSettings(false, true, false, globalSafeSearch));

        assertFalse(data.get("use_global_settings").getAsBoolean());
        assertFalse(data.get("filtering_enabled").getAsBoolean());
        assertTrue(data.get("safebrowsing_enabled").getAsBoolean());
        assertFalse(data.get("parental_enabled").getAsBoolean());
        assertEquals(globalSafeSearch, data.get("safe_search"));
        assertEquals("Dad's Phone", data.get("name").getAsString());
        assertEquals("192.168.0.10", data.getAsJsonArray("ids").get(0).getAsString());
        assertEquals("user_admin", data.getAsJsonArray("tags").get(0).getAsString());
        assertTrue(data.get("use_global_blocked_services").getAsBoolean());
        assertEquals(dad.size(), data.size());
        // The client read from the server must not be modified.
        assertTrue(dad.get("use_global_settings").getAsBoolean());
    }

    @Test
    void clientChannelIdsAreDerivedFromNames() {
        // A name without any ASCII letters or digits, here Cyrillic, still gets a valid channel ID.
        String cyrillic = "Дом";
        Map<String, String> ids = AdGuardHomeHandler
                .assignClientChannelIds(List.of("Dad's Phone", "Kid Tablet", "kid-tablet", cyrillic), Map.of());
        assertEquals("client-dad-s-phone", ids.get("Dad's Phone"));
        assertEquals("client-kid-tablet", ids.get("Kid Tablet"));
        assertEquals("client-kid-tablet-2", ids.get("kid-tablet"));
        assertEquals("client-client", ids.get(cyrillic));
        assertEquals(List.of("Dad's Phone", "Kid Tablet", "kid-tablet", cyrillic), List.copyOf(ids.keySet()));
    }

    @Test
    void clientChannelIdsDoNotCollideWithOtherSettingsChannels() {
        // The safe search channel of "TV" is client-tv-safe-search, so the client "TV Safe Search" needs another ID.
        Map<String, String> ids = AdGuardHomeHandler.assignClientChannelIds(List.of("TV", "TV Safe Search"), Map.of());
        assertEquals("client-tv", ids.get("TV"));
        assertEquals("client-tv-safe-search-2", ids.get("TV Safe Search"));
        assertEquals("client-tv-safe-search", ClientSetting.SAFE_SEARCH.channelId("client-tv"));
        assertEquals("client-tv", ClientSetting.FILTERING.channelId("client-tv"));
    }

    @Test
    void existingClientChannelIdsAreKept() {
        // "kid-tablet" got its channel first, so a newly added "Kid Tablet" must not take over its ID.
        Map<String, String> ids = AdGuardHomeHandler.assignClientChannelIds(List.of("Kid Tablet", "kid-tablet"),
                Map.of("kid-tablet", "client-kid-tablet", "Removed", "client-removed"));
        assertEquals("client-kid-tablet", ids.get("kid-tablet"));
        assertEquals("client-kid-tablet-2", ids.get("Kid Tablet"));
        assertFalse(ids.containsKey("Removed"));
    }

    @Test
    void pauseDurationFromQuantity() {
        assertEquals(300_000L, AdGuardHomeHandler.toPauseMillis(new QuantityType<>(5, Units.MINUTE)));
        assertEquals(1_500L, AdGuardHomeHandler.toPauseMillis(new QuantityType<>(1.5, Units.SECOND)));
        assertEquals(0L, AdGuardHomeHandler.toPauseMillis(new QuantityType<>(0, Units.HOUR)));
    }

    @Test
    void pauseDurationFromPlainNumberIsSeconds() {
        assertEquals(30_000L, AdGuardHomeHandler.toPauseMillis(new DecimalType(30)));
    }

    @Test
    void invalidPauseDurationsAreRejected() {
        assertNull(AdGuardHomeHandler.toPauseMillis(new DecimalType(-1)));
        assertNull(AdGuardHomeHandler.toPauseMillis(new QuantityType<>(5, SIUnits.METRE)));
        assertNull(AdGuardHomeHandler.toPauseMillis(OnOffType.ON));
    }

    @Test
    void configurationValidation() {
        AdGuardHomeConfiguration config = new AdGuardHomeConfiguration();
        assertNotNull(AdGuardHomeHandler.validateConfiguration(config));

        config.hostname = "http://192.168.0.203";
        assertEquals("@text/offline.configuration-error.hostname-format",
                AdGuardHomeHandler.validateConfiguration(config));

        config.hostname = "192.168.0.203";
        assertNull(AdGuardHomeHandler.validateConfiguration(config));

        config.username = "admin";
        assertEquals("@text/offline.configuration-error.credentials", AdGuardHomeHandler.validateConfiguration(config));

        config.password = "secret";
        assertNull(AdGuardHomeHandler.validateConfiguration(config));
    }

    @Test
    void exceptionClassification() {
        assertTrue(new AdGuardHomeException(ThingStatusDetail.COMMUNICATION_ERROR, "x", 400).isRejected());
        assertTrue(new AdGuardHomeException(ThingStatusDetail.COMMUNICATION_ERROR, "x", 404).isNotFound());
        assertFalse(new AdGuardHomeException(ThingStatusDetail.CONFIGURATION_ERROR, "x", 401).isRejected());
        assertFalse(new AdGuardHomeException(ThingStatusDetail.COMMUNICATION_ERROR, "x", 500).isRejected());
        assertFalse(
                new AdGuardHomeException(ThingStatusDetail.COMMUNICATION_ERROR, "x", AdGuardHomeException.NO_RESPONSE)
                        .isRejected());
    }
}
