package com.lakra.ai;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class AiService {
    private static final int CONNECT_TIMEOUT_MS = 20_000;
    private static final int READ_TIMEOUT_MS = 90_000;

    private AiService() {
    }

    static VideoProject generateProject(String topic, String geminiKey, String pollinationsKey) throws Exception {
        String prompt = "Create a concise, engaging short-form video script for this topic or user-provided script: "
                + topic
                + "\nReturn only valid JSON with this shape: {\"title\":\"short video title\","
                + "\"scenes\":[{\"title\":\"short scene heading\",\"narration\":\"spoken narration, 1-3 sentences\","
                + "\"image_prompt\":\"detailed visual prompt for a portrait 9:16 still image, no text or lettering\"}]}. "
                + "Create 3 to 6 scenes. Preserve factual meaning. Make scenes flow in order, and avoid inventing specific facts.";
        String response = geminiKey.isEmpty()
                ? requestPollinationsText(prompt, pollinationsKey)
                : requestGemini(prompt, geminiKey);
        JSONObject data = new JSONObject(stripCodeFence(response));
        JSONArray scenesJson = data.optJSONArray("scenes");
        if (scenesJson == null || scenesJson.length() == 0) {
            throw new IllegalStateException("The AI provider returned no scenes. Try a more specific topic or check your provider settings.");
        }
        List<VideoProject.Scene> scenes = new ArrayList<>();
        for (int i = 0; i < Math.min(scenesJson.length(), 6); i++) {
            JSONObject scene = scenesJson.optJSONObject(i);
            if (scene == null) continue;
            String title = scene.optString("title").trim();
            String narration = scene.optString("narration").trim();
            String imagePrompt = scene.optString("image_prompt").trim();
            if (!title.isEmpty() && !narration.isEmpty() && !imagePrompt.isEmpty()) {
                scenes.add(new VideoProject.Scene(title, narration, imagePrompt));
            }
        }
        if (scenes.isEmpty()) {
            throw new IllegalStateException("The AI response did not include complete scene titles, narration and image prompts. Try generating again.");
        }
        String title = data.optString("title", "").trim();
        if (title.isEmpty()) title = topic.length() > 60 ? topic.substring(0, 57).trim() + "…" : topic;
        return new VideoProject(topic, title, scenes);
    }

    private static String requestGemini(String prompt, String apiKey) throws Exception {
        URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key="
                + URLEncoder.encode(apiKey, "UTF-8"));
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            JSONObject generation = new JSONObject();
            generation.put("responseMimeType", "application/json");
            JSONObject body = new JSONObject();
            body.put("contents", new JSONArray().put(new JSONObject()
                    .put("parts", new JSONArray().put(new JSONObject().put("text", prompt)))));
            body.put("generationConfig", generation);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            String response = readResponse(connection);
            JSONObject result = new JSONObject(response);
            JSONArray candidates = result.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                throw new IllegalStateException(providerError(result, "Gemini did not return a script."));
            }
            return candidates.getJSONObject(0).getJSONObject("content")
                    .getJSONArray("parts").getJSONObject(0).getString("text");
        } finally {
            connection.disconnect();
        }
    }

    private static String requestPollinationsText(String prompt, String apiKey) throws Exception {
        String encoded = URLEncoder.encode(prompt, "UTF-8").replace("+", "%20");
        URL url = new URL("https://text.pollinations.ai/" + encoded + "?model=openai&json=true");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            if (!apiKey.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            return readResponse(connection);
        } finally {
            connection.disconnect();
        }
    }

    static Bitmap fetchSceneImage(VideoProject.Scene scene, String apiKey) throws Exception {
        String prompt = scene.imagePrompt + ", cinematic composition, portrait 9:16, no words, no logo";
        String encoded = URLEncoder.encode(prompt, "UTF-8").replace("+", "%20");
        URL url = new URL("https://image.pollinations.ai/prompt/" + encoded
                + "?width=720&height=1280&model=flux&nologo=true");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Accept", "image/*");
            if (!apiKey.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                String detail = readError(connection);
                throw new IllegalStateException("Image provider returned HTTP " + status
                        + (detail.isEmpty() ? "." : ": " + detail));
            }
            byte[] bytes;
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                bytes = output.toByteArray();
            }
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bitmap == null) throw new IllegalStateException("The image provider returned an unsupported image.");
            return bitmap;
        } finally {
            connection.disconnect();
        }
    }

    private static String readResponse(HttpURLConnection connection) throws Exception {
        int status = connection.getResponseCode();
        InputStream stream = status >= 200 && status < 300
                ? connection.getInputStream() : connection.getErrorStream();
        String body = stream == null ? "" : readText(stream);
        if (status < 200 || status >= 300) {
            String detail = body;
            try {
                JSONObject error = new JSONObject(body);
                detail = error.optJSONObject("error") == null
                        ? error.optString("message", body)
                        : error.optJSONObject("error").optString("message", body);
            } catch (Exception ignored) {
                // Keep the provider's plain-text error response.
            }
            throw new IllegalStateException("AI provider returned HTTP " + status
                    + (detail.trim().isEmpty() ? "." : ": " + detail.trim()));
        }
        return body;
    }

    private static String readError(HttpURLConnection connection) {
        try {
            InputStream stream = connection.getErrorStream();
            return stream == null ? "" : readText(stream).trim();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String readText(InputStream stream) throws Exception {
        try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static String providerError(JSONObject result, String fallback) {
        JSONObject error = result.optJSONObject("error");
        return error == null ? fallback : error.optString("message", fallback);
    }

    private static String stripCodeFence(String text) {
        String value = text.trim();
        if (value.startsWith("```")) {
            int firstLine = value.indexOf('\n');
            int lastFence = value.lastIndexOf("```");
            if (firstLine >= 0 && lastFence > firstLine) value = value.substring(firstLine + 1, lastFence).trim();
        }
        return value;
    }
}
