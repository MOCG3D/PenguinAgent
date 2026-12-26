package agent.ai;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** 多模态媒体管线：OCR（图片→文字）、ASR（语音→文字）、图像生成。 */
public final class MediaPipeline {
    private MediaPipeline() { }

    /** 媒体配置（原 Kotlin data class）。 */
    public static final class Config {
        public final String ocrBaseUrl, ocrKey, ocrModel;
        public final String asrBaseUrl, asrKey, asrModel;
        public final String imageBaseUrl, imageKey, imageModel;

        public Config(String ocrBaseUrl, String ocrKey, String ocrModel,
                      String asrBaseUrl, String asrKey, String asrModel,
                      String imageBaseUrl, String imageKey, String imageModel) {
            this.ocrBaseUrl = ocrBaseUrl == null ? "" : ocrBaseUrl;
            this.ocrKey = ocrKey == null ? "" : ocrKey;
            this.ocrModel = ocrModel == null ? "" : ocrModel;
            this.asrBaseUrl = asrBaseUrl == null ? "" : asrBaseUrl;
            this.asrKey = asrKey == null ? "" : asrKey;
            this.asrModel = asrModel == null ? "whisper-1" : asrModel;
            this.imageBaseUrl = imageBaseUrl == null ? "" : imageBaseUrl;
            this.imageKey = imageKey == null ? "" : imageKey;
            this.imageModel = imageModel == null ? "" : imageModel;
        }

        public Config() {
            this("", "", "", "", "", "", "", "", "");
        }

        public boolean getOcrReady() { return !ocrBaseUrl.trim().isEmpty() && !ocrKey.trim().isEmpty() && !ocrModel.trim().isEmpty(); }
        public boolean getAsrReady() { return !asrBaseUrl.trim().isEmpty() && !asrKey.trim().isEmpty(); }
        public boolean getImageReady() { return !imageBaseUrl.trim().isEmpty() && !imageKey.trim().isEmpty(); }
    }

    public static Config fromProvider(agent.provider.ConfigProvider p) {
        return new Config(
            nvl(p.getOcrBaseUrl()), nvl(p.getOcrApiKey()), nvl(p.getOcrModel(), "gpt-4o-mini"),
            nvl(p.getAsrBaseUrl()), nvl(p.getAsrApiKey()), nvl(p.getAsrModel(), "whisper-1"),
            nvl(p.getImageGenBaseUrl()), nvl(p.getImageGenApiKey()), nvl(p.getImageGenModel()));
    }

    private static String nvl(String s) { return s == null ? "" : s; }
    private static String nvl(String s, String def) { return s == null ? def : s; }

    private static byte[] download(String url, int max) {
        if (!url.startsWith("https") || url.contains("@")) return null;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "PenguinAgent");
            if (c.getResponseCode() < 200 || c.getResponseCode() > 299) { c.disconnect(); return null; }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            java.io.InputStream in = c.getInputStream();
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.size() + n > max) { in.close(); c.disconnect(); return null; }
                out.write(buf, 0, n);
            }
            in.close();
            c.disconnect();
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static String chat(String baseUrl, String key, String model, Object content) {
        try {
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("max_tokens", 1024);
            JSONArray messages = new JSONArray();
            JSONObject msg = new JSONObject();
            msg.put("role", "user");
            msg.put("content", content);
            messages.add(msg);
            body.put("messages", messages);
            HttpURLConnection c = (HttpURLConnection) new URL(
                baseUrl.replaceAll("/+$", "") + "/chat/completions").openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(60000);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Authorization", "Bearer " + key);
            c.getOutputStream().write(body.toJSONString().getBytes(StandardCharsets.UTF_8));
            if (c.getResponseCode() < 200 || c.getResponseCode() > 299) { c.disconnect(); return null; }
            JSONObject response = JSON.parseObject(readAll(c.getInputStream()));
            c.disconnect();
            JSONArray choices = response.getJSONArray("choices");
            if (choices == null || choices.isEmpty()) return null;
            JSONObject message = choices.getJSONObject(0).getJSONObject("message");
            return message != null ? message.getString("content") : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 图片 → 文字描述。配置缺失或失败返回 null。 */
    public static String ocr(Config config, String imageUrl) {
        return ocr(config, imageUrl, null);
    }

    /** 图片 → 文字/描述（可自定义提问 prompt）。配置缺失或失败返回 null。 */
    public static String ocr(Config config, String imageUrl, String prompt) {
        if (!config.getOcrReady()) return null;
        byte[] bytes = download(imageUrl, 8 * 1024 * 1024);
        if (bytes == null) return null;
        String dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes);
        JSONArray content = new JSONArray();
        JSONObject textPart = new JSONObject();
        textPart.put("type", "text");
        textPart.put("text", prompt != null && !prompt.trim().isEmpty() ? prompt.trim()
            : "请把图片中的所有文字原样转录出来；如果没有文字，用一句话描述图片内容。");
        content.add(textPart);
        JSONObject imagePart = new JSONObject();
        imagePart.put("type", "image_url");
        JSONObject imageUrlObj = new JSONObject();
        imageUrlObj.put("url", dataUrl);
        imagePart.put("image_url", imageUrlObj);
        content.add(imagePart);
        String result = chat(config.ocrBaseUrl, config.ocrKey, config.ocrModel, content);
        return result != null && !result.trim().isEmpty() ? result.trim() : null;
    }

    /** 语音 → 文字（OpenAI audio/transcriptions 兼容）。 */
    public static String transcribe(Config config, String voiceUrl) {
        if (!config.getAsrReady()) return null;
        byte[] bytes = download(voiceUrl, 16 * 1024 * 1024);
        if (bytes == null) return null;
        try {
            String boundary = "----AgentMedia" + System.currentTimeMillis();
            HttpURLConnection c = (HttpURLConnection) new URL(
                config.asrBaseUrl.replaceAll("/+$", "") + "/audio/transcriptions").openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(120000);
            c.setRequestProperty("Content-Type", "multipart/form-data;boundary=" + boundary);
            c.setRequestProperty("Authorization", "Bearer " + config.asrKey);
            byte[] head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n"
                + config.asrModel + "\r\n"
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voice.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8);
            byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(head.length + bytes.length + tail.length);
            java.io.OutputStream out = c.getOutputStream();
            out.write(head);
            out.write(bytes);
            out.write(tail);
            out.close();
            if (c.getResponseCode() < 200 || c.getResponseCode() > 299) { c.disconnect(); return null; }
            JSONObject response = JSON.parseObject(readAll(c.getInputStream()));
            c.disconnect();
            String text = response != null ? response.getString("text") : null;
            return text != null && !text.trim().isEmpty() ? text.trim() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 图像生成（OpenAI images/generations 兼容），返回可发送的 URL 或 null。 */
    public static String generateImage(Config config, String prompt) {
        if (!config.getImageReady() || prompt.trim().isEmpty()) return null;
        try {
            JSONObject body = new JSONObject();
            body.put("model", config.imageModel);
            body.put("prompt", prompt.substring(0, Math.min(1000, prompt.length())));
            body.put("n", 1);
            body.put("size", "1024x1024");
            HttpURLConnection c = (HttpURLConnection) new URL(
                config.imageBaseUrl.replaceAll("/+$", "") + "/images/generations").openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(180000);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Authorization", "Bearer " + config.imageKey);
            c.getOutputStream().write(body.toJSONString().getBytes(StandardCharsets.UTF_8));
            if (c.getResponseCode() < 200 || c.getResponseCode() > 299) { c.disconnect(); return null; }
            JSONObject response = JSON.parseObject(readAll(c.getInputStream()));
            c.disconnect();
            JSONArray data = response.getJSONArray("data");
            if (data == null || data.isEmpty()) return null;
            JSONObject first = data.getJSONObject(0);
            String url = first != null ? first.getString("url") : null;
            return url != null ? url : (first != null ? first.getString("b64_json") : null);
        } catch (Exception e) {
            return null;
        }
    }

    private static String readAll(java.io.InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
