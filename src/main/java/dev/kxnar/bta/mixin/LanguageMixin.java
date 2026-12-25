package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.LanguageArchives;
import java.io.*;
import java.util.List;
import java.util.zip.ZipFile;
import net.minecraft.core.lang.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = LanguageSeeker.class, remap = false)
abstract class LanguageMixin {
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
