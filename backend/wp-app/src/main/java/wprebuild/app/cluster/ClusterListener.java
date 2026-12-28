package wprebuild.app.cluster;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Objects;
import java.util.Properties;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Dedicated {@code LISTEN wp_cluster} connection, not taken from Hikari (ADR-017 §5). */
public final class ClusterListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ClusterListener.class);
    private static final long HEALTH_INTERVAL_NANOS = Duration.ofSeconds(30).toNanos();
    private static final long INITIAL_BACKOFF_MILLIS = 1_000L;
    private static final long MAX_BACKOFF_MILLIS = 30_000L;
    private static final int NOTIFY_WAIT_MILLIS = 1000;
    private static final int APPLICATION_NAME_MAX = 63;
    private static final String APPLICATION_NAME_PREFIX = "wp-cluster-listen-";

    private final String jdbcUrl;
    private final String username;
    private final String password;
    private final String instanceId;
    private final ApplicationEventPublisher events;
    private final ClusterMeters meters;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Object connectionLock = new Object();
    private volatile boolean running;
    private volatile boolean connected;
    private volatile int generation;
    private volatile Connection connection;
    private volatile Thread thread;

    public ClusterListener(
            String jdbcUrl,
            String username,
            String password,
            String instanceId,
            ApplicationEventPublisher events,
            ClusterMeters meters) {
        this.jdbcUrl = Objects.requireNonNull(jdbcUrl, "jdbcUrl");
        this.username = Objects.requireNonNull(username, "username");
        this.password = password == null ? "" : password;
        this.instanceId = Objects.requireNonNull(instanceId, "instance id");
        this.events = Objects.requireNonNull(events, "events");
        this.meters = Objects.requireNonNull(meters, "meters");
        if (jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("jdbc url must not be blank");
        }
        if (instanceId.isBlank()) {
            throw new IllegalArgumentException("instance id must not be blank");
        }
    }

    static String applicationName(String instanceId) {
        String id = Objects.requireNonNull(instanceId, "instance id");
        int budget = APPLICATION_NAME_MAX - APPLICATION_NAME_PREFIX.length();
        if (id.length() > budget) {
            id = id.substring(id.length() - budget);
        }
        return APPLICATION_NAME_PREFIX + id;
    }

    public boolean connected() {
        return connected;
    }

    @Override
    public void start() {
        synchronized (connectionLock) {
            if (running) {
                return;
            }
            running = true;
            int gen = ++generation;
            thread = Thread.ofVirtual().name("wp-cluster-listen-", 0).start(() -> loop(gen));
        }
    }

    @Override
    public void stop() {
        Thread current;
        synchronized (connectionLock) {
            running = false;
            connected = false;
            current = thread;
            thread = null;
        }
        closeQuietly();
        if (current != null) {
            current.interrupt();
            try {
                current.join(Duration.ofSeconds(5));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void loop(int gen) {
        boolean everConnected = false;
        long backoffMillis = INITIAL_BACKOFF_MILLIS;
        long nextHealthAt = 0L;
        try {
            while (running && generation == gen) {
                try {
                    Connection current = ensureConnection(everConnected, gen);
                    if (current == null) {
                        backoffMillis = nextBackoff(backoffMillis);
                        continue;
                    }
                    everConnected = true;
                    backoffMillis = INITIAL_BACKOFF_MILLIS;
                    PGNotification[] notifications =
                            current.unwrap(PGConnection.class).getNotifications(NOTIFY_WAIT_MILLIS);
                    if (!running || generation != gen) {
                        return;
                    }
                    if (current.isClosed()) {
                        throw new SQLException("cluster listen connection closed");
                    }
                    if (notifications != null) {
                        for (PGNotification notification : notifications) {
                            dispatch(notification.getParameter());
                        }
                    }
                    long now = System.nanoTime();
                    if (now >= nextHealthAt) {
                        healthCheck(current);
                        nextHealthAt = now + HEALTH_INTERVAL_NANOS;
                    }
                } catch (SQLException | RuntimeException failure) {
                    if (!running || generation != gen) {
                        return;
                    }
                    log.warn("cluster listen connection failed; reconnecting", failure);
                    connected = false;
                    closeQuietly();
                    if (!sleep(backoffMillis)) {
                        return;
                    }
                    backoffMillis = nextBackoff(backoffMillis);
                }
            }
        } finally {
            connected = false;
            closeQuietly();
        }
    }

    private Connection ensureConnection(boolean everConnected, int gen) throws SQLException {
        Connection existing;
        synchronized (connectionLock) {
            if (generation != gen) {
                return null;
            }
            existing = connection;
        }
        if (existing != null && !existing.isClosed()) {
            return existing;
        }
        Connection opened = open();
        synchronized (connectionLock) {
            if (!running || generation != gen) {
                closeQuietly(opened);
                return null;
            }
            connection = opened;
            connected = true;
        }
        if (everConnected) {
            meters.broadcastReconnect();
            try {
                events.publishEvent(new ClusterNotificationsResumed());
            } catch (RuntimeException handler) {
                log.error("failed to publish cluster notifications resumed", handler);
                meters.broadcastHandlerError();
            }
        }
        return opened;
    }

    private Connection open() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", username);
        properties.setProperty("password", password);
        properties.setProperty("ApplicationName", applicationName(instanceId));
        properties.setProperty("connectTimeout", "10");
        properties.setProperty("socketTimeout", "10");
        properties.setProperty("tcpKeepAlive", "true");
        Connection opened = DriverManager.getConnection(jdbcUrl, properties);
        try {
            opened.setAutoCommit(true);
            try (Statement statement = opened.createStatement()) {
                statement.execute("LISTEN wp_cluster");
            }
            return opened;
        } catch (SQLException ex) {
            closeQuietly(opened);
            throw ex;
        }
    }

    private static void healthCheck(Connection current) throws SQLException {
        try (Statement statement = current.createStatement();
                ResultSet rows = statement.executeQuery("select 1")) {
            if (!rows.next()) {
                throw new SQLException("cluster listen health check returned no row");
            }
        }
    }

    private void dispatch(String parameter) {
        try {
            JsonNode node = json.readTree(parameter);
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("cluster notification is not a JSON object");
            }
            String type = text(node, "type");
            String origin = text(node, "origin");
            String payload = text(node, "payload");
            if (instanceId.equals(origin)) {
                return;
            }
            events.publishEvent(new ClusterMessageReceived(type, payload, origin));
            meters.broadcastReceived(type);
        } catch (RuntimeException failed) {
            log.error("failed to handle cluster notification", failed);
            meters.broadcastHandlerError();
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString()) {
            throw new IllegalArgumentException("cluster notification missing " + field);
        }
        return value.asString();
    }

    private static long nextBackoff(long current) {
        return Math.min(current * 2, MAX_BACKOFF_MILLIS);
    }

    private boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return running;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void closeQuietly() {
        Connection toClose;
        synchronized (connectionLock) {
            toClose = connection;
            connection = null;
        }
        closeQuietly(toClose);
    }

    private static void closeQuietly(Connection toClose) {
        if (toClose == null) {
            return;
        }
        try {
            toClose.close();
        } catch (SQLException ignored) {
            log.debug("closing cluster listen connection failed", ignored);
        }
    }
}
