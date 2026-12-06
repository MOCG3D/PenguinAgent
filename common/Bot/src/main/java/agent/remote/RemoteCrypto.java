package agent.remote;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/** End-to-end command encryption; private and backup keys never leave this server. */
public final class RemoteCrypto {
    private final File directory;
    private final SecureRandom random = new SecureRandom();
    private KeyPair pair;

    public RemoteCrypto(File directory) {
        this.directory = directory;
    }

    private synchronized KeyPair keyPair() {
        if (pair != null) return pair;
        try {
            File file = new File(directory, "transport-key.json");
            if (!file.exists()) {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                KeyPair keys = generator.generateKeyPair();
                JSONObject json = new JSONObject();
                json.put("public", b64(keys.getPublic().getEncoded()));
                json.put("private", b64(keys.getPrivate().getEncoded()));
                atomic(file, json.toJSONString());
            }
            JSONObject value = JSON.parseObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            KeyFactory factory = KeyFactory.getInstance("RSA");
            pair = new KeyPair(
                factory.generatePublic(new X509EncodedKeySpec(unb64(value.getString("public")))),
                factory.generatePrivate(new PKCS8EncodedKeySpec(unb64(value.getString("private")))));
            return pair;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public String publicKey() {
        return b64(keyPair().getPublic().getEncoded());
    }

    public JSONObject decrypt(String id, JSONObject envelope) {
        if (envelope.getIntValue("v") != 1) throw new IllegalArgumentException("不支持的加密协议");
        try {
            Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
            rsa.init(Cipher.DECRYPT_MODE, keyPair().getPrivate(),
                new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
            byte[] key = rsa.doFinal(unb64(envelope.getString("key")));
            byte[] iv = unb64(envelope.getString("iv"));
            if (key.length != 32 || iv.length != 12) throw new IllegalArgumentException("密钥长度不合法");
            Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            aes.updateAAD(id.getBytes(StandardCharsets.UTF_8));
            byte[] bytes = aes.doFinal(unb64(envelope.getString("data")));
            if (bytes.length > 1048576) throw new IllegalArgumentException("载荷超限");
            JSONObject out = JSON.parseObject(new String(bytes, StandardCharsets.UTF_8));
            if (!id.equals(out.getString("id"))) throw new IllegalArgumentException("ID 不匹配");
            return out;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public String backup(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length > 512 * 1024) {
            throw new IllegalArgumentException("配置超过备份安全上限");
        }
        try {
            File file = new File(directory, "backup-key");
            if (!file.exists()) atomic(file, b64(randomBytes(32)));
            byte[] key = unb64(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim());
            if (key.length != 32) throw new IllegalArgumentException("备份密钥长度不合法");
            byte[] iv = randomBytes(12);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            return "v1:" + b64(iv) + ":" + b64(cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public String restore(String text) {
        try {
            String[] parts = text.split(":");
            if (parts.length != 3 || !"v1".equals(parts[0])) throw new IllegalArgumentException("备份格式不合法");
            byte[] key = unb64(new String(Files.readAllBytes(new File(directory, "backup-key").toPath()), StandardCharsets.UTF_8).trim());
            byte[] iv = unb64(parts[1]);
            if (key.length != 32 || iv.length != 12) throw new IllegalArgumentException("密钥长度不合法");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] bytes = cipher.doFinal(unb64(parts[2]));
            if (bytes.length > 512 * 1024) throw new IllegalArgumentException("配置超过备份安全上限");
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public JSONObject credentials(RemoteService service) {
        JSONObject out = new JSONObject();
        out.put("transportKey", publicKey());
        if (!service.username.trim().isEmpty() && service.password.length() >= 12) {
            try {
                File file = new File(directory, "credential-salt");
                if (!file.exists()) atomic(file, nonce());
                String salt = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
                out.put("user", sha256(service.username));
                out.put("salt", salt);
                javax.crypto.spec.PBEKeySpec spec = new PBEKeySpec(
                    service.password.toCharArray(), salt.getBytes(StandardCharsets.UTF_8), 100000, 256);
                byte[] derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
                out.put("password", hex(derived));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }

    public static byte[] randomBytes(int n) {
        byte[] out = new byte[n];
        new SecureRandom().nextBytes(out);
        return out;
    }

    public static String b64(byte[] value) {
        return Base64.getEncoder().encodeToString(value);
    }

    public static byte[] unb64(String value) {
        return Base64.getDecoder().decode(value);
    }

    public static String hex(byte[] value) {
        StringBuilder sb = new StringBuilder();
        for (byte b : value) sb.append(String.format("%02x", b & 255));
        return sb.toString();
    }

    public static String sha256(String value) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String nonce() {
        return hex(randomBytes(16));
    }

    public static String signature(String key, String method, String path, String time, String nonce, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String joined = method + "\n" + path + "\n" + time + "\n" + nonce + "\n" + sha256(body);
            return hex(mac.doFinal(joined.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static synchronized void atomic(File file, String text) {
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            java.nio.file.Path temp = Files.createTempFile(parent.toPath(), file.getName(), ".tmp");
            try {
                try {
                    Files.setPosixFilePermissions(temp,
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                } catch (Throwable ignored) { }
                Files.write(temp, text.getBytes(StandardCharsets.UTF_8));
                try {
                    Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
