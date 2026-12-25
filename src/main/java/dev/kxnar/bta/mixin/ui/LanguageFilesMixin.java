package dev.kxnar.bta.mixin.ui;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.ui.LanguageArchives;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.zip.ZipFile;
import net.minecraft.core.lang.Language;
import net.minecraft.core.lang.LanguageSeeker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Reads each language file once ({@link LanguageArchives}), not twice for each language. */
@Mixin(value = LanguageSeeker.class, remap = false)
abstract class LanguageFilesMixin {
    @WrapMethod(method = "seek")
    private static Language opt$seek(String id, Operation<Language> original) {
        try (var files = new LanguageArchives()) {
            return original.call(id);
        }
    }

    @WrapMethod(method = "getAvailableLanguages")
    private static List<Language> opt$available(Operation<List<Language>> original) {
        try (var files = new LanguageArchives()) {
            return original.call();
        }
    }

    @Redirect(
            method = {"seek", "getAvailableLanguages"},
            at = @At(value = "NEW", target = "(Ljava/io/File;)Ljava/util/zip/ZipFile;"),
            require = 2,
            allow = 2)
    private static ZipFile opt$language(File path) throws IOException {
        return LanguageArchives.read(path);
    }
}
