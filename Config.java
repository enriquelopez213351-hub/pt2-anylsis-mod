package local.pvpanalysis;

import com.google.gson.GsonBuilder;
import java.nio.file.*;
import net.fabricmc.loader.api.FabricLoader;

public class Config {
    public String outputDir = "debrief"; // relative to .minecraft, or an absolute path
    public String ffmpegPath = "ffmpeg";
    public boolean video = false, notify = true;
    public int width = 640, height = 360, fps = 10;
    public int leadInSeconds = 5, combatTimeoutSeconds = 15, maxClipSeconds = 180, minFreeMb = 500;

    static Config load() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("pvp-analysis.json");
        var gson = new GsonBuilder().setPrettyPrinting().create();
        try {
            if (Files.exists(file)) {
                Config c = gson.fromJson(Files.readString(file), Config.class);
                c.fps = Math.clamp(c.fps, 5, 10);
                c.width = Math.clamp(c.width, 320, 640) & ~1;
                c.height = Math.clamp(c.height, 180, 360) & ~1;
                c.maxClipSeconds = Math.clamp(c.maxClipSeconds, 10, 600);
                return c;
            }
            Files.writeString(file, gson.toJson(new Config()));
        } catch (Exception e) {
            System.err.println("[pvp-analysis] bad config, using defaults: " + e);
        }
        return new Config();
    }
}
