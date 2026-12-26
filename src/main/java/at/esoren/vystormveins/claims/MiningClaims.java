package at.esoren.vystormveins.claims;

import java.util.*;

/**
 * Mining claims: a player reserves the ore vein they found for a while. Each claim is a set of block positions with an
 * owner and an end time; one claim per player (a new one replaces the old), no block in two claims. Expired claims are
 * ignored and dropped on the next change. Saved with absolute expiry; every change is reported to {@link #onChange}
 * (see {@link ClaimsSaver}), so claims also survive a crash. Synchronized: on Folia claims change on region threads
 * while the snapshot for the file is taken on the global thread. Internal, not API.
 */
public final class MiningClaims {
    /** A claimed vein; {@code blocks} are packed positions ({@link #key}). Any thread. Internal, not API. */
    public record Claim(UUID owner, String ownerName, UUID world, String family, long until, Set<Long> blocks) {}

    private final Map<UUID, Claim> byOwner = new HashMap<>();
    private final Map<UUID, Map<Long, UUID>> owners = new HashMap<>();
    private volatile Runnable changed = () -> {};

    /** Called after every change of the claims (not after {@link #load}). Internal, not API. */
    public void onChange(Runnable listener) { changed = listener == null ? () -> {} : listener; }

    /** Internal, not API. */
    public static long key(int x, int y, int z) { return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF); }

    /** Result of {@link #claim}: {@code ok}, {@code taken} (with the other owner's claim) or {@code empty}. Any thread. Internal, not API. */
    public record Result(String code, Claim claim) {}

    /** Claims {@code blocks} for {@code owner} until {@code until}; refuses when any of them belongs to someone else. Internal, not API. */
    public synchronized Result claim(UUID owner, String ownerName, UUID world, String family, Collection<Long> blocks, long now, long until) {
        if (blocks.isEmpty()) return new Result("empty", null);
        prune(now);
        Map<Long, UUID> map = owners.getOrDefault(world, Map.of());
        for (long block : blocks) {
            UUID other = map.get(block);
            if (other != null && !other.equals(owner)) return new Result("taken", byOwner.get(other));
        }
        drop(owner);
        Claim claim = new Claim(owner, ownerName, world, family, until, Set.copyOf(blocks));
        byOwner.put(owner, claim);
        Map<Long, UUID> worldMap = owners.computeIfAbsent(world, w -> new HashMap<>());
        for (long block : blocks) worldMap.put(block, owner);
        changed.run();
        return new Result("ok", claim);
    }

    /** The live claim covering a block, if any. Internal, not API. */
    public synchronized Optional<Claim> at(UUID world, long block, long now) {
        UUID owner = owners.getOrDefault(world, Map.of()).get(block);
        Claim claim = owner == null ? null : byOwner.get(owner);
        return claim == null || claim.until() <= now ? Optional.empty() : Optional.of(claim);
    }

    /** Internal, not API. */
    public synchronized Optional<Claim> of(UUID owner, long now) {
        Claim claim = byOwner.get(owner);
        return claim == null || claim.until() <= now ? Optional.empty() : Optional.of(claim);
    }

    /** The owner mined one of their blocks: it leaves the claim; returns the blocks left (0 = claim ended). */
    synchronized int mined(UUID world, long block) {
        Map<Long, UUID> map = owners.get(world);
        UUID owner = map == null ? null : map.remove(block);
        Claim claim = owner == null ? null : byOwner.get(owner);
        if (claim == null) return 0;
        Set<Long> rest = new HashSet<>(claim.blocks());
        rest.remove(block);
        if (rest.isEmpty()) byOwner.remove(owner);
        else byOwner.put(owner, new Claim(owner, claim.ownerName(), claim.world(), claim.family(), claim.until(), Set.copyOf(rest)));
        changed.run();
        return rest.size();
    }

    synchronized boolean release(UUID owner) {
        if (!drop(owner)) return false;
        changed.run();
        return true;
    }

    private boolean drop(UUID owner) {
        Claim claim = byOwner.remove(owner);
        if (claim == null) return false;
        Map<Long, UUID> map = owners.get(claim.world());
        if (map != null) { for (long block : claim.blocks()) map.remove(block, owner); if (map.isEmpty()) owners.remove(claim.world()); }
        return true;
    }

    /** Drops expired claims (the file is not touched for that: expired claims are skipped when written and loaded). */
    synchronized void prune(long now) {
        for (UUID owner : List.copyOf(byOwner.keySet())) if (byOwner.get(owner).until() <= now) drop(owner);
    }

    /** Internal, not API. */
    public synchronized void load(java.nio.file.Path file, long now) throws Exception {
        if (!java.nio.file.Files.exists(file)) return;
        var data = new org.bukkit.configuration.file.YamlConfiguration();
        data.load(file.toFile());
        MiningClaims restored = new MiningClaims();
        for (String id : data.getKeys(false)) {
            var row = java.util.Objects.requireNonNull(data.getConfigurationSection(id));
            long until = row.getLong("until");
            if (until <= now) continue;
            var result = restored.claim(UUID.fromString(id), row.getString("name", id),
                    UUID.fromString(row.getString("world")), java.util.Objects.requireNonNull(row.getString("family")),
                    row.getLongList("blocks"), now, until);
            if (!result.code.equals("ok")) throw new IllegalArgumentException("Invalid stored claim " + id);
        }
        byOwner.clear();
        owners.clear();
        byOwner.putAll(restored.byOwner);
        owners.putAll(restored.owners);
    }

    /** Writes the claims at once (on the calling thread). Internal, not API. */
    public void save(java.nio.file.Path file, long now) throws java.io.IOException {
        write(file, snapshot(now));
    }

    /** The live claims as the text of claims.yml; cheap, taken where the claims change. Internal, not API. */
    public synchronized String snapshot(long now) {
        var data = new org.bukkit.configuration.file.YamlConfiguration();
        for (Claim claim : byOwner.values()) {
            if (claim.until() <= now) continue;
            var row = data.createSection(claim.owner().toString());
            row.set("name", claim.ownerName());
            row.set("world", claim.world().toString());
            row.set("family", claim.family());
            row.set("until", claim.until());
            row.set("blocks", List.copyOf(claim.blocks()));
        }
        return data.saveToString();
    }

    /** Writes a {@link #snapshot} atomically (temporary file, then move); any thread. Internal, not API. */
    public static void write(java.nio.file.Path file, String content) throws java.io.IOException {
        java.nio.file.Files.createDirectories(file.toAbsolutePath().getParent());
        var tmp = java.nio.file.Files.createTempFile(file.toAbsolutePath().getParent(), "claims-", ".tmp");
        try {
            java.nio.file.Files.writeString(tmp, content, java.nio.charset.StandardCharsets.UTF_8);
            java.nio.file.Files.move(tmp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally { java.nio.file.Files.deleteIfExists(tmp); }
    }

    synchronized int size() { return byOwner.size(); }
    /** Internal, not API. */
    public synchronized void clear() {
        boolean any = !byOwner.isEmpty();
        byOwner.clear();
        owners.clear();
        if (any) changed.run();
    }
}
