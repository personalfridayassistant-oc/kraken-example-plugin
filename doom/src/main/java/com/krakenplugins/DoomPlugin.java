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
 */
@PluginDescriptor(
        name = "Doom Prayer",
        description = "Auto-prays the correct protection prayer against Doom of Mokhiaotl projectiles (packet-based)",
        tags = {"doom", "prayer", "kraken"}
)
public class DoomPlugin extends Plugin {

    // Doom NPC IDs (as provided earlier)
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

    // Track active auto-enabled prayer per projectile instance
    private final Map<Integer, ActivePrayer> active = new ConcurrentHashMap<>();

    @Override
    protected void startUp() throws Exception {
        loadConfig();
    }

    @Override
    protected void shutDown() throws Exception {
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
        Integer prayer = projectileMap.get(projectileId);
        if (prayer == null) return;

        // Queue activation
        ActivePrayer ap = new ActivePrayer(prayer);
        ap.ticksToActivate = activationDelayTicks;
        int key = System.identityHashCode(p);
        ap.projectileKey = key;
        active.put(key, ap);
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        for (ActivePrayer ap : active.values()) {
            if (!ap.activated) {
                if (ap.ticksToActivate <= 0) {
                    boolean success = sendPrayerPacket(ap.prayerId, true);
                    if (success) {
                        ap.activated = true;
                        ap.autoEnabled = true;
                        ap.ticksToExpire = 10;
                    }
                } else {
                    ap.ticksToActivate--;
                }
            } else {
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

    private boolean sendPrayerPacket(int prayerId, boolean enable) {
        try {
            String className = "com.kraken.packet.PacketSender";
            Class<?> cls = Class.forName(className);
            try {
                java.lang.reflect.Method m = cls.getMethod("sendPrayerToggle", Client.class, int.class, boolean.class);
                m.invoke(null, client, prayerId, enable);
                return true;
            } catch (NoSuchMethodException e) {
                java.lang.reflect.Method m2 = cls.getMethod("sendVarp", Client.class, int.class, int.class);
                int varpId = prayerId;
                int varpValue = enable ? 1 : 0;
                m2.invoke(null, client, varpId, varpValue);
                return true;
            }
        } catch (Throwable t) {
            System.err.println("[DoomPlugin] Packet sender not available: " + t.getMessage());
            return false;
        }
    }

    private Object callIfExists(Object target, String method) {
        try {
            java.lang.reflect.Method m = target.getClass().getMethod(method);
            return m.invoke(target);
        } catch (Throwable e) {
            return null;
        }
    }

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
