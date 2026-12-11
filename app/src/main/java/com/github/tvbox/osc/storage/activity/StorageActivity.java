package com.github.tvbox.osc.storage.activity;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.storage.adapter.StorageAdapter;
import com.github.tvbox.osc.storage.bridge.StoragePlaybackBridge;
import com.github.tvbox.osc.storage.model.FolderCoverCache;
import com.github.tvbox.osc.storage.model.StorageDrive;
import com.github.tvbox.osc.storage.model.StorageEntry;
import com.github.tvbox.osc.storage.provider.StorageProvider;
import com.github.tvbox.osc.storage.provider.StorageProviderFactory;
import com.github.tvbox.osc.storage.repository.StorageRepository;
import com.github.tvbox.osc.storage.thumbnail.FolderCoverResolver;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.obsez.android.lib.filechooser.ChooserDialog;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class StorageActivity extends BaseActivity {
    private static final String TAG_IMAGE_PREVIEW = "StorageImagePreview";
    private static final int REQUEST_TREE = 4101;
    private static final long FOLDER_COVER_TTL = 24L * 60 * 60 * 1000;
    private static final long FAILED_COVER_TTL = 5L * 60 * 1000;
    private static final int SORT_NAME = 0;
    private static final int SORT_MODIFIED = 1;
    private static final int SORT_TYPE = 2;
    private static final int DIRECTORY_SORT_CACHE_LIMIT = 64;
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final ExecutorService coverIo = Executors.newSingleThreadExecutor();
    private final Map<String, List<StorageEntry>> directoryCache = new HashMap<>();
    private final Map<String, DirectoryPosition> directoryPositions = new HashMap<>();
    private final LinkedHashMap<String, SortSettings> directorySortSettings = new LinkedHashMap<>(16, 0.75f, true);
    private StorageAdapter adapter;
    private TvRecyclerView list;
    private TextView title;
    private TextView loadStatus;
    private StorageDrive drive;
    private StorageProvider provider;
    private String currentPath;
    private String rootPath;
    private int sortMode = SORT_NAME;
    private final boolean[] sortAscending = {true, true, true};
    private boolean foldersFirst = true;
    private boolean globalSortEnabled = true;
    private SortSettings globalSortSettings = new SortSettings();
    private volatile int directoryLoadId;
    private volatile int coverGeneration;
    private final Deque<String> pathHistory = new ArrayDeque<>();
    private final Set<String> thumbnailRefreshAttempted = new HashSet<>();

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_storage;
    }

    @Override
    protected void init() {
        title = findViewById(R.id.storageTitle);
        loadStatus = findViewById(R.id.storageLoadStatus);
        list = findViewById(R.id.storageList);
        adapter = new StorageAdapter();
        adapter.setOnThumbnailFailure(this::retryThumbnail);
        list.setAdapter(adapter);
        list.setLayoutManager(new V7LinearLayoutManager(this, V7LinearLayoutManager.VERTICAL, false));
        adapter.setOnItemClickListener((quickAdapter, view, position) ->
                onItemClick(adapter.getItem(position), position));
        adapter.setOnItemLongClickListener((quickAdapter, view, position) -> {
            StorageEntry item = adapter.getItem(position);
            if (item != null && item.storageRoot) {
                showManage(item.storageId);
                return true;
            }
            return false;
        });
        findViewById(R.id.storageHome).setOnClickListener(view -> finish());
        findViewById(R.id.storageRefresh).setOnClickListener(view -> {
            if (drive != null) {
                directoryCache.clear();
                thumbnailRefreshAttempted.clear();
                StorageRepository.invalidateFolderCovers(String.valueOf(drive.id), currentPath);
                loadDirectory(currentPath);
            } else {
                showRoots();
            }
        });
        findViewById(R.id.storageSort).setOnClickListener(view -> showSortOptions());
        findViewById(R.id.storageManage).setOnClickListener(view -> showManageList());
        loadSortPreferences();
        showRoots();
    }

    private void loadSortPreferences() {
        android.content.SharedPreferences preferences = getPreferences(MODE_PRIVATE);
        if (preferences.contains("storage_global_sort_category")
                || preferences.contains("storage_sort_category")) {
            String categoryKey = preferences.contains("storage_global_sort_category")
                    ? "storage_global_sort_category" : "storage_sort_category";
            sortMode = Math.max(SORT_NAME, Math.min(SORT_TYPE,
                    preferences.getInt(categoryKey, SORT_NAME)));
            for (int i = SORT_NAME; i <= SORT_TYPE; i++) {
                String directionKey = "storage_global_sort_direction_" + i;
                if (!preferences.contains(directionKey)) directionKey = "storage_sort_direction_" + i;
                sortAscending[i] = preferences.getBoolean(directionKey, true);
            }
        } else {
            int legacyMode = preferences.getInt("storage_sort_mode", 0);
            if (legacyMode == 1) {
                sortMode = SORT_NAME;
                sortAscending[SORT_NAME] = false;
            } else if (legacyMode == 2 || legacyMode == 3) {
                sortMode = SORT_MODIFIED;
                sortAscending[SORT_MODIFIED] = legacyMode == 2;
            }
        }
        foldersFirst = preferences.getBoolean("storage_folders_first", true);
        globalSortEnabled = preferences.getBoolean("storage_sort_global_enabled", true);
        globalSortSettings = currentSortSettings();
    }

    private SortSettings currentSortSettings() {
        return new SortSettings(sortMode, sortAscending, foldersFirst);
    }

    private void applySortSettings(SortSettings settings) {
        sortMode = settings.mode;
        System.arraycopy(settings.ascending, 0, sortAscending, 0, sortAscending.length);
        foldersFirst = settings.foldersFirst;
    }

    private void applySortSettingsForDirectory(String path) {
        if (globalSortEnabled) {
            applySortSettings(globalSortSettings);
            return;
        }
        String key = directorySortKey(path);
        SortSettings settings = directorySortSettings.get(key);
        if (settings == null) {
            settings = globalSortSettings.copy();
            rememberDirectorySortSettings(key, settings);
        }
        applySortSettings(settings);
    }

    private String directorySortKey(String path) {
        return drive.id + "\n" + path;
    }

    private void rememberDirectorySortSettings(String key, SortSettings settings) {
        directorySortSettings.put(key, settings.copy());
        while (directorySortSettings.size() > DIRECTORY_SORT_CACHE_LIMIT) {
            String oldestKey = directorySortSettings.keySet().iterator().next();
            directorySortSettings.remove(oldestKey);
        }
    }

    private void saveSortPreferences() {
        SortSettings activeSettings = currentSortSettings();
        android.content.SharedPreferences.Editor editor = getPreferences(MODE_PRIVATE).edit()
                .putBoolean("storage_sort_global_enabled", globalSortEnabled);
        if (globalSortEnabled) {
            globalSortSettings = activeSettings;
        } else if (currentPath != null && drive != null) {
            rememberDirectorySortSettings(directorySortKey(currentPath), activeSettings);
        }
        editor.putInt("storage_global_sort_category", globalSortSettings.mode)
                .putBoolean("storage_folders_first", globalSortSettings.foldersFirst);
        for (int i = SORT_NAME; i <= SORT_TYPE; i++) {
            editor.putBoolean("storage_global_sort_direction_" + i, globalSortSettings.ascending[i]);
        }
        editor.apply();
    }

    private void setGlobalSortEnabled(boolean enabled) {
        if (globalSortEnabled == enabled) return;
        if (!enabled && currentPath != null && drive != null) {
            rememberDirectorySortSettings(directorySortKey(currentPath), currentSortSettings());
        } else if (enabled) {
            applySortSettings(globalSortSettings);
        }
        globalSortEnabled = enabled;
        saveSortPreferences();
        if (currentPath != null) {
            applySortSettingsForDirectory(currentPath);
            refreshSortOrder();
        }
    }

    private void showRoots() {
        directoryCache.clear();
        directoryPositions.clear();
        thumbnailRefreshAttempted.clear();
        directoryLoadId++;
        coverGeneration++;
        drive = null;
        provider = null;
        currentPath = null;
        pathHistory.clear();
        title.setText(R.string.storage_title);
        loadStatus.setVisibility(View.GONE);
        findViewById(R.id.storageHome).setVisibility(View.VISIBLE);
        findViewById(R.id.storageManage).setVisibility(View.VISIBLE);
        findViewById(R.id.storageSort).setVisibility(View.GONE);
        findViewById(R.id.storageRefresh).setVisibility(View.GONE);
        List<StorageEntry> roots = new ArrayList<>();
        for (StorageDrive item : StorageRepository.getDrives()) {
            StorageEntry entry = new StorageEntry();
            entry.name = item.name;
            entry.storageRoot = true;
            entry.directory = true;
            entry.storageId = item.id;
            entry.storageType = item.type;
            entry.configJson = item.configJson;
            roots.add(entry);
        }
        adapter.setStorageProvider(null);
        adapter.setNewData(roots);
    }

    private void onItemClick(StorageEntry item, int position) {
        if (item == null) return;
        if (item.storageRoot) {
            openDrive(item);
            return;
        }
        if (item.isParent) {
            if (pathHistory.isEmpty()) showRoots();
            else {
                pathHistory.pop();
                loadDirectory(item.path);
            }
            return;
        }
        if (item.directory) {
            rememberDirectoryPosition(position);
            pathHistory.push(currentPath);
            loadDirectory(item.path);
        } else if (item.isImage()) {
            openImagePreview(item);
        } else if (item.isVideo()) {
            playVideo(item);
        } else {
            Toast.makeText(this, R.string.storage_unsupported, Toast.LENGTH_SHORT).show();
        }
    }

    private void openDrive(StorageEntry root) {
        drive = new StorageDrive();
        drive.id = root.storageId;
        drive.type = root.storageType;
        drive.name = root.name;
        drive.configJson = root.configJson;
        directoryCache.clear();
        directoryPositions.clear();
        thumbnailRefreshAttempted.clear();
        provider = StorageProviderFactory.create(this, drive);
        if (drive.type == StorageDrive.LOCAL) {
            if (drive.configJson == null || drive.configJson.isEmpty()) {
                rootPath = drive.name;
            } else {
                JsonObject config = JsonParser.parseString(drive.configJson).getAsJsonObject();
                rootPath = config.has("uri") ? config.get("uri").getAsString() : drive.name;
            }
        } else {
            JsonObject config = JsonParser.parseString(drive.configJson).getAsJsonObject();
            String initial = config.has("initPath") && !config.get("initPath").isJsonNull()
                    ? config.get("initPath").getAsString() : "";
            rootPath = initial.isEmpty() ? "/" : initial.startsWith("/") ? initial : "/" + initial;
        }
        pathHistory.clear();
        findViewById(R.id.storageHome).setVisibility(View.VISIBLE);
        findViewById(R.id.storageManage).setVisibility(View.GONE);
        findViewById(R.id.storageSort).setVisibility(View.VISIBLE);
        findViewById(R.id.storageRefresh).setVisibility(View.VISIBLE);
        loadDirectory(rootPath);
    }

    private void loadDirectory(String path) {
        if (!path.equals(currentPath)) thumbnailRefreshAttempted.clear();
        currentPath = path;
        applySortSettingsForDirectory(path);
        title.setText(drive.name + "  " + (path.startsWith("content://") ? getString(R.string.storage_local) : path));
        loadStatus.setText(R.string.storage_loading);
        loadStatus.setVisibility(View.VISIBLE);
        StorageDrive requestedDrive = drive;
        StorageProvider requestedProvider = provider;
        int requestId = ++directoryLoadId;
        int requestedCoverGeneration = ++coverGeneration;
        List<StorageEntry> cached = directoryCache.get(path);
        if (cached != null) {
            android.util.Log.d("StoragePerf", "directory cache hit; entries=" + cached.size());
            loadStatus.setVisibility(View.GONE);
            showDirectoryEntries(new ArrayList<>(cached), path, requestedDrive, requestedProvider,
                    requestedCoverGeneration, true);
            return;
        }
        adapter.setNewData(new ArrayList<>());
        long requestStartedAt = android.os.SystemClock.elapsedRealtime();
        io.execute(() -> {
            Map<String, StorageEntry> loadedEntries = new LinkedHashMap<>();
            int[] pageNumber = {0};
            try {
                requestedProvider.listProgressively(requestedDrive, path,
                        (pageEntries, loadedCount, totalCount, complete) -> {
                    if (requestId != directoryLoadId) throw new CancellationException();
                    for (StorageEntry entry : pageEntries) {
                        entry.storageId = requestedDrive.id;
                        entry.storageType = requestedDrive.type;
                        loadedEntries.put(entry.path, entry);
                    }
                    List<StorageEntry> snapshot = new ArrayList<>(loadedEntries.values());
                    boolean restoreSavedPosition = pageNumber[0]++ == 0;
                    int actualLoadedCount = loadedEntries.size();
                    runOnUiThread(() -> {
                        if (isFinishing() || drive != requestedDrive || !path.equals(currentPath)
                                || requestId != directoryLoadId) return;
                        if (complete) {
                            directoryCache.put(path, new ArrayList<>(snapshot));
                            loadStatus.setText(getString(R.string.storage_loaded_count, actualLoadedCount));
                            loadStatus.postDelayed(() -> {
                                if (requestId == directoryLoadId) loadStatus.setVisibility(View.GONE);
                            }, 2500);
                            android.util.Log.d("StoragePerf", "directory load complete; entries="
                                    + actualLoadedCount + "; elapsedMs="
                                    + (android.os.SystemClock.elapsedRealtime() - requestStartedAt));
                        } else {
                            String progress = totalCount > 0
                                    ? getString(R.string.storage_loading_progress_total, actualLoadedCount, totalCount)
                                    : getString(R.string.storage_loading_progress, actualLoadedCount);
                            loadStatus.setText(progress);
                            android.util.Log.d("StoragePerf", "directory page displayed; loaded="
                                    + actualLoadedCount + "; total=" + totalCount);
                        }
                        showDirectoryEntries(snapshot, path, requestedDrive, requestedProvider,
                                requestedCoverGeneration, restoreSavedPosition);
                    });
                });
            } catch (CancellationException ignored) {
                android.util.Log.d("StoragePerf", "directory load cancelled; path=" + path);
            } catch (Exception exception) {
                if (requestId != directoryLoadId) return;
                int partialCount = loadedEntries.size();
                runOnUiThread(() -> {
                    if (drive != requestedDrive || !path.equals(currentPath) || requestId != directoryLoadId) return;
                    if (partialCount > 0) {
                        loadStatus.setText(getString(R.string.storage_partial_load_failed,
                                partialCount, exception.getMessage()));
                    } else {
                        loadStatus.setVisibility(View.GONE);
                    }
                    android.util.Log.e("StoragePerf", "directory load failed after partial entries="
                            + partialCount + "; elapsedMs="
                            + (android.os.SystemClock.elapsedRealtime() - requestStartedAt), exception);
                    Toast.makeText(this, getString(R.string.storage_list_failed, exception.getMessage()), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void showDirectoryEntries(List<StorageEntry> entries, String path, StorageDrive requestedDrive,
                                      StorageProvider requestedProvider, int requestedCoverGeneration,
                                      boolean restoreSavedPosition) {
        ViewportAnchor viewportAnchor = restoreSavedPosition ? null : captureViewportAnchor();
        sort(entries);
        if (!path.equals(rootPath)) {
            StorageEntry parent = new StorageEntry();
            parent.name = "..";
            parent.directory = true;
            parent.isParent = true;
            parent.path = pathHistory.isEmpty() ? rootPath : pathHistory.peek();
            entries.add(0, parent);
        }
        DirectoryPosition savedPosition = restoreSavedPosition ? directoryPositions.get(path) : null;
        if (savedPosition != null) list.clearFocus();
        adapter.setStorageProvider(requestedProvider);
        adapter.setNewData(entries);
        if (savedPosition != null && !entries.isEmpty()) {
            int position = Math.min(savedPosition.selectedPosition, entries.size() - 1);
            int firstVisiblePosition = Math.min(savedPosition.firstVisiblePosition, entries.size() - 1);
            android.util.Log.d("StorageNav", "restoring directory position; path=" + path
                    + "; selected=" + position + "; firstVisible=" + firstVisiblePosition
                    + "; topOffset=" + savedPosition.topOffset);
            list.setSelectedPosition(position);
            list.postOnAnimation(() -> {
                if (drive != requestedDrive || !path.equals(currentPath)) return;
                LinearLayoutManager layoutManager = (LinearLayoutManager) list.getLayoutManager();
                if (layoutManager == null) return;
                layoutManager.scrollToPositionWithOffset(firstVisiblePosition, savedPosition.topOffset);
                list.postOnAnimation(() -> {
                    if (drive != requestedDrive || !path.equals(currentPath)) return;
                    View selectedItem = layoutManager.findViewByPosition(position);
                    boolean focusRequested = selectedItem != null && selectedItem.requestFocus();
                    View focusedItem = list.getFocusedChild();
                    int focusedPosition = focusedItem == null
                            ? RecyclerView.NO_POSITION : list.getChildAdapterPosition(focusedItem);
                    android.util.Log.d("StorageNav", "directory focus restored; path=" + path
                            + "; selected=" + position + "; focused=" + focusedPosition
                            + "; listSelected=" + list.getSelectedPosition()
                            + "; listHasFocus=" + list.hasFocus()
                            + "; focusRequested=" + focusRequested);
                });
            });
        } else if (viewportAnchor != null) {
            restoreViewportAnchor(entries, viewportAnchor, requestedDrive, path);
        }
        android.util.Log.d("StoragePerf", "directory displayed; entries=" + entries.size());
        resolveFolderCovers(entries, requestedDrive, requestedCoverGeneration);
    }

    private ViewportAnchor captureViewportAnchor() {
        LinearLayoutManager layoutManager = (LinearLayoutManager) list.getLayoutManager();
        if (layoutManager == null) return null;
        int firstVisiblePosition = layoutManager.findFirstVisibleItemPosition();
        if (firstVisiblePosition == RecyclerView.NO_POSITION) return null;
        StorageEntry firstVisible = adapter.getItem(firstVisiblePosition);
        View firstVisibleView = layoutManager.findViewByPosition(firstVisiblePosition);
        if (firstVisible == null || firstVisibleView == null) return null;
        String selectedPath = null;
        View focusedView = list.getFocusedChild();
        if (focusedView != null) {
            int selectedPosition = list.getChildAdapterPosition(focusedView);
            if (selectedPosition >= 0) {
                StorageEntry selected = adapter.getItem(selectedPosition);
                if (selected != null) selectedPath = selected.path;
            }
        }
        int topOffset = layoutManager.getDecoratedTop(firstVisibleView) - list.getPaddingTop();
        return new ViewportAnchor(firstVisible.path, selectedPath, topOffset);
    }

    private void restoreViewportAnchor(List<StorageEntry> entries, ViewportAnchor anchor,
                                       StorageDrive requestedDrive, String path) {
        int firstVisiblePosition = findEntryPosition(entries, anchor.firstVisiblePath);
        int selectedPosition = findEntryPosition(entries, anchor.selectedPath);
        if (firstVisiblePosition < 0) return;
        list.postOnAnimation(() -> {
            if (drive != requestedDrive || !path.equals(currentPath)) return;
            if (selectedPosition >= 0) list.setSelectedPosition(selectedPosition);
            list.postOnAnimation(() -> {
                if (drive != requestedDrive || !path.equals(currentPath)) return;
                LinearLayoutManager layoutManager = (LinearLayoutManager) list.getLayoutManager();
                if (layoutManager != null) {
                    layoutManager.scrollToPositionWithOffset(firstVisiblePosition, anchor.topOffset);
                }
            });
        });
    }

    private int findEntryPosition(List<StorageEntry> entries, String path) {
        if (path == null) return -1;
        for (int i = 0; i < entries.size(); i++) {
            if (path.equals(entries.get(i).path)) return i;
        }
        return -1;
    }

    private void rememberDirectoryPosition(int position) {
        if (currentPath == null || position < 0) return;
        LinearLayoutManager layoutManager = (LinearLayoutManager) list.getLayoutManager();
        if (layoutManager == null) return;
        int firstVisiblePosition = layoutManager.findFirstVisibleItemPosition();
        if (firstVisiblePosition == RecyclerView.NO_POSITION) return;
        View firstVisible = layoutManager.findViewByPosition(firstVisiblePosition);
        if (firstVisible == null) return;
        int topOffset = layoutManager.getDecoratedTop(firstVisible) - list.getPaddingTop();
        DirectoryPosition savedPosition = new DirectoryPosition(position, firstVisiblePosition, topOffset);
        directoryPositions.put(currentPath, savedPosition);
        android.util.Log.d("StorageNav", "saved directory position; path=" + currentPath
                + "; selected=" + position + "; firstVisible=" + firstVisiblePosition
                + "; topOffset=" + topOffset);
    }

    private static class DirectoryPosition {
        final int selectedPosition;
        final int firstVisiblePosition;
        final int topOffset;

        DirectoryPosition(int selectedPosition, int firstVisiblePosition, int topOffset) {
            this.selectedPosition = selectedPosition;
            this.firstVisiblePosition = firstVisiblePosition;
            this.topOffset = topOffset;
        }
    }

    private static class ViewportAnchor {
        final String firstVisiblePath;
        final String selectedPath;
        final int topOffset;

        ViewportAnchor(String firstVisiblePath, String selectedPath, int topOffset) {
            this.firstVisiblePath = firstVisiblePath;
            this.selectedPath = selectedPath;
            this.topOffset = topOffset;
        }
    }

    private void resolveFolderCovers(List<StorageEntry> entries, StorageDrive requestedDrive, int requestedCoverGeneration) {
        if (requestedDrive.type == StorageDrive.ALIST) return;
        int queued = 0;
        for (StorageEntry folder : entries) {
            if (!folder.directory || folder.isParent || queued >= 1) continue;
            FolderCoverCache cached = StorageRepository.getFolderCover(String.valueOf(requestedDrive.id), folder.path);
            long cacheAge = cached == null ? Long.MAX_VALUE : System.currentTimeMillis() - cached.updatedAt;
            boolean stableCache = cached != null
                    && ("cover-v1".equals(cached.coverKind) || "negative-v1".equals(cached.coverKind))
                    && cacheAge < FOLDER_COVER_TTL;
            boolean failedCache = cached != null && "failed-v1".equals(cached.coverKind)
                    && cacheAge < FAILED_COVER_TTL;
            if ((stableCache || failedCache) && cached.lastModified == folder.lastModified) {
                folder.thumbnailUrl = cached.coverRef;
                int index = adapter.getData().indexOf(folder);
                if (index >= 0) adapter.notifyItemChanged(index);
                continue;
            }
            if (folder.thumbnailUrl != null && !folder.thumbnailUrl.isEmpty()) continue;
            queued++;
            coverIo.execute(() -> {
                if (requestedCoverGeneration != coverGeneration || isFinishing()) return;
                long scanStartedAt = android.os.SystemClock.elapsedRealtime();
                try {
                    StorageProvider coverProvider = StorageProviderFactory.create(getApplicationContext(), requestedDrive);
                    String cover = FolderCoverResolver.findCover(coverProvider, requestedDrive, folder);
                    FolderCoverCache result = new FolderCoverCache();
                    result.connectionId = String.valueOf(requestedDrive.id);
                    result.path = folder.path;
                    result.coverRef = cover;
                    result.coverKind = cover == null ? "negative-v1" : "cover-v1";
                    result.updatedAt = System.currentTimeMillis();
                    result.lastModified = folder.lastModified;
                    StorageRepository.saveFolderCover(result);
                    folder.thumbnailUrl = cover;
                    android.util.Log.d("StoragePerf", "folder cover scan finished in "
                            + (android.os.SystemClock.elapsedRealtime() - scanStartedAt) + " ms");
                    runOnUiThread(() -> {
                        if (drive != requestedDrive || requestedCoverGeneration != coverGeneration) return;
                        int index = adapter.getData().indexOf(folder);
                        if (index >= 0) adapter.notifyItemChanged(index);
                    });
                } catch (Exception exception) {
                    saveFolderCoverFailure(requestedDrive, folder);
                    android.util.Log.w("StorageActivity", "Folder cover lookup failed", exception);
                }
            });
        }
    }

    private void saveFolderCoverFailure(StorageDrive requestedDrive, StorageEntry folder) {
        FolderCoverCache cache = new FolderCoverCache();
        cache.connectionId = String.valueOf(requestedDrive.id);
        cache.path = folder.path;
        cache.coverRef = null;
        cache.coverKind = "failed-v1";
        cache.updatedAt = System.currentTimeMillis();
        cache.lastModified = folder.lastModified;
        StorageRepository.saveFolderCover(cache);
    }

    private void retryThumbnail(StorageEntry failed) {
        if (drive == null || drive.type != StorageDrive.ALIST) return;
        if (failed.directory) return;
        StorageDrive requestedDrive = drive;
        StorageProvider requestedProvider = provider;
        if (failed.thumbnailRetried) {
            if (!failed.isImage() || failed.signedThumbnailFallback) return;
            failed.signedThumbnailFallback = true;
            io.execute(() -> {
                try {
                    String url = ((com.github.tvbox.osc.storage.provider.AlistStorageProvider) requestedProvider)
                            .resolveSignedUrl(requestedDrive, failed);
                    failed.thumbnailUrl = url;
                    runOnUiThread(() -> {
                        int index = adapter.getData().indexOf(failed);
                        if (drive == requestedDrive && index >= 0) adapter.notifyItemChanged(index);
                    });
                } catch (Exception exception) {
                    android.util.Log.w("StorageActivity", "Signed image fallback failed for " + failed.path, exception);
                }
            });
            return;
        }
        failed.thumbnailRetried = true;
        String refreshKey = requestedDrive.id + "\n" + failed.parentPath;
        if (!thumbnailRefreshAttempted.add(refreshKey)) return;
        io.execute(() -> {
            try {
                List<StorageEntry> refreshed = requestedProvider.list(requestedDrive, failed.parentPath);
                Map<String, StorageEntry> refreshedByPath = new HashMap<>();
                for (StorageEntry entry : refreshed) {
                    refreshedByPath.put(entry.path, entry);
                }
                runOnUiThread(() -> {
                    if (drive != requestedDrive || !failed.parentPath.equals(currentPath)) return;
                    adapter.setStorageProvider(requestedProvider);
                    List<StorageEntry> visibleEntries = adapter.getData();
                    for (int i = 0; i < visibleEntries.size(); i++) {
                        StorageEntry visible = visibleEntries.get(i);
                        StorageEntry fresh = refreshedByPath.get(visible.path);
                        if (fresh == null || visible.directory) continue;
                        visible.thumbnailUrl = fresh.thumbnailUrl;
                        visible.downloadSign = fresh.downloadSign;
                        visible.rawUrl = fresh.rawUrl;
                        visible.thumbnailRetried = true;
                        adapter.notifyItemChanged(i);
                    }
                });
            } catch (Exception exception) {
                android.util.Log.w("StorageActivity", "Thumbnail directory refresh failed", exception);
            }
        });
    }

    private void playVideo(StorageEntry entry) {
        StoragePlaybackBridge.play(this, drive, entry, adapter.getData());
    }

    private void openImagePreview(StorageEntry selected) {
        android.util.Log.d(TAG_IMAGE_PREVIEW, "Opening image preview; path=" + selected.path);
        Intent intent = new Intent(this, com.github.tvbox.osc.storage.preview.ImagePreviewActivity.class);
        intent.putExtra("driveId", drive.id);
        intent.putExtra("driveType", drive.type);
        intent.putExtra("driveName", drive.name);
        intent.putExtra("configJson", drive.configJson);
        intent.putExtra("parentPath", selected.parentPath);
        intent.putExtra("selectedPath", selected.path);
        intent.putExtra("sortMode", sortMode);
        intent.putExtra("sortAscending", sortAscending[sortMode]);
        startActivity(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        android.util.Log.d(TAG_IMAGE_PREVIEW, "Storage screen resumed; path=" + currentPath);
    }

    private void showAddOptions() {
        new AlertDialog.Builder(this, R.style.StorageDialogTheme)
                .setTitle(R.string.storage_add)
                .setItems(new String[]{getString(R.string.storage_local), getString(R.string.storage_webdav), getString(R.string.storage_alist)}, (dialog, which) -> {
                    if (which == 0) chooseLocalDirectory();
                    else showConfig(which == 1 ? StorageDrive.WEBDAV : StorageDrive.ALIST, null);
                }).show();
    }

    private void chooseLocalDirectory() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(intent, REQUEST_TREE);
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 41);
            return;
        }
        new ChooserDialog(this, R.style.FileChooserStyle)
                .withStringResources("选择目录", "确定", "取消")
                .withFilter(true, false)
                .withChosenListener((dir, dirFile) -> saveLocalDirectory(Uri.parse(dirFile.getAbsolutePath()), dirFile.getName()))
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_TREE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try {
                getContentResolver().takePersistableUriPermission(uri, flags);
                saveLocalDirectory(uri, displayName(uri));
            } catch (SecurityException exception) {
                Toast.makeText(this, R.string.storage_permission_failed, Toast.LENGTH_LONG).show();
            }
        }
    }

    private String displayName(Uri uri) {
        try {
            String documentId = DocumentsContract.getTreeDocumentId(uri);
            int slash = documentId.lastIndexOf(':');
            String name = slash >= 0 ? documentId.substring(slash + 1) : documentId;
            return name.isEmpty() ? getString(R.string.storage_local) : name;
        } catch (Exception exception) {
            return getString(R.string.storage_local);
        }
    }

    private void saveLocalDirectory(Uri uri, String name) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(name);
        new AlertDialog.Builder(this, R.style.StorageDialogTheme).setTitle(R.string.storage_name)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    StorageDrive item = new StorageDrive();
                    item.name = input.getText().toString().trim();
                    item.type = StorageDrive.LOCAL;
                    JsonObject config = new JsonObject();
                    config.addProperty("uri", uri.toString());
                    item.configJson = config.toString();
                    saveDrive(item);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void showConfig(int type, StorageDrive existing) {
        JsonObject old = existing == null || existing.configJson == null
                ? new JsonObject() : JsonParser.parseString(existing.configJson).getAsJsonObject();
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        form.setPadding(pad, pad, pad, 0);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        EditText name = field(form, R.string.storage_name, existing == null ? "" : existing.name, false);
        EditText url = field(form, R.string.storage_url, configValue(old, "url"), false);
        EditText path = field(form, R.string.storage_initial_path, configValue(old, "initPath"), false);
        EditText username = null;
        EditText password = null;
        EditText dirPassword = null;
        if (type == StorageDrive.WEBDAV) {
            username = field(form, R.string.storage_username, configValue(old, "username"), false);
            password = field(form, R.string.storage_password, configValue(old, "password"), true);
        } else {
            String savedUsername = configValue(old, "username");
            username = field(form, R.string.storage_username, savedUsername, false);
            password = field(form, R.string.storage_login_password,
                    configValue(old, "loginPassword").isEmpty() && !savedUsername.isEmpty()
                            ? configValue(old, "password") : configValue(old, "loginPassword"), true);
            dirPassword = field(form, R.string.storage_path_password,
                    configValue(old, "pathPassword").isEmpty() ? configValue(old, "password") : configValue(old, "pathPassword"), true);
        }
        EditText finalUsername = username;
        EditText finalPassword = password;
        EditText finalDirPassword = dirPassword;
        String oldConfigJson = existing == null ? null : existing.configJson;
        new AlertDialog.Builder(this, R.style.StorageDialogTheme)
                .setTitle(existing == null ? R.string.storage_add : R.string.storage_edit)
                .setView(scroll)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String storageName = name.getText().toString().trim();
                    String base = url.getText().toString().trim();
                    if (storageName.isEmpty() || base.isEmpty()) {
                        Toast.makeText(this, R.string.storage_name_url_required, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    JsonObject config = new JsonObject();
                    config.addProperty("url", base);
                    config.addProperty("initPath", path.getText().toString().trim());
                    if (type == StorageDrive.WEBDAV) {
                        config.addProperty("username", finalUsername.getText().toString());
                        config.addProperty("password", finalPassword.getText().toString());
                    } else {
                        config.addProperty("username", finalUsername.getText().toString());
                        config.addProperty("loginPassword", finalPassword.getText().toString());
                        config.addProperty("pathPassword", finalDirPassword.getText().toString());
                        config.addProperty("password", finalDirPassword.getText().toString());
                    }
                    StorageDrive item = existing == null ? new StorageDrive() : existing;
                    item.name = storageName;
                    item.type = type;
                    item.configJson = config.toString();
                    if (existing != null && !config.toString().equals(oldConfigJson)) {
                        StorageRepository.clearFolderCovers(existing.id);
                    }
                    saveDrive(item);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private EditText field(LinearLayout parent, int label, String value, boolean secret) {
        EditText edit = new EditText(this);
        edit.setHint(label);
        edit.setSingleLine(true);
        edit.setText(value);
        edit.setTextColor(ContextCompat.getColor(this, R.color.dialog_text_primary));
        edit.setHintTextColor(ContextCompat.getColor(this, R.color.dialog_text_hint_bright));
        edit.setTextSize(16);
        edit.setPadding(dp(12), dp(8), dp(12), dp(8));
        edit.setMinHeight(dp(48));
        edit.setBackgroundResource(R.drawable.button_danmu_setting);
        if (secret) edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        parent.addView(edit, params);
        return edit;
    }

    private String configValue(JsonObject config, String key) {
        if (!config.has(key) || config.get(key).isJsonNull()) return "";
        return config.get(key).getAsString();
    }

    private void saveDrive(StorageDrive item) {
        StorageRepository.save(item);
        showRoots();
    }

    private void showManage(int id) {
        StorageDrive selected = null;
        for (StorageDrive item : StorageRepository.getDrives()) if (item.id == id) selected = item;
        if (selected == null) return;
        StorageDrive target = selected;
        List<String> actions = new ArrayList<>();
        actions.add(getString(R.string.storage_delete));
        if (target.type != StorageDrive.LOCAL) actions.add(getString(R.string.storage_edit));
        new AlertDialog.Builder(this, R.style.StorageDialogTheme).setTitle(target.name).setItems(actions.toArray(new String[0]), (dialog, which) -> {
            if (which == 0) {
                new AlertDialog.Builder(this, R.style.StorageDialogTheme).setMessage(R.string.storage_confirm_delete)
                        .setPositiveButton(android.R.string.ok, (d, w) -> {
                            StorageRepository.delete(target);
                            showRoots();
                        }).setNegativeButton(android.R.string.cancel, null).show();
            } else {
                showConfig(target.type, target);
            }
        }).show();
    }

    private void showManageList() {
        List<StorageDrive> drives = StorageRepository.getDrives();
        int padding = dp(18);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(padding, 0, padding, padding);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(padding, dp(8), padding, dp(8));
        TextView heading = dialogText(R.string.storage_manage, 17);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        heading.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        TextView addButton = dialogText(R.string.storage_add_short, 14);
        addButton.setGravity(Gravity.CENTER);
        addButton.setFocusable(true);
        addButton.setClickable(true);
        addButton.setPadding(dp(12), dp(6), dp(12), dp(6));
        addButton.setBackgroundResource(R.drawable.button_danmu_setting);
        header.addView(heading);
        header.addView(addButton);

        ScrollView scroll = new ScrollView(this);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] dialogHolder = {null};
        if (drives.isEmpty()) {
            TextView empty = dialogText(R.string.storage_empty, 14);
            empty.setPadding(dp(12), dp(14), dp(12), dp(14));
            rows.addView(empty);
        } else {
            for (StorageDrive drive : drives) {
                TextView row = dialogText(drive.name, 14);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setFocusable(true);
                row.setClickable(true);
                row.setMinHeight(dp(44));
                row.setPadding(dp(12), dp(8), dp(12), dp(8));
                row.setBackgroundResource(R.drawable.button_danmu_setting);
                row.setOnClickListener(view -> {
                    if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                    showManage(drive.id);
                });
                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
                rowParams.bottomMargin = dp(6);
                rows.addView(row, rowParams);
            }
        }
        scroll.addView(rows);
        int listHeight = drives.isEmpty() ? dp(54) : Math.min(dp(drives.size() * 50), dp(360));
        content.addView(scroll, new LinearLayout.LayoutParams(-1, listHeight));

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.StorageDialogTheme)
                .setCustomTitle(header)
                .setView(content)
                .create();
        dialogHolder[0] = dialog;
        addButton.setOnClickListener(view -> {
            dialog.dismiss();
            showAddOptions();
        });
        dialog.show();
        dialog.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels - dp(48), dp(460)),
                -2);
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView dialogText(int textResource, float sizeSp) {
        return dialogText(getString(textResource), sizeSp);
    }

    private TextView dialogText(String text, float sizeSp) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(ContextCompat.getColor(this, R.color.dialog_text_primary));
        view.setTextSize(sizeSp);
        return view;
    }

    private void showSortOptions() {
        int padding = dp(12);
        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setPadding(padding, 0, padding, dp(8));

        TextView[] labels = new TextView[3];
        ImageView[] arrows = new ImageView[3];
        int[] labelResources = {
                R.string.storage_sort_name,
                R.string.storage_sort_modified,
                R.string.storage_sort_type
        };
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(24), dp(12), dp(20), dp(4));
        TextView heading = dialogText(R.string.storage_sort_dialog_title, 17);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        heading.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout globalToggle = new LinearLayout(this);
        globalToggle.setGravity(Gravity.CENTER_VERTICAL);
        globalToggle.setFocusable(true);
        globalToggle.setClickable(true);
        globalToggle.setBackgroundResource(R.drawable.button_danmu_setting);
        globalToggle.setPadding(dp(8), dp(6), dp(8), dp(6));
        TextView globalLabel = dialogText(R.string.storage_sort_global, 13);
        ImageView globalCheckbox = new ImageView(this);
        LinearLayout.LayoutParams checkParams = new LinearLayout.LayoutParams(dp(20), dp(20));
        checkParams.leftMargin = dp(6);
        globalToggle.addView(globalLabel);
        globalToggle.addView(globalCheckbox, checkParams);
        header.addView(heading);
        header.addView(globalToggle);

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.StorageDialogTheme)
                .setCustomTitle(header)
                .setView(options)
                .setNegativeButton(R.string.storage_done, null)
                .create();

        Runnable updateGlobalCheckbox = () -> {
            globalCheckbox.setImageResource(globalSortEnabled
                    ? R.drawable.icon_storage_checkbox_checked : R.drawable.icon_storage_checkbox);
            globalLabel.setTextColor(ContextCompat.getColor(this, globalSortEnabled
                    ? R.color.color_02F8E1 : R.color.dialog_text_primary));
            globalCheckbox.setContentDescription(getString(globalSortEnabled
                    ? R.string.storage_enabled : R.string.storage_disabled));
        };
        globalToggle.setOnClickListener(view -> {
            setGlobalSortEnabled(!globalSortEnabled);
            updateGlobalCheckbox.run();
        });
        updateGlobalCheckbox.run();

        for (int i = SORT_NAME; i <= SORT_TYPE; i++) {
            final int mode = i;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setFocusable(true);
            row.setClickable(true);
            row.setMinimumHeight(dp(44));
            row.setPadding(dp(12), dp(4), dp(12), dp(4));
            row.setBackgroundResource(R.drawable.button_danmu_setting);

            TextView label = new TextView(this);
            label.setText(labelResources[i]);
            label.setTextSize(14);
            label.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            ImageView arrow = new ImageView(this);
            int iconSize = dp(24);
            row.addView(label);
            row.addView(arrow, new LinearLayout.LayoutParams(iconSize, iconSize));
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
            rowParams.bottomMargin = dp(6);
            options.addView(row, rowParams);
            labels[i] = label;
            arrows[i] = arrow;
            row.setOnClickListener(view -> {
                sortMode = mode;
                sortAscending[mode] = !sortAscending[mode];
                saveSortPreferences();
                updateSortDialogRows(labels, arrows);
                refreshSortOrder();
            });
        }

        LinearLayout folderRow = new LinearLayout(this);
        folderRow.setGravity(Gravity.CENTER_VERTICAL);
        folderRow.setFocusable(true);
        folderRow.setClickable(true);
        folderRow.setMinimumHeight(dp(44));
        folderRow.setPadding(dp(12), dp(4), dp(12), dp(4));
        folderRow.setBackgroundResource(R.drawable.button_danmu_setting);
        TextView folderLabel = new TextView(this);
        folderLabel.setText(getString(R.string.storage_sort_folders_first));
        folderLabel.setTextColor(ContextCompat.getColor(this, R.color.dialog_text_primary));
        folderLabel.setTextSize(14);
        folderLabel.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        ImageView checkbox = new ImageView(this);
        int checkboxSize = dp(24);
        folderRow.addView(folderLabel);
        folderRow.addView(checkbox, new LinearLayout.LayoutParams(checkboxSize, checkboxSize));
        options.addView(folderRow);
        Runnable updateCheckbox = () -> checkbox.setImageResource(foldersFirst
                ? R.drawable.icon_storage_checkbox_checked : R.drawable.icon_storage_checkbox);
        updateCheckbox.run();
        folderRow.setOnClickListener(view -> {
            foldersFirst = !foldersFirst;
            saveSortPreferences();
            updateCheckbox.run();
            refreshSortOrder();
        });

        updateSortDialogRows(labels, arrows);
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels - dp(48), dp(440)),
                    -2);
        }
    }

    private void updateSortDialogRows(TextView[] labels, ImageView[] arrows) {
        int selectedColor = ContextCompat.getColor(this, R.color.color_02F8E1);
        int normalColor = ContextCompat.getColor(this, R.color.dialog_text_primary);
        for (int i = SORT_NAME; i <= SORT_TYPE; i++) {
            boolean selected = i == sortMode;
            labels[i].setTextColor(selected ? selectedColor : normalColor);
            labels[i].setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            arrows[i].setImageResource(sortAscending[i]
                    ? R.drawable.icon_storage_arrow_up : R.drawable.icon_storage_arrow_down);
            arrows[i].setContentDescription(getString(sortAscending[i]
                    ? R.string.storage_sort_ascending : R.string.storage_sort_descending));
            arrows[i].setAlpha(selected ? 1f : 0.45f);
        }
    }

    private static class SortSettings {
        final int mode;
        final boolean[] ascending;
        final boolean foldersFirst;

        SortSettings() {
            this(SORT_NAME, new boolean[]{true, true, true}, true);
        }

        SortSettings(int mode, boolean[] ascending, boolean foldersFirst) {
            this.mode = mode;
            this.ascending = ascending.clone();
            this.foldersFirst = foldersFirst;
        }

        SortSettings copy() {
            return new SortSettings(mode, ascending, foldersFirst);
        }
    }

    private void refreshSortOrder() {
        if (currentPath != null) {
            directoryPositions.remove(currentPath);
            loadDirectory(currentPath);
        }
    }

    private void sort(List<StorageEntry> entries) {
        Collections.sort(entries, new Comparator<StorageEntry>() {
            @Override
            public int compare(StorageEntry left, StorageEntry right) {
                if (foldersFirst && left.directory != right.directory) return left.directory ? -1 : 1;
                String leftName = left.name == null ? "" : left.name.toUpperCase(Locale.CHINESE);
                String rightName = right.name == null ? "" : right.name.toUpperCase(Locale.CHINESE);
                int result;
                if (sortMode == SORT_MODIFIED) {
                    result = Long.compare(left.lastModified, right.lastModified);
                } else if (sortMode == SORT_TYPE) {
                    result = Integer.compare(fileTypeOrder(left), fileTypeOrder(right));
                    if (result == 0) {
                        result = java.text.Collator.getInstance(Locale.CHINESE).compare(leftName, rightName);
                    }
                } else {
                    result = java.text.Collator.getInstance(Locale.CHINESE).compare(leftName, rightName);
                }
                if (sortMode == SORT_TYPE) return result;
                return sortAscending[sortMode] ? result : -result;
            }
        });
    }

    private int fileTypeOrder(StorageEntry entry) {
        if (entry.isVideo()) return sortAscending[SORT_TYPE] ? 0 : 1;
        if (entry.isImage()) return sortAscending[SORT_TYPE] ? 1 : 0;
        return 2;
    }

    @Override
    public void onBackPressed() {
        if (drive == null) {
            super.onBackPressed();
        } else if (pathHistory.isEmpty()) {
            showRoots();
        } else {
            String previous = pathHistory.pop();
            loadDirectory(previous);
        }
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        coverIo.shutdownNow();
        super.onDestroy();
    }
}
