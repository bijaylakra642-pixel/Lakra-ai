package com.lakra.ai;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQUEST_SAVE_VIDEO = 41;
    private static final String PREFS = "lakra_preferences";
    private static final String GEMINI_KEY = "gemini_key";
    private static final String POLLINATIONS_KEY = "pollinations_key";
    private static final int INK = Color.rgb(27, 35, 54);
    private static final int MUTED = Color.rgb(107, 118, 139);
    private static final int ACCENT = Color.rgb(90, 81, 232);
    private static final int PAGE = Color.rgb(247, 248, 252);

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextToSpeech textToSpeech;
    private boolean ttsReady;
    private boolean ttsLanguageReady;
    private LinearLayout root;
    private EditText topicInput;
    private EditText geminiInput;
    private EditText pollinationsInput;
    private TextView pipelineStatus;
    private Button generateButton;
    private Button retryImagesButton;
    private Button exportButton;
    private VideoProject project;
    private File voiceoverFile;
    private File pendingExportFile;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        textToSpeech = new TextToSpeech(this, status -> {
            ttsReady = status == TextToSpeech.SUCCESS;
            if (ttsReady) {
                int languageStatus = textToSpeech.setLanguage(Locale.getDefault());
                ttsLanguageReady = languageStatus != TextToSpeech.LANG_MISSING_DATA
                        && languageStatus != TextToSpeech.LANG_NOT_SUPPORTED;
                textToSpeech.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {
                    }

                    @Override
                    public void onDone(String utteranceId) {
                        runOnUiThread(() -> {
                            if ("project-voiceover".equals(utteranceId) && project != null) {
                                project.voiceoverReady = true;
                                showEditor("Voiceover ready. Preview your scenes and export the video.");
                            }
                        });
                    }

                    @Override
                    public void onError(String utteranceId) {
                        runOnUiThread(() -> {
                            if (generateButton != null) generateButton.setEnabled(true);
                            setPipelineError("Android Text-to-Speech could not create the voiceover. Check that a speech engine and voice are installed.");
                        });
                    }
                });
            }
        });
        showWelcome();
    }

    private void showWelcome() {
        root = pageRoot();
        LinearLayout content = new LinearLayout(this);
        content.setGravity(Gravity.CENTER);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(28), dp(32), dp(28), dp(32));

        TextView mark = label("LAKRA\nAI", 42, Color.WHITE, true);
        mark.setGravity(Gravity.CENTER);
        mark.setBackground(round(ACCENT, 28));
        content.addView(mark, new LinearLayout.LayoutParams(dp(140), dp(140)));

        TextView title = label("Turn an idea into a video.", 30, INK, true);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = wrap();
        titleParams.topMargin = dp(30);
        content.addView(title, titleParams);

        TextView subtitle = label(
                "Create a scene-by-scene script, AI images and a voiceover, then export a video right on your phone.",
                16, MUTED, false);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setLineSpacing(dp(5), 1f);
        LinearLayout.LayoutParams subtitleParams = wrap();
        subtitleParams.topMargin = dp(14);
        content.addView(subtitle, subtitleParams);

        Button start = button("GET STARTED");
        LinearLayout.LayoutParams startParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        startParams.topMargin = dp(34);
        content.addView(start, startParams);
        start.setOnClickListener(view -> showDashboard());

        TextView note = label("Your voiceover is made with Android's built-in TTS.", 13, MUTED, false);
        note.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams noteParams = wrap();
        noteParams.topMargin = dp(18);
        content.addView(note, noteParams);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    private void showDashboard() {
        root = pageRoot();
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = column();
        content.setPadding(dp(22), dp(18), dp(22), dp(32));
        addTopBar(content, "Video studio");

        TextView greeting = label("What should your video be about?", 27, INK, true);
        greeting.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams greetingParams = wrap();
        greetingParams.topMargin = dp(26);
        content.addView(greeting, greetingParams);
        TextView hint = label("Add a topic or paste a script. Lakra AI will shape it into short scenes.", 15, MUTED, false);
        hint.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams hintParams = wrap();
        hintParams.topMargin = dp(8);
        content.addView(hint, hintParams);

        EditText input = new EditText(this);
        input.setTextColor(INK);
        input.setHintTextColor(Color.rgb(150, 158, 175));
        input.setHint("e.g. A 60-second guide to growing herbs on a balcony");
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setTextSize(16);
        input.setMinLines(5);
        input.setPadding(dp(16), dp(15), dp(16), dp(15));
        input.setBackground(round(Color.WHITE, 18));
        topicInput = input;
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputParams.topMargin = dp(22);
        content.addView(input, inputParams);

        generateButton = button("GENERATE MY VIDEO");
        LinearLayout.LayoutParams generateParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        generateParams.topMargin = dp(14);
        content.addView(generateButton, generateParams);
        generateButton.setOnClickListener(view -> startGeneration());

        LinearLayout statusCard = card();
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.topMargin = dp(20);
        content.addView(statusCard, statusParams);
        pipelineStatus = label("Your project pipeline will appear here.", 14, MUTED, false);
        pipelineStatus.setLineSpacing(dp(4), 1f);
        statusCard.addView(pipelineStatus, matchWrap());
        retryImagesButton = button("RETRY IMAGE GENERATION");
        retryImagesButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        retryParams.topMargin = dp(12);
        statusCard.addView(retryImagesButton, retryParams);
        retryImagesButton.setOnClickListener(view -> fetchImages());

        TextView freeNote = label(
                "Images and script use your configured AI provider. Provider usage limits may apply. Voiceover uses your device's TTS engine.",
                13, MUTED, false);
        freeNote.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams freeParams = wrap();
        freeParams.topMargin = dp(22);
        content.addView(freeNote, freeParams);

        scroll.addView(content);
        root.addView(scroll);
        setContentView(root);
    }

    private void startGeneration() {
        String topic = topicInput == null ? "" : topicInput.getText().toString().trim();
        if (topic.isEmpty()) {
            topicInput.setError("Enter a topic or script first");
            return;
        }
        hideKeyboard();
        project = null;
        retryImagesButton.setVisibility(View.GONE);
        generateButton.setEnabled(false);
        pipelineStatus.setText("1/4  Writing your scene-by-scene script…");
        String gemini = preference(GEMINI_KEY);
        String pollinations = preference(POLLINATIONS_KEY);
        worker.execute(() -> {
            try {
                VideoProject created = AiService.generateProject(topic, gemini, pollinations);
                runOnUiThread(() -> {
                    project = created;
                    pipelineStatus.setText("1/4  Script ready · " + project.scenes.size()
                            + " scenes\n2/4  Creating scene images…");
                    fetchImages();
                });
            } catch (Exception exception) {
                runOnUiThread(() -> {
                    generateButton.setEnabled(true);
                    setPipelineError(exception.getMessage());
                });
            }
        });
    }

    private void fetchImages() {
        if (project == null) return;
        retryImagesButton.setVisibility(View.GONE);
        generateButton.setEnabled(false);
        pipelineStatus.setText("2/4  Creating scene images…");
        VideoProject current = project;
        String pollinations = preference(POLLINATIONS_KEY);
        worker.execute(() -> {
            try {
                for (int i = 0; i < current.scenes.size(); i++) {
                    VideoProject.Scene scene = current.scenes.get(i);
                    if (scene.image == null) {
                        Bitmap image = AiService.fetchSceneImage(scene, pollinations);
                        scene.image = image;
                    }
                    int completed = i + 1;
                    runOnUiThread(() -> pipelineStatus.setText(
                            "2/4  Scene images ready · " + completed + "/" + current.scenes.size()));
                }
                runOnUiThread(this::makeVoiceover);
            } catch (Exception exception) {
                runOnUiThread(() -> {
                    generateButton.setEnabled(true);
                    retryImagesButton.setVisibility(View.VISIBLE);
                    setPipelineError(exception.getMessage());
                });
            }
        });
    }

    private void makeVoiceover() {
        if (project == null) return;
        if (!ttsReady || !ttsLanguageReady || textToSpeech == null) {
            generateButton.setEnabled(true);
            setPipelineError("Android Text-to-Speech is not ready for your device language. Install or enable a speech engine and voice in device settings, then try again.");
            return;
        }
        pipelineStatus.setText("3/4  Creating your voiceover on this device…");
        voiceoverFile = new File(getCacheDir(), "lakra-voiceover-" + System.currentTimeMillis() + ".wav");
        int result = textToSpeech.synthesizeToFile(
                project.getNarration(), new Bundle(), voiceoverFile, "project-voiceover");
        if (result != TextToSpeech.SUCCESS) {
            generateButton.setEnabled(true);
            setPipelineError("Could not start Android Text-to-Speech. Check that a speech engine and voice are installed.");
        }
    }

    private void showEditor(String status) {
        if (project == null) return;
        root = pageRoot();
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = column();
        content.setPadding(dp(22), dp(18), dp(22), dp(34));
        addTopBar(content, "Your video");

        TextView title = label(project.title, 26, INK, true);
        title.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams titleParams = wrap();
        titleParams.topMargin = dp(22);
        content.addView(title, titleParams);

        TextView pipeline = label(status, 14, MUTED, false);
        pipeline.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams pipelineParams = wrap();
        pipelineParams.topMargin = dp(8);
        content.addView(pipeline, pipelineParams);

        LinearLayout previewCard = card();
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        previewParams.topMargin = dp(20);
        content.addView(previewCard, previewParams);

        if (project.exportedUri != null) {
            VideoView player = new VideoView(this);
            player.setVideoURI(project.exportedUri);
            player.setBackgroundColor(Color.BLACK);
            previewCard.addView(player, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(360)));
            Button playButton = button("PLAY PREVIEW");
            LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
            playParams.topMargin = dp(10);
            previewCard.addView(playButton, playParams);
            playButton.setOnClickListener(view -> {
                player.start();
                playButton.setText("PLAYING");
            });
        } else {
            VideoProject.Scene firstScene = project.scenes.get(0);
            ImageView image = new ImageView(this);
            image.setImageBitmap(firstScene.image);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackground(round(Color.rgb(231, 234, 244), 16));
            previewCard.addView(image, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));
            TextView subtitle = label(firstScene.narration, 15, INK, false);
            subtitle.setLineSpacing(dp(4), 1f);
            LinearLayout.LayoutParams subtitleParams = wrap();
            subtitleParams.topMargin = dp(14);
            previewCard.addView(subtitle, subtitleParams);
            TextView previewNote = label("Scene preview · " + project.scenes.size() + " scenes", 13, MUTED, false);
            LinearLayout.LayoutParams noteParams = wrap();
            noteParams.topMargin = dp(10);
            previewCard.addView(previewNote, noteParams);
        }

        TextView sceneHeading = label("SCENES", 12, MUTED, true);
        LinearLayout.LayoutParams sceneHeadingParams = wrap();
        sceneHeadingParams.topMargin = dp(24);
        content.addView(sceneHeading, sceneHeadingParams);
        for (int i = 0; i < project.scenes.size(); i++) {
            VideoProject.Scene scene = project.scenes.get(i);
            LinearLayout sceneCard = card();
            LinearLayout.LayoutParams sceneParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sceneParams.topMargin = dp(10);
            content.addView(sceneCard, sceneParams);
            TextView sceneTitle = label(String.format(Locale.getDefault(), "%02d  %s", i + 1, scene.title), 16, INK, true);
            sceneCard.addView(sceneTitle, matchWrap());
            TextView sceneText = label(scene.narration, 14, MUTED, false);
            sceneText.setLineSpacing(dp(3), 1f);
            LinearLayout.LayoutParams sceneTextParams = wrap();
            sceneTextParams.topMargin = dp(8);
            sceneCard.addView(sceneText, sceneTextParams);
        }

        exportButton = button("EXPORT & SAVE MP4");
        LinearLayout.LayoutParams exportParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        exportParams.topMargin = dp(22);
        content.addView(exportButton, exportParams);
        exportButton.setOnClickListener(view -> exportVideo());

        scroll.addView(content);
        root.addView(scroll);
        setContentView(root);
    }

    private void exportVideo() {
        if (project == null || voiceoverFile == null || !voiceoverFile.exists()) {
            setPipelineError("The voiceover file is missing. Generate the project again before exporting.");
            return;
        }
        exportButton.setEnabled(false);
        exportButton.setText("RENDERING MP4…");
        File rendered = new File(getCacheDir(), "lakra-video-" + System.currentTimeMillis() + ".mp4");
        VideoProject current = project;
        File audio = voiceoverFile;
        worker.execute(() -> {
            try {
                VideoExporter.export(current, audio, rendered);
                runOnUiThread(() -> {
                    pendingExportFile = rendered;
                    Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    picker.addCategory(Intent.CATEGORY_OPENABLE);
                    picker.setType("video/mp4");
                    picker.putExtra(Intent.EXTRA_TITLE, "LakraAI-" + System.currentTimeMillis() + ".mp4");
                    try {
                        startActivityForResult(picker, REQUEST_SAVE_VIDEO);
                        exportButton.setText("CHOOSE WHERE TO SAVE");
                    } catch (Exception exception) {
                        exportButton.setEnabled(true);
                        exportButton.setText("EXPORT & SAVE MP4");
                        setPipelineError("The video is rendered, but no file-save app is available on this device.");
                    }
                });
            } catch (Exception exception) {
                runOnUiThread(() -> {
                    exportButton.setEnabled(true);
                    exportButton.setText("EXPORT & SAVE MP4");
                    setPipelineError("Video export failed: " + exception.getMessage());
                });
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_SAVE_VIDEO || resultCode != RESULT_OK || data == null || data.getData() == null) {
            if (requestCode == REQUEST_SAVE_VIDEO && exportButton != null) {
                exportButton.setEnabled(true);
                exportButton.setText("EXPORT & SAVE MP4");
            }
            return;
        }
        Uri destination = data.getData();
        File source = pendingExportFile;
        worker.execute(() -> {
            try (InputStream input = new FileInputStream(source);
                 OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                if (output == null) throw new IllegalStateException("Could not open the selected save location.");
                byte[] buffer = new byte[32 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.flush();
                runOnUiThread(() -> {
                    project.exportedUri = destination;
                    showEditor("Video saved. Your MP4 is ready to preview.");
                });
            } catch (Exception exception) {
                runOnUiThread(() -> {
                    if (exportButton != null) {
                        exportButton.setEnabled(true);
                        exportButton.setText("EXPORT & SAVE MP4");
                    }
                    setPipelineError("Could not save the rendered video: " + exception.getMessage());
                });
            }
        });
    }

    private void showSettings() {
        root = pageRoot();
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = column();
        content.setPadding(dp(22), dp(18), dp(22), dp(34));
        addTopBar(content, "Settings");

        TextView title = label("Connect your AI providers", 26, INK, true);
        LinearLayout.LayoutParams titleParams = wrap();
        titleParams.topMargin = dp(24);
        content.addView(title, titleParams);
        TextView detail = label(
                "Keys are saved on this device and sent only to the provider you choose. Generation may be subject to provider quotas and terms.",
                14, MUTED, false);
        detail.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams detailParams = wrap();
        detailParams.topMargin = dp(9);
        content.addView(detail, detailParams);

        content.addView(label("Gemini API key (script generation)", 14, INK, true), topMargin(dp(24)));
        geminiInput = keyInput("Paste Gemini API key");
        geminiInput.setText(preference(GEMINI_KEY));
        content.addView(geminiInput, topMargin(dp(8)));

        content.addView(label("Pollinations.ai API key (optional)", 14, INK, true), topMargin(dp(18)));
        pollinationsInput = keyInput("Paste Pollinations.ai API key");
        pollinationsInput.setText(preference(POLLINATIONS_KEY));
        content.addView(pollinationsInput, topMargin(dp(8)));

        TextView fallback = label(
                "Without a Gemini key, Lakra AI uses Pollinations.ai's public text endpoint. Pollinations.ai also creates scene images. Free access and rate limits are controlled by each provider.",
                13, MUTED, false);
        fallback.setLineSpacing(dp(4), 1f);
        content.addView(fallback, topMargin(dp(14)));

        Button save = button("SAVE SETTINGS");
        content.addView(save, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        save.setOnClickListener(view -> {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(GEMINI_KEY, geminiInput.getText().toString().trim())
                    .putString(POLLINATIONS_KEY, pollinationsInput.getText().toString().trim())
                    .apply();
            hideKeyboard();
            showDashboard();
        });
        scroll.addView(content);
        root.addView(scroll);
        setContentView(root);
    }

    private void addTopBar(LinearLayout content, String title) {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = label("LAKRA AI", 16, INK, true);
        bar.addView(brand, new LinearLayout.LayoutParams(0, dp(44), 1f));
        Button settings = button("SETTINGS");
        settings.setTextSize(12);
        settings.setMinWidth(dp(92));
        settings.setPadding(dp(10), 0, dp(10), 0);
        settings.setBackground(round(Color.WHITE, 14));
        settings.setTextColor(ACCENT);
        bar.addView(settings, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        settings.setOnClickListener(view -> showSettings());
        content.addView(bar);
        if (!"Video studio".equals(title)) {
            TextView sub = label(title, 13, MUTED, false);
            LinearLayout.LayoutParams subParams = wrap();
            subParams.topMargin = dp(3);
            content.addView(sub, subParams);
        }
    }

    private EditText keyInput(String hint) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextSize(15);
        input.setTextColor(INK);
        input.setHint(hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setBackground(round(Color.WHITE, 14));
        return input;
    }

    private void setPipelineError(String message) {
        if (pipelineStatus != null) {
            pipelineStatus.setText((message == null || message.trim().isEmpty())
                    ? "The request could not be completed. Check your connection and provider settings."
                    : message);
            pipelineStatus.setTextColor(Color.rgb(179, 55, 65));
        }
    }

    private String preference(String key) {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getString(key, "");
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) {
            ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    private LinearLayout pageRoot() {
        LinearLayout layout = column();
        layout.setBackgroundColor(PAGE);
        return layout;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card() {
        LinearLayout layout = column();
        layout.setPadding(dp(16), dp(16), dp(16), dp(16));
        layout.setBackground(round(Color.WHITE, 18));
        return layout;
    }

    private Button button(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setAllCaps(false);
        button.setBackground(round(ACCENT, 16));
        button.setElevation(dp(2));
        return button;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return wrap();
    }

    private LinearLayout.LayoutParams topMargin(int margin) {
        LinearLayout.LayoutParams params = wrap();
        params.topMargin = margin;
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onBackPressed() {
        if (project != null) showEditor("Project in progress. Your script and scene images are saved for this session.");
        else showDashboard();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        if (textToSpeech != null) {
            textToSpeech.stop();
            textToSpeech.shutdown();
        }
        super.onDestroy();
    }
}
