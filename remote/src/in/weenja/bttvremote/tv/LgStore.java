package in.weenja.bttvremote.tv;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/**
 * What the app keeps about the paired LG TV, in a small file (dir/tv.properties): the client key from the prompt,
 * the MAC addresses (Wake-on-LAN), whether the TV wants TLS (wss on 3001), and its name. Plain Java, so the
 * desktop tests use it too. The address itself is a setting of the app (Tuning.TV_HOST).
 */
final class LgStore {

    private static final Object LOCK = new Object();
    private static final String FILE = "tv.properties";
    static final String KEY = "key", MACS = "macs", SECURE = "secure", NAME = "name";

    private final File dir;

    LgStore(File dir) {
        this.dir = dir;
    }

    private File file() {
        return new File(dir, FILE);
    }

    private Properties load() {
        Properties p = new Properties();
        File f = file();
        if (!f.exists()) return p;
        try (InputStream in = new FileInputStream(f)) {
            p.load(in);
        } catch (IOException ignored) {
        }
        return p;
    }

    private void save(Properties p) {
        dir.mkdirs();
        File tmp = new File(dir, FILE + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            p.store(out, "LG TV pairing");
        } catch (IOException e) {
            return;
        }
        if (!tmp.renameTo(file())) {
            file().delete();
            tmp.renameTo(file());
        }
    }

    String get(String key) {
        synchronized (LOCK) {
            return load().getProperty(key);
        }
    }

    void put(String key, String value) {
        synchronized (LOCK) {
            Properties p = load();
            if (value == null) p.remove(key);
            else p.setProperty(key, value);
            save(p);
        }
    }

    String key() {
        String k = get(KEY);
        return k == null || k.isEmpty() ? null : k;
    }

    List<String> macs() {
        String m = get(MACS);
        if (m == null || m.isEmpty()) return new ArrayList<>();
        return new ArrayList<>(Arrays.asList(m.split(",")));
    }

    void macs(List<String> macs) {
        put(MACS, String.join(",", macs));
    }

    boolean secure() {
        return "true".equals(get(SECURE));
    }

    String name() {
        String n = get(NAME);
        return n == null ? "" : n;
    }

    void clear() {
        synchronized (LOCK) {
            file().delete();
        }
    }
}
