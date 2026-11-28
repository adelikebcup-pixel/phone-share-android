package android.content;

import android.content.res.AssetManager;
import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Only OS adapters are substituted; all sharing and HTTP code runs unchanged. */
public class Context {
    public static final int MODE_PRIVATE = 0;
    private final Map<String, MemoryPreferences> preferences = new HashMap<>();
    private final File assets;
    private final File files;
    public Context(File assets, File files) { this.assets = assets; this.files = files; }
    public Context getApplicationContext() { return this; }
    public synchronized SharedPreferences getSharedPreferences(String name, int mode) {
        return preferences.computeIfAbsent(name, unused -> new MemoryPreferences());
    }
    public AssetManager getAssets() { return new AssetManager(assets); }
    public File getFilesDir() { return files; }
    public File getCacheDir() { return new File(files, "cache"); }
    public String getPackageName() { return "com.localshare.phone"; }

    private static final class MemoryPreferences implements SharedPreferences {
        private final Map<String, Object> values = new HashMap<>();
        public synchronized Map<String, ?> getAll() { return new HashMap<>(values); }
        public synchronized String getString(String key, String def) { return (String)values.getOrDefault(key, def); }
        @SuppressWarnings("unchecked")
        public synchronized Set<String> getStringSet(String key, Set<String> def) { return (Set<String>)values.getOrDefault(key, def); }
        public synchronized int getInt(String key, int def) { return (Integer)values.getOrDefault(key, def); }
        public synchronized long getLong(String key, long def) { return (Long)values.getOrDefault(key, def); }
        public synchronized float getFloat(String key, float def) { return (Float)values.getOrDefault(key, def); }
        public synchronized boolean getBoolean(String key, boolean def) { return (Boolean)values.getOrDefault(key, def); }
        public synchronized boolean contains(String key) { return values.containsKey(key); }
        public Editor edit() {
            return new Editor() {
                private final Map<String, Object> pending = new HashMap<>();
                private final Set<String> removed = new HashSet<>();
                private boolean clear;
                public Editor putString(String key, String value) { pending.put(key, value); return this; }
                public Editor putStringSet(String key, Set<String> value) { pending.put(key, new HashSet<>(value)); return this; }
                public Editor putInt(String key, int value) { pending.put(key, value); return this; }
                public Editor putLong(String key, long value) { pending.put(key, value); return this; }
                public Editor putFloat(String key, float value) { pending.put(key, value); return this; }
                public Editor putBoolean(String key, boolean value) { pending.put(key, value); return this; }
                public Editor remove(String key) { removed.add(key); return this; }
                public Editor clear() { clear = true; return this; }
                public boolean commit() {
                    synchronized (MemoryPreferences.this) {
                        if (clear) values.clear();
                        for (String key : removed) values.remove(key);
                        values.putAll(pending);
                    }
                    return true;
                }
                public void apply() { commit(); }
            };
        }
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
    }
}
