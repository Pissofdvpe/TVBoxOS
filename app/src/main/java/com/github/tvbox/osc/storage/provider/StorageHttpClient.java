package com.github.tvbox.osc.storage.provider;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;

public final class StorageHttpClient {
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build();
    private static final OkHttpClient DIRECTORY_CLIENT = CLIENT.newBuilder()
            .readTimeout(60, TimeUnit.SECONDS)
            .build();

    private StorageHttpClient() {
    }

    public static OkHttpClient get() {
        return CLIENT;
    }

    public static OkHttpClient getDirectoryClient() {
        return DIRECTORY_CLIENT;
    }
}
