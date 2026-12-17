package at.esoren.vystormveins.regrowth;

import org.bukkit.configuration.ConfigurationSection;

/** Reads the effective regrowth settings for a deposit. Server thread only. Internal, not API. */
public record RegrowthOptions(boolean enabled,long intervalMillis,boolean sound,String message) {
    static final String DEFAULT_MESSAGE="default";
    /** {@code default} or the German text of versions before 1.15.0: the warning comes from the language files. */
    static boolean languageText(String message) { return "default".equalsIgnoreCase(message.strip()) || message.startsWith("[VystormVeins] Achtung"); }
    /** Internal, not API. */
    public static RegrowthOptions read(ConfigurationSection config,String path,RegrowthOptions fallback) {
        return new RegrowthOptions(config.getBoolean(path+".enabled",fallback.enabled),
                Math.clamp(config.getLong(path+".interval-seconds",fallback.intervalMillis/1000),1,86400)*1000,
                config.getBoolean(path+".warning-sound",fallback.sound),
                config.getString(path+".warning-message",fallback.message));
    }
    /** Internal, not API. */
    public static RegrowthOptions defaults(ConfigurationSection config) {
        return read(config,"regrowth",new RegrowthOptions(false,60000,true,DEFAULT_MESSAGE));
    }
}
