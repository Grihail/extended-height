package io.github.extendedheight.core.cubic.io;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.extendedheight.ExtendedHeightMod;

/** LRU открытых файлов областей: сверх предела закрывает по одному давно не нужному */
public final class RegionCache {

    private final int limit;
    /** Порядок доступа: первый — самый старый */
    private final LinkedHashMap<String, EhRegionFile> files = new LinkedHashMap<>(64, 0.75f, true);
    private int closedByLimit;

    public RegionCache(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be >= 1");
        }
        this.limit = limit;
    }

    /** Открыть или взять из кэша; вызывающий обязан вернуть файл через release */
    public synchronized EhRegionFile acquire(File file, EhRegionFile.Kind kind, int rx, int ry, int rz)
        throws IOException {
        String key = file.getPath();
        EhRegionFile f = files.get(key);
        if (f == null) {
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
                throw new IOException("Cannot create " + dir);
            }
            f = EhRegionFile.open(file, kind, rx, ry, rz);
            files.put(key, f);
            evict();
        }
        f.refs++;
        return f;
    }

    public synchronized void release(EhRegionFile f) {
        f.refs--;
        if (f.refs == 0 && files.size() > limit) {
            evict();
        }
    }

    /** Закрывает самые старые незанятые файлы, пока их больше предела */
    private void evict() {
        Iterator<Map.Entry<String, EhRegionFile>> it = files.entrySet()
            .iterator();
        while (files.size() > limit && it.hasNext()) {
            EhRegionFile f = it.next()
                .getValue();
            if (f.refs > 0) {
                continue;
            }
            it.remove();
            closedByLimit++;
            try {
                f.close();
            } catch (IOException e) {
                ExtendedHeightMod.LOG.error("Cannot close cubic region file {}", f.file, e);
            }
        }
    }

    public synchronized int openCount() {
        return files.size();
    }

    public synchronized int closedByLimit() {
        return closedByLimit;
    }

    /** fsync всех открытых файлов */
    public void syncAll() throws IOException {
        for (EhRegionFile f : snapshot()) {
            try {
                f.sync();
            } catch (IOException e) {
                // Закрыт вытеснением: при закрытии уже был fsync
                if (!f.isClosed()) throw e;
            }
        }
    }

    /** Закрыть всё (выход из мира) */
    public synchronized void closeAll() throws IOException {
        IOException first = null;
        for (EhRegionFile f : files.values()) {
            try {
                f.close();
            } catch (IOException e) {
                if (first == null) first = e;
            }
        }
        files.clear();
        if (first != null) {
            throw first;
        }
    }

    private synchronized List<EhRegionFile> snapshot() {
        return new ArrayList<>(files.values());
    }
}
