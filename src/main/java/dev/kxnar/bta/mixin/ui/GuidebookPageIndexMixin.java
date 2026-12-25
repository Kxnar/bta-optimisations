package dev.kxnar.bta.mixin.ui;

import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.gui.guidebook.GuidebookPage;
import net.minecraft.client.gui.guidebook.GuidebookPageManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The number of a page of the guidebook. BTA searches the list of all pages for it, several times per frame. */
@Mixin(value = GuidebookPageManager.class, remap = false)
abstract class GuidebookPageIndexMixin {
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
