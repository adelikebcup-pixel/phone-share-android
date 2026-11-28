package com.localshare.phone;

import android.content.Context;

public final class AppState {
    private static ShareStore store;
    private AppState() {}
    public static synchronized ShareStore store(Context context) {
        if (store == null) store = new ShareStore(context.getApplicationContext());
        return store;
    }
    public static int port(Context context) { return store(context).getPort(); }
    public static void setPort(Context context, int port) { store(context).setPort(port); }
}
