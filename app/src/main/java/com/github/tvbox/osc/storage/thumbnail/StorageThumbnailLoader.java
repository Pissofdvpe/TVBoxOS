package com.github.tvbox.osc.storage.thumbnail;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;

import com.bumptech.glide.load.HttpException;

import javax.net.ssl.SSLException;
import java.util.Map;

public final class StorageThumbnailLoader {
    private StorageThumbnailLoader() {
    }

    public static void load(Context context, ImageView view, String url, Map<String, String> headers, String label) {
        load(context, view, url, headers, label, null);
    }

    public static void load(Context context, ImageView view, String url, Map<String, String> headers, String label, Runnable onFailure) {
        load(context, view, url, headers, label, onFailure, null);
    }

    public static void load(Context context, ImageView view, String url, Map<String, String> headers,
                            String label, Runnable onFailure, Runnable onSuccess) {
        Drawable fallback = new ColorDrawable(Color.TRANSPARENT);
        view.setContentDescription(label);
        if (url == null || url.isEmpty()) {
            Glide.with(context).clear(view);
            view.setImageDrawable(null);
            return;
        }
        okhttp3.HttpUrl parsedUrl = okhttp3.HttpUrl.parse(url);
        String requestHost = parsedUrl == null ? "unknown" : parsedUrl.host();
        boolean authorizationSent = headers != null && headers.containsKey("Authorization");
        Object model = url;
        if (headers != null && !headers.isEmpty() && (url.startsWith("http://") || url.startsWith("https://"))) {
            LazyHeaders.Builder builder = new LazyHeaders.Builder();
            for (Map.Entry<String, String> header : headers.entrySet()) {
                builder.addHeader(header.getKey(), header.getValue());
            }
            model = new GlideUrl(url, builder.build());
        }
        Glide.with(context)
                .load(model)
                .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                .centerCrop()
                .override(160, 160)
                .placeholder(fallback)
                .error(fallback)
                .listener(new RequestListener<Drawable>() {
                    @Override
                    public boolean onLoadFailed(GlideException exception, Object model, Target<Drawable> target, boolean firstResource) {
                        Throwable cause = exception.getRootCauses().isEmpty() ? exception : exception.getRootCauses().get(0);
                        boolean tlsFailure = hasTlsFailure(cause);
                        android.util.Log.w("StorageThumb", "thumbnail failed; cause=" + describeFailure(cause)
                                + "; host=" + requestHost
                                + "; authorization=" + (authorizationSent ? "present" : "absent")
                                + (tlsFailure ? "; retry=skipped" : ""));
                        if (!tlsFailure && onFailure != null) onFailure.run();
                        return false;
                    }

                    @Override
                    public boolean onResourceReady(Drawable resource, Object model, Target<Drawable> target, DataSource dataSource, boolean firstResource) {
                        android.util.Log.d("StorageThumb", "thumbnail loaded; host=" + requestHost
                                + "; source=" + dataSource);
                        if (onSuccess != null) onSuccess.run();
                        return false;
                    }
                })
                .into(view);
    }

    private static boolean hasTlsFailure(Throwable cause) {
        for (Throwable current = cause; current != null; current = current.getCause()) {
            if (current instanceof SSLException) return true;
        }
        return false;
    }

    private static String describeFailure(Throwable cause) {
        StringBuilder description = new StringBuilder();
        for (Throwable current = cause; current != null; current = current.getCause()) {
            if (description.length() > 0) description.append(" <- ");
            description.append(current.getClass().getSimpleName());
            if (current instanceof HttpException) {
                description.append("(http=").append(((HttpException) current).getStatusCode()).append(')');
            } else if (current instanceof SSLException && current.getMessage() != null) {
                description.append('(').append(current.getMessage().replaceAll("https?://[^\\s]+", "[url]")).append(')');
            }
            if (description.length() > 500) break;
        }
        return description.toString();
    }
}
