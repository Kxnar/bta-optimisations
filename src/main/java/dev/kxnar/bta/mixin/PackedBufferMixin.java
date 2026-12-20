package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.PackedUpload;
import java.nio.ByteBuffer;
import net.minecraft.client.render.terrain.VertexBuffer;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=VertexBuffer.class,remap=false)
abstract class PackedBufferMixin {
    @Shadow private int vbo;

    @Redirect(method="insertAtIndex",at=@At(value="INVOKE",target=
            "Lorg/lwjgl/opengl/GL41;glBufferSubData(IJLjava/nio/ByteBuffer;)V"),allow=1)
    private void opt$transfer(int binding,long position,ByteBuffer data) {
        if (!PackedUpload.issue(vbo,binding,position,data)) GL41.glBufferSubData(binding,position,data);
    }
}
