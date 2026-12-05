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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Printer status derived from the attributes of an IPP Get-Printer-Attributes response.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
public record IppPrinterStatus(@Nullable String state, @Nullable String stateMessage, List<String> stateReasons,
        @Nullable String makeAndModel, List<Marker> markers) {

    public static final String ATTR_PRINTER_STATE = "printer-state";
    public static final String ATTR_PRINTER_STATE_MESSAGE = "printer-state-message";
    public static final String ATTR_PRINTER_STATE_REASONS = "printer-state-reasons";
    public static final String ATTR_PRINTER_MAKE_AND_MODEL = "printer-make-and-model";
    public static final String ATTR_MARKER_NAMES = "marker-names";
    public static final String ATTR_MARKER_LEVELS = "marker-levels";
    public static final String ATTR_MARKER_COLORS = "marker-colors";
    public static final String ATTR_MARKER_TYPES = "marker-types";

    public static final List<String> REQUESTED_ATTRIBUTES = List.of(ATTR_PRINTER_STATE, ATTR_PRINTER_STATE_MESSAGE,
            ATTR_PRINTER_STATE_REASONS, ATTR_PRINTER_MAKE_AND_MODEL, ATTR_MARKER_NAMES, ATTR_MARKER_LEVELS,
            ATTR_MARKER_COLORS, ATTR_MARKER_TYPES);

    /**
     * A marker (ink cartridge, toner, waste container, ...) as described by the PWG 5100.9 marker attributes.
     *
     * @param index 1-based position of the marker in the printer's marker lists
     * @param name the printer-supplied marker name
     * @param color the marker color, for example {@code #00FFFF}, or {@code null} if not reported
     * @param type the marker type keyword, for example {@code toner} or {@code ink-cartridge}, or {@code null}
     * @param level the remaining level in percent, or {@code null} if the printer reports it as unavailable or unknown
     */
    public record Marker(int index, String name, @Nullable String color, @Nullable String type,
            @Nullable Integer level) {
    }

    /**
     * Builds the status from the printer attributes, keyed by attribute name, each with its list of values.
     */
    public static IppPrinterStatus fromAttributes(Map<String, List<String>> attributes) {
        return new IppPrinterStatus(normalizeState(first(attributes, ATTR_PRINTER_STATE)),
                first(attributes, ATTR_PRINTER_STATE_MESSAGE), stateReasons(attributes),
                first(attributes, ATTR_PRINTER_MAKE_AND_MODEL), markers(attributes));
    }

    private static @Nullable String first(Map<String, List<String>> attributes, String name) {
        List<String> values = attributes.get(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        String value = values.getFirst().trim();
        return value.isEmpty() ? null : value;
    }

    /**
     * printer-state is an enum (RFC 8011, section 5.4.11). cups4j translates known values to their keyword, but fall
     * back to the numeric values in case it could not.
     */
    private static @Nullable String normalizeState(@Nullable String state) {
        if (state == null) {
            return null;
        }
        return switch (state) {
            case "3", "idle" -> "idle";
            case "4", "processing" -> "processing";
            case "5", "stopped" -> "stopped";
            default -> null;
        };
    }

    private static List<String> stateReasons(Map<String, List<String>> attributes) {
        List<String> values = attributes.getOrDefault(ATTR_PRINTER_STATE_REASONS, List.of());
        // "none" is the explicit value for an empty set of reasons
        return values.stream().map(String::trim).filter(v -> !v.isEmpty() && !"none".equals(v)).toList();
    }

    private static List<Marker> markers(Map<String, List<String>> attributes) {
        List<String> names = attributes.getOrDefault(ATTR_MARKER_NAMES, List.of());
        List<String> levels = attributes.getOrDefault(ATTR_MARKER_LEVELS, List.of());
        List<String> colors = attributes.getOrDefault(ATTR_MARKER_COLORS, List.of());
        List<String> types = attributes.getOrDefault(ATTR_MARKER_TYPES, List.of());

        // the marker attributes are parallel lists; a marker needs at least a name and a level slot
        int count = Math.min(names.size(), levels.size());
        List<Marker> markers = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            markers.add(new Marker(i + 1, names.get(i).trim(), valueAt(colors, i), valueAt(types, i),
                    parseLevel(levels.get(i))));
        }
        return List.copyOf(markers);
    }

    private static @Nullable String valueAt(List<String> values, int index) {
        if (index >= values.size()) {
            return null;
        }
        String value = values.get(index).trim();
        return value.isEmpty() || "none".equals(value) ? null : value;
    }

    /**
     * PWG 5100.9 defines marker-levels as 0-100 percent, with -1 (unavailable), -2 (unknown) and -3 (some remaining,
     * amount unknown) as special values. None of these represent a known percentage.
     */
    private static @Nullable Integer parseLevel(String level) {
        try {
            int value = Integer.parseInt(level.trim());
            return value >= 0 && value <= 100 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
