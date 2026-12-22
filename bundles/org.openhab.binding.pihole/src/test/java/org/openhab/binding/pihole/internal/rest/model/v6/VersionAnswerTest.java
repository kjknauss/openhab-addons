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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.pihole.internal.rest.model.UpdatesAvailable;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * Tests for {@link VersionAnswer}.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
public class VersionAnswerTest {
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();

    private static UpdatesAvailable parse(String json) {
        VersionAnswer answer = Objects.requireNonNull(GSON.fromJson(json, VersionAnswer.class));
        return answer.updatesAvailable();
    }

    @Test
    public void reportsUpdateOnlyForOutdatedComponents() {
        var result = parse("""
                {
                  "version": {
                    "core": {
                      "local": { "branch": "master", "version": "v6.4.1", "hash": "a1b2c3d4" },
                      "remote": { "version": "v6.4.1", "hash": "a1b2c3d4" }
                    },
                    "web": {
                      "local": { "branch": "master", "version": "v6.4", "hash": "e5f6a7b8" },
                      "remote": { "version": "v6.5", "hash": "c9d0e1f2" }
                    },
                    "ftl": {
                      "local": { "branch": "master", "version": "v6.5.2", "hash": "12345678" },
                      "remote": { "version": "v6.6", "hash": "87654321" }
                    },
                    "docker": { "local": null, "remote": null }
                  },
                  "took": 0.0001
                }
                """);

        assertThat(result).isEqualTo(new UpdatesAvailable(false, true, true));
    }

    @Test
    public void installedNewerThanRemoteIsNoUpdate() {
        var result = parse("""
                {
                  "version": {
                    "core": { "local": { "version": "v6.10" }, "remote": { "version": "v6.9.1" } },
                    "web": { "local": { "version": "v6.5" }, "remote": { "version": "v6.5" } },
                    "ftl": { "local": { "version": "v6.6" }, "remote": { "version": "v6.6" } }
                  }
                }
                """);

        assertThat(result).isEqualTo(new UpdatesAvailable(false, false, false));
    }

    @Test
    public void missingVersionPartsCountAsZero() {
        var result = parse("""
                {
                  "version": {
                    "core": { "local": { "version": "v6.4" }, "remote": { "version": "v6.4.0" } },
                    "web": { "local": { "version": "v6.4.0" }, "remote": { "version": "v6.4" } },
                    "ftl": { "local": { "version": "v6.4" }, "remote": { "version": "v6.4.1" } }
                  }
                }
                """);

        assertThat(result).isEqualTo(new UpdatesAvailable(false, false, true));
    }

    @Test
    public void unknownWhenVersionMissingOrNotARelease() {
        var result = parse("""
                {
                  "version": {
                    "core": { "local": { "version": "v6.4.1", "branch": "dev" }, "remote": { "version": null } },
                    "web": { "local": { "version": "v6.5" }, "remote": null },
                    "ftl": { "local": { "version": "vDev-806d608" }, "remote": { "version": "v6.6" } }
                  }
                }
                """);

        assertThat(result).isEqualTo(new UpdatesAvailable(null, null, null));
    }

    @Test
    public void unknownWhenVersionObjectMissing() {
        assertThat(parse("{}")).isEqualTo(new UpdatesAvailable(null, null, null));
    }
}
