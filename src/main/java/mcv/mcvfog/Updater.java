package mcv.mcvfog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Title screen button that installs the newest mcvfog release from GitHub, only on a click.
 * Old jars: FML 1.21.1 (UniqueModListBuilder.selectNewestModInfo) loads only the newest of several files with the same
 * mod id, so the new jar is simply added next to the running one, and the next start deletes the older mcvfog jars.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class Updater {
    static final String REPO = "MeowMeowMachine/MCV";
    private static final Logger LOG = LogUtils.getLogger();
    private static final Set<String> HOSTS = Set.of("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com");
    private static final Pattern VERSION = Pattern.compile("\\d+(\\.\\d+){1,3}");
    private static final Pattern OLD_JAR = Pattern.compile("mcvfog-(\\d[\\d.]*)\\.jar");
    private static final long MAX = 20 << 20;
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    record Release(String version, String url, long size, String digest) {}

    private static boolean started;
    private static volatile Release offer;
    private static volatile boolean test, busy;
    private static volatile String label;
    private static Button button;

    @SubscribeEvent
    public static void onTitle(ScreenEvent.Init.Post e) {
        if (!(e.getScreen() instanceof TitleScreen)) return;
        if (!started) {
            started = true;
            run(() -> { cleanOld(); check(false, false); });
        }
        Release r = offer;
        if (r == null) { button = null; return; }
        String text = label != null ? label : "\u00a7eNew MCV " + r.version + "! Click to update" + (test ? " (test)" : "");
        // Top left is empty on the vanilla title screen; the mods button sits in the centre column.
        button = Button.builder(Component.literal(text), b -> click()).bounds(4, 4, 220, 20).build();
        button.active = !busy;
        e.addListener(button);
    }

    @SubscribeEvent
    public static void onCommands(RegisterClientCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("mcvupdate")
                .then(Commands.literal("check").executes(c -> { run(() -> check(true, false)); return 1; }))
                .then(Commands.literal("test").executes(c -> { run(() -> check(true, true)); return 1; })));
    }

    private static void run(Runnable r) {
        Thread t = new Thread(r, "mcvfog-updater");
        t.setDaemon(true);
        t.start();
    }

    private static ArtifactVersion current() {
        return ModList.get().getModContainerById(McvFog.MODID).orElseThrow().getModInfo().getVersion();
    }

    /** Background thread. Asks GitHub, sets the offer, refreshes an open title screen. */
    private static void check(boolean chat, boolean asTest) {
        String msg;
        try {
            Release r = fetch();
            boolean newer = new DefaultArtifactVersion(r.version).compareTo(current()) > 0;
            if (!busy) {
                offer = newer || asTest ? r : null;
                test = asTest;
                label = null;
            }
            msg = "MCV " + current() + ", latest " + r.version + (asTest ? ". Test button on the title screen." : newer ? ". Update on the title screen." : ".");
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
                if (mc.screen instanceof TitleScreen s) s.resize(mc, mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
            });
        } catch (Exception ex) {
            LOG.debug("mcvfog update check failed: {}", ex.toString());
            msg = "Update check failed: " + ex.getMessage();
        }
        if (chat) say(msg);
    }

    private static void say(String msg) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> { if (mc.player != null) mc.player.displayClientMessage(Component.literal(msg), false); });
    }

    private static Release fetch() throws Exception {
        HttpResponse<String> res = HTTP.send(request(URI.create("https://api.github.com/repos/" + REPO + "/releases/latest"))
                .header("Accept", "application/vnd.github+json").build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) throw new IOException("HTTP " + res.statusCode());
        JsonObject json = JsonParser.parseString(res.body()).getAsJsonObject();
        String tag = json.get("tag_name").getAsString();
        String v = tag.startsWith("v") ? tag.substring(1) : tag;
        if (!validVersion(v)) throw new IOException("bad tag " + tag);
        for (JsonElement a : json.getAsJsonArray("assets")) {
            JsonObject o = a.getAsJsonObject();
            if (!o.get("name").getAsString().equals("mcvfog-" + v + ".jar")) continue;
            JsonElement d = o.get("digest");
            return new Release(v, o.get("browser_download_url").getAsString(), o.get("size").getAsLong(),
                    d == null || d.isJsonNull() ? null : d.getAsString());
        }
        throw new IOException("no jar in release " + tag);
    }

    private static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).header("User-Agent", "mcvfog-updater");
    }

    private static void click() {
        Release r = offer;
        if (r == null || busy) return;
        boolean t = test;
        busy = true;
        if (button != null) button.active = false;
        run(() -> install(r, t));
    }

    /** Background thread. The test run does every check and then throws the file away. */
    private static void install(Release r, boolean t) {
        Path mods = FMLPaths.MODSDIR.get(), tmp = mods.resolve("mcvfog-" + r.version + ".jar.download");
        try {
            download(r, tmp);
            checkJar(tmp, r.version);
            if (t) {
                Files.delete(tmp);
                show("Test ok", false);
            } else {
                Files.move(tmp, mods.resolve("mcvfog-" + r.version + ".jar"), StandardCopyOption.REPLACE_EXISTING);
                show("Restart the game", true);
            }
        } catch (Exception ex) {
            LOG.warn("mcvfog update failed", ex);
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            show(t ? "Test failed: " + ex.getMessage() : "Update failed", false);
        }
    }

    /** Redirects by hand so every hop is checked against HOSTS. */
    private static void download(Release r, Path dst) throws Exception {
        if (r.digest == null) throw new IOException("no digest");
        if (r.size <= 0 || r.size > MAX) throw new IOException("bad size " + r.size);
        URI uri = URI.create(r.url);
        for (int hop = 0; ; hop++) {
            if (hop > 5 || !allowed(uri)) throw new IOException("blocked " + uri.getHost());
            HttpResponse<InputStream> res = HTTP.send(request(uri).build(), HttpResponse.BodyHandlers.ofInputStream());
            int code = res.statusCode();
            if (code / 100 == 3) {
                res.body().close();
                uri = uri.resolve(res.headers().firstValue("location").orElseThrow(() -> new IOException("no location")));
                continue;
            }
            if (code != 200) { res.body().close(); throw new IOException("HTTP " + code); }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long n = 0;
            int shown = -1;
            try (InputStream in = res.body(); OutputStream out = Files.newOutputStream(dst)) {
                byte[] buf = new byte[65536];
                for (int k; (k = in.read(buf)) > 0; ) {
                    n += k;
                    if (n > r.size) throw new IOException("too big");
                    md.update(buf, 0, k);
                    out.write(buf, 0, k);
                    int p = (int) (n * 100 / r.size);
                    if (p != shown) show("Downloading " + (shown = p) + "%", true);
                }
            }
            if (n != r.size) throw new IOException("size " + n + " != " + r.size);
            if (!digestOk(r.digest, md.digest())) throw new IOException("checksum mismatch");
            return;
        }
    }

    private static void checkJar(Path jar, String v) throws IOException {
        try (ZipFile z = new ZipFile(jar.toFile())) {
            ZipEntry en = z.getEntry("META-INF/neoforge.mods.toml");
            if (en == null) throw new IOException("not a mod");
            String toml;
            try (InputStream in = z.getInputStream(en)) { toml = new String(in.readAllBytes(), StandardCharsets.UTF_8); }
            if (!toml.contains("modId=\"mcvfog\"") || !toml.contains("version=\"" + v + "\"")) throw new IOException("wrong mod");
        }
    }

    private static void show(String text, boolean keepBusy) {
        label = text;
        busy = keepBusy;
        Minecraft.getInstance().execute(() -> {
            if (button == null) return;
            button.setMessage(Component.literal(text));
            button.active = !keepBusy;
        });
    }

    /** Next start after an update: older mcvfog jars go. FML holds them through NIO channels, which allow delete on Windows. */
    private static void cleanOld() {
        ArtifactVersion self = current();
        try (Stream<Path> files = Files.list(FMLPaths.MODSDIR.get())) {
            for (Path p : files.toList()) {
                String name = p.getFileName().toString(), v = oldJarVersion(name);
                if (v == null && !name.matches("mcvfog-\\d[\\d.]*\\.jar\\.download")) continue;
                if (v != null && new DefaultArtifactVersion(v).compareTo(self) >= 0) continue;
                try { Files.delete(p); LOG.info("mcvfog: deleted old {}", name); }
                catch (IOException ex) { LOG.debug("mcvfog: could not delete {}: {}", name, ex.toString()); }
            }
        } catch (Exception ex) {
            LOG.debug("mcvfog: old jar cleanup failed: {}", ex.toString());
        }
    }

    static boolean validVersion(String v) { return VERSION.matcher(v).matches(); }

    static boolean allowed(URI u) {
        return "https".equals(u.getScheme()) && u.getHost() != null && HOSTS.contains(u.getHost().toLowerCase())
                && (u.getPort() == -1 || u.getPort() == 443) && u.getUserInfo() == null;
    }

    static boolean digestOk(String digest, byte[] sha256) {
        return digest != null && digest.equalsIgnoreCase("sha256:" + HexFormat.of().formatHex(sha256));
    }

    /** Version of an mcvfog jar file name, or null for anything else. */
    static String oldJarVersion(String name) {
        Matcher m = OLD_JAR.matcher(name);
        return m.matches() ? m.group(1) : null;
    }

    static void selfCheck() throws Exception {
        if (!validVersion("1.0.62") || !validVersion("1.0") || validVersion("1") || validVersion("1.0.62/../x") || validVersion("1.0.0.0.0"))
            throw new AssertionError("validVersion");
        if (!allowed(URI.create("https://github.com/a/b")) || !allowed(URI.create("https://release-assets.githubusercontent.com/x"))
                || allowed(URI.create("http://github.com/a")) || allowed(URI.create("https://github.com.evil.com/a"))
                || allowed(URI.create("https://evil.com/a")) || allowed(URI.create("https://github.com:8443/a"))
                || allowed(URI.create("https://x@github.com/a")))
            throw new AssertionError("allowed");
        byte[] h = MessageDigest.getInstance("SHA-256").digest("x".getBytes(StandardCharsets.UTF_8));
        String hex = HexFormat.of().formatHex(h);
        if (!digestOk("sha256:" + hex, h) || digestOk(null, h) || digestOk(hex, h) || digestOk("sha256:" + hex.replace('a', 'b') + "0", h))
            throw new AssertionError("digestOk");
        if (!"1.0.61".equals(oldJarVersion("mcvfog-1.0.61.jar")) || oldJarVersion("mcvfog-1.0.61.jar.old") != null
                || oldJarVersion("mcvfogx-1.0.jar") != null || oldJarVersion("other-1.0.jar") != null || oldJarVersion("mcvfog-.jar") != null)
            throw new AssertionError("oldJarVersion");
    }

    private Updater() {}
}
