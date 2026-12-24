package fixture;

import java.util.Map;
import net.minecraft.client.render.item.model.ItemModel;
import net.minecraft.client.render.item.model.ItemModelDispatcher;
import net.minecraft.client.render.item.model.ItemModelStandard;
import net.minecraft.core.item.Item;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.Items;

final class ItemModelsCheck {
    @SuppressWarnings("unchecked")
    static void verify() throws Exception {
        Checks trace = new Checks();
        var dispatcher = ItemModelDispatcher.getInstance();
        var map = (Map<Item, ItemModel>) Scenario.field(dispatcher, "dispatches");
        int count = 0;
        for (int pass = 0; pass < 2; pass++) {
            if (dispatcher.getDispatch((ItemStack) null) != ItemModelDispatcher.emptyModel)
                throw new AssertionError("empty model");
            for (Item item : Item.itemsList) {
                if (item == null) continue;
                ItemModel model = map.containsKey(item) ? map.get(item) : dispatcher.getDefault();
                if (dispatcher.getDispatch(item) != model) throw new AssertionError("model " + item.id);
                for (int meta : new int[] {0, 1, 15, 65535}) {
                    ItemStack stack = new ItemStack(item, 1, meta, null);
                    if (dispatcher.getDispatch(stack) != model) throw new AssertionError("stack " + item.id);
                }
                trace.data.writeInt(item.id);
                trace.data.writeUTF(model.getClass().getName());
                count++;
            }
            if (pass == 0) {
                var sample = Items.TOOL_SHOVEL_WOOD;
                var old = dispatcher.getDispatch(sample);
                var updated = new ItemModelStandard(sample);
                dispatcher.addDispatch(updated);
                if (dispatcher.getDispatch(sample) != updated) throw new AssertionError("typed replacement");
                dispatcher.addDispatch(sample, old);
                if (dispatcher.getDispatch(sample) != old) throw new AssertionError("generic replacement");
                dispatcher.reload();
            }
        }
        // This is the final check, after all world rendering. Verify external entry writes
        // cannot make the index stale and immediately restore the original reference.
        for (var entry : map.entrySet()) {
            if (entry.getKey() != Items.TOOL_SHOVEL_WOOD) continue;
            var before = entry.getValue();
            try {
                entry.setValue(dispatcher.getDefault());
                if (dispatcher.getDispatch(entry.getKey()) != dispatcher.getDefault())
                    throw new AssertionError("escaped item view");
            } finally {
                entry.setValue(before);
            }
            trace.report("items-" + count);
            return;
        }
        throw new AssertionError("missing item for replacement");
    }
}
