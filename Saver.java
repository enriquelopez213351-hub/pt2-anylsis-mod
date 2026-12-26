package local.pvpanalysis;

import com.google.gson.Gson;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;

/** Runs on the worker thread only. */
class Saver {
    record Frame(long nanos, byte[] jpeg) {}

    static byte[] jpeg(int[] argb, int w, int h) throws IOException {
        var img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, w, h, argb, 0, w);
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    static String save(Config c, Path dir, String name, Map<String, Object> data,
                       List<Frame> frames, long start, long end) {
        try {
            Files.createDirectories(dir);
            long freeMb = Files.getFileStore(dir).getUsableSpace() >> 20;
            if (freeMb < 5) return "Disk full: fight not saved";
            String videoError = null;
            if (!c.video) videoError = "disabled";
            else if (frames.isEmpty()) videoError = "no frames captured";
            else if (freeMb < c.minFreeMb) videoError = "low disk space";
            else videoError = encode(c, dir, name, frames, start, end);
            data.put("video", videoError == null ? name + ".mp4" : null);
            data.put("videoError", videoError);
            // temp file then rename, so the app never reads a half-written JSON
            Path tmp = dir.resolve(name + ".json.tmp");
            Files.writeString(tmp, new Gson().toJson(data));
            Files.move(tmp, dir.resolve(name + ".json"), StandardCopyOption.REPLACE_EXISTING);
            return videoError == null ? "Fight saved" : "Fight saved without video (" + videoError + ")";
        } catch (Exception e) {
            e.printStackTrace();
            return "Could not save fight: " + e.getMessage();
        }
    }

    private static String encode(Config c, Path dir, String name, List<Frame> frames, long start, long end) {
        Path part = dir.resolve(name + ".part.mp4");
        try {
            var proc = new ProcessBuilder(c.ffmpegPath, "-y", "-loglevel", "error",
                    "-f", "mjpeg", "-framerate", "" + c.fps, "-i", "-",
                    "-c:v", "libx264", "-preset", "veryfast", "-crf", "26", "-pix_fmt", "yuv420p",
                    "-movflags", "+faststart", part.toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try (var in = proc.getOutputStream()) {
                // Constant frame rate: repeat frames over gaps so video time matches JSON time
                long step = 1_000_000_000L / c.fps;
                int i = 0;
                for (long t = start; t <= end; t += step) {
                    while (i + 1 < frames.size() && frames.get(i + 1).nanos() <= t) i++;
                    in.write(frames.get(i).jpeg());
                }
            }
            if (!proc.waitFor(120, java.util.concurrent.TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return "ffmpeg timed out";
            }
            if (proc.exitValue() != 0) return "ffmpeg failed";
            Files.move(part, dir.resolve(name + ".mp4"), StandardCopyOption.REPLACE_EXISTING);
            return null;
        } catch (Exception e) {
            return "ffmpeg not found or failed";
        } finally {
            try { Files.deleteIfExists(part); } catch (IOException ignored) {}
        }
    }
}
