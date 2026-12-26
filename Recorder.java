package local.pvpanalysis;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

public class Recorder implements ClientModInitializer {
    private static final long SEC = 1_000_000_000L;
    private record Ev(long nanos, Map<String, Object> data) {}

    private Config cfg;
    private final ArrayDeque<Ev> events = new ArrayDeque<>();
    private final ArrayDeque<Saver.Frame> frames = new ArrayDeque<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "pvp-analysis");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final AtomicInteger pending = new AtomicInteger();

    private boolean inCombat, dead, sprinting, using, attackDown, useDown, attackedEntity;
    private long combatStart, lastCombat, lastHitByPlayer, lastFrame, lastSample;
    private float health = -1, opponentHealth = -1;
    private Player opponent;
    private String opponentName, cause, useItem;
    private int epoch, useTicks;

    @Override
    public void onInitializeClient() {
        cfg = Config.load();
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> mc.execute(this::reset));
        AttackEntityCallback.EVENT.register((p, level, hand, target, hit) -> {
            var mc = Minecraft.getInstance();
            if (level.isClientSide() && p == mc.player && target instanceof Player other) {
                attackedEntity = true;
                engage(other);
                attack(mc.player, other, "hit_attempt");
            }
            return InteractionResult.PASS;
        });
    }

    private Map<String, Object> event(String type) {
        var m = new LinkedHashMap<String, Object>();
        m.put("type", type);
        events.add(new Ev(System.nanoTime(), m));
        return m;
    }

    private void engage(Player other) {
        long now = System.nanoTime();
        if (!inCombat) { inCombat = true; combatStart = now; }
        lastCombat = now;
        if (other != opponent) {
            opponent = other;
            opponentName = other.getName().getString();
            opponentHealth = -1;
        }
    }

    private void attack(LocalPlayer me, Player target, String type) {
        var m = event(type);
        float charge = me.getAttackStrengthScale(0.5f);
        m.put("cooldown", charge);
        m.put("onCooldown", charge < 0.9f);
        m.put("sprinting", me.isSprinting());
        m.put("yaw", me.getYRot());
        m.put("pitch", me.getXRot());
        if (target != null) spatial(m, me, target);
    }

    private void spatial(Map<String, Object> m, LocalPlayer me, Player o) {
        m.put("opponent", o.getName().getString());
        m.put("distance", me.distanceTo(o));
        var box = o.getBoundingBox();
        var eye = me.getEyePosition();
        double dx = Math.max(0, Math.max(box.minX - eye.x, eye.x - box.maxX));
        double dy = Math.max(0, Math.max(box.minY - eye.y, eye.y - box.maxY));
        double dz = Math.max(0, Math.max(box.minZ - eye.z, eye.z - box.maxZ));
        m.put("reach", Math.sqrt(dx * dx + dy * dy + dz * dz));
        var c = box.getCenter().subtract(eye);
        double yaw = Math.toDegrees(Math.atan2(-c.x, c.z));
        double pitch = -Math.toDegrees(Math.atan2(c.y, Math.hypot(c.x, c.z)));
        m.put("aimYawError", ((me.getYRot() - yaw) % 360 + 540) % 360 - 180);
        m.put("aimPitchError", me.getXRot() - pitch);
    }

    private static String id(ItemStack s) {
        return BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
    }

    private void tick(Minecraft mc) {
        LocalPlayer me = mc.player;
        if (me == null || mc.level == null || mc.gameMode == null) return;
        long now = System.nanoTime();
        boolean isDead = me.isDeadOrDying();
        boolean spectator = me.isSpectator();
        if (dead) { dead = isDead || spectator; health = -1; return; }

        float hp = me.getHealth() + me.getAbsorptionAmount();
        var src = me.getLastDamageSource();
        if (health >= 0 && hp != health) {
            var m = event("self_health");
            m.put("health", hp);
            m.put("delta", hp - health);
            if (hp < health && src != null) {
                cause = src.getMsgId();
                m.put("cause", cause);
                if (src.getEntity() instanceof Player other && other != me) {
                    engage(other);
                    lastHitByPlayer = now;
                    m.put("yaw", me.getYRot());
                    m.put("pitch", me.getXRot());
                    spatial(m, me, other);
                }
            }
        }
        health = hp;

        // Some duel servers move you to spectator instead of killing you
        boolean lost = isDead || (spectator && now - lastHitByPlayer < 3 * SEC);
        if (lost) {
            if (inCombat && now - lastHitByPlayer < 10 * SEC) save(mc, now, isDead ? "death" : "spectator");
            reset();
            dead = true;
            return;
        }
        if (inCombat && now - lastCombat > cfg.combatTimeoutSeconds * SEC) {
            inCombat = false;
            opponent = null;
            opponentName = null;
        }

        if (opponent != null && opponent.isAlive()) {
            float oh = opponent.getHealth() + opponent.getAbsorptionAmount();
            if (opponentHealth >= 0 && oh != opponentHealth) {
                var m = event("opponent_health");
                m.put("health", oh);
                m.put("delta", oh - opponentHealth);
                spatial(m, me, opponent);
            }
            opponentHealth = oh;
        }

        if (me.isSprinting() != sprinting) {
            sprinting = me.isSprinting();
            event("sprint").put("active", sprinting);
        }

        // Swings that did not connect with any player
        boolean attack = mc.mouseHandler.isMouseGrabbed() && mc.options.keyAttack.isDown();
        if (attack && !attackDown && !attackedEntity && inCombat) attack(me, opponent, "swing_miss");
        attackDown = attack;
        attackedEntity = false;

        boolean use = mc.mouseHandler.isMouseGrabbed() && mc.options.keyUse.isDown();
        if (use && !useDown) {
            String held = id(me.getMainHandItem());
            if (held.contains("potion")) event("potion_throw_or_start").put("item", held);
        }
        useDown = use;
        if (me.isUsingItem()) {
            if (!using) {
                useItem = id(me.getUseItem());
                useTicks = me.getUseItem().getUseDuration(me);
                event("use_start").put("item", useItem);
            }
            using = true;
        } else if (using) {
            var m = event("use_end");
            m.put("item", useItem);
            m.put("expectedTicks", useTicks);
            using = false;
        }

        // Position samples at 4 Hz
        if (now - lastSample >= SEC / 4) {
            lastSample = now;
            var m = event("sample");
            m.put("pos", new double[] {me.getX(), me.getY(), me.getZ()});
            m.put("yaw", me.getYRot());
            m.put("pitch", me.getXRot());
            if (opponent != null && opponent.isAlive()) {
                spatial(m, me, opponent);
                m.put("opponentPos", new double[] {opponent.getX(), opponent.getY(), opponent.getZ()});
            }
        }

        // Keep only the lead-in while idle; cap memory during long fights
        long keep = now - (inCombat ? cfg.maxClipSeconds : cfg.leadInSeconds) * SEC;
        while (!events.isEmpty() && events.peekFirst().nanos() < keep) events.removeFirst();
        while (!frames.isEmpty() && frames.peekFirst().nanos() < keep) frames.removeFirst();

        if (cfg.video && now - lastFrame >= SEC / cfg.fps - 5_000_000 && pending.get() < 1
                && (inCombat || mc.level.players().stream().anyMatch(p -> p != me && p.distanceTo(me) < 32))) {
            lastFrame = now;
            capture(mc, now);
        }
    }

    private void capture(Minecraft mc, long nanos) {
        int at = epoch;
        pending.incrementAndGet();
        try {
            Screenshot.takeScreenshot(Compat.target(mc), img -> {
                int w = img.getWidth(), h = img.getHeight();
                // Read only the pixels the video needs, not the whole screen
                int outW = cfg.width, outH = cfg.height;
                int[] px = new int[outW * outH];
                try (img) {
                    for (int y = 0; y < outH; y++)
                        for (int x = 0; x < outW; x++)
                            px[y * outW + x] = img.getPixel(x * w / outW, y * h / outH);
                }
                worker.execute(() -> {
                    try {
                        byte[] jpg = Saver.jpeg(px, outW, outH);
                        mc.execute(() -> { if (at == epoch) frames.add(new Saver.Frame(nanos, jpg)); });
                    } catch (Exception e) {
                        e.printStackTrace();
                    } finally {
                        pending.decrementAndGet();
                    }
                });
            });
        } catch (Exception e) {
            pending.decrementAndGet();
            cfg.video = false; // capture unsupported: keep recording JSON
            System.err.println("[pvp-analysis] video capture disabled: " + e);
        }
    }

    private void save(Minecraft mc, long end, String detection) {
        long start = end;
        if (!events.isEmpty()) start = events.peekFirst().nanos();
        if (!frames.isEmpty()) start = Math.min(start, frames.peekFirst().nanos());
        long epochStart = Instant.now().toEpochMilli() - (end - start) / 1_000_000;

        var list = new ArrayList<Map<String, Object>>();
        for (Ev e : events) {
            var m = new LinkedHashMap<String, Object>();
            m.put("t", (e.nanos() - start) / 1_000_000);
            m.putAll(e.data());
            list.add(m);
        }
        var data = new LinkedHashMap<String, Object>();
        String uid = UUID.randomUUID().toString().substring(0, 8);
        String name = "fight-" + epochStart + "-" + uid;
        data.put("schemaVersion", 1);
        data.put("id", name);
        data.put("startEpochMs", epochStart);
        data.put("durationMs", (end - start) / 1_000_000);
        data.put("combatStartMs", Math.max(0, (combatStart - start) / 1_000_000));
        data.put("result", "loss");
        data.put("lossDetection", detection);
        data.put("gamemode", mc.gameMode.getPlayerMode().getName());
        data.put("server", mc.getCurrentServer() == null ? null : mc.getCurrentServer().ip);
        data.put("opponent", opponentName);
        data.put("finalHealth", health);
        data.put("cause", cause);
        data.put("events", list);

        var dir = FabricLoader.getInstance().getGameDir().resolve(cfg.outputDir);
        var clip = new ArrayList<>(frames);
        long from = start;
        worker.execute(() -> {
            String msg = Saver.save(cfg, dir, name, data, clip, from, end);
            if (cfg.notify) mc.execute(() -> {
                if (mc.player != null) Compat.chat(mc.player, Component.literal("[PvP] " + msg));
            });
        });
    }

    private void reset() {
        epoch++;
        events.clear();
        frames.clear();
        inCombat = sprinting = using = attackDown = useDown = attackedEntity = false;
        health = opponentHealth = -1;
        opponent = null;
        opponentName = cause = null;
        lastHitByPlayer = 0;
        dead = false;
    }
}
