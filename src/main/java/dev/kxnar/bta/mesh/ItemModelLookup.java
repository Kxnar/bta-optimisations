package dev.kxnar.bta.mesh;

import dev.kxnar.bta.startup.Audit;
import java.util.AbstractMap;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.item.Item;

/** Only the item dispatcher's private map. Index live associations, never a stack or its variant. */
public final class ItemModelLookup extends AbstractMap<Object, Object> {

    private static final class Page {
        final Item[] keys = new Item[256];
        final Object[] values = new Object[256];
    }

    private final Map<Object, Object> live;
    private Page[] pages = new Page[128];

    public ItemModelLookup(Map<Object, Object> live) {
        this.live = live;
    }

    @Override
    public Object put(Object key, Object value) {
        Object previous = live.put(key, value);
        if (pages != null && key instanceof Item item && (item.id & ~32767) == 0) {
            int slot = item.id >>> 8;
            Page page = pages[slot];
            if (page == null) pages[slot] = page = new Page();
            page.keys[item.id & 255] = item;
            page.values[item.id & 255] = value;
        }
        return previous;
    }

    @Override
    public Object getOrDefault(Object key, Object missing) {
        if (pages != null && key instanceof Item item && (item.id & ~32767) == 0) {
            Page page = pages[item.id >>> 8];
            if (page != null && page.keys[item.id & 255] == key) {
                Object result = page.values[item.id & 255];
                if (Audit.ON) Audit.check("models of items", result == live.getOrDefault(key, missing));
                return result;
            }
        }
        return live.getOrDefault(key, missing);
    }

    @Override
    public Object get(Object key) {
        return live.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
        return live.containsKey(key);
    }

    @Override
    public int size() {
        return live.size();
    }

    @Override
    public void clear() {
        live.clear();
        if (pages != null) Arrays.fill(pages, null);
    }

    // An escaped writable view could mutate the underlying table without calling put.
    // No more indexing in this dispatcher, even after a later clear.
    @Override
    public Set<Entry<Object, Object>> entrySet() {
        pages = null;
        return live.entrySet();
    }
}
