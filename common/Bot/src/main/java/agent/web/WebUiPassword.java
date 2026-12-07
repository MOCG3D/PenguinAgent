package agent.web;

import agent.provider.BotShared;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;

/** WebUI 登录密码管理（Java 手写版）。 */
public final class WebUiPassword {
    private static final String FILE_NAME = "webui-password";
    private static final int SALT_LENGTH = 16;
    private static final int GENERATED_LENGTH = 24;
    private static final SecureRandom RANDOM = new SecureRandom();

    private WebUiPassword() { }

    private static File passwordFile() {
        File configDir = BotShared.getPlugin().getDataDirectory();
        return configDir != null ? new File(configDir, FILE_NAME) : new File(FILE_NAME);
    }

    public static boolean isConfigured() {
        try {
            File f = passwordFile();
            if (!f.isFile()) return false;
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return !text.trim().isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /** 确保密码文件存在，不存在则生成随机密码并返回明文（供日志）；已存在返回空串。 */
    public static String ensureGenerated() {
        try {
            File file = passwordFile();
            if (file.exists() && file.isFile()) {
                String cur = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                if (!cur.trim().isEmpty()) return "";
            }
            String plain = generateStrongPassword();
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            Files.write(file.toPath(), hashPassword(plain).getBytes(StandardCharsets.UTF_8));
            return plain;
        } catch (Exception e) {
            return "";
        }
    }

    private static String generateStrongPassword() {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789!@#$%^&*-_=+";
        StringBuilder sb = new StringBuilder(GENERATED_LENGTH);
        for (int i = 0; i < GENERATED_LENGTH; i++) sb.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        return sb.toString();
    }

    public static boolean verify(String plain) {
        String stored;
        try {
            File f = passwordFile();
            if (!f.isFile()) return false;
            stored = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return false;
        }
        if (stored.isEmpty()) return false;
        String[] parts = stored.split(":", 2);
        if (parts.length != 2) return false;
        return sha256(parts[0] + ":" + plain).equals(parts[1]);
    }

    public static boolean changePassword(String newPlain) {
        if (newPlain == null || newPlain.trim().isEmpty() || newPlain.length() < 6) return false;
        try {
            File file = passwordFile();
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            Files.write(file.toPath(), hashPassword(newPlain).getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String hashPassword(String plain) {
        byte[] saltBytes = new byte[SALT_LENGTH];
        RANDOM.nextBytes(saltBytes);
        StringBuilder salt = new StringBuilder();
        for (byte b : saltBytes) salt.append(String.format("%02x", b));
        return salt + ":" + sha256(salt + ":" + plain);
    }

    private static String sha256(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format("%02x", b));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
