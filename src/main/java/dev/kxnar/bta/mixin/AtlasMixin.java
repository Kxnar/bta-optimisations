package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ArchiveWalk;
import dev.kxnar.bta.AtlasPixels;
import java.awt.image.*;
import java.io.*;
import java.net.URISyntaxException;
import net.minecraft.client.render.texture.stitcher.*;
import net.minecraft.client.render.texturepack.*;
import net.minecraft.client.util.helper.Textures;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=AtlasStitcher.class, remap=false)
abstract class AtlasMixin {
    // Preserve the original pack and override lookups, including all three retries.
    // For a stock archive, a missing entry does not need a new ZipInputStream.
    @Redirect(method="getImage", at=@At(value="INVOKE",target=
        "Lnet/minecraft/client/render/texturepack/TexturePack;getResourceAsStream(Ljava/lang/String;)Ljava/io/InputStream;"),allow=1)
    private InputStream opt$layer(TexturePack pack,String path) {
        if (pack.getClass()==TexturePackDefault.class && path.startsWith("/") && !pack.hasFile(path)) return null;
        return pack.getResourceAsStream(path);
    }

    @Redirect(method="getImage", at=@At(value="INVOKE", target=
            "Lnet/minecraft/client/util/helper/Textures;readImageUnhandled(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"), allow=1)
    private BufferedImage opt$pixels(InputStream stream) throws IOException {
        return AtlasPixels.read(stream, Textures::readImageUnhandled);
    }

    @Redirect(method="initializeAll", at=@At(value="INVOKE", target=
        "Lnet/minecraft/client/render/texture/stitcher/TextureRegistry;getFilesAndSubFiles(Ljava/lang/String;Z)[Ljava/lang/String;"), allow=1)
    private String[] opt$walk(String folder, boolean recurse) throws IOException, URISyntaxException {
        try (AutoCloseable ignored = ArchiveWalk.join()) {
            return TextureRegistry.getFilesAndSubFiles(folder, recurse);
        } catch (IOException | URISyntaxException | RuntimeException e) {
            throw e;
        } catch (Exception impossible) {
            throw new IOException(impossible);
        }
    }
}
