package lab.chat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import jakarta.annotation.PreDestroy;

/**
 * ROUTE=pubsub: one Redis channel per user, "user:bob". The server holding bob's socket
 * subscribes to it; whoever has a message for bob publishes to it. No server needs to know
 * where bob is.
 *
 * Redis keeps nothing: no subscriber, or Redis down, and the push is gone. That is fine
 * because the inbox (Postgres) still has the message.
 */
@Component
@ConditionalOnProperty(name = "lab.route", havingValue = "pubsub")
class PubSubRouter implements Router, MessageListener {

    private static final Logger log = LoggerFactory.getLogger(PubSubRouter.class);
    private static final String PREFIX = "user:";

    /** How many servers subscribe to this channel? PUBSUB NUMSUB answers [channel, number]. */
    private static final RedisScript<Long> SUBSCRIBERS =
            RedisScript.of("return redis.call('PUBSUB', 'NUMSUB', ARGV[1])[2]", Long.class);

    private final Sockets sockets;
    private final StringRedisTemplate redis;
    private final double drop;
    private final RedisMessageListenerContainer subscriptions = new RedisMessageListenerContainer();

    /** Step 9: users whose subscribe or unsubscribe failed. Empty as long as Redis answers. */
    private final Set<String> toRepair = new HashSet<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    PubSubRouter(Sockets sockets, StringRedisTemplate redis, RedisConnectionFactory connections,
            @Value("${lab.pubsub.drop}") double drop,
            @Value("${lab.pubsub.repair-every}") Duration repairEvery) {
        this.sockets = sockets;
        this.drop = drop;
        this.redis = redis;
        // One virtual thread per message, so one slow client does not hold up the others.
        // Two quick messages may swap places: order is best effort, clients sort by createdAt.
        var threads = new SimpleAsyncTaskExecutor("pubsub-");
        threads.setVirtualThreads(true);
        subscriptions.setTaskExecutor(threads);
        subscriptions.setConnectionFactory(connections);
        subscriptions.afterPropertiesSet();
        // Never published to. It keeps the subscription connection open when nobody is online;
        // otherwise the first users to connect at the same moment race to open it.
        subscriptions.addMessageListener(this, new ChannelTopic("keep-open"));
        subscriptions.start();
        timer.scheduleWithFixedDelay(this::repair, repairEvery.toMillis(), repairEvery.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** synchronized: a closing old socket must not unsubscribe the new one's channel. */
    @Override
    public synchronized void register(String userId, String clientId, WebSocketSession session) {
        if (!session.isOpen()) {
            return;                                        // died while waiting here; must not replace a newer one
        }
        sockets.register(userId, clientId, session);
        try {
            // Returns after Redis confirmed. Only then may the caller read the inbox: a message
            // stored after that read is published to a channel we already listen to.
            subscriptions.addMessageListener(this, channel(userId));
        } catch (RuntimeException e) {
            log.warn("subscribe for {} failed, no live pushes until it is repaired: {}", userId, e.toString());
            toRepair.add(userId);
        }
    }

    @Override
    public synchronized void unregister(String userId, String clientId, WebSocketSession session) {
        sockets.unregister(userId, clientId, session);
        if (sockets.has(userId)) {
            return;                                        // another client, or already back on a newer socket
        }
        try {
            subscriptions.removeMessageListener(this, channel(userId));
        } catch (RuntimeException e) {
            log.warn("unsubscribe for {} failed: {}", userId, e.toString());
            toRepair.add(userId);
        }
    }

    /**
     * Step 9: Redis was down when a user came or left. Now the subscription means "online", so it must
     * become right again. Looks at who is here now, not at what failed: they may have come back.
     */
    private synchronized void repair() {
        for (String userId : List.copyOf(toRepair)) {
            try {
                subscriptions.addMessageListener(this, channel(userId));
                if (!sockets.has(userId)) {
                    // Only after subscribing again: Spring forgot the channel when the unsubscribe
                    // failed, and for a channel it does not know it sends nothing to Redis.
                    subscriptions.removeMessageListener(this, channel(userId));
                }
                toRepair.remove(userId);
                log.info("subscription of {} repaired", userId);
            } catch (RuntimeException e) {
                return;                                    // Redis is still down; next time
            }
        }
    }

    /** PUBLISH answers how many servers were subscribed; 0 = the user is online nowhere. */
    @Override
    public boolean push(String userId, String json) {
        try {
            Long servers = redis.convertAndSend(PREFIX + userId, json);
            return servers != null && servers > 0;
        } catch (RuntimeException e) {
            log.warn("publish for {} failed: {}", userId, e.toString());
            return false;
        }
    }

    /**
     * A server subscribes to user:bob as long as it holds a socket of bob's. So Redis knows already who
     * is online: nobody has to store it, or ask the other servers.
     */
    @Override
    public boolean isOnline(String userId) {
        if (sockets.has(userId)) {
            return true;
        }
        try {
            Long servers = redis.execute(SUBSCRIBERS, List.of(), PREFIX + userId);
            return servers != null && servers > 0;
        } catch (RuntimeException e) {
            log.warn("cannot ask if {} is online: {}", userId, e.toString());
            return false;                                  // then they see the last time we know, or null
        }
    }

    /** Runs on every server that subscribed to this user's channel. */
    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        if (ThreadLocalRandom.current().nextDouble() < drop) {
            // Step 7, on purpose. The sender's server cannot tell: PUBLISH answered 1.
            log.info("push on {} dropped", channel);
            return;
        }
        sockets.push(channel.substring(PREFIX.length()), new String(message.getBody(), StandardCharsets.UTF_8));
    }

    private static ChannelTopic channel(String userId) {
        return new ChannelTopic(PREFIX + userId);
    }

    @PreDestroy
    void stop() throws Exception {
        timer.shutdownNow();
        subscriptions.destroy();
    }
}
