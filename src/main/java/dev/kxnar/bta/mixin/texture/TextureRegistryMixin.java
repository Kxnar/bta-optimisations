package dev.kxnar.bta.mixin.texture;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.texture.TexturePackArchive;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.util.Map;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = TextureRegistry.class, remap = false)
abstract class TextureRegistryMixin {
    @WrapMethod(method = "init")
    private static void opt$initWalk(Operation<Void> original) {
        try (TexturePackArchive ignored = new TexturePackArchive()) {
            original.call();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Redirect(
            method = "getFilesAndSubFiles",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Ljava/nio/file/FileSystems;newFileSystem(Ljava/net/URI;Ljava/util/Map;)Ljava/nio/file/FileSystem;"),
            allow = 1)
    private static FileSystem opt$open(URI uri, Map<String, ?> options) throws IOException {
        return TexturePackArchive.open(uri, options);
    }

    @Redirect(
            method = "getFilesAndSubFiles",
            at = @At(value = "INVOKE", target = "Ljava/nio/file/FileSystem;close()V"),
            require = 2,
            allow = 2)
    private static void opt$close(FileSystem files) throws IOException {
        TexturePackArchive.release(files);
    }

    // Only reuse the prefix. The atlas and icon are still resolved through the live maps.
    @Redirect(
            method = {
                "getTexture(Lnet/minecraft/core/util/collection/NamespaceID;)Lnet/minecraft/client/render/texture/stitcher/IconCoordinate;",
                "hasTexture(Lnet/minecraft/core/util/collection/NamespaceID;)Z"
            },
            at = @At(value = "INVOKE", target = "Ljava/lang/String;substring(II)Ljava/lang/String;"),
            require = 2,
            allow = 2)
    private static String opt$prefix(String value, int start, int end) {
        if (start == 0) {
            if (end == 3 && value.startsWith("gui")) return "gui";
            if (end == 4 && value.startsWith("item")) return "item";
            if (end == 5 && value.startsWith("block")) return "block";
            if (end == 8 && value.startsWith("particle")) return "particle";
        }
        return value.substring(start, end);
    }
}
