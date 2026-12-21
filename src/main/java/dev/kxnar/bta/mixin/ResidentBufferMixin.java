package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.ResidentTerrain;
import java.nio.ByteBuffer;
import net.minecraft.client.render.terrain.*;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=VertexBuffer.class,remap=false)
abstract class ResidentBufferMixin {
    @Redirect(method="insertAtIndex",at=@At(value="INVOKE",target=
            "Lorg/lwjgl/opengl/GL41;glBufferSubData(IJLjava/nio/ByteBuffer;)V"),allow=1)
    private void opt$upload(int binding,long position,ByteBuffer data,VertexData<?> source,int index) {
        ResidentTerrain.upload((VertexBuffer)(Object)this,binding,position,data,
                source.getClass()==TessellatorTerrainImpl.TerrainVertexData.class);
    }

    @Inject(method="removeEntry",at=@At("HEAD"))
    private void opt$remove(VertexBuffer.Entry<?> entry,CallbackInfo ci) {
        if (entry!=null) ResidentTerrain.remove((VertexBuffer)(Object)this,entry.position);
    }
}
