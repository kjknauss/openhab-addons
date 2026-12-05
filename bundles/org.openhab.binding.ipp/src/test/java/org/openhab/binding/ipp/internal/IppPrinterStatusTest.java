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
package org.openhab.binding.ipp.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.ipp.internal.IppPrinterStatus.Marker;

/**
 * Tests for {@link IppPrinterStatus}.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
class IppPrinterStatusTest {

    @Test
    void parsesInkjetMarkers() {
        IppPrinterStatus status = IppPrinterStatus.fromAttributes(Map.of( //
                "marker-names", List.of("Black ink", "Cyan ink", "Magenta ink", "Yellow ink"), //
                "marker-levels", List.of("80", "45", "0", "100"), //
                "marker-colors", List.of("#000000", "#00FFFF", "#FF00FF", "#FFFF00"), //
                "marker-types", List.of("ink-cartridge", "ink-cartridge", "ink-cartridge", "ink-cartridge")));

        assertEquals(List.of(new Marker(1, "Black ink", "#000000", "ink-cartridge", 80),
                new Marker(2, "Cyan ink", "#00FFFF", "ink-cartridge", 45),
                new Marker(3, "Magenta ink", "#FF00FF", "ink-cartridge", 0),
                new Marker(4, "Yellow ink", "#FFFF00", "ink-cartridge", 100)), status.markers());
    }

    @Test
    void mapsSpecialLevelsToUnknown() {
        IppPrinterStatus status = IppPrinterStatus.fromAttributes(Map.of( //
                "marker-names", List.of("Toner", "Drum", "Waste", "Bad"), //
                "marker-levels", List.of("-1", "-2", "-3", "abc")));

        assertEquals(4, status.markers().size());
        status.markers().forEach(marker -> assertNull(marker.level(), marker.name()));
    }

    @Test
    void toleratesMissingOrShortParallelLists() {
        IppPrinterStatus status = IppPrinterStatus.fromAttributes(Map.of( //
                "marker-names", List.of("Black toner", "Cyan toner"), //
                "marker-levels", List.of("60", "30", "20"), //
                "marker-colors", List.of("none")));

        assertEquals(List.of(new Marker(1, "Black toner", null, null, 60), new Marker(2, "Cyan toner", null, null, 30)),
                status.markers());
    }

    @Test
    void noMarkersWhenPrinterDoesNotReportThem() {
        IppPrinterStatus status = IppPrinterStatus.fromAttributes(Map.of("printer-state", List.of("idle")));

        assertTrue(status.markers().isEmpty());
        assertTrue(status.stateReasons().isEmpty());
        assertNull(status.stateMessage());
        assertNull(status.makeAndModel());
    }

    @Test
    void parsesStateKeywordsAndNumericValues() {
        assertEquals("idle", IppPrinterStatus.fromAttributes(Map.of("printer-state", List.of("idle"))).state());
        assertEquals("processing", IppPrinterStatus.fromAttributes(Map.of("printer-state", List.of("4"))).state());
        assertEquals("stopped", IppPrinterStatus.fromAttributes(Map.of("printer-state", List.of("stopped"))).state());
        assertNull(IppPrinterStatus.fromAttributes(Map.of("printer-state", List.of("42"))).state());
    }

    @Test
    void parsesStateDetails() {
        IppPrinterStatus status = IppPrinterStatus.fromAttributes(Map.of( //
                "printer-state-message", List.of("Out of paper"), //
                "printer-state-reasons", List.of("media-empty-error", "toner-low-report"), //
                "printer-make-and-model", List.of("HP LaserJet Pro M404")));

        assertEquals("Out of paper", status.stateMessage());
        assertEquals(List.of("media-empty-error", "toner-low-report"), status.stateReasons());
        assertEquals("HP LaserJet Pro M404", status.makeAndModel());
    }

    @Test
    void dropsNoneStateReason() {
        IppPrinterStatus status = IppPrinterStatus
                .fromAttributes(Map.of("printer-state-reasons", List.of("none"), "printer-state-message", List.of("")));

        assertTrue(status.stateReasons().isEmpty());
        assertNull(status.stateMessage());
    }
}
