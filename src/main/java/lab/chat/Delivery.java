package lab.chat;

/**
 * How the server makes sure a stored message reaches a recipient who was offline
 * (docs/design/05-deep-dives.md section 1). Set with DELIVERY=inbox|cursor|naive.
 */
enum Delivery {
    /** Step 2: push to whoever is online, and forget. Kept to measure against. */
    NAIVE,
    /** Option A: one inbox row per recipient, deleted on ack, pushed again on connect. */
    INBOX,
    /** Option B: a sequence number per chat; the client asks for what comes after its cursor. */
    CURSOR;

    static Delivery parse(String value) {
        return valueOf(value.trim().toUpperCase());
    }
}
