package dev.kxnar.bta.mixin;

import net.minecraft.client.render.dynamictexture.DynamicTextureCustom;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The stock sheet is already split into contiguous RGBA frames for each atlas layer. */
@Mixin(value=DynamicTextureCustom.class,remap=false)
abstract class FrameMixin {
    @Shadow @Final protected byte[][] frameData;
    @Shadow @Final protected int frameCount;
    @Shadow private byte blend(int a,int b,float factor) { throw new AssertionError(); }
    @Unique private static final boolean opt$auditFrames=Boolean.getBoolean("btaopt.audit");
    @Unique private static int opt$copies,opt$blends;

    @Unique private int opt$stride(DynamicTextureCustom target,int first,int second) {
        if (target.getClass()!=DynamicTextureCustom.class || first<0 || second<0
                || first>=frameCount || second>=frameCount) return 0;
        IconCoordinate icon=target.targetTexture;
        if (icon.getClass()!=IconCoordinate.class || icon.width<=0 || icon.height<=0
                || icon.parentAtlas.layerCount!=frameData.length) return 0;
        long pixels=(long)icon.width*icon.height;
        if (pixels>Integer.MAX_VALUE/4) return 0;
        int bytes=(int)pixels*4;
        for (int i=0;i<frameData.length;i++) {
            if (frameData[i]==null || frameData[i].length!=(long)bytes*frameCount
                    || target.getImageData(i)==null || target.getImageData(i).length!=bytes) return 0;
        }
        return bytes;
    }

    @Inject(method="transferFrame",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$copy(int frame,CallbackInfo ci) {
        var self=(DynamicTextureCustom)(Object)this;
        int size=opt$stride(self,frame,frame);
        if (size==0) return;
        for (int i=0;i<frameData.length;i++)
            System.arraycopy(frameData[i],frame*size,self.getImageData(i),0,size);
        if (opt$auditFrames && ++opt$copies==64) System.out.println("AUDIT animation copies=64");
        ci.cancel();
    }

    @Inject(method="transferBlendedFrame",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$blend(int first,int second,float factor,CallbackInfo ci) {
        if (!(factor>0 && factor<1)) return;
        var self=(DynamicTextureCustom)(Object)this;
        int size=opt$stride(self,first,second);
        if (size==0) return;
        for (int i=0;i<frameData.length;i++) {
            byte[] from=frameData[i],to=self.getImageData(i);
            int a=first*size,b=second*size;
            for (int j=0;j<size;j++) to[j]=blend(from[a+j],from[b+j],factor);
        }
        if (opt$auditFrames && ++opt$blends==64) System.out.println("AUDIT animation blends=64");
        ci.cancel();
    }
}
