package com.github.tvbox.osc.storage.adapter;

import android.graphics.Color;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.storage.model.StorageEntry;
import com.github.tvbox.osc.storage.provider.StorageProvider;
import com.github.tvbox.osc.storage.thumbnail.StorageThumbnailLoader;

import java.util.ArrayList;

public class StorageAdapter extends BaseQuickAdapter<StorageEntry, BaseViewHolder> {
    private StorageProvider requestProvider;
    private OnThumbnailFailure onThumbnailFailure;

    public StorageAdapter() {
        super(R.layout.item_storage, new ArrayList<>());
    }

    public void setStorageProvider(StorageProvider requestProvider) {
        this.requestProvider = requestProvider;
    }

    public void setOnThumbnailFailure(OnThumbnailFailure listener) {
        onThumbnailFailure = listener;
    }

    @Override
    protected void convert(BaseViewHolder holder, StorageEntry item) {
        TextView name = holder.getView(R.id.storageName);
        TextView meta = holder.getView(R.id.storageMeta);
        ImageView thumb = holder.getView(R.id.storageThumb);
        TextView initial = holder.getView(R.id.storageInitial);
        String title = item.name == null ? "" : item.name;
        name.setText(title);
        meta.setText(item.storageRoot ? rootType(item.storageType) : item.directory ? "文件夹" : size(item.size));
        initial.setText(title.isEmpty() ? "…" : title.substring(0, 1));
        initial.setVisibility(View.VISIBLE);
        initial.setBackgroundColor(item.storageRoot ? rootColor(item.storageType) : item.directory ? Color.rgb(45, 54, 68) : Color.rgb(38, 42, 48));
        if (item.storageRoot) {
            thumb.setImageDrawable(null);
        } else {
            thumb.setTag(R.id.storageThumb, item);
            StorageThumbnailLoader.load(mContext, thumb, item.thumbnailUrl,
                    requestProvider == null ? null : requestProvider.headersFor(item.thumbnailUrl), title, () -> {
                if (onThumbnailFailure != null) onThumbnailFailure.onFailure(item);
            }, () -> {
                if (thumb.getTag(R.id.storageThumb) == item) initial.setVisibility(View.GONE);
            });
        }
        holder.itemView.setOnFocusChangeListener((view, focused) -> {
            view.setSelected(focused);
            view.setScaleX(focused ? 1.03f : 1f);
            view.setScaleY(focused ? 1.03f : 1f);
        });
    }

    private static String rootType(int type) {
        if (type == 0) return "本地";
        if (type == 1) return "WebDAV";
        return "AList";
    }

    private static int rootColor(int type) {
        return type == 0 ? Color.rgb(54, 84, 105) : type == 1 ? Color.rgb(54, 94, 74) : Color.rgb(104, 74, 54);
    }

    private static String size(long bytes) {
        if (bytes <= 0) return "";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024d * 1024d));
    }

    public interface OnThumbnailFailure {
        void onFailure(StorageEntry item);
    }
}
