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
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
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
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.thing.binding.ThingHandlerService;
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

    private volatile AdGuardHomeConfiguration config = new AdGuardHomeConfiguration();
    private @Nullable ScheduledFuture<?> pollingJob;
    /** Last state published per channel, used to answer REFRESH commands without querying the server. */
    private final Map<String, State> lastStates = new ConcurrentHashMap<>();
    private volatile Map<String, String> lastProperties = Map.of();
    private volatile @Nullable VersionInfo lastVersionInfo;
    private volatile @Nullable Instant lastVersionCheck;
    /** Set when the server is older than API v1.0.1; reset on initialize in case the server was upgraded. */
    private volatile boolean useLegacyFeatureApi;
    /** Cleared on dispose so that polls and commands still in flight do not publish stale state. */
    private volatile boolean active;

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
        this.config = config;
        lastStates.clear();
        lastProperties = Map.of();
        lastVersionInfo = null;
        lastVersionCheck = null;
        useLegacyFeatureApi = false;

        updateStatus(ThingStatus.UNKNOWN);
        active = true;
        pollingJob = scheduler.scheduleWithFixedDelay(this::poll, 0, config.refreshInterval, TimeUnit.SECONDS);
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
        active = false;
        ScheduledFuture<?> job = pollingJob;
        if (job != null) {
            job.cancel(true);
            pollingJob = null;
        }
        lastStates.clear();
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        String channelId = channelUID.getId();
        if (command instanceof RefreshType) {
            State state = lastStates.get(channelId);
            if (state != null) {
                updateState(channelId, state);
            }
            return;
        }
        if (!isSupportedCommand(channelId, command)) {
            logger.debug("Unsupported command {} for channel {}", command, channelId);
            return;
        }
        scheduler.execute(() -> executeCommand(channelId, command));
    }

    private boolean isSupportedCommand(String channelId, Command command) {
        return switch (channelId) {
            case CHANNEL_PROTECTION, CHANNEL_FILTERING, CHANNEL_SAFE_BROWSING, CHANNEL_PARENTAL_CONTROL,
                    CHANNEL_SAFE_SEARCH, CHANNEL_QUERY_LOG ->
                command instanceof OnOffType;
            case CHANNEL_PROTECTION_PAUSE -> toPauseMillis(command) != null;
            // Only a fixed set of actions is allowed, so the channel cannot be used to send arbitrary requests.
            case CHANNEL_ACTION -> command instanceof StringType action && ACTIONS.contains(action.toString());
            default -> false;
        };
    }

    private void executeCommand(String channelId, Command command) {
        if (!active) {
            return;
        }
        AdGuardHomeConfiguration config = this.config;
        try {
            switch (channelId) {
                case CHANNEL_PROTECTION -> setProtection(config, command == OnOffType.ON, null);
                case CHANNEL_PROTECTION_PAUSE -> {
                    Long millis = toPauseMillis(command);
                    if (millis != null) {
                        pauseProtection(config, millis);
                    }
                }
                case CHANNEL_FILTERING -> setFiltering(config, command == OnOffType.ON);
                case CHANNEL_SAFE_BROWSING -> setFeature(config, "/safebrowsing", command == OnOffType.ON);
                case CHANNEL_PARENTAL_CONTROL -> setFeature(config, "/parental", command == OnOffType.ON);
                case CHANNEL_SAFE_SEARCH ->
                    updateEnabled(config, "/safesearch/status", "/safesearch/settings", command == OnOffType.ON);
                case CHANNEL_QUERY_LOG ->
                    updateEnabled(config, "/querylog/config", "/querylog/config/update", command == OnOffType.ON);
                case CHANNEL_ACTION -> executeAction(config, command.toString());
                default -> {
                    return;
                }
            }
        } catch (AdGuardHomeException e) {
            handleCommandFailure(channelId, e);
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        // Refresh right away so channels reflect the command instead of waiting for the next poll.
        poll();
    }

    private void executeAction(AdGuardHomeConfiguration config, String action)
            throws AdGuardHomeException, InterruptedException {
        switch (action) {
            case ACTION_REFRESH_FILTERS -> refreshFilters(config);
            case ACTION_CLEAR_DNS_CACHE -> post(config, "/cache_clear", null);
            case ACTION_CHECK_FOR_UPDATE -> checkVersion(config, true);
            default -> {
            }
        }
    }

    private void handleCommandFailure(String operation, AdGuardHomeException e) {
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
    void pauseProtection(AdGuardHomeConfiguration config, long millis)
            throws AdGuardHomeException, InterruptedException {
        if (millis == 0) {
            setProtection(config, true, null);
        } else {
            setProtection(config, false, millis);
        }
    }

    private void setProtection(AdGuardHomeConfiguration config, boolean enabled, @Nullable Long durationMillis)
            throws AdGuardHomeException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("enabled", enabled);
        if (durationMillis != null) {
            body.addProperty("duration", durationMillis);
        }
        post(config, "/protection", body);
    }

    /**
     * Enables or disables safe browsing or parental control. API v1.0.1 added {@code PUT /control/<feature>} and
     * deprecated the older {@code POST /control/<feature>/enable|disable}, so the older form is only used when the
     * server does not know the new one.
     */
    private void setFeature(AdGuardHomeConfiguration config, String featurePath, boolean enabled)
            throws AdGuardHomeException, InterruptedException {
        if (!useLegacyFeatureApi) {
            JsonObject body = new JsonObject();
            body.addProperty("enabled", enabled);
            try {
                send(config, HttpMethod.PUT, featurePath, body);
                return;
            } catch (AdGuardHomeException e) {
                if (!e.isNotFound() && e.getHttpStatus() != HttpStatus.METHOD_NOT_ALLOWED_405) {
                    throw e;
                }
                logger.debug("AdGuard Home does not support PUT {}{}, using the legacy API", API_PATH, featurePath);
                useLegacyFeatureApi = true;
            }
        }
        post(config, featurePath + (enabled ? "/enable" : "/disable"), null);
    }

    private void setFiltering(AdGuardHomeConfiguration config, boolean enabled)
            throws AdGuardHomeException, InterruptedException {
        // The endpoint also sets the list update interval, so send back the interval the server reports.
        JsonObject status = parseObject(get(config, "/filtering/status"));
        JsonObject body = new JsonObject();
        body.addProperty("enabled", enabled);
        JsonElement interval = status.get("interval");
        if (interval != null) {
            body.add("interval", interval);
        }
        post(config, "/filtering/config", body);
    }

    /**
     * Changes the {@code enabled} flag of a settings object while keeping all other settings unchanged.
     */
    private void updateEnabled(AdGuardHomeConfiguration config, String readPath, String writePath, boolean enabled)
            throws AdGuardHomeException, InterruptedException {
        JsonObject settings = withEnabled(parseObject(get(config, readPath)), enabled);
        send(config, HttpMethod.PUT, writePath, settings);
    }

    static JsonObject withEnabled(JsonObject settings, boolean enabled) {
        JsonObject copy = settings.deepCopy();
        copy.addProperty("enabled", enabled);
        return copy;
    }

    void refreshFilters(AdGuardHomeConfiguration config) throws AdGuardHomeException, InterruptedException {
        for (boolean allowlist : new boolean[] { false, true }) {
            JsonObject body = new JsonObject();
            body.addProperty("whitelist", allowlist);
            post(config, "/filtering/refresh", body);
        }
    }

    void addBlocklist(AdGuardHomeConfiguration config, String name, String url)
            throws AdGuardHomeException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        body.addProperty("url", url);
        body.addProperty("whitelist", false);
        post(config, "/filtering/add_url", body);
    }

    void removeBlocklist(AdGuardHomeConfiguration config, String url)
            throws AdGuardHomeException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("url", url);
        body.addProperty("whitelist", false);
        post(config, "/filtering/remove_url", body);
    }

    /**
     * Enables or disables a blocklist.
     *
     * @return {@code false} if no blocklist with this URL exists
     */
    boolean setBlocklistEnabled(AdGuardHomeConfiguration config, String url, boolean enabled)
            throws AdGuardHomeException, InterruptedException {
        FilteringStatus status = parse(get(config, "/filtering/status"), FilteringStatus.class);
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
        post(config, "/filtering/set_url", body);
        return true;
    }

    static FilteringStatus.@Nullable Filter findBlocklist(FilteringStatus status, String url) {
        List<FilteringStatus.Filter> filters = status.filters;
        if (filters == null) {
            return null;
        }
        return filters.stream().filter(filter -> url.equals(filter.url)).findFirst().orElse(null);
    }

    // Polling

    private void poll() {
        if (!active) {
            return;
        }
        AdGuardHomeConfiguration config = this.config;
        try {
            ServerStatus status = parse(get(config, "/status"), ServerStatus.class);
            if (!active) {
                return;
            }
            updateStatus(ThingStatus.ONLINE);
            updateServerStatusChannels(status);
            updateServerProperties(status);

            // Read only what linked channels need, since every endpoint is a separate request.
            if (isAnyLinked(FILTERING_CHANNELS)) {
                FilteringStatus filtering = getOptional(config, "/filtering/status", FilteringStatus.class);
                publish(CHANNEL_FILTERING, toOnOff(filtering == null ? null : filtering.enabled));
                publish(CHANNEL_RULES_COUNT, toDecimal(filtering == null ? null : activeRulesCount(filtering)));
            }
            if (isLinked(CHANNEL_SAFE_BROWSING)) {
                ToggleStatus safeBrowsing = getOptional(config, "/safebrowsing/status", ToggleStatus.class);
                publish(CHANNEL_SAFE_BROWSING, toOnOff(safeBrowsing == null ? null : safeBrowsing.enabled));
            }
            if (isLinked(CHANNEL_PARENTAL_CONTROL)) {
                ToggleStatus parental = getOptional(config, "/parental/status", ToggleStatus.class);
                publish(CHANNEL_PARENTAL_CONTROL, toOnOff(parental == null ? null : parental.enabled));
            }
            if (isLinked(CHANNEL_SAFE_SEARCH)) {
                ToggleStatus safeSearch = getOptional(config, "/safesearch/status", ToggleStatus.class);
                publish(CHANNEL_SAFE_SEARCH, toOnOff(safeSearch == null ? null : safeSearch.enabled));
            }
            if (isLinked(CHANNEL_QUERY_LOG)) {
                ToggleStatus queryLog = getOptional(config, "/querylog/config", ToggleStatus.class);
                publish(CHANNEL_QUERY_LOG, toOnOff(queryLog == null ? null : queryLog.enabled));
            }
            if (isAnyLinked(STATISTICS_CHANNELS)) {
                updateStatisticsChannels(getOptional(config, "/stats", Statistics.class));
            }
            if (isAnyLinked(VERSION_CHANNELS)) {
                Instant lastCheck = lastVersionCheck;
                if (lastCheck == null || lastCheck.plus(VERSION_CHECK_INTERVAL).isBefore(Instant.now())) {
                    checkVersion(config, false);
                }
                updateVersionChannels(status.version, lastVersionInfo);
            }
        } catch (AdGuardHomeException e) {
            if (active) {
                updateStatus(e.getStatusDetail(), e.getMessage());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void checkVersion(AdGuardHomeConfiguration config, boolean recheckNow)
            throws AdGuardHomeException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("recheck_now", recheckNow);
        VersionInfo versionInfo;
        try {
            versionInfo = parse(post(config, "/version.json", body), VersionInfo.class);
        } catch (AdGuardHomeException e) {
            // The server answers with an error when it cannot reach the update server.
            if (!e.isRejected() && e.getHttpStatus() < 500) {
                throw e;
            }
            logger.debug("AdGuard Home update check failed with HTTP status {}", e.getHttpStatus());
            versionInfo = null;
        }
        lastVersionInfo = versionInfo;
        lastVersionCheck = Instant.now();
    }

    private boolean isAnyLinked(Set<String> channelIds) {
        return channelIds.stream().anyMatch(this::isLinked);
    }

    private void updateServerStatusChannels(ServerStatus status) {
        publish(CHANNEL_PROTECTION, toOnOff(status.protectionEnabled));
        publish(CHANNEL_RUNNING, toOnOff(status.running));
        Double pauseMillis = status.protectionDisabledDuration;
        publish(CHANNEL_PROTECTION_PAUSE,
                pauseMillis == null ? UnDefType.UNDEF : new QuantityType<>(pauseMillis / 1000, Units.SECOND));
    }

    private void updateServerProperties(ServerStatus status) {
        String version = status.version;
        Map<String, String> properties = version == null || version.isBlank() ? Map.of()
                : Map.of(Thing.PROPERTY_FIRMWARE_VERSION, version);
        if (!properties.equals(lastProperties)) {
            updateProperties(properties);
            lastProperties = properties;
        }
    }

    private void updateStatisticsChannels(@Nullable Statistics stats) {
        if (stats == null) {
            STATISTICS_CHANNELS.forEach(channelId -> publish(channelId, UnDefType.UNDEF));
            return;
        }
        publish(CHANNEL_DNS_QUERIES, toDecimal(stats.numDnsQueries));
        publish(CHANNEL_BLOCKED_QUERIES, toDecimal(stats.numBlockedFiltering));
        publish(CHANNEL_SAFE_BROWSING_BLOCKED, toDecimal(stats.numReplacedSafebrowsing));
        publish(CHANNEL_PARENTAL_BLOCKED, toDecimal(stats.numReplacedParental));
        publish(CHANNEL_SAFE_SEARCH_ENFORCED, toDecimal(stats.numReplacedSafesearch));
        publish(CHANNEL_BLOCKED_RATIO, toQuantity(blockedRatio(stats), Units.PERCENT));
        Double seconds = stats.avgProcessingTime;
        publish(CHANNEL_AVERAGE_PROCESSING_TIME,
                toQuantity(seconds == null ? null : seconds * 1000, MetricPrefix.MILLI(Units.SECOND)));
    }

    private void updateVersionChannels(@Nullable String currentVersion, @Nullable VersionInfo versionInfo) {
        String latestVersion = versionInfo == null || Boolean.TRUE.equals(versionInfo.disabled) ? null
                : versionInfo.newVersion;
        publish(CHANNEL_LATEST_VERSION,
                latestVersion == null || latestVersion.isBlank() ? UnDefType.UNDEF : new StringType(latestVersion));
        publish(CHANNEL_UPDATE_AVAILABLE, toOnOff(isUpdateAvailable(currentVersion, versionInfo)));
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

    private void publish(String channelId, State state) {
        if (!active) {
            return;
        }
        lastStates.put(channelId, state);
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

    AdGuardHomeConfiguration getConfiguration() {
        return config;
    }

    boolean isActive() {
        return active;
    }

    /**
     * Polls the server right away so channels reflect a change made by a rule action.
     */
    void refreshAfterAction() {
        scheduler.execute(this::poll);
    }

    /**
     * Reads an endpoint that older server versions may not provide.
     *
     * @return the parsed response, or {@code null} if the server does not know the endpoint
     */
    private <T> @Nullable T getOptional(AdGuardHomeConfiguration config, String path, Class<T> type)
            throws AdGuardHomeException, InterruptedException {
        try {
            return parse(get(config, path), type);
        } catch (AdGuardHomeException e) {
            if (e.isNotFound()) {
                logger.debug("AdGuard Home does not support {}{}", API_PATH, path);
                return null;
            }
            throw e;
        }
    }

    private String get(AdGuardHomeConfiguration config, String path) throws AdGuardHomeException, InterruptedException {
        return send(config, HttpMethod.GET, path, null);
    }

    private String post(AdGuardHomeConfiguration config, String path, @Nullable JsonObject body)
            throws AdGuardHomeException, InterruptedException {
        return send(config, HttpMethod.POST, path, body);
    }

    /**
     * Sends a request to the AdGuard Home API.
     *
     * @param path the path below {@code /control}
     * @param body the JSON request body, or {@code null} to send a request without body
     * @return the response body
     */
    private String send(AdGuardHomeConfiguration config, HttpMethod method, String path, @Nullable JsonObject body)
            throws AdGuardHomeException, InterruptedException {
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
