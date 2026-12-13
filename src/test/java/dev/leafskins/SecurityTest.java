package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;
import static dev.leafskins.TestData.*;

import static org.junit.jupiter.api.Assertions.*;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import javax.imageio.ImageIO;

class SecurityTest {
    @Test
    void signatureTrustAndLimits() throws Exception {
        var t = skin("Alex");
        assertEquals("slim", t.model());
        assertEquals(HASH, t.hash());
        assertEquals("alex", t.name());
        var production = TextureValidator.production();
        fails(TEXTURE, () -> production.verify(t.value(), t.signature()));
        fails(TEXTURE, () -> validator.verify(t.value(), null));
        fails(TEXTURE, () -> validator.verify("A".repeat(16385), t.signature()));
        fails(TEXTURE, () -> validator.verify(t.value() + "A", t.signature()));
        fails(TEXTURE, () -> validator.verify(t.value(), "!"));
    }

    @Test
    void malformedProperties() {
        for (String input :
                List.of(
                        "null",
                        "[]",
                        "{}",
                        payload("Alex").replace("minecraft.net", "minecraft.net.example.org"),
                        payload("Alex").replace("slim", "giant"),
                        payload("Alex").replace("timestamp", "other"),
                        payload("Alex").replace("http://", "file://"),
                        payload("Alex").replace("SKIN", "invalid"),
                        payload("Alex").replace("123", "123,\"timestamp\":321"),
                        "{\"x\":" + "[".repeat(100) + "0" + "]".repeat(100) + "}"))
            fails(TEXTURE, () -> verify(input));
        fails(MISSING, () -> verify(payload("Alex").replace("SKIN", "CAPE")));
        assertEquals("classic", verify(payload("Alex").replace("slim", "classic")).model());
    }

    @Test
    void hostnameAndCredentialPolicy() {
        var hosts = Set.of("skins.example.org");
        String good = "https://skins.example.org/ok.png";
        assertEquals(good, UrlPolicy.parse(good, hosts).toASCIIString());
        fails(INVALID, () -> UrlPolicy.parse(good, Set.of()));
        for (String s :
                List.of(
                        "http://skins.example.org/x.png",
                        "https://user@skins.example.org/x.png",
                        "https://127.0.0.1/x.png",
                        "https://[::1]/x.png",
                        good + "?key=secret",
                        good + "#x",
                        "https://skins.example.org:443/x.png",
                        "https://skins.example.org/../x.png",
                        "https://skins.example.org.example.net/s.png",
                        "https://skins.example.org/%2e%2e/x.png"))
            fails(INVALID, () -> UrlPolicy.parse(s, hosts));
    }

    @Test
    void connectionTimeRebindingAndMixedAnswers() throws Exception {
        var publicIp = InetAddress.getByName("8.8.8.8");
        var answer = new InetAddress[] {publicIp};
        var pinned = UrlPolicy.checked(answer);
        answer[0] = InetAddress.getByName("169.254.169.254");
        assertEquals(publicIp, pinned[0]);
        assertThrows(UnknownHostException.class, () -> UrlPolicy.checked(answer));
        for (String ip :
                List.of(
                        "0.0.0.0",
                        "10.0.0.1",
                        "127.0.0.1",
                        "100.100.100.200",
                        "172.16.0.1",
                        "192.168.1.1",
                        "198.18.0.1",
                        "192.0.2.1",
                        "224.0.0.1",
                        "255.255.255.255",
                        "::",
                        "::1",
                        "fd00::1",
                        "fe80::1",
                        "ff02::1",
                        "2001:db8::1",
                        "::ffff:127.0.0.1",
                        "64:ff9b::a00:1",
                        "2002:7f00:1::",
                        "168.63.129.16")) {
            var invalid = InetAddress.getByName(ip);
            assertThrows(
                    UnknownHostException.class,
                    () -> UrlPolicy.checked(new InetAddress[] {publicIp, invalid}),
                    ip);
        }
        assertEquals(
                1,
                UrlPolicy.checked(new InetAddress[] {InetAddress.getByName("2606:4700:4700::1111")})
                        .length);
    }

    static byte[] png(int w, int h) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB), "PNG", out);
        return out.toByteArray();
    }

    @Test
    void pngModernLegacyAndMalformed() throws Exception {
        for (int h : List.of(32, 64)) {
            var good = png(64, h);
            assertEquals(
                    h, ImageIO.read(new ByteArrayInputStream(SkinPng.clean(good))).getHeight());
            fails(INVALID, () -> SkinPng.clean(Arrays.copyOf(good, good.length - 1)));
            good[20] ^= 1;
            fails(INVALID, () -> SkinPng.clean(good));
        }
        for (var bad : List.of(png(32, 64), png(64, 65), new byte[0], new byte[131073]))
            fails(INVALID, () -> SkinPng.clean(bad));
    }

    @Test
    void boundedInflation() throws Exception {
        var original = png(64, 64);
        var compressed = new ByteArrayOutputStream();
        try (var deflate = new DeflaterOutputStream(compressed)) {
            deflate.write(new byte[2000000]);
        }
        byte[] data = compressed.toByteArray();
        var buf = ByteBuffer.allocate(33 + 12 + data.length + 12);
        buf.put(original, 0, 33).putInt(data.length).putInt(0x49444154).put(data);
        var crc = new CRC32();
        crc.update(buf.array(), 37, 4 + data.length);
        buf.putInt((int) crc.getValue()).put(original, original.length - 12, 12);
        fails(INVALID, () -> SkinPng.clean(buf.array()));
    }

    @Test
    void literalMiniMessage() {
        String hostile = "<click:run_command:'/op somebody'>foo</click><red>X";
        var c = ConfigurationService.render("<green><value></green>", hostile);
        assertEquals(hostile, PlainTextComponentSerializer.plainText().serialize(c));
        assertFalse(c.toString().contains("ClickEvent{"));
        fails(INVALID, () -> Source.name("../x"));
        fails(INVALID, () -> Source.account("x;op y"));
    }

    @Test
    void invalidReloadAndPolicy(@TempDir Path path) throws Exception {
        var service = new ConfigurationService(path);
        var before = service.load(null);
        var file = path.resolve("config.yml");
        String text = Files.readString(file);
        for (String change :
                List.of(
                        "cache-size: 0",
                        "cache-size: 8192",
                        "language: ../../test",
                        "debug: maybe")) {
            var key = change.substring(0, change.indexOf(':'));
            Files.writeString(file, text.replaceAll("(?m)^" + key + ":.*$", change));
            assertThrows(RuntimeException.class, () -> service.load(before));
            assertFalse(before.debug());
        }
        Files.writeString(file, text.replace("en_US", "vi_VN"));
        Files.writeString(
                path.resolve("skins.yml"),
                "defaults: ['@Test']\nrandom-default: true\nblacklist: ['hash:"
                        + HASH
                        + "']\nprotected: [Alex]\n");
        var next = service.load(before);
        assertEquals(Source.named("test"), SkinService.pick(next, true));
        fails(DENIED, () -> next.allow(Source.account("alex"), null, false));
        next.allow(Source.account("alex"), null, true);
        fails(DENIED, () -> next.allow(Source.named("other"), skin("abc"), true));
    }

    @Test
    void httpClientPinsValidatedAnswersAndRechecksNewConnections() throws Exception {
        var count = new java.util.concurrent.atomic.AtomicInteger();
        try (var dns =
                new CheckedDns(
                        1000,
                        host ->
                                new InetAddress[] {
                                    InetAddress.getByName(
                                            count.getAndIncrement() == 0 ? "8.8.8.8" : "10.0.0.1")
                                })) {
            var first = dns.resolve("skins.example.org", 443).getFirst();
            assertFalse(first.isUnresolved());
            assertEquals("8.8.8.8", first.getAddress().getHostAddress());
            assertThrows(UnknownHostException.class, () -> dns.resolve("skins.example.org", 443));
            assertEquals(2, count.get());
        }
    }

    @Test
    void resolverTimeout() {
        var hold = new java.util.concurrent.CountDownLatch(1);
        try (var dns =
                new CheckedDns(
                        20,
                        host -> {
                            try {
                                hold.await();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            return new InetAddress[0];
                        })) {
            fails(TIMEOUT, () -> dns.resolve("skins.example.org"));
        } finally {
            hold.countDown();
        }
    }

    @Test
    void disabledImagePolicyAndProviderLifecycle(@TempDir Path root) throws Exception {
        var config = new ConfigurationService(root).load(null);
        try (var network = new NetworkProvider(config.infra(), TextureValidator.production())) {
            var image =
                    Source.url(
                            "https://images.example.org/alex.png",
                            "auto",
                            Set.of("images.example.org"));
            fails(INVALID, () -> network.fetch(image, Deadline.after(10000)));
            assertTrue(network.status().contains("session closed"));
        }
    }
}
