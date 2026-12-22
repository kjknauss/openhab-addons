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

import static org.openhab.binding.adguardhome.internal.AdGuardHomeBindingConstants.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.measure.Quantity;
import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.StringRequestContent;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.http.HttpStatus;
import org.openhab.binding.adguardhome.internal.dto.FilteringStatus;
import org.openhab.binding.adguardhome.internal.dto.ServerStatus;
import org.openhab.binding.adguardhome.internal.dto.Statistics;
import org.openhab.binding.adguardhome.internal.dto.ToggleStatus;
import org.openhab.binding.adguardhome.internal.dto.VersionInfo;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.MetricPrefix;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.thing.binding.ThingHandlerService;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * The {@link AdGuardHomeHandler} polls and controls an AdGuard Home server through its REST API.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
public class AdGuardHomeHandler extends BaseThingHandler {

    private static final long REQUEST_TIMEOUT_SECONDS = 10;
    private static final String API_PATH = "/control";
    private static final Gson GSON = new Gson();

    /** The server caches the result of update checks for hours, so asking it more often is pointless. */
    private static final Duration VERSION_CHECK_INTERVAL = Duration.ofHours(1);

    private static final Set<String> STATISTICS_CHANNELS = Set.of(CHANNEL_DNS_QUERIES, CHANNEL_BLOCKED_QUERIES,
            CHANNEL_BLOCKED_RATIO, CHANNEL_SAFE_BROWSING_BLOCKED, CHANNEL_PARENTAL_BLOCKED,
            CHANNEL_SAFE_SEARCH_ENFORCED, CHANNEL_AVERAGE_PROCESSING_TIME);
    private static final Set<String> FILTERING_CHANNELS = Set.of(CHANNEL_FILTERING, CHANNEL_RULES_COUNT);
    private static final Set<String> VERSION_CHANNELS = Set.of(CHANNEL_LATEST_VERSION, CHANNEL_UPDATE_AVAILABLE);
    private static final Set<String> ACTIONS = Set.of(ACTION_REFRESH_FILTERS, ACTION_CLEAR_DNS_CACHE,
            ACTION_CHECK_FOR_UPDATE);

    private final Logger logger = LoggerFactory.getLogger(AdGuardHomeHandler.class);
    private final HttpClient httpClient;

    private @Nullable ScheduledFuture<?> pollingJob;
    /** Replaced on every initialize and cleared on dispose. */
    private volatile @Nullable Session currentSession;

    /**
     * The configuration and server state of the handler between {@code initialize()} and {@code dispose()}.
     *
     * <p>
     * The same handler is initialized again after a configuration change, while polls and commands may still be in
     * flight. These keep the session they were started with and must not publish anything once it is replaced.
     */
    static final class Session {
        private final AdGuardHomeConfiguration config;
        /** Last state published per channel, used to answer REFRESH commands without querying the server. */
        private final Map<String, State> lastStates = new ConcurrentHashMap<>();
        private volatile Map<String, String> lastProperties = Map.of();
        private volatile @Nullable VersionInfo lastVersionInfo;
        private volatile @Nullable Instant lastVersionCheck;
        /** Set when the server is older than API v1.0.1. */
        private volatile boolean useLegacyFeatureApi;

        private Session(AdGuardHomeConfiguration config) {
            this.config = config;
        }
    }

    public AdGuardHomeHandler(Thing thing, HttpClient httpClient) {
        super(thing);
        this.httpClient = httpClient;
    }

    @Override
    public Collection<Class<? extends ThingHandlerService>> getServices() {
        return List.of(AdGuardHomeActions.class);
    }

    @Override
    public void initialize() {
        AdGuardHomeConfiguration config = getConfigAs(AdGuardHomeConfiguration.class);
        String configError = validateConfiguration(config);
        if (configError != null) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, configError);
            return;
        }

        updateStatus(ThingStatus.UNKNOWN);
        Session session = new Session(config);
        currentSession = session;
        pollingJob = scheduler.scheduleWithFixedDelay(() -> poll(session), 0, config.refreshInterval, TimeUnit.SECONDS);
    }

    /**
     * @return the status description of the configuration error, or {@code null} if the configuration is valid
     */
    static @Nullable String validateConfiguration(AdGuardHomeConfiguration config) {
        String hostname = config.hostname.trim();
        if (hostname.isEmpty()) {
            return "@text/offline.configuration-error.hostname";
        }
        if (hostname.contains("/")) {
            return "@text/offline.configuration-error.hostname-format";
        }
        if (config.username.isBlank() != config.password.isBlank()) {
            return "@text/offline.configuration-error.credentials";
        }
        return null;
    }

    @Override
    public void dispose() {
        currentSession = null;
        ScheduledFuture<?> job = pollingJob;
        if (job != null) {
            job.cancel(true);
            pollingJob = null;
        }
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        Session session = currentSession;
        if (session == null) {
            return;
        }
        String channelId = channelUID.getId();
        if (command instanceof RefreshType) {
            State state = session.lastStates.get(channelId);
            if (state != null) {
                updateState(channelId, state);
            }
            return;
        }
        if (!isSupportedCommand(channelId, command)) {
            logger.debug("Unsupported command {} for channel {}", command, channelId);
            return;
        }
        scheduler.execute(() -> executeCommand(session, channelId, command));
    }

    private boolean isSupportedCommand(String channelId, Command command) {
        return switch (channelId) {
            case CHANNEL_PROTECTION, CHANNEL_FILTERING, CHANNEL_SAFE_BROWSING, CHANNEL_PARENTAL_CONTROL,
                    CHANNEL_SAFE_SEARCH, CHANNEL_QUERY_LOG ->
                command instanceof OnOffType;
            case CHANNEL_PROTECTION_PAUSE -> toPauseMillis(command) != null;
            // Only a fixed set of actions is allowed, so the channel cannot be used to send arbitrary requests.
            case CHANNEL_ACTION -> command instanceof StringType action && ACTIONS.contains(action.toString());
            default -> command instanceof OnOffType && getClientChannel(channelId) != null;
        };
    }

    private record ClientChannel(String clientName, ClientSetting setting) {
    }

    /**
     * @return the client and setting of a client channel, or {@code null} if the channel is no client channel
     */
    private @Nullable ClientChannel getClientChannel(String channelId) {
        Channel channel = getThing().getChannel(channelId);
        if (channel == null) {
            return null;
        }
        ClientSetting setting = ClientSetting.fromChannelType(channel.getChannelTypeUID());
        String clientName = channel.getProperties().get(PROPERTY_CLIENT_NAME);
        return setting == null || clientName == null ? null : new ClientChannel(clientName, setting);
    }

    private void executeCommand(Session session, String channelId, Command command) {
        if (!isCurrent(session)) {
            return;
        }
        try {
            switch (channelId) {
                case CHANNEL_PROTECTION -> setProtection(session, command == OnOffType.ON, null);
                case CHANNEL_PROTECTION_PAUSE -> {
                    Long millis = toPauseMillis(command);
                    if (millis != null) {
                        pauseProtection(session, millis);
                    }
                }
                case CHANNEL_FILTERING -> setFiltering(session, command == OnOffType.ON);
                case CHANNEL_SAFE_BROWSING -> setFeature(session, "/safebrowsing", command == OnOffType.ON);
                case CHANNEL_PARENTAL_CONTROL -> setFeature(session, "/parental", command == OnOffType.ON);
                case CHANNEL_SAFE_SEARCH ->
                    updateEnabled(session, "/safesearch/status", "/safesearch/settings", command == OnOffType.ON);
                case CHANNEL_QUERY_LOG ->
                    updateEnabled(session, "/querylog/config", "/querylog/config/update", command == OnOffType.ON);
                case CHANNEL_ACTION -> executeAction(session, command.toString());
                default -> {
                    ClientChannel clientChannel = getClientChannel(channelId);
                    if (clientChannel == null) {
                        return;
                    }
                    if (!setClientSetting(session, clientChannel.clientName(), clientChannel.setting(),
                            command == OnOffType.ON)) {
                        logger.debug("AdGuard Home has no client named '{}'", clientChannel.clientName());
                    }
                }
            }
        } catch (AdGuardHomeException e) {
            handleCommandFailure(session, channelId, e);
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        // Refresh right away so channels reflect the command instead of waiting for the next poll.
        poll(session);
    }

    private void executeAction(Session session, String action) throws AdGuardHomeException, InterruptedException {
        switch (action) {
            case ACTION_REFRESH_FILTERS -> refreshFilters(session);
            case ACTION_CLEAR_DNS_CACHE -> post(session, "/cache_clear", null);
            case ACTION_CHECK_FOR_UPDATE -> checkVersion(session, true);
            default -> {
            }
        }
    }

    /**
     * Reports a failed command or rule action. Only a rejected request is logged as a warning, since the Thing status
     * shows all other failures.
     */
    void handleCommandFailure(Session session, String operation, AdGuardHomeException e) {
        if (!isCurrent(session)) {
            return;
        }
        if (e.isRejected()) {
            logger.warn("AdGuard Home rejected '{}' with HTTP status {}", operation, e.getHttpStatus());
        } else {
            updateStatus(e.getStatusDetail(), e.getMessage());
        }
    }

    /**
     * Converts a pause duration command into milliseconds. Plain numbers are taken as seconds.
     *
     * @return the duration in milliseconds, or {@code null} if the command is not a valid duration
     */
    static @Nullable Long toPauseMillis(Command command) {
        double millis;
        if (command instanceof QuantityType<?> quantity) {
            QuantityType<?> inMillis = quantity.toUnit(MetricPrefix.MILLI(Units.SECOND));
            if (inMillis == null) {
                return null;
            }
            millis = inMillis.doubleValue();
        } else if (command instanceof DecimalType decimal) {
            millis = decimal.doubleValue() * 1000;
        } else {
            return null;
        }
        if (!Double.isFinite(millis) || millis < 0 || millis > Long.MAX_VALUE) {
            return null;
        }
        return Math.round(millis);
    }

    // Operations, also used by the rule actions

    /**
     * Pauses protection for the given time, or resumes it if the time is zero.
     */
    void pauseProtection(Session session, long millis) throws AdGuardHomeException, InterruptedException {
        if (millis == 0) {
            setProtection(session, true, null);
        } else {
            setProtection(session, false, millis);
        }
    }

    private void setProtection(Session session, boolean enabled, @Nullable Long durationMillis)
            throws AdGuardHomeException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("enabled", enabled);
        if (durationMillis != null) {
            body.addProperty("duration", durationMillis);
        }
        post(session, "/protection", body);
    }

    /**
     * Enables or disables safe browsing or parental control. API v1.0.1 added {@code PUT /control/<feature>} and
     * deprecated the older {@code POST /control/<feature>/enable|disable}, so the older form is only used when the
     * server does not know the new one.
     */
    private void setFeature(Session session, String featurePath, boolean enabled)
            throws AdGuardHomeException, InterruptedException {
        if (!session.useLegacyFeatureApi) {
            JsonObject body = new JsonObject();
            body.addProperty("enabled", enabled);
            try {
                send(session, HttpMethod.PUT, featurePath, body);
                return;
            } catch (AdGuardHomeException e) {
                if (!e.isNotFound() && e.getHttpStatus() != HttpStatus.METHOD_NOT_ALLOWED_405) {
                    throw e;
                }
                logger.debug("AdGuard Home does not support PUT {}{}, using the legacy API", API_PATH, featurePath);
                session.useLegacyFeatureApi = true;
            }
        }
        post(session, featurePath + (enabled ? "/enable" : "/disable"), null);
    }

    private void setFiltering(Session session, boolean enabled) throws AdGuardHomeException, InterruptedException {
        // The endpoint also sets the list update interval, so send back the interval the server reports.
        JsonObject status = parseObject(get(session, "/filtering/status"));
        JsonObject body = new JsonObject();
        body.addProperty("enabled", enabled);
        JsonElement interval = status.get("interval");
        if (interval != null) {
            body.add("interval", interval);
        }
        post(session, "/filtering/config", body);
    }

    /**
     * Changes the {@code enabled} flag of a settings object while keeping all other settings unchanged.
     */
    private void updateEnabled(Session session, String readPath, String writePath, boolean enabled)
            throws AdGuardHomeException, InterruptedException {
        JsonObject settings = withEnabled(parseObject(get(session, readPath)), enabled);
        send(session, HttpMethod.PUT, writePath, settings);
    }

    static JsonObject withEnabled(JsonObject settings, boolean enabled) {
        JsonObject copy = settings.deepCopy();
        copy.addProperty("enabled", enabled);
        return copy;
    }

    void refreshFilters(Session session) throws AdGuardHomeException, InterruptedException {
        for (boolean allowlist : new boolean[] { false, true }) {
            JsonObject body = new JsonObject();
            body.addProperty("whitelist", allowlist);
            post(session, "/filtering/refresh", body);
        }
    }

    void addBlocklist(Session session, String name, String url) throws AdGuardHomeException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        body.addProperty("url", url);
        body.addProperty("whitelist", false);
        post(session, "/filtering/add_url", body);
    }

    void removeBlocklist(Session session, String url) throws AdGuardHomeException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("url", url);
        body.addProperty("whitelist", false);
        post(session, "/filtering/remove_url", body);
    }

    /**
     * Enables or disables a blocklist.
     *
     * @return {@code false} if no blocklist with this URL exists
     */
    boolean setBlocklistEnabled(Session session, String url, boolean enabled)
            throws AdGuardHomeException, InterruptedException {
        FilteringStatus status = parse(get(session, "/filtering/status"), FilteringStatus.class);
        FilteringStatus.Filter filter = findBlocklist(status, url);
        if (filter == null) {
            return false;
        }
        // The server replaces name, URL and state at once, so the current name must be sent back.
        JsonObject data = new JsonObject();
        String name = filter.name;
        data.addProperty("name", name == null ? "" : name);
        data.addProperty("url", url);
        data.addProperty("enabled", enabled);
        JsonObject body = new JsonObject();
        body.addProperty("url", url);
        body.addProperty("whitelist", false);
        body.add("data", data);
        post(session, "/filtering/set_url", body);
        return true;
    }

    /**
     * Changes one setting of a persistent client.
     *
     * @return {@code false} if no client with this name exists
     */
    boolean setClientSetting(Session session, String clientName, ClientSetting setting, boolean enabled)
            throws AdGuardHomeException, InterruptedException {
        JsonObject client = findClient(parseClients(get(session, "/clients")), clientName);
        if (client == null) {
            return false;
        }
        boolean globalNeeded = usesGlobalSettings(client) && !(setting == ClientSetting.USE_GLOBAL_SETTINGS && enabled);
        @Nullable
        GlobalSettings global = globalNeeded ? readGlobalSettings(session) : null;
        JsonObject data = withClientSetting(client, setting, enabled, global);
        if (data == null) {
            return true;
        }
        // The server replaces the whole client with the data sent, so every other setting is sent back unchanged.
        JsonObject body = new JsonObject();
        body.addProperty("name", clientName);
        body.add("data", data);
        post(session, "/clients/update", body);
        return true;
    }

    /**
     * The global protection settings that apply to clients using the global settings.
     *
     * @param safeSearch the global safe search settings object
     */
    record GlobalSettings(boolean filtering, boolean safeBrowsing, boolean parental, JsonObject safeSearch) {
        boolean isEnabled(ClientSetting setting) {
            return switch (setting) {
                case USE_GLOBAL_SETTINGS -> true;
                case FILTERING -> filtering;
                case SAFE_BROWSING -> safeBrowsing;
                case PARENTAL_CONTROL -> parental;
                case SAFE_SEARCH -> Boolean.TRUE.equals(getBoolean(safeSearch, "enabled"));
            };
        }
    }

    private GlobalSettings readGlobalSettings(Session session) throws AdGuardHomeException, InterruptedException {
        JsonObject safeSearch = parseObject(get(session, "/safesearch/status"));
        requireState(getBoolean(safeSearch, "enabled"));
        return new GlobalSettings(requireState(parse(get(session, "/filtering/status"), FilteringStatus.class).enabled),
                requireState(parse(get(session, "/safebrowsing/status"), ToggleStatus.class).enabled),
                requireState(parse(get(session, "/parental/status"), ToggleStatus.class).enabled), safeSearch);
    }

    /**
     * Global settings are copied to clients, so a missing state must not be taken as disabled.
     */
    private static boolean requireState(@Nullable Boolean enabled) throws AdGuardHomeException {
        if (enabled == null) {
            throw invalidResponse(null);
        }
        return enabled;
    }

    /**
     * A client whose {@code use_global_settings} flag is missing is treated as using the global settings, which is
     * the server's default.
     */
    static boolean usesGlobalSettings(JsonObject client) {
        return !Boolean.FALSE.equals(getBoolean(client, FIELD_USE_GLOBAL_SETTINGS));
    }

    /**
     * Builds the data of a client with one setting changed.
     *
     * <p>
     * A client using the global settings is switched to its own settings, which take over the global values so that
     * only the requested setting changes. Otherwise its stored (possibly stale) settings would suddenly apply.
     *
     * @param global the global settings; required if the client uses the global settings
     * @return the new client data, or {@code null} if the setting already has the requested effective value
     */
    static @Nullable JsonObject withClientSetting(JsonObject client, ClientSetting setting, boolean enabled,
            @Nullable GlobalSettings global) {
        boolean usesGlobal = usesGlobalSettings(client);
        if (setting == ClientSetting.USE_GLOBAL_SETTINGS) {
            if (usesGlobal == enabled) {
                return null;
            }
            if (enabled) {
                JsonObject data = client.deepCopy();
                data.addProperty(FIELD_USE_GLOBAL_SETTINGS, true);
                return data;
            }
            return withOwnSettings(client, Objects.requireNonNull(global));
        }
        if (!usesGlobal) {
            if (Boolean.valueOf(enabled).equals(setting.getStored(client))) {
                return null;
            }
            JsonObject data = client.deepCopy();
            setting.setStored(data, enabled);
            return data;
        }
        GlobalSettings globalSettings = Objects.requireNonNull(global);
        if (globalSettings.isEnabled(setting) == enabled) {
            return null;
        }
        JsonObject data = withOwnSettings(client, globalSettings);
        setting.setStored(data, enabled);
        return data;
    }

    /**
     * Builds the data of a client that switches from the global settings to its own settings, keeping the effective
     * global protection settings.
     */
    static JsonObject withOwnSettings(JsonObject client, GlobalSettings global) {
        JsonObject data = client.deepCopy();
        data.addProperty(FIELD_USE_GLOBAL_SETTINGS, false);
        data.addProperty("filtering_enabled", global.filtering());
        data.addProperty("safebrowsing_enabled", global.safeBrowsing());
        data.addProperty("parental_enabled", global.parental());
        data.add(FIELD_SAFE_SEARCH, global.safeSearch().deepCopy());
        return data;
    }

    /**
     * Calculates the effective state of a client setting, which is the global one if the client uses the global
     * settings.
     *
     * @param global the global state of the setting, or {@code null} if it is unknown
     * @return the effective state, or {@code null} if it is unknown
     */
    static @Nullable Boolean getClientState(JsonObject client, ClientSetting setting, @Nullable Boolean global) {
        Boolean useGlobalSettings = getBoolean(client, FIELD_USE_GLOBAL_SETTINGS);
        if (setting == ClientSetting.USE_GLOBAL_SETTINGS || useGlobalSettings == null) {
            return useGlobalSettings;
        }
        return useGlobalSettings ? global : setting.getStored(client);
    }

    /**
     * Reads the persistent clients from a {@code GET /control/clients} response. Clients only known from DNS
     * traffic or DHCP ({@code auto_clients}) have no settings of their own and are not included.
     */
    static List<JsonObject> parseClients(String json) throws AdGuardHomeException {
        JsonElement clients = parseObject(json).get("clients");
        if (clients == null || !clients.isJsonArray()) {
            return List.of();
        }
        List<JsonObject> result = new ArrayList<>();
        for (JsonElement client : clients.getAsJsonArray()) {
            if (client.isJsonObject() && getString(client.getAsJsonObject(), "name") != null) {
                result.add(client.getAsJsonObject());
            }
        }
        return result;
    }

    static @Nullable JsonObject findClient(List<JsonObject> clients, String name) {
        return clients.stream().filter(client -> name.equals(getString(client, "name"))).findFirst().orElse(null);
    }

    static @Nullable Boolean getBoolean(JsonObject object, String key) {
        JsonElement element = object.get(key);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()
                ? element.getAsBoolean()
                : null;
    }

    private static @Nullable String getString(JsonObject object, String key) {
        JsonElement element = object.get(key);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString()
                : null;
    }

    /**
     * Assigns a channel ID base to each client name. The filtering channel of a client has the base as its ID, the
     * channels of its other settings append a suffix to it. Clients that already have channels keep their base so
     * that links survive the addition of other clients; bases of new clients are derived from their names and chosen
     * so that none of their channel IDs is used by another client.
     *
     * @param clientNames the names of the clients that need channels
     * @param existingIds the IDs of existing client filtering channels by client name
     * @return the channel ID base of each client name, in the order of {@code clientNames}
     */
    static Map<String, String> assignClientChannelIds(List<String> clientNames, Map<String, String> existingIds) {
        Set<String> usedIds = new HashSet<>();
        Set<String> keptNames = new HashSet<>();
        for (String name : clientNames) {
            String id = existingIds.get(name);
            if (id != null && reserveChannelIds(id, usedIds)) {
                keptNames.add(name);
            }
        }
        Map<String, String> ids = new LinkedHashMap<>();
        for (String name : clientNames) {
            String id = keptNames.contains(name) ? existingIds.get(name) : null;
            if (id == null) {
                String base = CLIENT_CHANNEL_PREFIX + toIdSegment(name);
                id = base;
                for (int suffix = 2; !reserveChannelIds(id, usedIds); suffix++) {
                    id = base + "-" + suffix;
                }
            }
            ids.put(name, id);
        }
        return ids;
    }

    /**
     * Reserves the channel IDs of all settings of a client if none of them is used yet.
     *
     * @return whether the IDs were reserved
     */
    private static boolean reserveChannelIds(String baseId, Set<String> usedIds) {
        List<String> channelIds = Arrays.stream(ClientSetting.values()).map(setting -> setting.channelId(baseId))
                .toList();
        if (channelIds.stream().anyMatch(usedIds::contains)) {
            return false;
        }
        usedIds.addAll(channelIds);
        return true;
    }

    private static String toIdSegment(String name) {
        String segment = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return segment.isEmpty() ? "client" : segment;
    }

    /**
     * Adds the channels of each persistent client and removes the channels of clients that no longer exist.
     *
     * @return the channel ID base of each client name
     */
    private Map<String, String> updateClientChannels(Session session, List<String> clientNames) {
        List<Channel> channels = getThing().getChannels();
        Map<String, String> existingIds = new HashMap<>();
        for (Channel channel : channels) {
            String clientName = channel.getProperties().get(PROPERTY_CLIENT_NAME);
            if (CHANNEL_TYPE_CLIENT_FILTERING.equals(channel.getChannelTypeUID()) && clientName != null) {
                existingIds.put(clientName, channel.getUID().getId());
            }
        }
        Map<String, String> ids = assignClientChannelIds(clientNames, existingIds);
        if (!isCurrent(session)) {
            return ids;
        }

        List<Channel> clientChannels = new ArrayList<>();
        boolean changed = false;
        for (Map.Entry<String, String> entry : ids.entrySet()) {
            String name = entry.getKey();
            for (ClientSetting setting : ClientSetting.values()) {
                String id = setting.channelId(entry.getValue());
                Channel existing = getThing().getChannel(id);
                if (existing != null && setting.channelTypeUID.equals(existing.getChannelTypeUID())
                        && name.equals(existing.getProperties().get(PROPERTY_CLIENT_NAME))) {
                    clientChannels.add(existing);
                } else {
                    changed = true;
                    clientChannels.add(ChannelBuilder.create(new ChannelUID(getThing().getUID(), id), "Switch")
                            .withType(setting.channelTypeUID).withLabel(name + " " + setting.label)
                            .withDescription("Enables or disables " + setting.description
                                    + " for the AdGuard Home client " + name)
                            .withProperties(Map.of(PROPERTY_CLIENT_NAME, name)).build());
                }
            }
        }
        List<Channel> updated = new ArrayList<>();
        channels.stream().filter(channel -> ClientSetting.fromChannelType(channel.getChannelTypeUID()) == null)
                .forEach(updated::add);
        changed |= updated.size() + clientChannels.size() != channels.size();
        if (!changed) {
            return ids;
        }
        updated.addAll(clientChannels);
        logger.debug("Updating client channels of {} for clients {}", getThing().getUID(), clientNames);
        updateThing(editThing().withChannels(updated).build());
        return ids;
    }

    static FilteringStatus.@Nullable Filter findBlocklist(FilteringStatus status, String url) {
        List<FilteringStatus.Filter> filters = status.filters;
        if (filters == null) {
            return null;
        }
        return filters.stream().filter(filter -> url.equals(filter.url)).findFirst().orElse(null);
    }

    // Polling

    private void poll(Session session) {
        if (!isCurrent(session)) {
            return;
        }
        try {
            ServerStatus status = parse(get(session, "/status"), ServerStatus.class);
            if (!isCurrent(session)) {
                return;
            }
            updateStatus(ThingStatus.ONLINE);
            updateServerStatusChannels(session, status);
            updateServerProperties(session, status);

            // The client list is always read, since it decides which client channels exist.
            String clientsJson = getOptionalRaw(session, "/clients");
            List<JsonObject> clients = clientsJson == null ? List.of() : parseClients(clientsJson);
            Map<String, String> clientChannelIds = updateClientChannels(session, clients.stream()
                    .map(client -> Objects.requireNonNull(getString(client, "name"))).sorted().toList());
            boolean clientUsesGlobalSettings = clients.stream().anyMatch(AdGuardHomeHandler::usesGlobalSettings);

            // Read only what linked channels need, since every endpoint is a separate request. Global states are
            // also needed for client channels of clients that use the global settings.
            for (ClientSetting setting : ClientSetting.values()) {
                boolean clientChannelLinked = clientChannelIds.values().stream()
                        .anyMatch(id -> isLinked(setting.channelId(id)));
                boolean globalNeeded = clientChannelLinked && clientUsesGlobalSettings;
                @Nullable
                Boolean global = switch (setting) {
                    case USE_GLOBAL_SETTINGS -> null;
                    case FILTERING -> pollFiltering(session, globalNeeded);
                    case SAFE_BROWSING ->
                        pollToggle(session, CHANNEL_SAFE_BROWSING, "/safebrowsing/status", globalNeeded);
                    case PARENTAL_CONTROL ->
                        pollToggle(session, CHANNEL_PARENTAL_CONTROL, "/parental/status", globalNeeded);
                    case SAFE_SEARCH -> pollToggle(session, CHANNEL_SAFE_SEARCH, "/safesearch/status", globalNeeded);
                };
                if (clientChannelLinked) {
                    for (JsonObject client : clients) {
                        String baseId = clientChannelIds.get(getString(client, "name"));
                        if (baseId != null) {
                            publish(session, setting.channelId(baseId),
                                    toOnOff(getClientState(client, setting, global)));
                        }
                    }
                }
            }
            pollToggle(session, CHANNEL_QUERY_LOG, "/querylog/config", false);
            if (isAnyLinked(STATISTICS_CHANNELS)) {
                updateStatisticsChannels(session, getOptional(session, "/stats", Statistics.class));
            }
            if (isAnyLinked(VERSION_CHANNELS)) {
                Instant lastCheck = session.lastVersionCheck;
                if (lastCheck == null || lastCheck.plus(VERSION_CHECK_INTERVAL).isBefore(Instant.now())) {
                    checkVersion(session, false);
                }
                updateVersionChannels(session, status.version, session.lastVersionInfo);
            }
        } catch (AdGuardHomeException e) {
            if (isCurrent(session)) {
                updateStatus(e.getStatusDetail(), e.getMessage());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Reads the global filtering status if a channel needs it.
     *
     * @return whether filtering is enabled, or {@code null} if it was not read or is unknown
     */
    private @Nullable Boolean pollFiltering(Session session, boolean needed)
            throws AdGuardHomeException, InterruptedException {
        if (!needed && !isAnyLinked(FILTERING_CHANNELS)) {
            return null;
        }
        FilteringStatus filtering = getOptional(session, "/filtering/status", FilteringStatus.class);
        Boolean enabled = filtering == null ? null : filtering.enabled;
        publish(session, CHANNEL_FILTERING, toOnOff(enabled));
        publish(session, CHANNEL_RULES_COUNT, toDecimal(filtering == null ? null : activeRulesCount(filtering)));
        return enabled;
    }

    /**
     * Reads a global feature status if its channel is linked or the state is needed otherwise.
     *
     * @return whether the feature is enabled, or {@code null} if it was not read or is unknown
     */
    private @Nullable Boolean pollToggle(Session session, String channelId, String path, boolean needed)
            throws AdGuardHomeException, InterruptedException {
        if (!needed && !isLinked(channelId)) {
            return null;
        }
        ToggleStatus status = getOptional(session, path, ToggleStatus.class);
        Boolean enabled = status == null ? null : status.enabled;
        publish(session, channelId, toOnOff(enabled));
        return enabled;
    }

    private void checkVersion(Session session, boolean recheckNow) throws AdGuardHomeException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("recheck_now", recheckNow);
        VersionInfo versionInfo;
        try {
            versionInfo = parse(post(session, "/version.json", body), VersionInfo.class);
        } catch (AdGuardHomeException e) {
            // The server answers with an error when it cannot reach the update server.
            if (!e.isRejected() && e.getHttpStatus() < 500) {
                throw e;
            }
            logger.debug("AdGuard Home update check failed with HTTP status {}", e.getHttpStatus());
            versionInfo = null;
        }
        session.lastVersionInfo = versionInfo;
        session.lastVersionCheck = Instant.now();
    }

    private boolean isAnyLinked(Set<String> channelIds) {
        return channelIds.stream().anyMatch(this::isLinked);
    }

    private void updateServerStatusChannels(Session session, ServerStatus status) {
        publish(session, CHANNEL_PROTECTION, toOnOff(status.protectionEnabled));
        publish(session, CHANNEL_RUNNING, toOnOff(status.running));
        Double pauseMillis = status.protectionDisabledDuration;
        publish(session, CHANNEL_PROTECTION_PAUSE,
                pauseMillis == null ? UnDefType.UNDEF : new QuantityType<>(pauseMillis / 1000, Units.SECOND));
    }

    private void updateServerProperties(Session session, ServerStatus status) {
        String version = status.version;
        Map<String, String> properties = version == null || version.isBlank() ? Map.of()
                : Map.of(Thing.PROPERTY_FIRMWARE_VERSION, version);
        if (isCurrent(session) && !properties.equals(session.lastProperties)) {
            updateProperties(properties);
            session.lastProperties = properties;
        }
    }

    private void updateStatisticsChannels(Session session, @Nullable Statistics stats) {
        if (stats == null) {
            STATISTICS_CHANNELS.forEach(channelId -> publish(session, channelId, UnDefType.UNDEF));
            return;
        }
        publish(session, CHANNEL_DNS_QUERIES, toDecimal(stats.numDnsQueries));
        publish(session, CHANNEL_BLOCKED_QUERIES, toDecimal(stats.numBlockedFiltering));
        publish(session, CHANNEL_SAFE_BROWSING_BLOCKED, toDecimal(stats.numReplacedSafebrowsing));
        publish(session, CHANNEL_PARENTAL_BLOCKED, toDecimal(stats.numReplacedParental));
        publish(session, CHANNEL_SAFE_SEARCH_ENFORCED, toDecimal(stats.numReplacedSafesearch));
        publish(session, CHANNEL_BLOCKED_RATIO, toQuantity(blockedRatio(stats), Units.PERCENT));
        Double seconds = stats.avgProcessingTime;
        publish(session, CHANNEL_AVERAGE_PROCESSING_TIME,
                toQuantity(seconds == null ? null : seconds * 1000, MetricPrefix.MILLI(Units.SECOND)));
    }

    private void updateVersionChannels(Session session, @Nullable String currentVersion,
            @Nullable VersionInfo versionInfo) {
        String latestVersion = versionInfo == null || Boolean.TRUE.equals(versionInfo.disabled) ? null
                : versionInfo.newVersion;
        publish(session, CHANNEL_LATEST_VERSION,
                latestVersion == null || latestVersion.isBlank() ? UnDefType.UNDEF : new StringType(latestVersion));
        publish(session, CHANNEL_UPDATE_AVAILABLE, toOnOff(isUpdateAvailable(currentVersion, versionInfo)));
    }

    /**
     * Calculates the share of DNS queries blocked by filtering rules in percent.
     *
     * @return the ratio, 0 if there were no queries, or {@code null} if the counters are missing
     */
    static @Nullable Double blockedRatio(Statistics stats) {
        Double queries = stats.numDnsQueries;
        Double blocked = stats.numBlockedFiltering;
        if (queries == null || blocked == null) {
            return null;
        }
        return queries <= 0 ? 0.0 : blocked * 100 / queries;
    }

    /**
     * @return the number of rules in all enabled blocklists
     */
    static double activeRulesCount(FilteringStatus status) {
        List<FilteringStatus.Filter> filters = status.filters;
        if (filters == null) {
            return 0;
        }
        return filters.stream().filter(filter -> Boolean.TRUE.equals(filter.enabled)).map(filter -> filter.rulesCount)
                .mapToDouble(count -> count == null ? 0 : count).sum();
    }

    /**
     * @return whether a newer version is available, or {@code null} if this is unknown
     */
    static @Nullable Boolean isUpdateAvailable(@Nullable String currentVersion, @Nullable VersionInfo versionInfo) {
        if (versionInfo == null || Boolean.TRUE.equals(versionInfo.disabled) || currentVersion == null) {
            return null;
        }
        String newVersion = versionInfo.newVersion;
        return newVersion != null && !newVersion.isBlank() && !newVersion.equals(currentVersion);
    }

    private void publish(Session session, String channelId, State state) {
        if (!isCurrent(session)) {
            return;
        }
        session.lastStates.put(channelId, state);
        updateState(channelId, state);
    }

    private static State toDecimal(@Nullable Double value) {
        return value == null ? UnDefType.UNDEF : new DecimalType(value);
    }

    private static State toOnOff(@Nullable Boolean value) {
        return value == null ? UnDefType.UNDEF : OnOffType.from(value);
    }

    private static <Q extends Quantity<Q>> State toQuantity(@Nullable Double value, Unit<Q> unit) {
        return value == null ? UnDefType.UNDEF : new QuantityType<>(value, unit);
    }

    // HTTP

    /**
     * @return the current session, or {@code null} if the handler is not initialized
     */
    @Nullable
    Session getSession() {
        return currentSession;
    }

    private boolean isCurrent(Session session) {
        return session.equals(currentSession);
    }

    /**
     * Polls the server right away so channels reflect a change made by a rule action.
     */
    void refreshAfterAction(Session session) {
        scheduler.execute(() -> poll(session));
    }

    /**
     * Reads an endpoint that older server versions may not provide.
     *
     * @return the parsed response, or {@code null} if the server does not know the endpoint
     */
    private <T> @Nullable T getOptional(Session session, String path, Class<T> type)
            throws AdGuardHomeException, InterruptedException {
        String json = getOptionalRaw(session, path);
        return json == null ? null : parse(json, type);
    }

    /**
     * Reads an endpoint that older server versions may not provide.
     *
     * @return the response body, or {@code null} if the server does not know the endpoint
     */
    private @Nullable String getOptionalRaw(Session session, String path)
            throws AdGuardHomeException, InterruptedException {
        try {
            return get(session, path);
        } catch (AdGuardHomeException e) {
            if (e.isNotFound()) {
                logger.debug("AdGuard Home does not support {}{}", API_PATH, path);
                return null;
            }
            throw e;
        }
    }

    private String get(Session session, String path) throws AdGuardHomeException, InterruptedException {
        return send(session, HttpMethod.GET, path, null);
    }

    private String post(Session session, String path, @Nullable JsonObject body)
            throws AdGuardHomeException, InterruptedException {
        return send(session, HttpMethod.POST, path, body);
    }

    /**
     * Sends a request to the AdGuard Home API.
     *
     * @param path the path below {@code /control}
     * @param body the JSON request body, or {@code null} to send a request without body
     * @return the response body
     */
    private String send(Session session, HttpMethod method, String path, @Nullable JsonObject body)
            throws AdGuardHomeException, InterruptedException {
        AdGuardHomeConfiguration config = session.config;
        // Redirects are not followed so the credentials are never sent to another location.
        Request request = httpClient.newRequest(config.hostname.trim(), config.port)
                .scheme(config.useHttps ? "https" : "http").method(method).path(API_PATH + path).followRedirects(false)
                .timeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!config.username.isBlank()) {
            String credentials = Base64.getEncoder()
                    .encodeToString((config.username + ":" + config.password).getBytes(StandardCharsets.UTF_8));
            request.headers(headers -> headers.put(HttpHeader.AUTHORIZATION, "Basic " + credentials));
        }
        // The server rejects a Content-Type on requests without body, so it is only set together with a body.
        if (body != null) {
            request.body(new StringRequestContent("application/json", GSON.toJson(body), StandardCharsets.UTF_8));
        }

        ContentResponse response;
        try {
            response = request.send();
        } catch (TimeoutException | ExecutionException e) {
            logger.debug("Request {} {}{} to AdGuard Home at {}:{} failed: {}", method, API_PATH, path, config.hostname,
                    config.port, e.getMessage());
            throw new AdGuardHomeException(ThingStatusDetail.COMMUNICATION_ERROR,
                    "@text/offline.communication-error.unreachable", e);
        }

        int status = response.getStatus();
        if (status == HttpStatus.UNAUTHORIZED_401 || status == HttpStatus.FORBIDDEN_403) {
            throw new AdGuardHomeException(ThingStatusDetail.CONFIGURATION_ERROR,
                    "@text/offline.configuration-error.authentication", status);
        }
        if (status != HttpStatus.OK_200) {
            logger.debug("Request {} {}{} to AdGuard Home returned HTTP status {}: {}", method, API_PATH, path, status,
                    response.getContentAsString());
            throw new AdGuardHomeException(ThingStatusDetail.COMMUNICATION_ERROR,
                    "@text/offline.communication-error.http-status [\"" + status + "\"]", status);
        }
        return response.getContentAsString();
    }

    static <T> T parse(String json, Class<T> type) throws AdGuardHomeException {
        @Nullable
        T result;
        try {
            result = GSON.fromJson(json, type);
        } catch (JsonParseException e) {
            throw invalidResponse(e);
        }
        if (result == null) {
            throw invalidResponse(null);
        }
        return result;
    }

    static JsonObject parseObject(String json) throws AdGuardHomeException {
        try {
            JsonElement element = JsonParser.parseString(json);
            if (element.isJsonObject()) {
                return element.getAsJsonObject();
            }
        } catch (JsonParseException e) {
            throw invalidResponse(e);
        }
        throw invalidResponse(null);
    }

    private static AdGuardHomeException invalidResponse(@Nullable Throwable cause) {
        String description = "@text/offline.communication-error.invalid-response";
        return cause == null
                ? new AdGuardHomeException(ThingStatusDetail.COMMUNICATION_ERROR, description,
                        AdGuardHomeException.NO_RESPONSE)
                : new AdGuardHomeException(ThingStatusDetail.COMMUNICATION_ERROR, description, cause);
    }
}
