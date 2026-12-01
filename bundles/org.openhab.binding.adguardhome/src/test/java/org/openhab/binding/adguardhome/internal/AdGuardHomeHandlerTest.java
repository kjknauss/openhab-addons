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
