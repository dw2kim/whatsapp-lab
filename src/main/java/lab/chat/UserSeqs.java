package lab.chat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Step 7: one counter per user in Redis, "seq:bob" = how many messages were ever stored in bob's chats,
 * his own included
 * (docs/design/05-deep-dives.md section 5). Every ping carries it. A client that counted fewer
 * knows that Pub/Sub dropped something, and asks for its inbox.
 *
 * One counter for all of a user's clients (step 8): each push goes to all of them, also to the one
 * that sent the message, so they all count the same.
 *
 * Only a hint: the inbox (Postgres) is the record. If Redis is down or loses the counter, the
 * worst case is a useless sync or a late message. Not used with DELIVERY=cursor or naive.
 */
@Component
class UserSeqs {

    private static final Logger log = LoggerFactory.getLogger(UserSeqs.class);
    private static final String PREFIX = "seq:";

    /**
     * INCR for every key. A script and not a pipeline: Spring opens a new connection for each
     * pipeline (we have no pool), but sends a script over the one connection the app shares.
     */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> COUNT = RedisScript.of("""
            local numbers = {}
            for i, key in ipairs(KEYS) do
              numbers[i] = redis.call('INCR', key)
            end
            return numbers""", List.class);

    private final StringRedisTemplate redis;
    private final boolean on;

    UserSeqs(StringRedisTemplate redis, @Value("${lab.delivery}") String delivery) {
        this.redis = redis;
        this.on = Delivery.parse(delivery) == Delivery.INBOX;
    }

    /**
     * +1 for each of these users, in one round trip. Call after the message is committed: a
     * client that sees the new number must find the message in its inbox. Empty if Redis fails.
     */
    Map<String, Long> next(Collection<String> users) {
        return ask(users, "count", list -> redis.execute(COUNT, list));
    }

    /** The numbers as they are now, in one round trip (0 = nothing yet). Empty if Redis fails. */
    Map<String, Long> current(Collection<String> users) {
        return ask(users, "read", list -> redis.opsForValue().multiGet(list));
    }

    private interface Command {
        List<?> run(List<String> keys);
    }

    private Map<String, Long> ask(Collection<String> users, String what, Command command) {
        if (!on || users.isEmpty()) {
            return Map.of();
        }
        List<String> names = new ArrayList<>(users);
        try {
            List<?> numbers = command.run(names.stream().map(user -> PREFIX + user).toList());
            Map<String, Long> byUser = new HashMap<>();
            for (int i = 0; i < names.size(); i++) {
                Object number = numbers.get(i);
                byUser.put(names.get(i), number == null ? 0 : Long.parseLong(number.toString()));
            }
            return byUser;
        } catch (RuntimeException e) {
            log.warn("cannot {} user sequences: {}", what, e.toString());
            return Map.of();
        }
    }
}
