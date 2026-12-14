package com.lakra.ai;

import android.graphics.Bitmap;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

final class VideoProject {
    final String topic;
    final String title;
    final List<Scene> scenes;
    boolean voiceoverReady;
    Uri exportedUri;

    VideoProject(String topic, String title, List<Scene> scenes) {
        this.topic = topic;
        this.title = title;
        this.scenes = new ArrayList<>(scenes);
    }

    String getNarration() {
        StringBuilder text = new StringBuilder();
        for (Scene scene : scenes) {
            if (text.length() > 0) text.append("\n\n");
            text.append(scene.narration);
        }
        return text.toString();
    }

    static final class Scene {
        final String title;
        final String narration;
        final String imagePrompt;
        Bitmap image;

        Scene(String title, String narration, String imagePrompt) {
            this.title = title;
            this.narration = narration;
            this.imagePrompt = imagePrompt;
        }
    }
}
