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
package org.openhab.binding.pihole.internal.rest.model.v6;

import java.util.Arrays;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.pihole.internal.rest.model.UpdatesAvailable;

/**
 * Answer of the {@code /api/info/version} endpoint, giving the installed ({@code local}) and the latest released
 * ({@code remote}) version of each Pi-hole component.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
public record VersionAnswer(@Nullable Versions version) {
    public record Versions(@Nullable Component core, @Nullable Component web, @Nullable Component ftl) {
    }

    public record Component(@Nullable ComponentVersion local, @Nullable ComponentVersion remote) {
        /**
         * Tells whether a newer release than the installed one is available.
         *
         * @return {@code null} when either version is missing or is not a release version (e.g. a development
         *         build), as availability cannot be determined then
         */
        public @Nullable Boolean updateAvailable() {
            int[] installed = parse(local);
            int[] latest = parse(remote);
            if (installed == null || latest == null) {
                return null;
            }
            // pad with zeros so that e.g. v6.4 and v6.4.0 compare as equal
            int length = Math.max(installed.length, latest.length);
            return Arrays.compare(Arrays.copyOf(installed, length), Arrays.copyOf(latest, length)) < 0;
        }

        private static int @Nullable [] parse(@Nullable ComponentVersion componentVersion) {
            String version = componentVersion == null ? null : componentVersion.version();
            if (version == null) {
                return null;
            }
            String[] parts = (version.startsWith("v") ? version.substring(1) : version).split("\\.");
            try {
                return Arrays.stream(parts).mapToInt(Integer::parseInt).toArray();
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    public record ComponentVersion(@Nullable String version) {
    }

    public UpdatesAvailable updatesAvailable() {
        Versions versions = version;
        if (versions == null) {
            return new UpdatesAvailable(null, null, null);
        }
        return new UpdatesAvailable(updateAvailable(versions.core()), updateAvailable(versions.web()),
                updateAvailable(versions.ftl()));
    }

    private static @Nullable Boolean updateAvailable(@Nullable Component component) {
        return component == null ? null : component.updateAvailable();
    }
}
