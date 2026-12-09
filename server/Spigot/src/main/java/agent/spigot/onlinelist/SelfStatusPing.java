package agent.spigot.onlinelist;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.imageio.ImageIO;

/**
 * 通过 Server List Ping 向本机服务器查询状态（与客户端按下"刷新"看到的信息一致）。
 *
 * 相比直接读 server.properties / server-icon.png，这种方式能拿到
 * 插件改写后的真实 MOTD（如 MiniMOTD、彩色 hex MOTD）以及 ping 时下发的图标，
 * 与玩家在多人游戏列表里看到的效果完全一致。
 */
public final class SelfStatusPing {
    /** 原 KT data class Info。 */
    public static final class Info {
        private final String motd;
        private final BufferedImage icon;
        private final String versionName;
        private final Integer protocol;

        public Info(String motd, BufferedImage icon, String versionName, Integer protocol) {
            this.motd = motd;
            this.icon = icon;
            this.versionName = versionName;
            this.protocol = protocol;
        }

        public String getMotd() { return motd; }
        public BufferedImage getIcon() { return icon; }
        public String getVersionName() { return versionName; }
        public Integer getProtocol() { return protocol; }
    }

    private static final long CACHE_MS = 30_000L;
    private static volatile Info cache;
    private static volatile long cachedAt;
    private static volatile Socket activeSocket;

    private SelfStatusPing() { }

    public static void cancelRefresh() {
        try {
            Socket socket = activeSocket;
            if (socket != null) socket.close();
        } catch (Exception ignored) { }
        activeSocket = null;
        invalidate();
    }

    /** 只读缓存（不发起网络请求，可在主线程安全调用）。 */
    public static Info cached() {
        Info info = cache;
        return info != null && System.currentTimeMillis() - cachedAt < CACHE_MS ? info : null;
    }

    /** 后台刷新（会发起 Socket 请求，只在异步线程调用）。 */
    public static void refresh(int port) {
        if (Thread.currentThread().isInterrupted()) return;
        Info info;
        try {
            info = ping("127.0.0.1", port);
        } catch (Throwable ignored) {
            return;
        }
        if (info == null || Thread.currentThread().isInterrupted()) return;
        cache = info;
        cachedAt = System.currentTimeMillis();
    }

    public static void invalidate() {
        cache = null;
        cachedAt = 0L;
    }

    private static Info ping(String host, int port) {
        Socket socket = new Socket();
        activeSocket = socket;
        try {
            socket.connect(new InetSocketAddress(host, port), 1500);
            socket.setSoTimeout(2000);
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            DataInputStream input = new DataInputStream(socket.getInputStream());
            ByteArrayOutputStream handshake = new ByteArrayOutputStream();
            DataOutputStream handshakeOut = new DataOutputStream(handshake);
            writeVarInt(handshakeOut, 0x00);
            writeVarInt(handshakeOut, 767);
            writeString(handshakeOut, host);
            handshakeOut.writeShort(port);
            writeVarInt(handshakeOut, 1);
            writeVarInt(output, handshake.size());
            output.write(handshake.toByteArray());
            writeVarInt(output, 1);
            writeVarInt(output, 0x00);
            output.flush();
            readVarInt(input);
            readVarInt(input);
            int length = readVarInt(input);
            if (length <= 0 || length > 2_000_000) return null;
            byte[] bytes = new byte[length];
            input.readFully(bytes);
            JSONObject root = JSON.parseObject(new String(bytes, StandardCharsets.UTF_8));
            if (root == null) return null;
            Object description = root.get("description");
            String motd;
            if (description instanceof String) {
                motd = (String) description;
            } else {
                try {
                    net.kyori.adventure.text.Component component =
                        net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                            .deserialize(JSON.toJSONString(description));
                    motd = net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().serialize(component);
                } catch (Throwable ignored) {
                    motd = "";
                }
            }
            String favicon = root.getString("favicon");
            if (favicon == null) {
                JSONObject faviconObject = root.getJSONObject("favicon");
                favicon = faviconObject != null ? faviconObject.toString() : null;
            }
            BufferedImage icon = favicon != null ? decodeFavicon(favicon) : null;
            JSONObject version = root.getJSONObject("version");
            String versionName = version != null ? version.getString("name") : null;
            Integer protocol = version != null ? version.getInteger("protocol") : null;
            return new Info(motd, icon, versionName, protocol);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (activeSocket == socket) activeSocket = null;
            try { socket.close(); } catch (Exception ignored) { }
        }
    }

    private static BufferedImage decodeFavicon(String value) {
        try {
            String raw = value.contains("base64,") ? value.substring(value.indexOf("base64,") + 7) : value;
            byte[] bytes = Base64.getDecoder().decode(raw);
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeVarInt(DataOutputStream output, int value) throws Exception {
        int current = value;
        while (true) {
            int bits = current & 0x7F;
            current >>>= 7;
            if (current != 0) output.write(bits | 0x80);
            else { output.write(bits); break; }
        }
    }

    private static int readVarInt(DataInputStream input) throws Exception {
        int value = 0;
        int position = 0;
        while (true) {
            int read = input.readByte() & 255;
            value |= (read & 0x7F) << position;
            if ((read & 0x80) == 0) return value;
            position += 7;
            if (position > 35) return value;
        }
    }

    private static void writeString(DataOutputStream output, String text) throws Exception {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        writeVarInt(output, bytes.length);
        output.write(bytes);
    }
}
