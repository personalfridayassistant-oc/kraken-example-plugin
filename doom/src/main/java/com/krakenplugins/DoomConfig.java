package com.krakenplugins;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("doomprayer")
public interface DoomConfig extends Config {

    @ConfigItem(
            keyName = "activationDelayTicks",
            name = "Activation delay (ticks)",
            description = "Number of game ticks to wait after projectile spawn before enabling the protection prayer"
    )
    default int activationDelayTicks() {
        return 0;
    }

    @ConfigItem(
            keyName = "projectileMapping",
            name = "Projectile -> Prayer mapping",
            description = "Comma-separated mapping of projectileId:prayerId. Example: 1500:3380,1501:3379"
    )
    default String projectileMapping() {
        // Default mappings provided by user: projectileIDs map to protection prayers
        // Range projectile 3380 -> Protect from Missiles (3380)
        // Melee projectile 3378 -> Protect from Melee (3378)
        // Mage projectile 3379 -> Protect from Magic (3379)
        return "3380:3380,3378:3378,3379:3379";
    }
}
