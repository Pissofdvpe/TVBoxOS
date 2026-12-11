package com.github.tvbox.osc.storage.preview;

import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.transition.Transition;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.storage.model.StorageDrive;
import com.github.tvbox.osc.storage.model.StorageEntry;
import com.github.tvbox.osc.storage.provider.AlistStorageProvider;
import com.github.tvbox.osc.storage.provider.StorageProvider;
import com.github.tvbox.osc.storage.provider.StorageProviderFactory;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ImagePreviewActivity extends com.github.tvbox.osc.base.BaseActivity {
    private static final int CONTROLS_HIDE_DELAY_MS = 5000;
    private static final int[] SLIDESHOW_INTERVALS_SECONDS = {2, 3, 5, 10};
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<Integer, String> resolvedUrls = new ConcurrentHashMap<>();
    private final Map<Integer, Boolean> signedFallbackAttempted = new HashMap<>();
    private ArrayList<StorageEntry> images;
    private StorageDrive drive;
    private StorageProvider provider;
    private String parentPath;
    private String selectedPath;
    private ZoomableImageView imageView;
    private TextView counter;
    private View controls;
    private Button previousButton;
    private Button qualityButton;
    private Button nextButton;
    private Button slideshowButton;
    private Button intervalButton;
    private int index;
    private int sortMode;
    private boolean sortAscending = true;
    private int imageRequestId;
    private int slideshowIntervalIndex = 2;
    private boolean originalMode;
    private boolean alistPrepared;
    private boolean controlsVisible;
    private boolean slideshowPlaying;
    private CustomTarget<Bitmap> activeTarget;
    private final Runnable hideControlsRunnable = this::hideControls;
    private final Runnable slideshowRunnable = new Runnable() {
        @Override
        public void run() {
            if (!slideshowPlaying || isFinishing()) return;
            move(1);
            scheduleSlideshowTick();
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_image_preview;
    }

    @Override
    protected void init() {
        drive = new StorageDrive();
        drive.id = getIntent().getIntExtra("driveId", 0);
        drive.type = getIntent().getIntExtra("driveType", 0);
        drive.name = getIntent().getStringExtra("driveName");
        drive.configJson = getIntent().getStringExtra("configJson");
        parentPath = getIntent().getStringExtra("parentPath");
        selectedPath = getIntent().getStringExtra("selectedPath");
        sortMode = getIntent().getIntExtra("sortMode", 0);
        sortAscending = getIntent().getBooleanExtra("sortAscending", true);
        provider = StorageProviderFactory.create(this, drive);
        android.util.Log.d("StorageImagePreview", "Preview opened; driveId=" + drive.id
                + "; parentPath=" + parentPath + "; selectedPath=" + selectedPath);
        imageView = findViewById(R.id.previewImage);
        counter = findViewById(R.id.previewCounter);
        controls = findViewById(R.id.previewControls);
        previousButton = findViewById(R.id.previewPrevious);
        qualityButton = findViewById(R.id.previewQuality);
        nextButton = findViewById(R.id.previewNext);
        slideshowButton = findViewById(R.id.previewSlideshow);
        intervalButton = findViewById(R.id.previewInterval);
        imageView.setFocusable(true);
        imageView.setFocusableInTouchMode(true);
        previousButton.setOnClickListener(view -> move(-1));
        nextButton.setOnClickListener(view -> move(1));
        qualityButton.setOnClickListener(view -> {
            originalMode = !originalMode;
            updateQualityButton();
            loadCurrent();
            resetControlsTimeout();
        });
        slideshowButton.setOnClickListener(view -> toggleSlideshow());
        intervalButton.setOnClickListener(view -> cycleSlideshowInterval());
        View.OnFocusChangeListener controlsFocusListener = (view, hasFocus) -> {
            if (hasFocus && controlsVisible) resetControlsTimeout();
        };
        previousButton.setOnFocusChangeListener(controlsFocusListener);
        qualityButton.setOnFocusChangeListener(controlsFocusListener);
        nextButton.setOnFocusChangeListener(controlsFocusListener);
        slideshowButton.setOnFocusChangeListener(controlsFocusListener);
        intervalButton.setOnFocusChangeListener(controlsFocusListener);
        updateQualityButton();
        updateSlideshowButtons();
        imageView.requestFocus();
        showControls(false);
        setPreviewActionsEnabled(false);
        loadImages();
    }

    private void loadImages() {
        long startedAt = android.os.SystemClock.elapsedRealtime();
        io.execute(() -> {
            try {
                if (parentPath == null || selectedPath == null) {
                    throw new IOException("图片预览参数无效");
                }
                List<StorageEntry> entries = provider.list(drive, parentPath);
                ArrayList<StorageEntry> loadedImages = new ArrayList<>();
                for (StorageEntry entry : entries) {
                    if (!entry.directory && entry.isImage()) {
                        entry.storageId = drive.id;
                        entry.storageType = drive.type;
                        loadedImages.add(entry);
                    }
                }
                sortImages(loadedImages);
                int selectedIndex = -1;
                for (int i = 0; i < loadedImages.size(); i++) {
                    if (selectedPath.equals(loadedImages.get(i).path)) {
                        selectedIndex = i;
                        break;
                    }
                }
                if (selectedIndex < 0) {
                    throw new IOException("所选图片已不在当前目录中");
                }
                int finalSelectedIndex = selectedIndex;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    images = loadedImages;
                    index = finalSelectedIndex;
                    alistPrepared = true;
                    android.util.Log.d("StorageImagePreview", "Image list loaded; entries=" + entries.size()
                            + "; images=" + images.size()
                            + "; index=" + index + "; elapsedMs="
                            + (android.os.SystemClock.elapsedRealtime() - startedAt));
                    setPreviewActionsEnabled(true);
                    loadCurrent();
                });
            } catch (Exception exception) {
                android.util.Log.e("StorageImagePreview", "Unable to load image list; parentPath="
                        + parentPath, exception);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, getString(R.string.storage_open_failed, exception.getMessage()),
                            Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        });
    }

    private void sortImages(List<StorageEntry> entries) {
        Comparator<StorageEntry> comparator;
        if (sortMode == 1) {
            comparator = Comparator.comparingLong(entry -> entry.lastModified);
        } else {
            Collator collator = Collator.getInstance(Locale.CHINA);
            comparator = (left, right) -> collator.compare(left.name, right.name);
        }
        if (!sortAscending) comparator = comparator.reversed();
        entries.sort(comparator);
    }

    private void setPreviewActionsEnabled(boolean enabled) {
        previousButton.setEnabled(enabled);
        qualityButton.setEnabled(enabled);
        nextButton.setEnabled(enabled);
        slideshowButton.setEnabled(enabled);
        intervalButton.setEnabled(enabled);
    }

    private void loadCurrent() {
        if (images == null || images.isEmpty()) return;
        int requestedIndex = index;
        int requestId = ++imageRequestId;
        StorageEntry entry = images.get(index);
        counter.setText((index + 1) + " / " + images.size());
        counter.setContentDescription(entry.name + ", " + (index + 1) + " / " + images.size());
        String thumb = entry.thumbnailUrl;
        if (!originalMode && thumb != null && !thumb.isEmpty()) {
            if (drive.type != StorageDrive.ALIST || alistPrepared) {
                loadBitmap(thumb, provider.headersFor(thumb), requestedIndex, requestId, false);
                return;
            }
            io.execute(() -> {
                try {
                    List<StorageEntry> refreshed = provider.list(drive, entry.parentPath);
                    alistPrepared = true;
                    for (StorageEntry current : refreshed) {
                        if (entry.path.equals(current.path)) {
                            entry.thumbnailUrl = current.thumbnailUrl;
                            entry.downloadSign = current.downloadSign;
                            entry.rawUrl = current.rawUrl;
                            break;
                        }
                    }
                    runOnUiThread(() -> {
                        if (!isCurrentRequest(requestedIndex, requestId)) return;
                        if (entry.thumbnailUrl == null || entry.thumbnailUrl.isEmpty()) {
                            loadOriginal(entry, requestedIndex, requestId);
                        } else {
                            loadBitmap(entry.thumbnailUrl, provider.headersFor(entry.thumbnailUrl),
                                    requestedIndex, requestId, false);
                        }
                    });
                } catch (IOException exception) {
                    runOnUiThread(() -> {
                        if (isCurrentRequest(requestedIndex, requestId)) {
                            loadOriginal(entry, requestedIndex, requestId);
                        }
                    });
                }
            });
        } else {
            loadOriginal(entry, requestedIndex, requestId);
        }
    }

    private void loadOriginal(StorageEntry entry, int requestedIndex, int requestId) {
        String existing = resolvedUrls.get(requestedIndex);
        if (existing != null) {
            loadBitmap(existing, provider.headersFor(existing), requestedIndex, requestId, true);
            return;
        }
        io.execute(() -> {
            try {
                String url = provider.resolveFile(drive, entry);
                resolvedUrls.put(requestedIndex, url);
                runOnUiThread(() -> {
                    if (isCurrentRequest(requestedIndex, requestId)) {
                        loadBitmap(url, provider.headersFor(url), requestedIndex, requestId, true);
                    }
                });
            } catch (Exception exception) {
                runOnUiThread(() -> {
                    if (isCurrentRequest(requestedIndex, requestId)) {
                        Toast.makeText(this, getString(R.string.storage_open_failed, exception.getMessage()), Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private boolean isCurrentRequest(int requestedIndex, int requestId) {
        return !isFinishing() && index == requestedIndex && imageRequestId == requestId;
    }

    private void loadBitmap(String url, Map<String, String> headers, int requestedIndex,
                            int requestId, boolean requestOriginal) {
        if (activeTarget != null) Glide.with(this).clear(activeTarget);
        Object model = url;
        if (headers != null && !headers.isEmpty() && (url.startsWith("http://") || url.startsWith("https://"))) {
            LazyHeaders.Builder builder = new LazyHeaders.Builder();
            for (Map.Entry<String, String> header : headers.entrySet()) builder.addHeader(header.getKey(), header.getValue());
            model = new GlideUrl(url, builder.build());
        }
        int width = Math.max(1, getResources().getDisplayMetrics().widthPixels);
        int height = Math.max(1, getResources().getDisplayMetrics().heightPixels);
        RequestOptions options = new RequestOptions().override(width, height)
                .format(com.bumptech.glide.load.DecodeFormat.PREFER_RGB_565)
                .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC);
        activeTarget = new CustomTarget<Bitmap>(width, height) {
            @Override
            public void onResourceReady(Bitmap resource, @Nullable Transition<? super Bitmap> transition) {
                if (isCurrentRequest(requestedIndex, requestId)) imageView.displayBitmap(resource);
            }

            @Override
            public void onLoadCleared(@Nullable android.graphics.drawable.Drawable placeholder) {
                imageView.setImageDrawable(placeholder);
            }
        };
        Glide.with(this).asBitmap().load(model).apply(options).listener(new RequestListener<Bitmap>() {
            @Override
            public boolean onLoadFailed(@Nullable GlideException exception, Object model, Target<Bitmap> target, boolean firstResource) {
                if (isCurrentRequest(requestedIndex, requestId)) {
                    if (!requestOriginal) {
                        loadOriginal(images.get(requestedIndex), requestedIndex, requestId);
                    } else if (drive.type == StorageDrive.ALIST && !Boolean.TRUE.equals(signedFallbackAttempted.get(requestedIndex))) {
                        signedFallbackAttempted.put(requestedIndex, true);
                        StorageEntry entry = images.get(requestedIndex);
                        io.execute(() -> {
                            try {
                                String signedUrl = ((AlistStorageProvider) provider).resolveSignedUrl(drive, entry);
                                resolvedUrls.put(requestedIndex, signedUrl);
                                runOnUiThread(() -> {
                                    if (isCurrentRequest(requestedIndex, requestId)) {
                                        loadBitmap(signedUrl, provider.headersFor(signedUrl),
                                                requestedIndex, requestId, true);
                                    }
                                });
                            } catch (Exception signedException) {
                                runOnUiThread(() -> {
                                    if (isCurrentRequest(requestedIndex, requestId)) Toast.makeText(ImagePreviewActivity.this,
                                            R.string.storage_image_load_failed, Toast.LENGTH_LONG).show();
                                });
                            }
                        });
                    } else {
                        Toast.makeText(ImagePreviewActivity.this, R.string.storage_image_load_failed, Toast.LENGTH_LONG).show();
                    }
                }
                return false;
            }

            @Override
            public boolean onResourceReady(Bitmap resource, Object model, Target<Bitmap> target, DataSource dataSource, boolean firstResource) {
                return false;
            }
        }).into(activeTarget);
    }

    private void move(int delta) {
        if (images == null) return;
        if (images.size() < 2) return;
        index = (index + delta + images.size()) % images.size();
        loadCurrent();
        resetControlsTimeout();
    }

    private void updateQualityButton() {
        qualityButton.setText(originalMode
                ? R.string.storage_quality_original
                : R.string.storage_quality_thumbnail);
    }

    private void updateSlideshowButtons() {
        slideshowButton.setText(slideshowPlaying
                ? R.string.storage_slideshow_pause
                : R.string.storage_slideshow_start);
        intervalButton.setText(getString(R.string.storage_slideshow_interval,
                SLIDESHOW_INTERVALS_SECONDS[slideshowIntervalIndex]));
    }

    private void toggleSlideshow() {
        slideshowPlaying = !slideshowPlaying;
        if (slideshowPlaying) scheduleSlideshowTick();
        else mainHandler.removeCallbacks(slideshowRunnable);
        updateSlideshowButtons();
        resetControlsTimeout();
    }

    private void cycleSlideshowInterval() {
        slideshowIntervalIndex = (slideshowIntervalIndex + 1) % SLIDESHOW_INTERVALS_SECONDS.length;
        updateSlideshowButtons();
        if (slideshowPlaying) scheduleSlideshowTick();
        resetControlsTimeout();
    }

    private void scheduleSlideshowTick() {
        mainHandler.removeCallbacks(slideshowRunnable);
        if (slideshowPlaying && !isFinishing()) {
            long delay = SLIDESHOW_INTERVALS_SECONDS[slideshowIntervalIndex] * 1000L;
            mainHandler.postDelayed(slideshowRunnable, delay);
        }
    }

    private void showControls(boolean focusPrevious) {
        controls.setVisibility(View.VISIBLE);
        counter.setVisibility(View.VISIBLE);
        controlsVisible = true;
        if (focusPrevious) previousButton.requestFocus();
        resetControlsTimeout();
    }

    private void resetControlsTimeout() {
        mainHandler.removeCallbacks(hideControlsRunnable);
        if (controlsVisible && !isFinishing()) {
            mainHandler.postDelayed(hideControlsRunnable, CONTROLS_HIDE_DELAY_MS);
        }
    }

    private void hideControls() {
        if (!controlsVisible) return;
        controlsVisible = false;
        controls.setVisibility(View.GONE);
        counter.setVisibility(View.GONE);
        imageView.requestFocus();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) return true;
            if (event.getAction() == KeyEvent.ACTION_UP) {
                android.util.Log.d("StorageImagePreview", "Back key received; closing preview");
                finish();
                return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (!controlsVisible) {
                    showControls(true);
                } else if (!controls.hasFocus()) {
                    previousButton.requestFocus();
                }
                resetControlsTimeout();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && controlsVisible) {
                hideControls();
                return true;
            }
            if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
                    && !controlsVisible) {
                showControls(true);
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (!controlsVisible) {
                    move(-1);
                    return true;
                }
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (!controlsVisible) {
                    move(1);
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        android.util.Log.d("StorageImagePreview", "System back received; closing preview");
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        android.util.Log.d("StorageImagePreview", "Preview resumed");
        if (slideshowPlaying) scheduleSlideshowTick();
        resetControlsTimeout();
    }

    @Override
    protected void onPause() {
        mainHandler.removeCallbacks(hideControlsRunnable);
        mainHandler.removeCallbacks(slideshowRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        android.util.Log.d("StorageImagePreview", "Preview destroyed; changingConfigurations="
                + isChangingConfigurations());
        imageRequestId++;
        slideshowPlaying = false;
        mainHandler.removeCallbacks(hideControlsRunnable);
        mainHandler.removeCallbacks(slideshowRunnable);
        io.shutdownNow();
        if (activeTarget != null) {
            Glide.with(getApplicationContext()).clear(activeTarget);
            activeTarget = null;
        }
        super.onDestroy();
    }
}
