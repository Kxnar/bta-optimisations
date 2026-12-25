package dev.kxnar.bta.mixin;

import java.util.*;
import net.minecraft.client.gui.guidebook.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = GuidebookPageManager.class, remap = false)
abstract class PageMixin {
    @Shadow
    @Final
    private List<GuidebookPage> pages;

    @Unique
    private final IdentityHashMap<GuidebookPage, Integer> opt$pages = new IdentityHashMap<>();

    @Unique
    private boolean opt$ready;

    @Inject(method = "updatePages", at = @At("HEAD"), allow = 1)
    private void opt$reset(CallbackInfo ci) {
        opt$ready = false;
        opt$pages.clear();
    }

    @Inject(method = "updatePages", at = @At("RETURN"), allow = 1)
    private void opt$index(CallbackInfo ci) {
        for (int i = 0; i < pages.size(); i++) opt$pages.putIfAbsent(pages.get(i), i);
        opt$ready = true;
    }

    @Redirect(
            method = {"getPageIndex", "getSectionIndex"},
            at = @At(value = "INVOKE", target = "Ljava/util/List;indexOf(Ljava/lang/Object;)I"),
            require = 3,
            allow = 3)
    private int opt$number(List<?> list, Object page) {
        if (opt$ready
                && list == pages
                && page != null
                && page.getClass().getName().startsWith("net.minecraft.client.gui.guidebook.")) {
            Integer index = opt$pages.get(page);
            if (index != null) return index;
        }
        return list.indexOf(page);
    }
}
