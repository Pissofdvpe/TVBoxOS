package com.github.tvbox.osc.storage.activity;

import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.storage.model.StorageDrive;
import com.github.tvbox.osc.storage.model.StorageEntry;
import com.github.tvbox.osc.storage.provider.AlistStorageProvider;
import com.github.tvbox.osc.storage.provider.StorageProvider;
import com.github.tvbox.osc.storage.provider.StorageProviderFactory;
import com.github.tvbox.osc.ui.fragment.PlayFragment;
import com.github.tvbox.osc.util.LOG;

import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class StoragePlaybackActivity extends BaseActivity {
    private PlayFragment playFragment;
    private View playerHost;
    private TextView title;
    private TextView status;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService playbackIo = Executors.newSingleThreadExecutor();
    private boolean triedSignedFallback;
    private boolean playbackStarted;
    private boolean miniPlayer = true;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_storage_playback;
    }

    @Override
    protected void init() {
        LOG.i("storage playback activity initializing TVBox player");
        playerHost = findViewById(R.id.storagePlayerHost);
        title = findViewById(R.id.storagePlayerTitle);
        status = findViewById(R.id.storagePlaybackStatus);
        title.setText(getIntent().getStringExtra("name"));
        playFragment = new PlayFragment();
        getSupportFragmentManager().beginTransaction()
                .add(R.id.storagePlayerHost, playFragment)
                .commitNow();
        playFragment.setUserVisibleHint(true);
        playFragment.setPreviewMode(true);
        playFragment.setStoragePlaybackErrorListener(this::retrySignedAlistUrl);
        playFragment.getViewLifecycleOwnerLiveData().observe(this, owner -> resolveAndStartPlayback());
    }

    private void resolveAndStartPlayback() {
        if (playbackStarted || isFinishing() || playFragment == null || playFragment.getView() == null) return;
        playbackStarted = true;
        StorageDrive drive = getStorageDrive();
        StorageEntry entry = getStorageEntry();
        status.setText(R.string.storage_resolving_video);
        playbackIo.execute(() -> {
            try {
                StorageProvider provider = StorageProviderFactory.create(this, drive);
                String url = provider.resolveFile(drive, entry);
                runOnUiThread(() -> {
                    if (isFinishing() || playFragment == null) return;
                    status.setVisibility(View.GONE);
                    playFragment.setStoragePlayback(entry.name, url,
                            new HashMap<>(provider.headersFor(url)));
                    LOG.i("storage playback activity handed video to TVBox player");
                });
            } catch (Exception exception) {
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    status.setText(getString(R.string.storage_open_failed, exception.getMessage()));
                    Toast.makeText(this, getString(R.string.storage_open_failed, exception.getMessage()),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void retrySignedAlistUrl() {
        if (triedSignedFallback || getIntent().getIntExtra("driveType", -1) != StorageDrive.ALIST) {
            if (triedSignedFallback) Toast.makeText(this, R.string.storage_play_failed, Toast.LENGTH_LONG).show();
            return;
        }
        triedSignedFallback = true;
        StorageDrive drive = getStorageDrive();
        StorageEntry entry = getStorageEntry();
        io.execute(() -> {
            try {
                AlistStorageProvider provider = new AlistStorageProvider();
                String fallback = provider.resolveSignedUrl(drive, entry);
                runOnUiThread(() -> {
                    if (playFragment != null) {
                        playFragment.retryStoragePlayback(fallback,
                                new HashMap<>(provider.headersFor(fallback)));
                    }
                });
            } catch (Exception exception) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.storage_play_failed), Toast.LENGTH_LONG).show());
            }
        });
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                && event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
            setMiniPlayer(!miniPlayer);
            return true;
        }
        if (playFragment != null && playFragment.dispatchKeyEvent(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (playFragment != null && playFragment.onKeyDown(keyCode, event)) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (playFragment != null && playFragment.onKeyUp(keyCode, event)) return true;
        return super.onKeyUp(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (!miniPlayer) {
            setMiniPlayer(true);
            return;
        }
        if (playFragment != null && playFragment.onBackPressed()) return;
        super.onBackPressed();
    }

    private void setMiniPlayer(boolean mini) {
        miniPlayer = mini;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) playerHost.getLayoutParams();
        if (mini) {
            params.width = getResources().getDimensionPixelSize(R.dimen.vs_480);
            params.height = getResources().getDimensionPixelSize(R.dimen.vs_320);
            params.gravity = Gravity.TOP | Gravity.START;
            params.leftMargin = getResources().getDimensionPixelSize(R.dimen.vs_50);
            params.topMargin = getResources().getDimensionPixelSize(R.dimen.vs_30);
            if (!playbackStarted || status.getText().equals(getString(R.string.storage_resolving_video))) {
                status.setVisibility(View.VISIBLE);
            }
        } else {
            params.width = ViewGroup.LayoutParams.MATCH_PARENT;
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
            params.gravity = Gravity.TOP | Gravity.START;
            params.leftMargin = 0;
            params.topMargin = 0;
            status.setVisibility(View.GONE);
        }
        playerHost.setLayoutParams(params);
        if (playFragment != null) playFragment.setPreviewMode(mini);
    }

    private StorageDrive getStorageDrive() {
        StorageDrive drive = new StorageDrive();
        drive.id = getIntent().getIntExtra("driveId", 0);
        drive.type = getIntent().getIntExtra("driveType", -1);
        drive.name = getIntent().getStringExtra("driveName");
        drive.configJson = getIntent().getStringExtra("configJson");
        return drive;
    }

    private StorageEntry getStorageEntry() {
        return (StorageEntry) getIntent().getSerializableExtra("entry");
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        playbackIo.shutdownNow();
        super.onDestroy();
    }
}
