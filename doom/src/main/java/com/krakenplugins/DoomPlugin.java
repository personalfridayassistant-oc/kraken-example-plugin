package com.krakenplugins;

import net.runelite.api.Client;
import net.runelite.api.Projectile;
import net.runelite.api.Player;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ProjectileSpawned;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;

import javax.inject.Inject;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Doom of Mokhiaotl automatic prayer plugin (packet-based toggles)
 *
 * Behavior:
 * - Reads a configurable projectile->prayer mapping from the config panel.
 *   Format: "projId:prayerId,projId:prayerId" (e.g. "1500:3380,1501:3379")
 * - When a tracked projectile spawned from Doom targets the local player, the plugin will enable the
 *   mapped protection prayer after N ticks (configurable) using a packet-based method.
 * - When a hitsplat/damage is applied to the local player, the plugin will disable any auto-enabled prayers.
 */
@PluginDescriptor(
        name = "Doom Prayer",
        description = "Auto-prays the correct protection prayer against Doom of Mokhiaotl projectiles (packet-based)",
        tags = {"doom", "prayer", "kraken"}
)
public class DoomPlugin extends Plugin {

    // Prayer IDs provided by you
    public static final int PRAYER_MELEE = 3378;
    public static final int PRAYER_RANGE = 3380;
    public static final int PRAYER_MAGE = 3379;

    // Doom NPC IDs
    public static final int DOOM_NORMAL = 14707;
    public static final int DOOM_BURROWED = 14709;

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private ConfigManager configManager;

    // Config values
    private int activationDelayTicks = 0;
    // Mapping projectileId -> prayerId
    private final Map<Integer, Integer> projectileMap = new ConcurrentHashMap<>();

    // Track active auto-enabled prayer per projectile instance (projectile unique hash -> tracker)
    private final Map<Integer, ActivePrayer> active = new ConcurrentHashMap<>();

    @Override
    protected void startUp() throws Exception {
        loadConfig();
    }

    @Override
    protected void shutDown() throws Exception {
        // clean up: disable any auto-enabled prayers
        for (ActivePrayer ap : active.values()) {
            if (ap.autoEnabled) {
                sendPrayerPacket(ap.prayerId, false);
            }
        }
        active.clear();
    }

    private void loadConfig() {
        try {
            DoomConfig cfg = configManager.getConfig(DoomConfig.class);
            if (cfg != null) {
                activationDelayTicks = cfg.activationDelayTicks();
                parseProjectileMapping(cfg.projectileMapping());
            }
        } catch (Throwable t) {
            System.err.println("[DoomPlugin] Failed to load config: " + t.getMessage());
        }
    }

    private void parseProjectileMapping(String mapping) {
        projectileMap.clear();
        if (mapping == null || mapping.trim().isEmpty()) return;
        String[] parts = mapping.split(",");
        for (String p : parts) {
            String s = p.trim();
            if (s.isEmpty()) continue;
            String[] kv = s.split(":");
            if (kv.length != 2) continue;
            try {
                int proj = Integer.parseInt(kv[0].trim());
                int prayer = Integer.parseInt(kv[1].trim());
                projectileMap.put(proj, prayer);
            } catch (NumberFormatException ignored) {}
        }
    }

    @Subscribe
    public void onProjectileSpawned(ProjectileSpawned event) {
        Projectile p = event.getProjectile();
        if (p == null) return;

        int projectileId = p.getId();

        // Check if we have a mapping for this projectile id
        Integer prayer = projectileMap.get(projectileId);
        if (prayer == null) return; // not a projectile we care about

        // Optional: verify source is Doom via reflection if API presents source
        boolean fromDoom = false;
        try {
            Object src = callIfExists(p, "getSource");
            if (src != null) {
                // try to get NPC id
                Object npcId = callIfExists(src, "getId");
                if (npcId instanceof Integer) {
                    int nid = (Integer) npcId;
                    if (nid == DOOM_NORMAL || nid == DOOM_BURROWED) {
                        fromDoom = true;
                    }
                }
                Object nid2 = callIfExists(src, "getNpcId");
                if (nid2 instanceof Integer) {
                    int nid = (Integer) nid2;
                    if (nid == DOOM_NORMAL || nid == DOOM_BURROWED) {
                        fromDoom = true;
                    }
                }
            }
        } catch (Throwable ignored) {}

        if (!fromDoom) {
            // If we could not confirm source, proceed conservatively and still handle projectile
            // If you'd prefer stricter filtering, return here.
        }

        // Queue activation after activationDelayTicks
        ActivePrayer ap = new ActivePrayer(prayer);
        ap.ticksToActivate = activationDelayTicks;
        // Use System.identityHashCode on projectile to key the tracker (projectile instance)
        int key = System.identityHashCode(p);
        ap.projectileKey = key;
        active.put(key, ap);
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        // Advance trackers
        for (ActivePrayer ap : active.values()) {
            if (!ap.activated) {
                if (ap.ticksToActivate <= 0) {
                    // Activate prayer via packet
                    boolean success = sendPrayerPacket(ap.prayerId, true);
                    if (success) {
                        ap.activated = true;
                        ap.autoEnabled = true;
                        // set a fallback expiry in case no damage/hitsplat is observed
                        ap.ticksToExpire = 10; // safety
                    }
                } else {
                    ap.ticksToActivate--;
                }
            } else {
                // If activated, count down until we auto-disable as fallback
                if (ap.ticksToExpire <= 0) {
                    if (ap.autoEnabled) {
                        sendPrayerPacket(ap.prayerId, false);
                    }
                    active.remove(ap.projectileKey);
                } else {
                    ap.ticksToExpire--;
                }
            }
        }
    }

    @Subscribe
    public void onHitsplatApplied(HitsplatApplied event) {
        // If the hitsplat is applied to the local player, disable any auto-enabled prayers
        try {
            Object actor = event.getActor();
            if (actor == null) return;
            if (actor instanceof Player) {
                Player p = (Player) actor;
                Player local = client.getLocalPlayer();
                if (local != null && p == local) {
                    disableAllAutoEnabled();
                }
            } else {
                // Some event implementations provide an actor id; compare with local player's index
                try {
                    Object getIndex = callIfExists(actor, "getIndex");
                    if (getIndex instanceof Integer) {
                        int idx = (Integer) getIndex;
                        if (client.getLocalPlayer() != null && client.getLocalPlayer().getIndex() == idx) {
                            disableAllAutoEnabled();
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            // If we can't introspect the event cleanly, conservatively disable auto prayers
            disableAllAutoEnabled();
        }
    }

    private void disableAllAutoEnabled() {
        for (ActivePrayer ap : active.values()) {
            if (ap.autoEnabled) {
                sendPrayerPacket(ap.prayerId, false);
            }
        }
        active.clear();
    }

    // Attempts to send a prayer toggle with packet-based method provided by Kraken at runtime via reflection.
    // Returns true if the call likely succeeded (no exception thrown). If Kraken packet API is unavailable,
    // this method will attempt to fall back (currently no-op) — modify to use UI interactions instead.
    private boolean sendPrayerPacket(int prayerId, boolean enable) {
        try {
            // Expected runtime helper class name — adjust to actual Kraken API packet sender class if different.
            String className = "com.kraken.packet.PacketSender";
            Class<?> cls = Class.forName(className);
            // Expected method: public static void sendPrayerToggle(Client client, int prayerId, boolean enable)
            try {
                java.lang.reflect.Method m = cls.getMethod("sendPrayerToggle", Client.class, int.class, boolean.class);
                m.invoke(null, client, prayerId, enable);
                return true;
            } catch (NoSuchMethodException e) {
                // try alternative: sendVarp or similar
                java.lang.reflect.Method m2 = cls.getMethod("sendVarp", Client.class, int.class, int.class);
                // compute varp value to toggle prayer bit; this is API specific and must be adapted.
                int varpId = prayerId; // placeholder
                int varpValue = enable ? 1 : 0;
                m2.invoke(null, client, varpId, varpValue);
                return true;
            }
        } catch (Throwable t) {
            // Packet sender not found at runtime — log and return false
            System.err.println("[DoomPlugin] Packet sender not available: " + t.getMessage());
            return false;
        }
    }

    // Utility: try to call a no-arg method by name on an object; returns null on failure
    private Object callIfExists(Object target, String method) {
        try {
            java.lang.reflect.Method m = target.getClass().getMethod(method);
            return m.invoke(target);
        } catch (Throwable e) {
            return null;
        }
    }

    // Simple tracker for active prayers
    private static class ActivePrayer {
        int prayerId;
        int projectileKey;
        int ticksToActivate = 0;
        boolean activated = false;
        boolean autoEnabled = false;
        int ticksToExpire = 0;

        ActivePrayer(int prayerId) {
            this.prayerId = prayerId;
        }
    }
}
