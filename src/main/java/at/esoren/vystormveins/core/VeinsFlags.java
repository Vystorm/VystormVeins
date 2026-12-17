package at.esoren.vystormveins.core;

import at.esoren.vystormveins.VeinsRuntime;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.region.AreaFlag;
import java.util.EnumMap;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Checks optional area flags for mining features. Server thread only. Internal, not API. */
public interface VeinsFlags {
    /** Identifies a tracked location or area flag. Any thread. */
    enum Key {
        VEIN_MINING("vein-mining"), DEEP_VEINS("deep-veins"), VEIN_REGROWTH("vein-regrowth"),
        MINING_CLAIMS("mining-claims"), PROSPECTING("prospecting");

        final String id;
        Key(String id) { this.id = id; }
    }

    VeinsFlags NONE = new VeinsFlags() {};
    default boolean denied(Key key, Player player, Location at, boolean tell) { return false; }
    default boolean regrowthDenied(Location at) { return false; }

    /** Delegates area checks to registered Core flags. Server thread only. */
    final class Registered implements VeinsFlags {
        private final EnumMap<Key, AreaFlag> flags = new EnumMap<>(Key.class);

        Registered(API core, VeinsRuntime plugin) {
            var registry = core.area().flags();
            for (Key key : Key.values()) {
                String label = "area-flag." + key.id;
                flags.put(key, registry.register(plugin.owner, key.id,
                        key == Key.VEIN_REGROWTH ? AreaFlag.Kind.WORLD : AreaFlag.Kind.PLAYER,
                        plugin.texts().ref(label), plugin.texts().ref(label + "-desc")));
            }
        }

        public boolean denied(Key key, Player player, Location at, boolean tell) {
            AreaFlag flag = flags.get(key);
            return !(tell ? flag.allowedOrTell(player, at) : flag.allowed(player, at));
        }

        public boolean regrowthDenied(Location at) { return !flags.get(Key.VEIN_REGROWTH).allowed(at); }
    }
}
